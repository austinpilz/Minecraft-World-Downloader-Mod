package com.pilzbros.archiver.survey;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class WarpSurveyTest {
    @TempDir
    Path folder;

    static SurveyLocation at(String world, Long seed, double x, double z) {
        return new SurveyLocation(world, seed, "minecraft:overworld", x, 64, z, 0, 0, 0, 0, 5.9999968E7, "creative");
    }

    static WarpRecord visited(String warp, SurveyLocation location) {
        WarpRecord record = new WarpRecord();
        record.warp = warp;
        record.status = WarpRecord.Status.VISITED;
        record.location = location;
        record.attempts = 1;
        return record;
    }

    private static String warpFor(WarpSurvey survey, String world) {
        return survey.getWorlds().stream().filter(el -> el.name().equals(world)).findFirst().orElseThrow().warp().warp;
    }

    @Test
    void picksOneWarpPerWorld() throws IOException {
        WarpSurvey survey = WarpSurvey.load(folder, "test");
        survey.addListedWorlds(List.of("minecraft:games", "minecraft:hidden"));
        survey.add(visited("town", at("minecraft:tgf1.18", 1L, 100, 100)));
        survey.add(visited("far-spawn", at("minecraft:tgf1.18", 1L, 5000, 0)));
        survey.add(visited("near", at("minecraft:games", 1L, -20, 10)));
        survey.add(visited("other", at("minecraft:games", 1L, 500, 10)));
        survey.add(visited("base", at("minecraft:tgn_1.8", 1L, 0, 0)));
        survey.add(visited("TGN1.8", at("minecraft:tgn_1.8", 1L, 300, 0)));

        assertEquals("far-spawn", warpFor(survey, "minecraft:tgf1.18"));
        assertEquals("near", warpFor(survey, "minecraft:games"));
        assertEquals("TGN1.8", warpFor(survey, "minecraft:tgn_1.8"));

        WarpSurvey.World hidden = survey.getWorlds().stream().filter(el -> el.name().equals("minecraft:hidden")).findFirst().orElseThrow();
        assertNull(hidden.warp());
        assertEquals(4, survey.getWorlds().size());
    }

    @Test
    void ownChoiceIsUsedAndRemembered() throws IOException {
        WarpSurvey survey = WarpSurvey.load(folder, "test");
        survey.setWarps(List.of("spawn", "town", "castle"));
        survey.add(visited("spawn", at("minecraft:games", 1L, 0, 0)));
        survey.add(visited("town", at("minecraft:games", 1L, 900, 0)));
        survey.add(visited("castle", at("minecraft:games", 1L, 90, 0)));
        assertEquals("minecraft:games", survey.choose("Town"));
        assertNull(survey.choose("nowhere"));
        survey.save();

        WarpSurvey again = WarpSurvey.load(folder, "test");
        assertEquals("town", warpFor(again, "minecraft:games"));
        again.choose("castle");
        assertEquals("castle", warpFor(again, "minecraft:games"));
    }

    @Test
    void sameNameWithOtherSeedIsAnotherWorld() throws IOException {
        WarpSurvey survey = WarpSurvey.load(folder, "test");
        survey.add(visited("a", at("minecraft:overworld", null, 0, 0)));
        survey.add(visited("b", at("minecraft:overworld", 1L, 0, 0)));
        survey.add(visited("c", at("minecraft:overworld", 2L, 0, 0)));

        assertEquals(2, survey.getWorlds().size());
    }

    @Test
    void writesFiles() throws IOException {
        WarpSurvey survey = WarpSurvey.load(folder, "test");
        survey.setWarps(List.of("spawn", "broken", "later"));
        survey.add(visited("spawn", at("minecraft:games", -7L, -12.5, 0)));
        WarpRecord failed = new WarpRecord();
        failed.warp = "broken";
        failed.status = WarpRecord.Status.FAILED;
        failed.attempts = 3;
        failed.message = "Error: \"no\", sorry";
        survey.add(failed);
        survey.save();

        List<String> warps = Files.readAllLines(folder.resolve("warps.csv"));
        assertEquals(4, warps.size());
        int columns = warps.get(0).split(",").length;
        assertTrue(warps.get(1).startsWith("spawn,visited,minecraft:games,-12.5,64,0,"), warps.get(1));
        assertTrue(warps.get(1).contains(",-7,creative,"), warps.get(1));
        assertTrue(warps.get(2).startsWith("broken,failed,") && warps.get(2).endsWith("\"Error: \"\"no\"\", sorry\""), warps.get(2));
        assertTrue(warps.get(3).startsWith("later,not visited yet,"));
        assertEquals(columns, warps.get(3).split(",", -1).length);
        assertEquals(columns, warps.get(1).split(",", -1).length);

        List<String> worlds = Files.readAllLines(folder.resolve("worlds.csv"));
        assertTrue(worlds.get(1).startsWith("minecraft:games,spawn,spawn warp,-12.5,64,0,1,"), worlds.get(1));
        assertEquals(worlds.get(0).split(",").length, worlds.get(1).split(",", -1).length);
    }

    @Test
    void valuesArentRunAsFormulas() {
        assertEquals("'=1+1", WarpSurvey.escape("=1+1"));
        assertEquals("'-home", WarpSurvey.escape("-home"));
        assertEquals("-12.5", WarpSurvey.escape("-12.5"));
        assertEquals("", WarpSurvey.escape(null));
    }

    @Test
    void noticesAnotherServerAndKeepsOldFiles() throws IOException {
        WarpSurvey survey = WarpSurvey.load(folder, "test");
        assertTrue(survey.setWarps(List.of("a", "b", "c")));
        for (String warp : List.of("a", "b", "c")) survey.add(visited(warp, at("minecraft:games", 1L, 0, 0)));
        survey.save();

        assertTrue(survey.setWarps(List.of("a", "B", "new")));
        assertFalse(survey.setWarps(List.of("a", "x", "y", "z")));

        survey.startOver();
        assertTrue(survey.getResults().isEmpty());
        assertFalse(Files.exists(folder.resolve("survey.json")));
        try (var files = Files.list(folder)) {
            Function<Path, String> name = el -> el.getFileName().toString().replaceAll("\\d", "0");
            assertEquals("old-0000-00-00-000000", files.map(name).collect(Collectors.joining()));
        }
    }
}
