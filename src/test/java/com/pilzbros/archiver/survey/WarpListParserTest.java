package com.pilzbros.archiver.survey;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WarpListParserTest {
    private final WarpListParser parser = new WarpListParser();

    @Test
    void readsPages() {
        assertFalse(parser.accept("There are 1,240 warps. Showing page 1 of 62."));
        assertTrue(parser.accept("arena, TGF1.18, spawn"));
        assertEquals(1240, parser.getTotal());
        assertEquals(1, parser.getPage());
        assertEquals(62, parser.getPages());

        parser.accept("There are 1,240 warps. Showing page 2 of 62.");
        parser.accept("town, spawn");
        assertEquals(2, parser.getPage());
        assertEquals(List.of("arena", "TGF1.18", "spawn", "town"), parser.getNames());
    }

    @Test
    void readsShortList() {
        assertTrue(parser.accept("Warps: arena, spawn"));
        assertEquals(2, parser.getTotal());
        assertEquals(List.of("arena", "spawn"), parser.getNames());
    }

    @Test
    void readsHeaderAndNamesInOneMessage() {
        assertTrue(parser.accept("There are 2 warps. Showing page 1 of 1.\na, b"));
        assertEquals(List.of("a", "b"), parser.getNames());
    }

    @Test
    void ignoresOtherChat() {
        assertFalse(parser.accept("<Steve> warps: are fun, right"));
        assertFalse(parser.accept("Steve joined the game"));
        parser.accept("There are 2 warps. Showing page 1 of 1.");
        assertFalse(parser.accept("Steve joined the game"));
        assertTrue(parser.accept("a, b"));
        assertEquals(List.of("a", "b"), parser.getNames());
    }
}
