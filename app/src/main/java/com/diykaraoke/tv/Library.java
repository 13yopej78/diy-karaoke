package com.diykaraoke.tv;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Finds karaoke files on USB drives and internal storage. */
public class Library {

    private volatile List<Song> songs = new ArrayList<>();
    private volatile List<File> soundFonts = new ArrayList<>();
    private List<File> foundFonts = new ArrayList<>();

    /** SoundFont (.sf2) files found in the song folders. */
    public List<File> soundFonts() { return soundFonts; }
    private final Map<String, Song> byId = new HashMap<>();
    private volatile boolean scanning = false;
    private volatile String lastScanInfo = "Not scanned yet";

    public List<Song> all() { return songs; }
    public boolean isScanning() { return scanning; }
    public String info() { return lastScanInfo; }

    public synchronized Song get(String id) { return byId.get(id); }

    private android.content.Context context;
    private Store store;
    private volatile String rootsReport = "";

    public void setContext(android.content.Context c, Store store) {
        context = c.getApplicationContext();
        this.store = store;
    }
    public String rootsReport() { return rootsReport; }

    /** Folders that will be scanned: only the song folders the user chose. */
    public List<File> scanRoots() {
        List<String> chosen = store == null ? new ArrayList<String>() : store.songFolders();
        if (chosen.isEmpty()) {
            rootsReport = "No song folder chosen yet.";
            return new ArrayList<>();
        }
        List<File> out = new ArrayList<>();
        StringBuilder report = new StringBuilder("Scanning only your chosen folders:\n");
        for (String c : chosen) {
            File f = new File(c);
            boolean ok = f.isDirectory() && f.listFiles() != null;
            report.append(c).append(ok ? " (ok)" : " (NOT found / not readable)").append("\n");
            if (ok) out.add(f);
        }
        rootsReport = report.toString();
        return out;
    }

    /** Video files in the background-videos folder (and its subfolders), shuffled. */
    public static List<File> backgroundVideos(String folder) {
        List<File> out = new ArrayList<>();
        if (folder == null || folder.isEmpty()) return out;
        collectVideos(new File(folder), out, 0);
        Collections.shuffle(out);
        return out;
    }

    private static void collectVideos(File dir, List<File> out, int depth) {
        if (depth > 4 || out.size() > 500) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) { collectVideos(f, out, depth + 1); continue; }
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".webm") || n.endsWith(".mov")
                    || n.endsWith(".avi") || n.endsWith(".m4v") || n.endsWith(".ts")) out.add(f);
        }
    }

    /** One level of sub-folders, for the folder picker. Empty path = list the drives. */
    public org.json.JSONObject browse(String path) throws org.json.JSONException {
        org.json.JSONObject o = new org.json.JSONObject();
        org.json.JSONArray dirs = new org.json.JSONArray();
        if (path == null || path.isEmpty()) {
            o.put("path", "");
            o.put("parent", org.json.JSONObject.NULL);
            for (File r : roots()) dirs.put(new org.json.JSONObject().put("name", driveLabel(r)).put("path", r.getPath()));
        } else {
            File d = new File(path);
            o.put("path", d.getPath());
            boolean isRoot = false;
            for (File r : roots()) if (r.getPath().equals(d.getPath())) isRoot = true;
            o.put("parent", isRoot || d.getParentFile() == null ? "" : d.getParent());
            File[] kids = d.listFiles();
            List<File> sorted = new ArrayList<>();
            if (kids != null) for (File k : kids) if (k.isDirectory() && !k.getName().startsWith(".")) sorted.add(k);
            Collections.sort(sorted, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
            for (File k : sorted) dirs.put(new org.json.JSONObject().put("name", k.getName()).put("path", k.getPath()));
        }
        o.put("dirs", dirs);
        return o;
    }

    public static String driveLabel(File r) {
        String p = r.getPath();
        if (p.startsWith("/storage/emulated")) return "Shield internal storage";
        return "USB drive (" + r.getName() + ")";
    }

    /**
     * Folders to scan. On Android 11 the /storage folder itself usually can't be listed,
     * so USB drives are found through the system's storage list instead.
     */
    public List<File> roots() {
        java.util.LinkedHashMap<String, File> found = new java.util.LinkedHashMap<>();
        StringBuilder report = new StringBuilder();

        if (context != null) {
            try {
                android.os.storage.StorageManager sm =
                        (android.os.storage.StorageManager) context.getSystemService(android.content.Context.STORAGE_SERVICE);
                for (android.os.storage.StorageVolume v : sm.getStorageVolumes()) {
                    File dir = null;
                    if (android.os.Build.VERSION.SDK_INT >= 30) dir = v.getDirectory();
                    if (dir == null) {
                        try {
                            Object path = v.getClass().getMethod("getPath").invoke(v);
                            if (path != null) dir = new File(path.toString());
                        } catch (Exception ignored) { }
                    }
                    if (dir != null) addRoot(found, report, dir, v.isRemovable() ? "USB" : "internal");
                }
            } catch (Exception e) {
                report.append("storage list failed: ").append(e.getMessage()).append("; ");
            }
            try {
                for (File f : context.getExternalFilesDirs(null)) {
                    if (f == null) continue;
                    String p = f.getPath();
                    int i = p.indexOf("/Android/data/");
                    if (i > 0) addRoot(found, report, new File(p.substring(0, i)), "app dir");
                }
            } catch (Exception ignored) { }
        }

        for (String parent : new String[]{"/storage", "/mnt/media_rw", "/mnt/usb", "/mnt"}) {
            File[] vols = new File(parent).listFiles();
            if (vols == null) continue;
            for (File v : vols) {
                String n = v.getName();
                if (n.equals("emulated") || n.equals("self") || n.equals("sdcard0") || n.equals("runtime")
                        || n.equals("user") || n.equals("secure") || n.equals("asec") || n.equals("obb")
                        || n.equals("appfuse") || n.equals("expand") || n.equals("pass_through")
                        || n.equals("installer") || n.equals("androidwritable") || n.equals("media_rw")
                        || n.equals("vendor") || n.equals("product") || n.equals("sdcard")) continue;
                if (v.isDirectory()) addRoot(found, report, v, parent);
            }
        }
        addRoot(found, report, new File("/storage/emulated/0"), "internal");
        if (store == null || store.songFolders().isEmpty()) rootsReport = report.toString();
        return new ArrayList<>(found.values());
    }

    private static void addRoot(java.util.Map<String, File> found, StringBuilder report, File dir, String label) {
        String key;
        try { key = dir.getCanonicalPath(); } catch (Exception e) { key = dir.getPath(); }
        if (found.containsKey(key)) return;
        // The same drive can show up under several paths (e.g. /storage/1A2B-3C4D and /mnt/media_rw/1A2B-3C4D).
        for (File f : found.values()) {
            if (f.getName().equals(dir.getName()) && !dir.getName().equals("0")) return;
        }
        boolean ok = dir.isDirectory() && dir.canRead() && dir.listFiles() != null;
        report.append(dir.getPath()).append(" (").append(label).append(ok ? ", ok" : ", NOT readable").append(")\n");
        if (ok) found.put(key, dir);
    }

    public void scan() {
        if (scanning) return;
        scanning = true;
        try {
            List<File> roots = scanRoots();
            List<Song> found = new ArrayList<>();
            foundFonts = new ArrayList<>();
            for (File r : roots) {
                boolean internal = r.getPath().startsWith("/storage/emulated");
                walk(r, found, 0, internal);
            }
            Collections.sort(found, (a, b) -> a.title.compareToIgnoreCase(b.title));
            soundFonts = foundFonts;
            Map<String, Song> map = new HashMap<>();
            for (Song s : found) map.put(s.id, s);
            synchronized (this) {
                byId.clear();
                byId.putAll(map);
                songs = found;
            }
            StringBuilder sb = new StringBuilder();
            sb.append(found.size()).append(" songs found in ");
            for (int i = 0; i < roots.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(roots.get(i).getPath());
            }
            if (store != null && store.songFolders().isEmpty()) {
                lastScanInfo = "No song folder chosen yet — press OK on the remote and pick 📁 Song folders "
                        + "(or use ⚙ on your phone).";
                return;
            }
            if (roots.isEmpty()) sb.append("(your song folder can't be read — is the USB drive plugged in?)");

            lastScanInfo = sb.toString();
        } finally {
            scanning = false;
        }
    }

    private void walk(File dir, List<Song> out, int depth, boolean internal) {
        if (depth > 12) return;
        // Don't list background videos as songs.
        if (store != null && !store.get("bgFolder").isEmpty() && dir.getPath().equals(store.get("bgFolder"))) return;
        String dn = dir.getName();
        if (dn.startsWith(".")) return;
        // On internal storage skip the Android system folder (huge, no songs).
        if (internal && depth == 1 && dn.equals("Android")) return;
        File[] files = dir.listFiles();
        if (files == null) return;

        Map<String, File> cdgs = new HashMap<>();
        Map<String, File> audios = new HashMap<>();
        for (File f : files) {
            if (f.isDirectory()) {
                walk(f, out, depth + 1, internal);
                continue;
            }
            String name = f.getName();
            if (name.startsWith(".")) continue;
            String lower = name.toLowerCase(Locale.ROOT);
            int dot = lower.lastIndexOf('.');
            if (dot < 0) continue;
            String ext = lower.substring(dot + 1);
            String base = name.substring(0, dot);
            String key = base.toLowerCase(Locale.ROOT);
            switch (ext) {
                case "cdg":
                    cdgs.put(key, f);
                    break;
                case "sf2":
                    foundFonts.add(f);
                    break;
                case "mp3": case "m4a": case "ogg": case "wav": case "flac": case "aac":
                    audios.put(key, f);
                    break;
                case "zip":
                    out.add(new Song(makeId(f), Song.Type.ZIP, base, f.getPath(), null));
                    break;
                case "mid": case "midi": case "kar":
                    out.add(new Song(makeId(f), Song.Type.MIDI, base, f.getPath(), null));
                    break;
                case "mp4": case "mkv": case "avi": case "webm": case "mov": case "mpg": case "mpeg": case "vob": case "ts":
                    out.add(new Song(makeId(f), Song.Type.VIDEO, base, f.getPath(), null));
                    break;
                default:
                    break;
            }
        }
        for (Map.Entry<String, File> e : cdgs.entrySet()) {
            File audio = audios.get(e.getKey());
            if (audio != null) {
                String name = audio.getName();
                String base = name.substring(0, name.lastIndexOf('.'));
                out.add(new Song(makeId(e.getValue()), Song.Type.CDG, base, audio.getPath(), e.getValue().getPath()));
            }
        }
    }

    private static String makeId(File f) {
        return Integer.toHexString(f.getPath().hashCode()) + Long.toHexString(f.length() & 0xFFFFF);
    }

    /** Case-insensitive search over file name; every word must appear. sort = "title" or "artist". */
    public List<Song> search(String query, int limit, String sort) {
        List<Song> result = new ArrayList<>();
        String[] words = query == null ? new String[0] : query.toLowerCase(Locale.ROOT).trim().split("\\s+");
        for (Song s : songs) {
            String t = s.title.toLowerCase(Locale.ROOT);
            boolean ok = true;
            for (String w : words) {
                if (!w.isEmpty() && !t.contains(w)) { ok = false; break; }
            }
            if (ok) result.add(s);
        }
        sortSongs(result, sort);
        return result.size() > limit ? new ArrayList<>(result.subList(0, limit)) : result;
    }

    public List<Song> search(String query, int limit) { return search(query, limit, "title"); }

    public static void sortSongs(List<Song> list, String sort) {
        if ("artist".equals(sort)) {
            Collections.sort(list, (a, b) -> {
                int c = a.sortArtist().compareTo(b.sortArtist());
                return c != 0 ? c : a.name.compareToIgnoreCase(b.name);
            });
        } else {
            Collections.sort(list, (a, b) -> a.name.compareToIgnoreCase(b.name));
        }
    }

    /** All artists (sorted) with their song counts. */
    public List<String[]> artists() {
        java.util.TreeMap<String, int[]> counts = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Song s : songs) {
            String a = s.artist.isEmpty() ? "(Unknown artist)" : s.artist;
            int[] c = counts.get(a);
            if (c == null) counts.put(a, new int[]{1}); else c[0]++;
        }
        List<String[]> out = new ArrayList<>();
        for (java.util.Map.Entry<String, int[]> e : counts.entrySet()) out.add(new String[]{e.getKey(), String.valueOf(e.getValue()[0])});
        return out;
    }

    public List<Song> byArtist(String artist) {
        List<Song> out = new ArrayList<>();
        boolean unknown = artist.equals("(Unknown artist)");
        for (Song s : songs) {
            if (unknown ? s.artist.isEmpty() : s.artist.equalsIgnoreCase(artist)) out.add(s);
        }
        sortSongs(out, "title");
        return out;
    }
}
