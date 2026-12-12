package com.kompik.iptvplayer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class M3uParser {
    private static final Pattern GROUP = Pattern.compile("group-title=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern TVG_NAME = Pattern.compile("tvg-name=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private M3uParser() {}

    public static List<Channel> parse(Reader source) throws IOException {
        List<Channel> result = new ArrayList<>();
        BufferedReader reader = new BufferedReader(source);
        String line;
        String name = "Канал";
        String group = "";
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXTINF")) {
                int comma = line.lastIndexOf(',');
                String displayName = comma >= 0 ? line.substring(comma + 1).trim() : "";
                Matcher title = TVG_NAME.matcher(line);
                name = !displayName.isEmpty() ? displayName : (title.find() ? title.group(1).trim() : "Канал");
                Matcher category = GROUP.matcher(line);
                group = category.find() ? category.group(1).trim() : "";
            } else if (line.startsWith("#EXTGRP:")) {
                group = line.substring(8).trim();
            } else if (!line.startsWith("#")) {
                result.add(new Channel(name, group, line));
                name = "Канал";
                group = "";
            }
        }
        return result;
    }
}
