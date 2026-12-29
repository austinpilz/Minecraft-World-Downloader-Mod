package com.pilzbros.archiver.survey;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the list of warps from chat, as shown by EssentialsX' {@code /warps}:
 * <pre>
 * There are 240 warps. Showing page 1 of 12.
 * arena, castle, spawn, ...
 * </pre>
 * A server with only a few warps shows {@code Warps: arena, castle} instead.
 */
public class WarpListParser {
    private static final Pattern PAGE = Pattern.compile("([\\d.,]+)\\s+warps?\\b.*?page\\s+(\\d+)\\s+of\\s+(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SHORT_LIST = Pattern.compile("^\\W*warps?:\\s*(.+)$", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern NAMES = Pattern.compile("^\\s*[^\\s,]+(\\s*,\\s*[^\\s,]+)*\\s*,?\\s*$");

    private final Set<String> names = new LinkedHashSet<>();
    private int total = -1;
    private int page;
    private int pages;
    private boolean expectNames;

    /**
     * @return true if the message was part of the list
     */
    public boolean accept(String message) {
        // the header and the names can be in one message
        for (String line : message.strip().split("\\R")) {
            if (acceptLine(line)) return true;
        }
        return false;
    }

    private boolean acceptLine(String line) {
        Matcher header = PAGE.matcher(line);
        if (header.find()) {
            total = Integer.parseInt(header.group(1).replaceAll("[.,]", ""));
            page = Integer.parseInt(header.group(2));
            pages = Integer.parseInt(header.group(3));
            expectNames = true;
            return false;
        }

        Matcher shortList = SHORT_LIST.matcher(line);
        if (shortList.matches() && NAMES.matcher(shortList.group(1)).matches()) {
            addNames(shortList.group(1));
            total = names.size();
            page = pages = 1;
            return true;
        }

        if (expectNames && NAMES.matcher(line).matches()) {
            addNames(line);
            expectNames = false;
            return true;
        }
        return false;
    }

    private void addNames(String list) {
        for (String name : list.split(",")) {
            if (!name.isBlank()) names.add(name.strip());
        }
    }

    /** Number of warps the server says there are, -1 if it hasn't said. */
    public int getTotal() {
        return total;
    }

    public int getPage() {
        return page;
    }

    public int getPages() {
        return pages;
    }

    public List<String> getNames() {
        return new ArrayList<>(names);
    }

    /** Warp names aren't case-sensitive. */
    static List<String> merge(List<String> first, List<String> second) {
        List<String> res = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (List<String> list : List.of(first, second)) {
            for (String name : list) {
                if (!name.isBlank() && seen.add(name.strip().toLowerCase(Locale.ROOT))) res.add(name.strip());
            }
        }
        return res;
    }
}
