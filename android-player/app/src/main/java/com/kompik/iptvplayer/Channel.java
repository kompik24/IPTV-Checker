package com.kompik.iptvplayer;

public class Channel {
    public final String name;
    public final String group;
    public final String url;

    public Channel(String name, String group, String url) {
        this.name = name == null || name.trim().isEmpty() ? "Канал" : name.trim();
        this.group = group == null ? "" : group.trim();
        this.url = url == null ? "" : url.trim();
    }

    @Override public String toString() {
        return group.isEmpty() ? name : group + "  •  " + name;
    }
}
