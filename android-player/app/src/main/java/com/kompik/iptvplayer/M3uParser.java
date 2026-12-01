package com.kompik.iptvplayer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class M3uParser {
    private static final Pattern GROUP = Pattern.compile("group-title=\"([^\"]*)\"");
    private M3uParser() {}

    public static List<Channel> parse(Reader source) throws IOException {
        List<Channel> result = new ArrayList<>();
        BufferedReader reader = new BufferedReader(source);
        String line, name = "Канал", group = "";
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.startsWith("#EXTINF")) {
                int comma = line.lastIndexOf(',');
                name = comma >= 0 ? line.substring(comma + 1).trim() : "Канал";
                Matcher matcher = GROUP.matcher(line);
                group = matcher.find() ? matcher.group(1) : "";
            } else if (!line.isEmpty() && !line.startsWith("#")) {
                result.add(new Channel(name, group, line));
                name = "Канал";
                group = "";
            }
        }
        return result;
    }
}
