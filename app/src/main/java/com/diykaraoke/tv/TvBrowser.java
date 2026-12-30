package com.diykaraoke.tv;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Song browser on the TV, used with the remote's D-pad. */
public class TvBrowser extends LinearLayout {

    public interface Host {
        void closeBrowser();
        void addToQueue(Song s, String singer, boolean playNext);
        void rescanLibrary();
        void settingsChanged();
    }

    private static class Row {
        String title = "", sub = "";
        Song song;
        Runnable action;
    }

    private final Library library;
    private final Store store;
    private final Host host;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private final LinearLayout menu;
    private final TextView header;
    private final EditText search;
    private final TextView hint;
    private final ListView list;
    private final RowAdapter adapter = new RowAdapter();
    private final Deque<Runnable> backStack = new ArrayDeque<>();

    private String view = "songs";       // songs | artist | fav | history | youtube | folders | browse | address
    private String sort = "title";
    private String currentArtist = "";
    private String tvSinger = "";
    private Runnable currentScreen;
    private View firstMenuButton;

    public TvBrowser(Context c, Library library, Store store, Host host) {
        super(c);
        this.library = library;
        this.store = store;
        this.host = host;
        setOrientation(HORIZONTAL);
        setBackgroundColor(Color.argb(235, 18, 8, 40));
        setPadding(dp(24), dp(20), dp(24), dp(20));

        menu = new LinearLayout(c);
        menu.setOrientation(VERTICAL);
        addView(menu, new LayoutParams(dp(250), -1));

        TextView logo = new TextView(c);
        logo.setText("🎤 Pick a song");
        logo.setTextColor(Color.rgb(255, 210, 60));
        logo.setTextSize(24);
        logo.setTypeface(Typeface.DEFAULT_BOLD);
        logo.setPadding(dp(8), 0, 0, dp(12));
        menu.addView(logo);

        firstMenuButton = menuButton("🎵  Songs A–Z (title)", () -> go(this::showSongsByTitle));
        menuButton("🎵  Songs by artist", () -> go(this::showSongsByArtistSort));
        menuButton("👤  Artists", () -> go(this::showArtists));
        menuButton("★  Favorites", () -> go(this::showFavorites));
        menuButton("🕘  Played history", () -> go(this::showHistory));
        menuButton("▶  YouTube search", () -> go(this::showYouTube));
        menuButton("📁  Song folders 🔒", () -> requireAdmin(() -> go(this::showFolders)));
        menuButton("🎞  Background videos 🔒", () -> requireAdmin(() -> go(this::showBackground)));
        menuButton("🎹  MIDI sound 🔒", () -> requireAdmin(() -> go(this::showMidiSound)));
        menuButton("📱  Phone address 🔒", () -> requireAdmin(() -> go(this::showAddress)));
        menuButton("🔑  Admin PIN 🔒", () -> requireAdmin(() -> go(this::showPin)));
        menuButton("✕  Close", host::closeBrowser);

        LinearLayout right = new LinearLayout(c);
        right.setOrientation(VERTICAL);
        right.setPadding(dp(24), 0, 0, 0);
        addView(right, new LayoutParams(0, -1, 1f));

        header = new TextView(c);
        header.setTextColor(Color.WHITE);
        header.setTextSize(22);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        right.addView(header);

        search = new EditText(c);
        search.setSingleLine(true);
        search.setTextSize(18);
        search.setTextColor(Color.BLACK);
        search.setHintTextColor(Color.GRAY);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setBackground(focusBg(Color.WHITE, Color.rgb(255, 230, 140)));
        search.setPadding(dp(12), dp(8), dp(12), dp(8));
        LayoutParams slp = new LayoutParams(-1, -2);
        slp.topMargin = dp(10);
        right.addView(search, slp);

        hint = new TextView(c);
        hint.setTextColor(Color.argb(170, 255, 255, 255));
        hint.setTextSize(14);
        hint.setPadding(0, dp(6), 0, dp(6));
        right.addView(hint);

        list = new ListView(c);
        list.setAdapter(adapter);
        list.setDivider(new ColorDrawable(Color.argb(40, 255, 255, 255)));
        list.setDividerHeight(1);
        list.setSelector(rounded(Color.argb(150, 255, 210, 60)));
        list.setDrawSelectorOnTop(false);
        list.setOnItemClickListener((p, v, pos, id) -> onRowClicked(adapter.getItem(pos)));
        right.addView(list, new LayoutParams(-1, 0, 1f));

        search.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN);
            if (!enter) return false;
            hideKeyboard();
            onSearchSubmit();
            return true;
        });
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c2) { }
            public void onTextChanged(CharSequence s, int a, int b, int c2) { }
            public void afterTextChanged(Editable e) {
                if (view.equals("songs") || view.equals("fav") || view.equals("history") || view.equals("artists")) {
                    ui.removeCallbacks(liveFilter);
                    ui.postDelayed(liveFilter, 400);
                }
            }
        });
    }

    private final Runnable liveFilter = () -> { if (currentScreen != null && !view.equals("youtube")) currentScreen.run(); };

    // ---------------------------------------------------------------- public

    public void open() {
        setVisibility(VISIBLE);
        bringToFront();
        if (currentScreen == null) {
            backStack.clear();
            currentScreen = this::showSongsByTitle;
        }
        currentScreen.run();
        list.requestFocus();
        if (adapter.getCount() == 0) firstMenuButton.requestFocus();
    }

    public void refresh() {
        if (getVisibility() == VISIBLE && currentScreen != null && !view.equals("youtube")) currentScreen.run();
    }

    /** BACK key: go back one screen, or close. */
    public void onBack() {
        if (search.hasFocus() && !search.getText().toString().isEmpty()) {
            search.setText("");
            return;
        }
        if (!backStack.isEmpty()) {
            currentScreen = backStack.pop();
            currentScreen.run();
            list.requestFocus();
        } else {
            host.closeBrowser();
        }
    }

    // ---------------------------------------------------------------- screens

    private void go(Runnable screen) {
        backStack.clear();
        search.setText("");
        currentScreen = screen;
        screen.run();
        list.requestFocus();
    }

    private void push(Runnable screen) {
        if (currentScreen != null) backStack.push(currentScreen);
        currentScreen = screen;
        screen.run();
        list.post(() -> { list.setSelection(0); list.requestFocus(); });
    }

    private void showSongsByTitle() { sort = "title"; showSongs(); }

    private void showSongsByArtistSort() { sort = "artist"; showSongs(); }

    private void showSongs() {
        view = "songs";
        setSearch(true, "Type to search your songs (press OK to open the keyboard)");
        List<Song> songs = library.search(search.getText().toString(), 100000, sort);
        header.setText(sort.equals("artist") ? "Songs by artist" : "Songs A–Z");
        hint.setText(songs.size() + " songs · OK = choose · BACK = close"
                + (library.isScanning() ? " · scanning drives…" : ""));
        setRows(songRows(songs, sort.equals("artist")));
    }

    private void showArtists() {
        view = "artists";
        setSearch(true, "Type to find an artist");
        String q = search.getText().toString().toLowerCase(Locale.ROOT).trim();
        header.setText("Artists");
        List<Row> rows = new ArrayList<>();
        for (String[] a : library.artists()) {
            if (!q.isEmpty() && !a[0].toLowerCase(Locale.ROOT).contains(q)) continue;
            Row r = new Row();
            r.title = a[0];
            r.sub = a[1] + (a[1].equals("1") ? " song" : " songs");
            final String artist = a[0];
            r.action = () -> push(() -> showArtist(artist));
            rows.add(r);
        }
        hint.setText(rows.size() + " artists");
        setRows(rows);
    }

    private void showArtist(String artist) {
        view = "artist";
        currentArtist = artist;
        setSearch(false, "");
        List<Song> songs = library.byArtist(artist);
        header.setText(artist);
        hint.setText(songs.size() + " songs · BACK = all artists");
        setRows(songRows(songs, false));
    }

    private void showFavorites() {
        view = "fav";
        setSearch(true, "Type to filter favorites");
        header.setText("★ Favorites");
        String q = search.getText().toString();
        List<Song> songs = new ArrayList<>();
        for (String k : store.favoriteKeys()) {
            Song s = Store.fromSaved(store.favoriteInfo(k), library);
            if (s != null && contains(s.title, q)) songs.add(s);
        }
        hint.setText(songs.isEmpty() ? "No favorites yet — choose a song and pick ★ Add to favorites"
                : songs.size() + " favorites");
        setRows(songRows(songs, false));
    }

    private void showHistory() {
        view = "history";
        setSearch(true, "Type to filter history");
        header.setText("🕘 Played history");
        String q = search.getText().toString();
        JSONArray h = store.history();
        List<Row> rows = new ArrayList<>();
        SimpleDateFormat fmt = new SimpleDateFormat("MMM d, h:mm a", Locale.getDefault());
        for (int i = 0; i < h.length(); i++) {
            JSONObject e = h.optJSONObject(i);
            Song s = Store.fromSaved(e, library);
            if (s == null || !contains(s.title, q)) continue;
            Row r = songRow(s, false);
            String singer = e.optString("singer");
            r.sub = fmt.format(new Date(e.optLong("time"))) + (singer.isEmpty() ? "" : " · 🎤 " + singer) + " · " + s.typeLabel()
                    + (store.isFavorite(s.key()) ? "  ★" : "");
            rows.add(r);
        }
        if (h.length() > 0) {
            Row clear = new Row();
            clear.title = "🗑  Clear history";
            clear.action = () -> requireAdmin(() -> confirm("Clear the played history?", () -> { store.clearHistory(); showHistory(); }));
            rows.add(clear);
        }
        hint.setText(h.length() == 0 ? "Nothing played yet" : h.length() + " songs played");
        setRows(rows);
    }

    private void showYouTube() {
        view = "youtube";
        setSearch(true, "Song or artist, then press OK / Search on the keyboard");
        header.setText("▶ YouTube search");
        hint.setText("Select the box above, type a song, and press Search. \"karaoke\" is added automatically.");
        setRows(new ArrayList<>());
        search.post(search::requestFocus);
    }

    private void runYouTubeSearch(String q) {
        if (q.trim().isEmpty()) return;
        hint.setText("Searching YouTube…");
        String full = q.toLowerCase(Locale.ROOT).contains("karaoke") ? q : q + " karaoke";
        worker.execute(() -> {
            try {
                JSONArray res = YouTube.search(full, store.get("ytKey"));
                List<Row> rows = new ArrayList<>();
                for (int i = 0; i < res.length(); i++) {
                    JSONObject v = res.getJSONObject(i);
                    Song s = new Song(v.getString("videoId"), Song.Type.YOUTUBE, v.optString("title"), null, null);
                    Row r = new Row();
                    r.song = s;
                    r.title = s.title;
                    r.sub = v.optString("channel") + "  " + v.optString("duration") + (store.isFavorite(s.key()) ? "  ★" : "");
                    rows.add(r);
                }
                ui.post(() -> {
                    if (!view.equals("youtube")) return;
                    hint.setText(rows.size() + " results for \"" + full + "\"");
                    setRows(rows);
                    list.requestFocus();
                });
            } catch (Exception e) {
                ui.post(() -> hint.setText("YouTube search failed: " + e.getMessage()
                        + "\nFix: add a free YouTube API key on the phone page (⚙)."));
            }
        });
    }

    private void showFolders() {
        view = "folders";
        setSearch(false, "");
        header.setText("📁 Song folders");
        List<String> folders = store.songFolders();
        hint.setText(folders.isEmpty()
                ? "No song folder chosen yet. Add the folder with your karaoke songs below — only that folder and its subfolders will be scanned."
                : "Only these folders (and their subfolders) are scanned. Select one to remove it.");
        List<Row> rows = new ArrayList<>();
        for (String f : folders) {
            Row r = new Row();
            r.title = "📁  " + f;
            r.sub = "Select to remove";
            r.action = () -> confirm("Stop scanning this folder?\n" + f, () -> {
                store.removeSongFolder(f);
                host.rescanLibrary();
                showFolders();
            });
            rows.add(r);
        }
        Row add = new Row();
        add.title = "➕  Add a song folder…";
        add.sub = "Browse your USB drive and pick the folder with your karaoke songs";
        add.action = () -> { browseTarget = "songs"; push(() -> showBrowse("")); };
        rows.add(add);
        Row rescan = new Row();
        rescan.title = "🔄  Rescan now";
        rescan.sub = library.info();
        rescan.action = () -> { host.rescanLibrary(); hint.setText("Rescanning…"); };
        rows.add(rescan);
        setRows(rows);
    }

    private void showBrowse(String path) {
        view = "browse";
        setSearch(false, "");
        List<Row> rows = new ArrayList<>();
        try {
            JSONObject b = library.browse(path);
            String p = b.optString("path");
            header.setText(p.isEmpty() ? "Choose a drive" : p);
            hint.setText(p.isEmpty() ? "Open the drive with your songs" : "Open subfolders, or choose this folder");
            if (!p.isEmpty()) {
                Row use = new Row();
                use.title = "✔  Use this folder";
                use.sub = p + "  (all subfolders included)";
                use.action = () -> {
                    backStack.clear();
                    if (browseTarget.equals("background")) {
                        store.put("bgFolder", p);
                        store.put("bgEnabled", "1");
                        host.settingsChanged();
                        host.rescanLibrary();
                        currentScreen = this::showBackground;
                        showBackground();
                        return;
                    }
                    store.addSongFolder(p);
                    host.rescanLibrary();
                    currentScreen = this::showFolders;
                    showFolders();
                    hint.setText("Saved. Scanning only your chosen folders now…");
                };
                rows.add(use);
            }
            JSONArray dirs = b.optJSONArray("dirs");
            for (int i = 0; dirs != null && i < dirs.length(); i++) {
                JSONObject d = dirs.getJSONObject(i);
                Row r = new Row();
                r.title = "📁  " + d.optString("name");
                final String dp = d.optString("path");
                r.sub = p.isEmpty() ? dp : "";
                r.action = () -> push(() -> showBrowse(dp));
                rows.add(r);
            }
            if (dirs == null || dirs.length() == 0) hint.setText(p.isEmpty() ? "No drives found" : "No subfolders here");
        } catch (Exception e) {
            hint.setText("Can't open folder: " + e.getMessage());
        }
        setRows(rows);
    }

    private String browseTarget = "songs";
    private long unlockedUntil = 0;

    /** Runs the action only after the admin PIN is entered (if a PIN is set). Stays unlocked 10 minutes. */
    private void requireAdmin(Runnable action) {
        if (!store.pinSet() || System.currentTimeMillis() < unlockedUntil) {
            action.run();
            return;
        }
        EditText in = new EditText(getContext());
        in.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        in.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(4)});
        in.setHint("4-digit PIN");
        new AlertDialog.Builder(getContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("🔒 Admin PIN")
                .setMessage("This setting is for the admin only.\n\nForgot the PIN? Shield Settings → Apps → Meowke → Clear data "
                        + "(this also clears favorites and settings).")
                .setView(in)
                .setPositiveButton("OK", (d, w) -> {
                    if (store.checkPin(in.getText().toString())) {
                        unlockedUntil = System.currentTimeMillis() + 10 * 60 * 1000;
                        action.run();
                    } else {
                        hint.setText("Wrong PIN");
                        new AlertDialog.Builder(getContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                .setMessage("Wrong PIN").setPositiveButton("OK", null).show();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
        in.requestFocus();
    }

    private void showMidiSound() {
        view = "midisound";
        setSearch(false, "");
        header.setText("🎹 MIDI sound");
        String cur = store.get("soundfont");
        List<java.io.File> fonts = library.soundFonts();
        hint.setText("Choose the instrument sounds for MIDI songs. Put SoundFont files (.sf2) anywhere in your song folder, "
                + "then rescan. Tip: while a MIDI song plays, press ← on the remote to switch and compare.");
        List<Row> rows = new ArrayList<>();
        Row b = new Row();
        b.title = (cur.isEmpty() ? "✔  " : "     ") + "Android built-in";
        b.sub = "Small and basic, always available";
        b.action = () -> { store.put("soundfont", ""); host.settingsChanged(); showMidiSound(); };
        rows.add(b);
        for (java.io.File f : fonts) {
            Row r = new Row();
            r.title = (f.getPath().equals(cur) ? "✔  " : "     ") + f.getName();
            r.sub = Math.round(f.length() / 1048576.0) + " MB · " + f.getParent();
            r.action = () -> { store.put("soundfont", f.getPath()); host.settingsChanged(); showMidiSound(); };
            rows.add(r);
        }
        if (fonts.isEmpty()) {
            Row n = new Row();
            n.title = "No .sf2 files found yet";
            n.sub = "Copy a SoundFont (e.g. GeneralUser GS) into your song folder, then Song folders → Rescan";
            rows.add(n);
        }
        setRows(rows);
    }

    private void showPin() {
        view = "pin";
        setSearch(true, "Type a new 4-digit PIN, then press OK / Done");
        search.setText("");
        search.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        header.setText("🔑 Admin PIN");
        hint.setText(store.pinSet()
                ? "A PIN is set. Phones are guests until they log in with it (⚙ tab). Type a new PIN to change it."
                : "No PIN yet — anyone can change settings. Set a 4-digit PIN to protect song folders, background videos and the phone address.");
        List<Row> rows = new ArrayList<>();
        if (store.pinSet()) {
            Row r = new Row();
            r.title = "🗑  Remove PIN";
            r.sub = "Anyone will be able to change settings";
            r.action = () -> confirm("Remove the admin PIN?", () -> { store.setPin(""); showPin(); });
            rows.add(r);
        }
        setRows(rows);
        search.post(search::requestFocus);
    }

    private void showBackground() {
        view = "background";
        setSearch(false, "");
        header.setText("🎞 Background videos");
        String folder = store.get("bgFolder");
        int count = Library.backgroundVideos(folder).size();
        hint.setText("Videos from this folder play silently behind CDG and MIDI songs, like a karaoke machine.\n"
                + "Tip: make a folder like \"Backgrounds\" on the USB drive and put a few scenery videos (.mp4) in it.");
        List<Row> rows = new ArrayList<>();
        Row f = new Row();
        f.title = folder.isEmpty() ? "📁  Choose background videos folder…" : "📁  " + folder;
        f.sub = folder.isEmpty() ? "Browse your USB drive" : count + " videos · select to change folder";
        f.action = () -> { browseTarget = "background"; push(() -> showBrowse("")); };
        rows.add(f);
        if (!folder.isEmpty()) {
            Row t = new Row();
            boolean on = store.backgroundOn();
            t.title = on ? "✔  Background videos: ON" : "✕  Background videos: OFF";
            t.sub = "Select to turn " + (on ? "off" : "on");
            t.action = () -> {
                store.put("bgEnabled", on ? "0" : "1");
                host.settingsChanged();
                showBackground();
            };
            rows.add(t);
            Row r = new Row();
            r.title = "🗑  Remove background folder";
            r.action = () -> { store.put("bgFolder", ""); host.settingsChanged(); host.rescanLibrary(); showBackground(); };
            rows.add(r);
        }
        setRows(rows);
    }

    private void showAddress() {
        view = "address";
        String cur = store.get("qrAddress");
        setSearch(true, "e.g. 192.168.1.50:5555   (leave empty for automatic)");
        search.setText(cur);
        header.setText("📱 Phone address (QR code)");
        hint.setText("Only needed if phones are on a different router than the Shield.\n"
                + "Type the address phones should use, then press OK / Done on the keyboard.\n"
                + "Current QR address: " + store.get("currentUrl"));
        setRows(new ArrayList<>());
        search.post(search::requestFocus);
    }

    private void onSearchSubmit() {
        String q = search.getText().toString();
        if (view.equals("pin")) {
            if (!q.trim().matches("\\d{4}")) { hint.setText("The PIN must be exactly 4 digits."); return; }
            store.setPin(q.trim());
            unlockedUntil = System.currentTimeMillis() + 10 * 60 * 1000;
            search.setText("");
            showPin();
            hint.setText("PIN saved. All phones are now guests until they log in with the PIN.");
            return;
        }
        if (view.equals("youtube")) runYouTubeSearch(q);
        else if (view.equals("address")) {
            store.put("qrAddress", q);
            host.settingsChanged();
            hint.setText("Saved. The QR code now points to: " + (q.trim().isEmpty() ? "(automatic)" : q.trim()));
        } else if (currentScreen != null) {
            currentScreen.run();
            list.requestFocus();
        }
    }

    // ---------------------------------------------------------------- song actions

    private void onRowClicked(Row r) {
        if (r == null) return;
        if (r.action != null) { r.action.run(); return; }
        if (r.song == null) return;
        Song s = r.song;
        boolean fav = store.isFavorite(s.key());
        String[] items = {
                "➕  Add to queue",
                "🎤  Add to queue with singer name…",
                "⏭  Play next (top of queue)",
                fav ? "☆  Remove from favorites" : "★  Add to favorites",
                "Cancel"};
        new AlertDialog.Builder(getContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(s.title)
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: host.addToQueue(s, tvSinger, false); break;
                        case 1: askSinger(s); break;
                        case 2: host.addToQueue(s, tvSinger, true); break;
                        case 3:
                            store.toggleFavorite(s);
                            if (view.equals("youtube")) {
                                r.sub = r.sub.replace("  ★", "") + (store.isFavorite(s.key()) ? "  ★" : "");
                                adapter.notifyDataSetChanged();
                            } else refresh();
                            break;
                        default: break;
                    }
                })
                .show();
    }

    private void askSinger(Song s) {
        EditText in = new EditText(getContext());
        in.setSingleLine(true);
        in.setText(tvSinger);
        in.setHint("Singer name");
        new AlertDialog.Builder(getContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Who is singing?")
                .setView(in)
                .setPositiveButton("Add", (d, w) -> {
                    tvSinger = in.getText().toString().trim();
                    host.addToQueue(s, tvSinger, false);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirm(String msg, Runnable yes) {
        new AlertDialog.Builder(getContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage(msg)
                .setPositiveButton("Yes", (d, w) -> yes.run())
                .setNegativeButton("No", null)
                .show();
    }

    // ---------------------------------------------------------------- rows / helpers

    private List<Row> songRows(List<Song> songs, boolean artistFirst) {
        List<Row> rows = new ArrayList<>(songs.size());
        for (Song s : songs) rows.add(songRow(s, artistFirst));
        return rows;
    }

    private Row songRow(Song s, boolean artistFirst) {
        Row r = new Row();
        r.song = s;
        boolean fav = store.isFavorite(s.key());
        if (artistFirst && !s.artist.isEmpty()) {
            r.title = s.artist + "  —  " + s.name;
            r.sub = s.typeLabel();
        } else {
            r.title = s.name;
            r.sub = (s.artist.isEmpty() ? "" : s.artist + " · ") + s.typeLabel();
        }
        if (fav) r.sub += "  ★";
        return r;
    }

    private void setRows(List<Row> rows) {
        adapter.rows = rows;
        adapter.notifyDataSetChanged();
    }

    private void setSearch(boolean visible, String hintText) {
        if (!view.equals("pin")) search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setVisibility(visible ? VISIBLE : GONE);
        search.setHint(hintText);
    }

    private static boolean contains(String text, String q) {
        if (q == null || q.trim().isEmpty()) return true;
        String t = text.toLowerCase(Locale.ROOT);
        for (String w : q.toLowerCase(Locale.ROOT).trim().split("\\s+")) if (!t.contains(w)) return false;
        return true;
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
    }

    private View menuButton(String label, Runnable action) {
        TextView b = new TextView(getContext());
        b.setText(label);
        b.setTextSize(18);
        b.setFocusable(true);
        b.setClickable(true);
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        b.setTextColor(new ColorStateList(new int[][]{{android.R.attr.state_focused}, {}},
                new int[]{Color.BLACK, Color.WHITE}));
        b.setBackground(focusBg(Color.TRANSPARENT, Color.rgb(255, 210, 60)));
        b.setOnClickListener(v -> action.run());
        LayoutParams lp = new LayoutParams(-1, -2);
        lp.bottomMargin = dp(4);
        menu.addView(b, lp);
        return b;
    }

    private StateListDrawable focusBg(int normal, int focused) {
        StateListDrawable d = new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_focused}, rounded(focused));
        d.addState(new int[]{}, rounded(normal));
        return d;
    }

    private GradientDrawable rounded(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(8));
        return g;
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private class RowAdapter extends BaseAdapter {
        List<Row> rows = new ArrayList<>();

        public int getCount() { return rows.size(); }
        public Row getItem(int i) { return rows.get(i); }
        public long getItemId(int i) { return i; }

        public View getView(int i, View convert, ViewGroup parent) {
            LinearLayout v;
            TextView t1, t2;
            if (convert instanceof LinearLayout) {
                v = (LinearLayout) convert;
                t1 = (TextView) v.getChildAt(0);
                t2 = (TextView) v.getChildAt(1);
            } else {
                v = new LinearLayout(getContext());
                v.setOrientation(VERTICAL);
                v.setPadding(dp(12), dp(8), dp(12), dp(8));
                t1 = new TextView(getContext());
                t1.setTextColor(Color.WHITE);
                t1.setTextSize(19);
                t1.setSingleLine(true);
                t2 = new TextView(getContext());
                t2.setTextColor(Color.argb(170, 255, 255, 255));
                t2.setTextSize(14);
                t2.setSingleLine(true);
                v.addView(t1);
                v.addView(t2);
            }
            Row r = rows.get(i);
            t1.setText(r.title);
            t2.setText(r.sub);
            t2.setVisibility(r.sub == null || r.sub.isEmpty() ? GONE : VISIBLE);
            return v;
        }
    }
}
