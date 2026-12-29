package com.pilzbros.archiver.survey;

import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Carries out a {@link WarpSurvey}: finds out which warps there are, then visits them one at a time. Call {@link #tick}
 * regularly and pass on what the server does.
 * <p>
 * Doesn't use any Minecraft classes, so it can be tested without a game.
 */
public class SurveyRunner {
    /** What the runner needs the game for. */
    public interface Client {
        /** Run a command, given without the slash. */
        void runCommand(String command);

        /** Ask the server for completions of the text. The answer goes to {@link SurveyRunner#onCompletions}. */
        void requestCompletions(int id, String text);

        /** Where the player is, or null while they aren't in a world. */
        SurveyLocation location();

        /** Whether the chunks around the player have arrived. */
        boolean isGroundLoaded();

        void info(String message);

        void warning(String message);
    }

    /**
     * @param warpCommand   command to use a warp, without slash
     * @param listCommand   command that lists the warps
     * @param arrivalCommand command to run on arrival unless the player is in creative or spectator already, may be empty
     * @param staySeconds   time to stay at a warp after the ground has loaded
     * @param pauseSeconds  time between leaving a warp and the next command
     * @param timeoutSeconds time to wait for a warp to work
     * @param limit         stop after this many warps, 0 for no limit
     */
    public record Options(String warpCommand, String listCommand, String arrivalCommand, double staySeconds, double pauseSeconds, double timeoutSeconds, int limit) {
    }

    private enum Step { SETTLE, COMPLETIONS, LIST, NEXT, ARRIVE, GROUND, STAY, DONE }

    private static final int MAX_ATTEMPTS = 3;
    private static final int MAX_COOLDOWNS = 20;
    private static final long SETTLE_MILLIS = 3_000;
    private static final long COMPLETIONS_MILLIS = 6_000;
    private static final long LIST_MILLIS = 5_000;
    private static final long GROUND_MILLIS = 15_000;
    /** Time for the server to change the game mode by itself, which can be set per world. */
    private static final long GAME_MODE_MILLIS = 1_000;
    private static final long RETRY_MILLIS = 5_000;
    private static final long COOLDOWN_MILLIS = 10_000;
    /** The teleport can follow right after a message that looks like an error, e.g. one about a different plugin. */
    private static final long FAILURE_GRACE_MILLIS = 2_000;
    /** Extra time if the server says the teleport takes a while. */
    private static final long WARMUP_MILLIS = 60_000;

    // EssentialsX messages: errors, being on a cooldown, and having to stand still first
    private static final Pattern FAILURE = Pattern.compile(
        "error|(no|not have) access|does ?n[o']t exist|not (find|found)|unknown (or incomplete )?command|permission|not allowed|denied|invalid|can ?not|can't|unsafe|cancell?ed",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern COOLDOWN = Pattern.compile("before next (teleport|command)|cooldown|wait .*(second|minute)", Pattern.CASE_INSENSITIVE);
    private static final Pattern WARMUP = Pattern.compile("will commence|don'?t move|teleporting in", Pattern.CASE_INSENSITIVE);

    private final Client client;
    private final WarpSurvey survey;
    private final Options options;

    private Step step = Step.SETTLE;
    private long stepStart = -1;
    private long now;

    private int completionId;
    private List<String> completions = List.of();
    private String listFailure;
    private WarpListParser listParser = new WarpListParser();
    private int requestedPage;
    private boolean readAllPages;

    private String warp;
    private int attempts;
    private int cooldowns;
    private long warpStart;
    private long failureSeen;
    private boolean warmingUp;
    private long waitUntil;
    private boolean arrived;
    private boolean groundLoaded;
    private boolean ranArrivalCommand;
    private int visitedThisRun;
    private final Deque<String> messages = new ArrayDeque<>();

    public SurveyRunner(Client client, WarpSurvey survey, Options options) {
        this.client = client;
        this.survey = survey;
        this.options = options;
    }

    public boolean isDone() {
        return step == Step.DONE;
    }

    /** Short description of what is going on, for the module list. */
    public String getStatus() {
        return switch (step) {
            case SETTLE, COMPLETIONS, LIST -> "getting warps";
            case DONE -> "done";
            default -> survey.getResults().size() + "/" + survey.getWarps().size();
        };
    }

    /**
     * @param now the current time in milliseconds
     */
    public void tick(long now) {
        this.now = now;
        if (stepStart < 0) stepStart = now;

        switch (step) {
            case SETTLE -> {
                if (client.location() != null && elapsed() >= SETTLE_MILLIS) requestCompletions();
            }
            case COMPLETIONS -> {
                if (elapsed() >= COMPLETIONS_MILLIS) requestPage(1);
            }
            case LIST -> {
                if (elapsed() >= LIST_MILLIS) finishList();
            }
            case NEXT -> next();
            case ARRIVE -> waitForArrival();
            case GROUND -> waitForGround();
            case STAY -> {
                if (elapsed() >= options.staySeconds() * 1000) record();
            }
            case DONE -> { }
        }
    }

    private long elapsed() {
        return now - stepStart;
    }

    private void go(Step step) {
        this.step = step;
        this.stepStart = now;
    }

    // ---- finding the warps

    private void requestCompletions() {
        completionId = 1_000_000 + (int) (now % 1_000_000);
        go(Step.COMPLETIONS);
        client.requestCompletions(completionId, "/" + options.warpCommand() + " ");
    }

    /**
     * Pass on the server's answer to a completion request.
     */
    public void onCompletions(int id, List<String> names) {
        if (step != Step.COMPLETIONS || id != completionId) return;
        completions = WarpListParser.merge(names, List.of());
        // compare it to the number of warps the server says there are
        requestPage(1);
    }

    private void requestPage(int page) {
        requestedPage = page;
        if (completions.isEmpty()) readAllPages = true;
        go(Step.LIST);
        client.runCommand(options.listCommand() + (page > 1 ? " " + page : ""));
    }

    private void onListMessage(String message) {
        if (!listParser.accept(message)) {
            if (FAILURE.matcher(message).find()) listFailure = message.strip();
            return;
        }
        if (listParser.getPage() != requestedPage) return;

        int total = listParser.getTotal();
        if (!completions.isEmpty() && completions.size() < total && !readAllPages) {
            client.warning("Tab-completion gave " + completions.size() + " warps, but the server says there are " + total + ". Reading all pages.");
            readAllPages = true;
        }
        if (readAllPages && requestedPage < listParser.getPages()) {
            requestPage(requestedPage + 1);
        } else {
            finishList();
        }
    }

    private void finishList() {
        List<String> warps = WarpListParser.merge(completions, listParser.getNames());
        int total = listParser.getTotal();
        if (warps.isEmpty()) {
            warps = survey.getWarps();
            if (warps.isEmpty()) {
                finish("Couldn't get the list of warps from /" + options.warpCommand() + " or /" + options.listCommand() + ". "
                    + (listFailure == null ? "Check the command settings." : "The server said: " + listFailure), true);
                return;
            }
            client.warning("Couldn't get the list of warps, using the one from last time.");
        } else if (total < 0) {
            client.warning("Found " + warps.size() + " warps, but couldn't check the number with /" + options.listCommand() + ".");
        } else if (warps.size() != total) {
            client.warning("Found " + warps.size() + " warps, but the server says there are " + total + ".");
        }

        try {
            if (!survey.setWarps(warps)) {
                client.warning("The existing survey is of a different server. Its files were moved to a folder starting with old-.");
                survey.startOver();
                survey.setWarps(warps);
            }
        } catch (IOException ex) {
            finish("Can't move the files of the previous survey: " + ex.getMessage(), true);
            return;
        }

        int remaining = survey.getRemaining().size();
        if (!save()) return;
        client.info(remaining == warps.size()
            ? warps.size() + " warps to visit."
            : "Continuing: " + remaining + " of " + warps.size() + " warps left.");
        go(Step.NEXT);
    }

    // ---- visiting them

    private void next() {
        if (client.location() == null || now < waitUntil || elapsed() < options.pauseSeconds() * 1000) return;

        if (warp == null) {
            List<String> remaining = survey.getRemaining();
            if (remaining.isEmpty()) {
                finish(summary(), false);
                return;
            }
            if (options.limit() > 0 && visitedThisRun >= options.limit()) {
                finish("Stopped after " + visitedThisRun + " warps, " + remaining.size() + " left. Check the files in "
                    + survey.getFolder() + ", then set the limit to 0 to do the rest.", false);
                return;
            }
            warp = remaining.get(0);
            attempts = 0;
            cooldowns = 0;
        }

        attempts++;
        arrived = false;
        failureSeen = 0;
        warmingUp = false;
        ranArrivalCommand = false;
        messages.clear();
        warpStart = now;
        go(Step.ARRIVE);
        client.runCommand(options.warpCommand() + " " + warp);
    }

    /** Pass on that the server moved the player, within a world or to another one. */
    public void onTeleport() {
        if (step == Step.ARRIVE) {
            arrived = true;
        } else if (step == Step.GROUND || step == Step.STAY) {
            // moved again, e.g. to a safe spot. Start over with waiting for the ground.
            go(Step.GROUND);
        }
    }

    /** Pass on a chat message. */
    public void onMessage(String message) {
        if (step == Step.LIST) {
            onListMessage(message);
            return;
        }
        // <name> is a player talking
        if (step != Step.ARRIVE || message.isBlank() || message.startsWith("<")) return;

        messages.addLast(message.strip());
        if (messages.size() > 3) messages.removeFirst();

        if (WARMUP.matcher(message).find()) {
            warmingUp = true;
        } else if (COOLDOWN.matcher(message).find()) {
            if (++cooldowns <= MAX_COOLDOWNS) {
                // the command wasn't carried out, so it doesn't count as an attempt
                attempts--;
                waitUntil = now + COOLDOWN_MILLIS;
                go(Step.NEXT);
            } else {
                failureSeen = now;
            }
        } else if (FAILURE.matcher(message).find()) {
            failureSeen = now;
        }
    }

    private void waitForArrival() {
        if (arrived && client.location() != null) {
            go(Step.GROUND);
        } else if (failureSeen > 0 && now - failureSeen >= FAILURE_GRACE_MILLIS) {
            fail(String.join(" / ", messages));
        } else if (elapsed() >= options.timeoutSeconds() * 1000 + (warmingUp ? WARMUP_MILLIS : 0)) {
            fail(messages.isEmpty() ? "nothing happened" : String.join(" / ", messages));
        }
    }

    private void fail(String reason) {
        if (attempts < MAX_ATTEMPTS) {
            waitUntil = now + RETRY_MILLIS;
            go(Step.NEXT);
            return;
        }
        WarpRecord record = newRecord(WarpRecord.Status.FAILED);
        record.message = reason;
        client.warning("Warp " + warp + " failed: " + reason);
        finishWarp(record);
    }

    private void waitForGround() {
        SurveyLocation location = client.location();
        if (location == null || elapsed() < GAME_MODE_MILLIS) return;

        if (!ranArrivalCommand && !options.arrivalCommand().isEmpty()) {
            ranArrivalCommand = true;
            if (!Set.of("creative", "spectator").contains(location.gameMode())) client.runCommand(options.arrivalCommand());
        }
        groundLoaded = client.isGroundLoaded();
        if (groundLoaded || elapsed() >= GROUND_MILLIS) go(Step.STAY);
    }

    private void record() {
        SurveyLocation location = client.location();
        if (location == null) return;

        WarpRecord record = newRecord(WarpRecord.Status.VISITED);
        record.location = location;
        if (!groundLoaded) record.message = "the ground didn't load";
        finishWarp(record);
    }

    private WarpRecord newRecord(WarpRecord.Status status) {
        WarpRecord record = new WarpRecord();
        record.warp = warp;
        record.status = status;
        record.attempts = attempts;
        record.time = Instant.ofEpochMilli(now).truncatedTo(ChronoUnit.SECONDS).toString();
        record.seconds = (now - warpStart) / 1000.0;
        return record;
    }

    private void finishWarp(WarpRecord record) {
        survey.add(record);
        warp = null;
        visitedThisRun++;
        if (save()) go(Step.NEXT);
    }

    // ---- the end

    private boolean save() {
        try {
            survey.save();
            return true;
        } catch (IOException ex) {
            finish("Can't save the survey: " + ex.getMessage(), true);
            return false;
        }
    }

    private void finish(String message, boolean isProblem) {
        go(Step.DONE);
        if (isProblem) client.warning(message);
        else client.info(message);
    }

    private String summary() {
        List<WarpSurvey.World> worlds = survey.getWorlds();
        List<String> parts = new ArrayList<>();
        List<WarpRecord> failed = survey.getFailed();
        parts.add("Done: " + (survey.getResults().size() - failed.size()) + " warps lead to "
            + worlds.stream().filter(el -> el.warp() != null).count() + " worlds.");

        List<String> unreachable = worlds.stream().filter(el -> el.warp() == null).map(WarpSurvey.World::name).toList();
        if (!unreachable.isEmpty()) parts.add("No warp leads to " + String.join(", ", unreachable) + ".");

        if (!failed.isEmpty()) parts.add(failed.size() + (failed.size() == 1 ? " warp" : " warps") + " failed, see warps.csv.");

        parts.add("Files are in " + survey.getFolder());
        return String.join(" ", parts);
    }
}
