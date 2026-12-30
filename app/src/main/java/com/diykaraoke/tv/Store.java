package com.diykaraoke.tv;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Saved settings, favorites and play history. Thread-safe. */
public class Store {
    private static final int HISTORY_MAX = 300;

    private final SharedPreferences prefs;
    private JSONObject favorites;  // key -> {title, type, id}
    private JSONArray history;     // newest first: {key, title, type, id, singer, time}

    public Store(Context c) {
        prefs = c.getApplicationContext().getSharedPreferences("settings", Context.MODE_PRIVATE);
        try { favorites = new JSONObject(prefs.getString("favorites", "{}")); } catch (Exception e) { favorites = new JSONObject(); }
        try { history = new JSONArray(prefs.getString("history", "[]")); } catch (Exception e) { history = new JSONArray(); }
    }

    // ---------------------------------------------------------------- settings

    public String get(String key) { return prefs.getString(key, ""); }

    public void put(String key, String value) { prefs.edit().putString(key, value == null ? "" : value.trim()).apply(); }

    /** Folders chosen for scanning; empty = scan every drive. */
    public List<String> songFolders() {
        List<String> out = new ArrayList<>();
        for (String line : get("songFolders").split("\n")) {
            if (!line.trim().isEmpty()) out.add(line.trim());
        }
        // Older version stored a single folder under "songFolder".
        String old = get("songFolder");
        if (!old.isEmpty() && !out.contains(old)) out.add(old);
        return out;
    }

    public void setSongFolders(List<String> folders) {
        StringBuilder sb = new StringBuilder();
        for (String f : folders) {
            if (f == null || f.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(f.trim());
        }
        prefs.edit().putString("songFolders", sb.toString()).putString("songFolder", "").apply();
    }

    public void addSongFolder(String path) {
        List<String> f = songFolders();
        if (!f.contains(path)) f.add(path);
        setSongFolders(f);
    }

    public void removeSongFolder(String path) {
        List<String> f = songFolders();
        f.remove(path);
        setSongFolders(f);
    }

    // ---------------------------------------------------------------- admin PIN

    public boolean pinSet() { return get("adminPin").length() == 4; }

    public boolean checkPin(String pin) { return pinSet() && get("adminPin").equals(pin == null ? "" : pin.trim()); }

    /** Sets a new 4-digit PIN (empty = no PIN). Logs out every phone. */
    public synchronized void setPin(String pin) {
        prefs.edit().putString("adminPin", pin == null ? "" : pin.trim()).putString("adminTokens", "").apply();
    }

    public synchronized String newAdminToken() {
        String t = java.util.UUID.randomUUID().toString();
        String all = get("adminTokens");
        prefs.edit().putString("adminTokens", all.isEmpty() ? t : all + "\n" + t).apply();
        return t;
    }

    public synchronized boolean validToken(String t) {
        if (t == null || t.trim().isEmpty()) return false;
        for (String x : get("adminTokens").split("\n")) if (x.equals(t.trim())) return true;
        return false;
    }

    public synchronized void removeToken(String t) {
        StringBuilder sb = new StringBuilder();
        for (String x : get("adminTokens").split("\n")) {
            if (x.isEmpty() || x.equals(t)) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(x);
        }
        prefs.edit().putString("adminTokens", sb.toString()).apply();
    }

    /** Background videos are on when a folder is chosen, unless switched off. */
    public boolean backgroundOn() {
        return !get("bgFolder").isEmpty() && !get("bgEnabled").equals("0");
    }

    // ---------------------------------------------------------------- favorites

    public synchronized boolean isFavorite(String key) { return favorites.has(key); }

    public synchronized boolean toggleFavorite(Song s) {
        String key = s.key();
        if (favorites.has(key)) {
            favorites.remove(key);
            save();
            return false;
        }
        try {
            favorites.put(key, new JSONObject().put("title", s.title).put("type", s.type.name()).put("id", s.id));
        } catch (Exception ignored) { }
        save();
        return true;
    }

    /** Favorite keys in the order they were added. */
    public synchronized List<String> favoriteKeys() {
        List<String> out = new ArrayList<>();
        JSONArray names = favorites.names();
        if (names != null) for (int i = 0; i < names.length(); i++) out.add(names.optString(i));
        return out;
    }

    public synchronized JSONObject favoriteInfo(String key) { return favorites.optJSONObject(key); }

    // ---------------------------------------------------------------- history

    public synchronized void addHistory(Song s, String singer) {
        try {
            JSONObject e = new JSONObject();
            e.put("key", s.key());
            e.put("title", s.title);
            e.put("type", s.type.name());
            e.put("id", s.id);
            e.put("singer", singer == null ? "" : singer);
            e.put("time", System.currentTimeMillis());
            JSONArray n = new JSONArray();
            n.put(e);
            for (int i = 0; i < history.length() && n.length() < HISTORY_MAX; i++) n.put(history.get(i));
            history = n;
        } catch (Exception ignored) { }
        save();
    }

    public synchronized JSONArray history() {
        try { return new JSONArray(history.toString()); } catch (Exception e) { return new JSONArray(); }
    }

    public synchronized void clearHistory() {
        history = new JSONArray();
        save();
    }

    private void save() {
        prefs.edit().putString("favorites", favorites.toString()).putString("history", history.toString()).apply();
    }

    /** Rebuilds a Song from a saved favorite/history entry (YouTube songs only need the id). */
    public static Song fromSaved(JSONObject o, Library lib) {
        if (o == null) return null;
        String type = o.optString("type");
        String id = o.optString("id");
        if (type.equals("YOUTUBE")) return new Song(id, Song.Type.YOUTUBE, o.optString("title"), null, null);
        return lib.get(id);
    }
}
