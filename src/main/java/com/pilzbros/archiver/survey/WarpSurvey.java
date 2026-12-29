package com.pilzbros.archiver.survey;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Everything a survey has found so far. Written to disk after every warp, so it can continue after a disconnect.
 * <p>
 * survey.json holds the state, warps.csv and worlds.csv are made from it and are only written.
 */
public class WarpSurvey {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String STATE_FILE = "survey.json";

    /** Why a warp was picked for a world. */
    public enum Choice { YOU, SPAWN, NEAREST }

    /**
     * One of the server's worlds.
     *
     * @param warp   the warp to use to get there, null if none leads there
     * @param listed whether the server listed the world when joining, worlds can also be loaded later
     */
    public record World(String name, Long hashedSeed, WarpRecord warp, Choice choice, List<WarpRecord> warps, boolean listed) {
    }

    private static class State {
        int version = 1;
        String server;
        Set<String> listedWorlds = new LinkedHashSet<>();
        List<String> warps = new ArrayList<>();
        Map<String, WarpRecord> results = new LinkedHashMap<>();
        /** World to warp, for worlds where the user picked the warp. */
        Map<String, String> chosen = new LinkedHashMap<>();
    }

    private final Path folder;
    private State state;

    private WarpSurvey(Path folder, State state) {
        this.folder = folder;
        this.state = state;
    }

    /**
     * Load the survey in the given folder, or start a new one if there is none.
     */
    public static WarpSurvey load(Path folder, String server) throws IOException {
        Path file = folder.resolve(STATE_FILE);
        State state = null;
        if (Files.exists(file)) {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                state = GSON.fromJson(reader, State.class);
            } catch (RuntimeException ex) {
                throw new IOException("Can't read " + file + ": " + ex.getMessage(), ex);
            }
        }
        if (state == null) {
            state = new State();
            state.server = server;
        }
        return new WarpSurvey(folder, state);
    }

    public Path getFolder() {
        return folder;
    }

    /**
     * Set the warps that exist now.
     *
     * @return false if they have so little in common with those of the existing survey that it must be of another server
     */
    public boolean setWarps(List<String> warps) {
        if (!state.results.isEmpty()) {
            Set<String> current = warps.stream().map(WarpSurvey::key).collect(Collectors.toSet());
            long known = state.results.keySet().stream().filter(current::contains).count();
            if (known * 2 < state.results.size()) return false;
        }
        state.warps = new ArrayList<>(warps);
        return true;
    }

    /**
     * Move the files of the existing survey to a folder of their own and start over.
     */
    public void startOver() throws IOException {
        if (Files.exists(folder.resolve(STATE_FILE))) {
            Path backup = folder.resolve("old-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss")));
            Files.createDirectories(backup);
            for (String name : List.of(STATE_FILE, "warps.csv", "worlds.csv")) {
                if (Files.exists(folder.resolve(name))) {
                    Files.move(folder.resolve(name), backup.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        String server = state.server;
        state = new State();
        state.server = server;
    }

    public void addListedWorlds(Iterable<String> worlds) {
        worlds.forEach(state.listedWorlds::add);
    }

    public Set<String> getListedWorlds() {
        return Set.copyOf(state.listedWorlds);
    }

    public List<String> getWarps() {
        return List.copyOf(state.warps);
    }

    public List<WarpRecord> getResults() {
        return List.copyOf(state.results.values());
    }

    public List<String> getRemaining() {
        return state.warps.stream().filter(el -> !state.results.containsKey(key(el))).toList();
    }

    public List<WarpRecord> getFailed() {
        return state.results.values().stream().filter(el -> !el.isVisited()).toList();
    }

    public void add(WarpRecord record) {
        state.results.put(key(record.warp), record);
    }

    /** Forget the failed warps, so they are tried again. */
    public int retryFailed() {
        List<WarpRecord> failed = getFailed();
        failed.forEach(el -> state.results.remove(key(el.warp)));
        return failed.size();
    }

    /**
     * Use the given warp for the world it leads to.
     *
     * @return the world, or null if the warp hasn't been visited
     */
    public String choose(String warp) {
        WarpRecord record = state.results.get(key(warp));
        if (record == null || !record.isVisited()) return null;
        String world = record.location.world();
        // with several worlds of the same name, only replace the choice for the same one
        state.chosen.values().removeIf(el -> {
            WarpRecord other = state.results.get(key(el));
            return other != null && other.isVisited() && isSameWorld(other.location, record.location);
        });
        state.chosen.put(worldKey(record.location), record.warp);
        return world;
    }

    private static String key(String warp) {
        return warp.toLowerCase(Locale.ROOT);
    }

    private static String worldKey(SurveyLocation location) {
        return location.world() + "#" + location.hashedSeed();
    }

    /** On a network, several servers can have a world with the same name. Those have different seeds. */
    private static boolean isSameWorld(SurveyLocation a, SurveyLocation b) {
        return a.world().equals(b.world())
            && (a.hashedSeed() == null || b.hashedSeed() == null || a.hashedSeed().equals(b.hashedSeed()));
    }

    /**
     * All worlds that were listed by the server or reached by a warp, sorted by name.
     */
    public List<World> getWorlds() {
        List<List<WarpRecord>> groups = new ArrayList<>();
        // records with a seed go first, so the ones without can join them
        state.results.values().stream().filter(WarpRecord::isVisited)
            .sorted(Comparator.comparing(el -> el.location.hashedSeed() == null))
            .forEach(record -> groups.stream()
                .filter(group -> isSameWorld(group.get(0).location, record.location))
                .findFirst()
                .orElseGet(() -> {
                    groups.add(new ArrayList<>());
                    return groups.get(groups.size() - 1);
                })
                .add(record));

        List<World> worlds = new ArrayList<>();
        for (List<WarpRecord> group : groups) {
            SurveyLocation location = group.get(0).location;
            WarpRecord chosen = group.stream().filter(el -> state.chosen.containsValue(el.warp)).findFirst().orElse(null);
            WarpRecord spawn = pickSpawn(location.world(), group);
            WarpRecord nearest = group.stream().min(Comparator.comparingDouble(WarpRecord::distanceToOrigin)).orElseThrow();
            worlds.add(new World(location.world(), location.hashedSeed(),
                chosen != null ? chosen : spawn != null ? spawn : nearest,
                chosen != null ? Choice.YOU : spawn != null ? Choice.SPAWN : Choice.NEAREST,
                group, state.listedWorlds.contains(location.world())));
        }
        for (String listed : state.listedWorlds) {
            if (worlds.stream().noneMatch(el -> el.name().equals(listed))) {
                worlds.add(new World(listed, null, null, null, List.of(), true));
            }
        }
        worlds.sort(Comparator.comparing(World::name));
        return worlds;
    }

    /**
     * The world's spawn warp: one called spawn, or named after the world itself.
     */
    private static WarpRecord pickSpawn(String world, List<WarpRecord> warps) {
        String worldName = simplify(world.substring(world.indexOf(':') + 1));
        return warps.stream()
            .filter(el -> simplify(el.warp).contains("spawn") || simplify(el.warp).equals(worldName))
            .min(Comparator.comparingDouble(WarpRecord::distanceToOrigin))
            .orElse(null);
    }

    private static String simplify(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    public void save() throws IOException {
        Files.createDirectories(folder);
        write(STATE_FILE, GSON.toJson(state));
        write("warps.csv", warpsCsv());
        write("worlds.csv", worldsCsv());
    }

    /**
     * Written next to the old file first, so a crash doesn't lose the old one. If the CSV is open in a program that locks
     * it, the new version is left next to it rather than failing the survey.
     */
    private void write(String name, String contents) throws IOException {
        Path temp = folder.resolve(name + ".new");
        Files.writeString(temp, contents);
        try {
            Files.move(temp, folder.resolve(name), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            if (name.equals(STATE_FILE)) throw ex;
        }
    }

    private String warpsCsv() {
        StringBuilder csv = new StringBuilder();
        row(csv, "warp", "status", "world", "x", "y", "z", "yaw", "pitch", "dimension_type", "border_center_x",
            "border_center_z", "border_size", "hashed_seed", "game_mode", "attempts", "seconds", "time", "message");
        for (String warp : WarpListParser.merge(state.warps, state.results.values().stream().map(el -> el.warp).toList())) {
            WarpRecord record = state.results.get(key(warp));
            if (record == null) {
                row(csv, warp, "not visited yet", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "");
                continue;
            }
            SurveyLocation l = record.location;
            row(csv, warp, record.status.name().toLowerCase(Locale.ROOT),
                l == null ? "" : l.world(), l == null ? "" : number(l.x()), l == null ? "" : number(l.y()),
                l == null ? "" : number(l.z()), l == null ? "" : number(l.yaw()), l == null ? "" : number(l.pitch()),
                l == null ? "" : l.dimensionType(), l == null ? "" : number(l.borderCenterX()),
                l == null ? "" : number(l.borderCenterZ()), l == null ? "" : number(l.borderSize()),
                l == null ? "" : Objects.toString(l.hashedSeed(), ""), l == null ? "" : l.gameMode(),
                String.valueOf(record.attempts), number(record.seconds), record.time, record.message);
        }
        return csv.toString();
    }

    private String worldsCsv() {
        StringBuilder csv = new StringBuilder();
        row(csv, "world", "warp", "picked_because", "warp_x", "warp_y", "warp_z", "warps_in_world", "dimension_type",
            "border_center_x", "border_center_z", "border_size", "hashed_seed", "listed_by_server");
        for (World world : getWorlds()) {
            SurveyLocation l = world.warp() == null ? null : world.warp().location;
            String reason = world.choice() == null ? (getRemaining().isEmpty() ? "no warp leads here" : "no warp found yet") : switch (world.choice()) {
                case YOU -> "your choice";
                case SPAWN -> "spawn warp";
                case NEAREST -> "nearest to 0,0";
            };
            row(csv, world.name(), world.warp() == null ? "" : world.warp().warp, reason,
                l == null ? "" : number(l.x()), l == null ? "" : number(l.y()), l == null ? "" : number(l.z()),
                String.valueOf(world.warps().size()), l == null ? "" : l.dimensionType(),
                l == null ? "" : number(l.borderCenterX()), l == null ? "" : number(l.borderCenterZ()),
                l == null ? "" : number(l.borderSize()), Objects.toString(world.hashedSeed(), ""), world.listed() ? "yes" : "no");
        }
        return csv.toString();
    }

    private static String number(double value) {
        String res = String.format(Locale.ROOT, "%.1f", value);
        return res.endsWith(".0") ? res.substring(0, res.length() - 2) : res;
    }

    private static void row(StringBuilder csv, String... values) {
        for (int i = 0; i < values.length; i++) {
            if (i > 0) csv.append(',');
            csv.append(escape(values[i]));
        }
        csv.append('\n');
    }

    /**
     * Warp names and messages come from the server. Spreadsheets run a value that starts with one of these characters as
     * a formula, which a coordinate like -12 is not.
     */
    static String escape(String value) {
        if (value == null) return "";
        if (value.matches("(?s)[=+\\-@\\t\\r].*") && !value.matches("-?\\d+(\\.\\d+)?")) value = "'" + value;
        return value.matches("(?s).*[,\"\\r\\n].*") ? '"' + value.replace("\"", "\"\"") + '"' : value;
    }
}
