package com.pilzbros.archiver.survey;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs surveys against a pretend server that answers a little later, like a real one.
 */
class SurveyRunnerTest {
    @TempDir
    Path folder;

    private FakeServer server;
    private String arrivalCommand = "";

    private class FakeServer implements SurveyRunner.Client {
        final Map<String, SurveyLocation> warps = new LinkedHashMap<>();
        /** Warps that say this instead of working, as many times as there are messages. */
        final Map<String, List<String>> refusals = new LinkedHashMap<>();
        final List<String> commands = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        final List<String> infos = new ArrayList<>();
        boolean completionsWork = true;
        boolean listWorks = true;
        int completionLimit = Integer.MAX_VALUE;
        int pageSize = 3;
        long warmup = 0;

        SurveyRunner runner;
        SurveyLocation location = WarpSurveyTest.at("minecraft:overworld", null, 0, 0);
        long now = 0;
        long groundAt = 0;
        final TreeMap<Long, List<Runnable>> events = new TreeMap<>();

        void later(long millis, Runnable event) {
            events.computeIfAbsent(now + millis, el -> new ArrayList<>()).add(event);
        }

        @Override
        public void runCommand(String command) {
            commands.add(command);
            String[] parts = command.split(" ");
            if (parts[0].equals("warps")) {
                if (!listWorks) {
                    later(100, () -> runner.onMessage("You do not have access to that command."));
                    return;
                }
                int page = parts.length > 1 ? Integer.parseInt(parts[1]) : 1;
                List<String> names = new ArrayList<>(warps.keySet());
                int pages = (names.size() + pageSize - 1) / pageSize;
                later(100, () -> runner.onMessage("There are " + names.size() + " warps. Showing page " + page + " of " + pages + "."));
                later(100, () -> runner.onMessage(String.join(", ", names.subList((page - 1) * pageSize, Math.min(page * pageSize, names.size())))));
                return;
            }

            if (parts[0].equals("gamemode")) {
                assertEquals("survival", location.gameMode());
                return;
            }

            String warp = parts[1];
            List<String> refusal = refusals.get(warp);
            if (refusal != null && !refusal.isEmpty()) {
                String message = refusal.remove(0);
                if (!message.isEmpty()) later(100, () -> runner.onMessage(message));
                return;
            }
            if (warmup > 0) later(100, () -> runner.onMessage("Teleportation will commence in a while. Don't move."));
            later(warmup + 200, () -> {
                location = warps.get(warp);
                groundAt = now + 1000;
                runner.onTeleport();
            });
        }

        @Override
        public void requestCompletions(int id, String text) {
            assertEquals("/warp ", text);
            if (completionsWork) later(100, () -> runner.onCompletions(id, warps.keySet().stream().limit(completionLimit).toList()));
        }

        @Override
        public SurveyLocation location() {
            return location;
        }

        @Override
        public boolean isGroundLoaded() {
            return now >= groundAt;
        }

        @Override
        public void info(String message) {
            infos.add(message);
        }

        @Override
        public void warning(String message) {
            warnings.add(message);
        }

        void run(WarpSurvey survey, int limit, long millis) {
            runner = new SurveyRunner(this, survey, new SurveyRunner.Options("warp", "warps", arrivalCommand, 6, 3, 15, limit));
            events.clear();
            for (long end = now + millis; now < end && !runner.isDone(); now += 50) {
                runner.tick(now);
                while (!events.isEmpty() && events.firstKey() <= now) events.pollFirstEntry().getValue().forEach(Runnable::run);
            }
        }

        long count(String command) {
            return commands.stream().filter(command::equals).count();
        }
    }

    @BeforeEach
    void setUp() {
        server = new FakeServer();
        server.warps.put("spawn", WarpSurveyTest.at("minecraft:overworld", 1L, 0, 0));
        server.warps.put("town", WarpSurveyTest.at("minecraft:overworld", 1L, 900, 0));
        server.warps.put("arena", WarpSurveyTest.at("minecraft:games", 2L, 0, 0));
        server.warps.put("nether", WarpSurveyTest.at("minecraft:the_nether", 1L, 0, 0));
        server.warps.put("old", WarpSurveyTest.at("minecraft:tgf1.18", 3L, 0, 0));
    }

    private WarpSurvey load() throws IOException {
        return WarpSurvey.load(folder, "test");
    }

    @Test
    void visitsEveryWarpOnce() throws IOException {
        server.run(load(), 0, 600_000);

        assertTrue(server.runner.isDone());
        assertEquals(List.of("warps", "warp spawn", "warp town", "warp arena", "warp nether", "warp old"), server.commands);
        assertEquals(List.of(), server.warnings);
        WarpSurvey survey = load();
        assertEquals(4, survey.getWorlds().size());
        assertEquals("minecraft:tgf1.18", survey.getResults().get(4).location.world());
        // about ten seconds each
        assertTrue(server.now < 65_000, "took " + server.now);
        assertTrue(server.infos.get(server.infos.size() - 1).startsWith("Done: 5 warps lead to 4 worlds."));
    }

    @Test
    void readsPagesWithoutTabCompletion() throws IOException {
        server.completionsWork = false;
        server.run(load(), 0, 600_000);

        assertEquals(1, server.count("warps 2"));
        assertEquals(5, load().getResults().size());
    }

    @Test
    void readsPagesIfTabCompletionIsIncomplete() throws IOException {
        server.completionLimit = 4;
        server.run(load(), 0, 600_000);

        assertEquals(5, load().getResults().size());
        assertTrue(server.warnings.get(0).contains("gave 4 warps"));
    }

    @Test
    void stopsAtLimitAndContinues() throws IOException {
        server.run(load(), 2, 600_000);
        assertTrue(server.runner.isDone());
        assertEquals(2, load().getResults().size());

        server.run(load(), 0, 600_000);
        assertEquals(5, load().getResults().size());
        assertEquals(1, server.count("warp spawn"));
        assertTrue(server.infos.contains("Continuing: 3 of 5 warps left."));
    }

    @Test
    void continuesAfterDisconnect() throws IOException {
        // stopped somewhere on the way to the third warp
        server.run(load(), 0, 25_000);
        assertFalse(server.runner.isDone());
        int before = load().getResults().size();
        assertTrue(before > 0 && before < 5);

        server.run(load(), 0, 600_000);
        assertEquals(5, load().getResults().size());
        assertTrue(load().getFailed().isEmpty());
    }

    @Test
    void retriesTwiceThenLogsWhatTheServerSaid() throws IOException {
        server.refusals.put("town", new ArrayList<>(List.of("Error: That warp does not exist.")));
        server.refusals.put("arena", new ArrayList<>(List.of("Error: no.", "Error: no.", "You do not have permission for that warp.")));
        server.run(load(), 0, 600_000);

        assertEquals(2, server.count("warp town"));
        assertEquals(3, server.count("warp arena"));
        List<WarpRecord> failed = load().getFailed();
        assertEquals(1, failed.size());
        assertEquals("arena", failed.get(0).warp);
        assertEquals("You do not have permission for that warp.", failed.get(0).message);
        assertEquals(5, load().getResults().size());
    }

    @Test
    void silentWarpTimesOut() throws IOException {
        server.refusals.put("town", new ArrayList<>(List.of("", "", "")));
        server.run(load(), 0, 600_000);
        assertEquals("nothing happened", load().getFailed().get(0).message);
    }

    @Test
    void cooldownIsNotAFailure() throws IOException {
        List<String> cooldowns = new ArrayList<>();
        for (int i = 0; i < 5; i++) cooldowns.add("Time before next teleport: 30 seconds.");
        server.refusals.put("town", cooldowns);
        server.run(load(), 0, 600_000);

        assertTrue(load().getFailed().isEmpty());
        assertEquals(1, load().getResults().get(1).attempts);
    }

    @Test
    void waitsForWarmup() throws IOException {
        server.warmup = 30_000;
        server.run(load(), 0, 600_000);
        assertTrue(load().getFailed().isEmpty());
        assertEquals(1, server.count("warp old"));
    }

    @Test
    void runsArrivalCommandInSurvivalOnly() throws IOException {
        SurveyLocation arena = server.warps.get("arena");
        server.warps.put("arena", new SurveyLocation(arena.world(), 2L, "", 0, 64, 0, 0, 0, 0, 0, 100, "survival"));
        arrivalCommand = "gamemode creative";
        server.run(load(), 0, 600_000);

        assertEquals(1, server.count("gamemode creative"));
        assertEquals(server.commands.indexOf("warp arena") + 1, server.commands.indexOf("gamemode creative"));
        assertEquals(5, load().getResults().size());
    }

    @Test
    void playerChatIsNotAFailure() throws IOException {
        SurveyRunner runner = new SurveyRunner(server, load(), new SurveyRunner.Options("warp", "warps", arrivalCommand, 6, 3, 15, 0));
        server.runner = runner;
        server.warmup = 5_000;
        for (; server.now < 200_000 && !runner.isDone(); server.now += 50) {
            runner.tick(server.now);
            runner.onMessage("<Steve> I can't find it, error");
            while (!server.events.isEmpty() && server.events.firstKey() <= server.now) server.events.pollFirstEntry().getValue().forEach(Runnable::run);
        }
        assertEquals(5, load().getResults().size());
        assertEquals(6, server.commands.size());
    }

    @Test
    void otherServerInSameFolderStartsOver() throws IOException {
        server.run(load(), 0, 600_000);
        server.warps.clear();
        server.warps.put("lobby", WarpSurveyTest.at("minecraft:overworld", 9L, 0, 0));
        server.run(load(), 0, 600_000);

        assertEquals(1, load().getResults().size());
        assertTrue(server.warnings.get(0).contains("different server"));
    }

    @Test
    void givesUpWithoutWarps() throws IOException {
        server.completionsWork = false;
        server.listWorks = false;
        server.run(load(), 0, 600_000);

        assertTrue(server.runner.isDone());
        assertTrue(server.warnings.get(0).startsWith("Couldn't get the list of warps"));
        assertTrue(server.warnings.get(0).endsWith("The server said: You do not have access to that command."));
    }
}
