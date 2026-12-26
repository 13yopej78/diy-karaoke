package com.diykaraoke.tv;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;

/** A song in the library or the queue. */
public class Song {
    public enum Type { CDG, ZIP, VIDEO, MIDI, YOUTUBE }

    public final String id;      // library id, or YouTube video id
    public final Type type;
    public final String title;   // full display name (usually the file name)
    public final String path;    // main file (audio / zip / video / midi); null for YouTube
    public final String cdgPath; // only for CDG
    public final String artist;  // parsed from the file name ("" if unknown)
    public final String name;    // song name parsed from the file name

    public Song(String id, Type type, String title, String path, String cdgPath) {
        this.id = id;
        this.type = type;
        this.title = title;
        this.path = path;
        this.cdgPath = cdgPath;
        String[] an = parseArtistTitle(title);
        this.artist = an[0];
        this.name = an[1];
    }

    /** Key used for favorites and history. */
    public String key() {
        return type == Type.YOUTUBE ? "yt:" + id : id;
    }

    /**
     * Guesses artist and song from names like
     * "Bon Jovi - Always", "SC8125-03 - Bon Jovi - Always", "SF123-05 Bon Jovi - Always".
     */
    static String[] parseArtistTitle(String raw) {
        String s = raw.replace('_', ' ').trim();
        String[] parts = s.split("\\s+-\\s+|\\s*–\\s*");
        int start = 0;
        if (parts.length >= 3 && looksLikeDiscCode(parts[0])) start = 1;
        if (parts.length - start >= 2) {
            String artist = parts[start].trim();
            StringBuilder title = new StringBuilder();
            for (int i = start + 1; i < parts.length; i++) {
                if (title.length() > 0) title.append(" - ");
                title.append(parts[i].trim());
            }
            // "SF123-05 Bon Jovi" -> strip a leading code inside the artist part
            String[] words = artist.split("\\s+", 2);
            if (words.length == 2 && looksLikeDiscCode(words[0])) artist = words[1];
            return new String[]{artist, title.toString()};
        }
        return new String[]{"", s};
    }

    private static boolean looksLikeDiscCode(String p) {
        String t = p.trim();
        if (t.isEmpty() || t.contains(" ")) return false;
        boolean digit = false;
        for (char c : t.toCharArray()) if (Character.isDigit(c)) digit = true;
        return digit && t.length() <= 14;
    }

    public String typeLabel() {
        switch (type) {
            case CDG: case ZIP: return "CDG";
            case VIDEO: return "Video";
            case MIDI: return "MIDI";
            case YOUTUBE: return "YouTube";
        }
        return "";
    }

    public String sortArtist() {
        return (artist.isEmpty() ? "~" : artist).toLowerCase(Locale.ROOT);
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("type", typeLabel());
        o.put("title", title);
        o.put("artist", artist);
        o.put("name", name);
        o.put("fkey", key());
        return o;
    }
}
