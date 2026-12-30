package com.diykaraoke.tv;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.view.SurfaceView;
import android.net.Uri;

import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MergingMediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class MainActivity extends Activity implements KaraokeServer.Controller, QueueManager.Listener, TvBrowser.Host {

    private enum Mode { IDLE, INTRO, LOADING, CDG, VIDEO, MIDI, YOUTUBE, YTNATIVE, EXTERNAL }

    private static final int INTRO_MS = 5000;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Library library = new Library();
    private final QueueManager queue = new QueueManager();
    private KaraokeServer server;
    private Store store;
    private TvBrowser browser;
    private boolean leftForExternal = false;
    private int externalToken = -1;

    // Views
    private FrameLayout root;
    private CdgView cdgView;
    private LyricsView lyricsView;
    private SurfaceView videoSurface;
    private WebView webView;
    private LinearLayout splash;
    private TextView splashUrl, splashStatus, splashQueue;
    private ImageView qrImage;
    private GradientDrawable splashBg;
    private TextView introText;
    private TextView banner;
    private TextView toast;

    // Playback state (touched only on the UI thread)
    private Mode mode = Mode.IDLE;
    private int playToken = 0;
    private MediaPlayer player;      // CDG / MIDI audio, or the VideoView's player
    private boolean paused = false;
    private int semitones = 0;
    private String serverUrl = "";
    private long lastSkipPress = 0;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            ui.postDelayed(MainActivity.this::rescan, 1500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        store = new Store(this);
        library.setContext(this, store);
        buildUi();

        queue.setListener(this);
        server = new KaraokeServer(this, library, queue, this, store);
        server.start();

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_MEDIA_MOUNTED);
        f.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
        f.addAction(Intent.ACTION_MEDIA_REMOVED);
        f.addDataScheme("file");
        registerReceiver(usbReceiver, f);

        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        } else {
            rescan();
        }
        showIdle();
        refreshSplash();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        rescan();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshSplash();
        if (bgShowing && bgExo != null && !paused) bgExo.play();
        if (mode == Mode.EXTERNAL && leftForExternal) {
            leftForExternal = false;
            final int token = externalToken;
            ui.postDelayed(() -> { if (mode == Mode.EXTERNAL) songFinished(token); }, 800);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (bgExo != null) bgExo.pause();
        if (mode == Mode.EXTERNAL) leftForExternal = true;
        if (!paused && (mode == Mode.CDG || mode == Mode.MIDI || mode == Mode.VIDEO || mode == Mode.YOUTUBE || mode == Mode.YTNATIVE)) {
            togglePauseNow();
        }
    }

    @Override
    protected void onDestroy() {
        try { unregisterReceiver(usbReceiver); } catch (Exception ignored) { }
        stopPlayback();
        if (exo != null) exo.release();
        releaseBackground();
        server.stop();
        worker.shutdownNow();
        super.onDestroy();
    }

    private void rescan() {
        new Thread(() -> {
            library.scan();
            ui.post(() -> {
                refreshSplash();
                if (browser != null) browser.refresh();
            });
        }).start();
        refreshSplash();
    }

    // ---------------------------------------------------------------- UI

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        FrameLayout.LayoutParams match = new FrameLayout.LayoutParams(-1, -1);

        cdgView = new CdgView(this);
        root.addView(cdgView, match);

        lyricsView = new LyricsView(this);
        root.addView(lyricsView, new FrameLayout.LayoutParams(-1, -1));

        // Video picture (local videos, YouTube, background videos) sits under everything else.
        videoSurface = new SurfaceView(this);
        FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(-1, -1);
        vlp.gravity = Gravity.CENTER;
        root.addView(videoSurface, 0, vlp);

        webView = new WebView(this);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setUserAgentString(ws.getUserAgentString().replace("; wv", ""));
        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient());
        webView.addJavascriptInterface(new YtBridge(), "Android");
        webView.setBackgroundColor(Color.BLACK);
        webView.setFocusable(false);
        root.addView(webView, new FrameLayout.LayoutParams(-1, -1));

        buildSplash();
        root.addView(splash, new FrameLayout.LayoutParams(-1, -1));

        browser = new TvBrowser(this, library, store, this);
        root.addView(browser, new FrameLayout.LayoutParams(-1, -1));

        introText = new TextView(this);
        introText.setGravity(Gravity.CENTER);
        introText.setTextColor(Color.WHITE);
        introText.setTextSize(34);
        introText.setTypeface(Typeface.DEFAULT_BOLD);
        introText.setBackgroundColor(Color.rgb(30, 10, 60));
        root.addView(introText, new FrameLayout.LayoutParams(-1, -1));

        banner = new TextView(this);
        banner.setTextColor(Color.WHITE);
        banner.setTextSize(18);
        banner.setPadding(dp(16), dp(8), dp(16), dp(8));
        banner.setBackground(rounded(Color.argb(190, 0, 0, 0)));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-2, -2);
        blp.gravity = Gravity.TOP | Gravity.START;
        blp.setMargins(dp(24), dp(16), dp(24), 0);
        root.addView(banner, blp);

        toast = new TextView(this);
        toast.setTextColor(Color.WHITE);
        toast.setTextSize(18);
        toast.setPadding(dp(16), dp(8), dp(16), dp(8));
        toast.setBackground(rounded(Color.argb(220, 120, 20, 40)));
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-2, -2);
        tlp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        tlp.bottomMargin = dp(32);
        root.addView(toast, tlp);

        setContentView(root);
        hideAllLayers();
        browser.setVisibility(View.GONE);
        banner.setVisibility(View.GONE);
        toast.setVisibility(View.GONE);
    }

    private GradientDrawable rounded(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(10));
        return g;
    }

    private void buildSplash() {
        splash = new LinearLayout(this);
        splash.setOrientation(LinearLayout.HORIZONTAL);
        splash.setGravity(Gravity.CENTER_VERTICAL);
        splash.setPadding(dp(48), dp(32), dp(48), dp(32));
        GradientDrawable bg = splashBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Color.rgb(40, 10, 90), Color.rgb(120, 20, 90)});
        splash.setBackground(bg);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        titleRow.addView(logo, new LinearLayout.LayoutParams(dp(96), dp(96)));
        TextView title = new TextView(this);
        title.setText("Meowke");
        title.setTextColor(Color.rgb(255, 212, 59));
        title.setTextSize(48);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(16), 0, 0, 0);
        titleRow.addView(title);
        left.addView(titleRow);

        TextView how = new TextView(this);
        how.setText("Scan the QR code with your phone (same Wi-Fi)\nto search songs and add them to the queue.");
        how.setTextColor(Color.WHITE);
        how.setTextSize(20);
        how.setPadding(0, dp(12), 0, dp(8));
        left.addView(how);

        splashUrl = new TextView(this);
        splashUrl.setTextColor(Color.rgb(140, 220, 255));
        splashUrl.setTextSize(24);
        splashUrl.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        left.addView(splashUrl);

        splashQueue = new TextView(this);
        splashQueue.setTextColor(Color.WHITE);
        splashQueue.setTextSize(20);
        splashQueue.setPadding(0, dp(20), 0, dp(12));
        left.addView(splashQueue);

        splashStatus = new TextView(this);
        splashStatus.setTextColor(Color.argb(170, 255, 255, 255));
        splashStatus.setTextSize(14);
        left.addView(splashStatus);

        splash.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));

        qrImage = new ImageView(this);
        qrImage.setBackgroundColor(Color.WHITE);
        qrImage.setPadding(dp(10), dp(10), dp(10), dp(10));
        splash.addView(qrImage, new LinearLayout.LayoutParams(dp(260), dp(260)));
    }

    private void refreshSplash() {
        String ip = localIp();
        String url = ip == null ? "(not connected to a network)" : "http://" + ip + ":" + KaraokeServer.PORT;
        String custom = store.get("qrAddress");
        if (!custom.isEmpty()) {
            url = custom.contains("://") ? custom : "http://" + custom;
            if (!url.substring(url.indexOf("://") + 3).contains(":")) url += ":" + KaraokeServer.PORT;
            ip = "custom";
        }
        if (!url.equals(serverUrl)) {
            serverUrl = url;
            store.put("currentUrl", url);
            splashUrl.setText(url + (custom.isEmpty() ? "" : "\n(Shield's own address: http://" + localIp() + ":" + KaraokeServer.PORT + ")"));
            if (ip != null) qrImage.setImageBitmap(qr(url, 512));
        }
        StringBuilder q = new StringBuilder();
        List<QueueManager.Entry> list = queue.snapshot();
        if (list.isEmpty()) {
            q.append("The queue is empty — add a song from your phone!");
        } else {
            q.append("Up next:\n");
            for (int i = 0; i < Math.min(5, list.size()); i++) {
                QueueManager.Entry e = list.get(i);
                q.append(i + 1).append(". ").append(e.song.title);
                if (!e.singer.isEmpty()) q.append("  —  ").append(e.singer);
                q.append('\n');
            }
            if (list.size() > 5) q.append("… and ").append(list.size() - 5).append(" more");
        }
        splashQueue.setText(q.toString().trim());
        String perm = "";
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            perm = "  ⚠ Storage permission not granted — USB songs can't be read.";
        }
        splashStatus.setText((library.isScanning() ? "Scanning drives…" : library.info()) + perm
                + "\nRemote: OK or ↓ = pick songs on TV · ↑ = rescan\nWhile singing: OK = pause · ← = key/tempo/voice · ↓ = pick songs · → twice = skip · ↑ = now/next");
        if (library.isScanning()) ui.postDelayed(this::refreshSplash, 1500);
    }

    private void hideAllLayers() {
        cdgView.setVisibility(View.GONE);
        lyricsView.setVisibility(View.GONE);
        webView.setVisibility(View.GONE);
        splash.setVisibility(View.GONE);
        introText.setVisibility(View.GONE);
    }

    private void showIdle() {
        mode = Mode.IDLE;
        hideAllLayers();
        splash.setVisibility(View.VISIBLE);
        updateBackground();
        banner.setVisibility(View.GONE);
        refreshSplash();
    }

    private final Runnable hideBanner = () -> banner.setVisibility(View.GONE);
    private final Runnable hideToast = () -> toast.setVisibility(View.GONE);

    private void showBanner(String text, long ms) {
        banner.setText(text);
        banner.setVisibility(View.VISIBLE);
        banner.bringToFront();
        ui.removeCallbacks(hideBanner);
        ui.postDelayed(hideBanner, ms);
    }

    private void showToast(String text) {
        toast.setText(text);
        toast.setVisibility(View.VISIBLE);
        toast.bringToFront();
        ui.removeCallbacks(hideToast);
        ui.postDelayed(hideToast, text.length() > 80 ? 10000 : 4000);
    }

    private String nowAndNextText() {
        QueueManager.Entry cur = queue.current();
        StringBuilder sb = new StringBuilder();
        if (cur != null) {
            sb.append("♪ ").append(cur.song.title);
            if (!cur.singer.isEmpty()) sb.append("  —  ").append(cur.singer);
        }
        QueueManager.Entry next = queue.peek();
        sb.append("\nNext: ");
        if (next == null) sb.append("(nothing queued)");
        else {
            sb.append(next.song.title);
            if (!next.singer.isEmpty()) sb.append("  —  ").append(next.singer);
        }
        sb.append("\nAdd songs: ").append(serverUrl);
        return sb.toString();
    }

    // ---------------------------------------------------------------- queue / playback flow

    @Override
    public void onQueueChanged() {
        ui.post(() -> {
            if (mode == Mode.IDLE && queue.size() > 0) {
                startNext();
            } else if (mode == Mode.IDLE) {
                refreshSplash();
            }
        });
    }

    private void startNext() {
        stopPlayback();
        QueueManager.Entry e = queue.next();
        if (e == null) {
            showIdle();
            return;
        }
        final int token = ++playToken;
        mode = Mode.INTRO;
        semitones = 0;
        tempo = 1f;
        vocalRemover.setEnabled(false);
        paused = false;
        hideAllLayers();
        String who = e.singer.isEmpty() ? "" : "🎤  " + e.singer + "\n\n";
        introText.setText(who + e.song.title + "\n\n(" + e.song.typeLabel() + ")");
        introText.setVisibility(View.VISIBLE);
        updateBackground();
        ui.postDelayed(() -> {
            if (token == playToken) play(e, token);
        }, INTRO_MS);
    }

    private void songFinished(int token) {
        if (token != playToken) return;
        queue.clearCurrent();
        startNext();
    }

    private void failAndSkip(int token, String message) {
        if (token != playToken) return;
        showToast(message);
        stopPlayback();
        ui.postDelayed(() -> songFinished(token), 2500);
    }

    private void play(QueueManager.Entry e, int token) {
        mode = Mode.LOADING;
        store.addHistory(e.song, e.singer);
        Song s = e.song;
        switch (s.type) {
            case CDG:
                prepareCdg(s.path, s.cdgPath, token);
                break;
            case ZIP:
                worker.execute(() -> {
                    try {
                        File[] files = extractZip(new File(s.path));
                        ui.post(() -> prepareCdg(files[0].getPath(), files[1].getPath(), token));
                    } catch (Exception ex) {
                        ui.post(() -> failAndSkip(token, "Can't open zip: " + ex.getMessage()));
                    }
                });
                break;
            case MIDI:
                playMidi(s, token);
                break;
            case VIDEO:
                playVideo(s, token);
                break;
            case YOUTUBE:
                playYouTube(s, token);
                break;
        }
    }

    private void prepareCdg(String audioPath, String cdgPath, int token) {
        if (token != playToken) return;
        worker.execute(() -> {
            try {
                byte[] cdg = readAll(new File(cdgPath));
                ui.post(() -> startCdg(audioPath, new CdgDecoder(cdg), token));
            } catch (Exception ex) {
                ui.post(() -> failAndSkip(token, "Can't read CDG file: " + ex.getMessage()));
            }
        });
    }

    private void startCdg(String audioPath, CdgDecoder decoder, int token) {
        if (token != playToken) return;
        try {
            // CDG audio goes through ExoPlayer so key, tempo and voice removal all work.
            mode = Mode.CDG;
            ExoPlayer p = exo();
            exoUse = ExoUse.SONG;
            exoToken = token;
            p.setRepeatMode(Player.REPEAT_MODE_OFF);
            p.setVolume(1f);
            p.setMediaItem(MediaItem.fromUri(Uri.fromFile(new File(audioPath))));
            applySongParams();
            p.prepare();
            p.play();
            hideAllLayers();
            cdgView.setTransparent(startBackground());
            cdgView.setVisibility(View.VISIBLE);
            cdgView.start(decoder, this::audioPosition);
            showBanner(nowAndNextText(), 8000);
        } catch (Exception ex) {
            failAndSkip(token, "Can't play audio: " + ex.getMessage());
        }
    }

    // MIDI songs: Android's built-in synthesizer, or a SoundFont chosen in the settings.
    private SoundFontPlayer sfPlayer;
    private byte[] midiData;
    private MidiLyrics midiLyrics;
    private String midiTitle;
    private String midiSoundInUse = "";

    private void playMidi(Song s, int token) {
        midiTitle = s.title;
        loadMidi(s.path, token, 0, false);
    }

    /** Loads the MIDI song with the chosen sound. startMs > 0 continues from that point (when switching sound). */
    private void loadMidi(String path, int token, long startMs, boolean reuseData) {
        final String sf = store.get("soundfont");
        final byte[] cached = reuseData ? midiData : null;
        if (startMs == 0 && !reuseData) {
            introText.setText((introText.getVisibility() == View.VISIBLE ? introText.getText() + "\n\n" : "")
                    + (sf.isEmpty() ? "" : "Loading SoundFont…"));
        }
        worker.execute(() -> {
            try {
                byte[] data = cached != null ? cached : readAll(new File(path));
                MidiLyrics lyrics = cached != null && midiLyrics != null ? midiLyrics : MidiLyrics.parse(data);
                String problem = null;
                SoundFontPlayer sp = null;
                if (!sf.isEmpty()) {
                    if (!new File(sf).canRead()) problem = "SoundFont not found — using the built-in sound";
                    else if (!SoundFontPlayer.ensureFont(sf)) problem = "Couldn't load that SoundFont — using the built-in sound";
                    else {
                        sp = SoundFontPlayer.create(data);
                        if (sp == null) problem = "Couldn't play this MIDI with the SoundFont — using the built-in sound";
                    }
                }
                File copy = null;
                if (sp == null) {
                    File dir = new File(getCacheDir(), "midi");
                    dir.mkdirs();
                    copy = new File(dir, "song.mid");
                    try (OutputStream os = new FileOutputStream(copy)) { os.write(data); }
                }
                final SoundFontPlayer fsp = sp;
                final File fcopy = copy;
                final String fproblem = problem;
                ui.post(() -> {
                    midiData = data;
                    midiLyrics = lyrics;
                    if (fproblem != null) showToast(fproblem);
                    if (fsp != null) startMidiSoundFont(fsp, lyrics, token, startMs, sf);
                    else startMidi(fcopy, lyrics, midiTitle, token, startMs);
                });
            } catch (Throwable ex) {
                ui.post(() -> failAndSkip(token, "Can't read MIDI file: " + ex.getMessage()));
            }
        });
    }

    private void startMidiSoundFont(SoundFontPlayer sp, MidiLyrics lyrics, int token, long startMs, String sf) {
        if (token != playToken) { sp.release(); return; }
        sfPlayer = sp;
        midiSoundInUse = sf;
        if (startMs > 0) sp.seek(startMs);
        applySongParams();
        hideAllLayers();
        lyricsView.setTransparent(startBackground());
        lyricsView.setVisibility(View.VISIBLE);
        mode = Mode.MIDI;
        sp.start(() -> ui.post(() -> { if (sfPlayer == sp) songFinished(token); }));
        if (paused) sp.setPaused(true);
        lyricsView.start(lyrics, lyrics.title.isEmpty() ? midiTitle : lyrics.title, this::audioPosition);
        if (startMs == 0) showBanner(nowAndNextText(), 8000);
        else showBanner("🎹 MIDI sound: " + new File(sf).getName(), 3000);
    }

    private void startMidi(File file, MidiLyrics lyrics, String title, int token, long startMs) {
        if (token != playToken) return;
        try {
            MediaPlayer mp = new MediaPlayer();
            try (FileInputStream fis = new FileInputStream(file)) {
                mp.setDataSource(fis.getFD());
            }
            mp.setOnCompletionListener(m -> songFinished(token));
            mp.setOnErrorListener((m, what, extra) -> { failAndSkip(token, "MIDI error (" + what + ")"); return true; });
            mp.prepare();
            player = mp;
            midiSoundInUse = "";
            hideAllLayers();
            lyricsView.setTransparent(startBackground());
            lyricsView.setVisibility(View.VISIBLE);
            mode = Mode.MIDI;
            if (startMs > 0) mp.seekTo((int) startMs);
            mp.start();
            if (paused) mp.pause();
            lyricsView.start(lyrics, lyrics.title.isEmpty() ? title : lyrics.title, this::audioPosition);
            if (startMs == 0) showBanner(nowAndNextText(), 8000);
            else showBanner("🎹 MIDI sound: Android built-in", 3000);
        } catch (Exception ex) {
            failAndSkip(token, "Can't play MIDI: " + ex.getMessage());
        }
    }

    /** The MIDI sound setting changed while a MIDI song plays: continue the song with the new sound. */
    private void switchMidiSoundIfNeeded() {
        if (mode != Mode.MIDI || midiData == null) return;
        String want = store.get("soundfont");
        if (want.equals(midiSoundInUse)) return;
        long pos = audioPosition();
        lyricsView.stop();
        if (sfPlayer != null) { sfPlayer.release(); sfPlayer = null; }
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) { }
            try { player.release(); } catch (Exception ignored) { }
            player = null;
        }
        mode = Mode.LOADING;
        if (!want.isEmpty()) showBanner("🎹 Loading SoundFont…", 4000);
        loadMidi(null, playToken, Math.max(1, pos), true);
    }

    // ---------------------------------------------------------------- video player (local videos, YouTube, backgrounds)

    private enum ExoUse { NONE, SONG, BACKGROUND }
    private final VocalRemover vocalRemover = new VocalRemover();
    private float tempo = 1f;
    private ExoPlayer exo;
    private ExoUse exoUse = ExoUse.NONE;
    private int exoToken = -1;

    private ExoPlayer exo() {
        if (exo == null) {
            DefaultRenderersFactory rf = new DefaultRenderersFactory(this) {
                @Override
                protected AudioSink buildAudioSink(Context context, boolean enableFloatOutput,
                                                   boolean enableAudioTrackPlaybackParams) {
                    return new DefaultAudioSink.Builder(context)
                            .setAudioProcessors(new AudioProcessor[]{vocalRemover})
                            .build();
                }
            };
            exo = new ExoPlayer.Builder(this, rf).build();
            exo.addListener(new Player.Listener() {
                @Override
                public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_ENDED && exoUse == ExoUse.SONG && exoToken == playToken) {
                        songFinished(playToken);
                    }
                }

                @Override
                public void onPlayerError(PlaybackException error) {
                    onExoError(error);
                }

                @Override
                public void onVideoSizeChanged(VideoSize size) {
                    if (!bgShowing) fitSurface(size.width, size.height, false);
                }
            });
        }
        return exo;
    }

    /** Keeps the video's shape: fit inside the screen for songs, fill the screen for backgrounds. */
    private void fitSurface(int vw, int vh, boolean fill) {
        int w = root.getWidth(), h = root.getHeight();
        if (vw <= 0 || vh <= 0 || w <= 0 || h <= 0) return;
        float scale = fill ? Math.max((float) w / vw, (float) h / vh) : Math.min((float) w / vw, (float) h / vh);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams((int) (vw * scale), (int) (vh * scale));
        lp.gravity = Gravity.CENTER;
        videoSurface.setLayoutParams(lp);
    }

    private void onExoError(PlaybackException error) {
        if (exoUse == ExoUse.BACKGROUND) {
            stopExo();
            return;
        }
        if (exoUse != ExoUse.SONG || exoToken != playToken) return;
        if (mode == Mode.YTNATIVE && ytSong != null) {
            lastYtError = ytAttemptName + ": " + error.getErrorCodeName()
                    + (error.getCause() != null ? " (" + error.getCause().getMessage() + ")" : "");
            stopExo();
            nextYtAttempt(playToken);
        } else {
            failAndSkip(playToken, "Can't play this video (" + error.getErrorCodeName() + ")");
        }
    }

    private void stopExo() {
        if (exo != null) {
            try { exo.stop(); exo.clearMediaItems(); exo.clearVideoSurfaceView(videoSurface); } catch (Exception ignored) { }
        }
        exoUse = ExoUse.NONE;
    }

    private boolean exoSong() {
        return (mode == Mode.VIDEO || mode == Mode.YTNATIVE || mode == Mode.CDG) && exoUse == ExoUse.SONG && exo != null;
    }

    // ---- background videos: their own player, so they keep running between songs ----

    private ExoPlayer bgExo;
    private String bgLoadedFolder = null;
    private boolean bgHasVideos = false;
    private boolean bgShowing = false;
    private int bgErrors = 0;
    private String bgFailedFolder = null;

    private ExoPlayer bgPlayer() {
        if (bgExo == null) {
            bgExo = new ExoPlayer.Builder(this).build();
            bgExo.setVolume(0f);
            bgExo.setRepeatMode(Player.REPEAT_MODE_ALL);
            bgExo.setShuffleModeEnabled(true);
            bgExo.addListener(new Player.Listener() {
                @Override
                public void onVideoSizeChanged(VideoSize size) {
                    if (bgShowing) fitSurface(size.width, size.height, true);
                }

                @Override
                public void onPlayerError(PlaybackException error) {
                    // A video that can't be played: move on to another one.
                    if (++bgErrors > 10 || bgExo.getMediaItemCount() < 2) {
                        bgFailedFolder = store.get("bgFolder"); // stop retrying until the folder changes
                        releaseBackground();
                        updateBackground();
                        return;
                    }
                    bgExo.seekToNextMediaItem();
                    bgExo.prepare();
                    if (bgShowing) bgExo.play();
                }

                @Override
                public void onMediaItemTransition(MediaItem item, int reason) {
                    bgErrors = 0;
                }
            });
        }
        return bgExo;
    }

    private void releaseBackground() {
        if (bgExo != null) {
            try { bgExo.clearVideoSurfaceView(videoSurface); bgExo.release(); } catch (Exception ignored) { }
        }
        bgExo = null;
        bgLoadedFolder = null;
        bgHasVideos = false;
        bgShowing = false;
    }

    /** Loads the background playlist if the folder changed. */
    private void loadBackgroundIfNeeded() {
        String folder = store.get("bgFolder");
        if (folder.equals(bgLoadedFolder)) return;
        bgLoadedFolder = folder;
        if (folder.equals(bgFailedFolder)) { bgHasVideos = false; return; }
        List<File> vids = Library.backgroundVideos(folder);
        bgHasVideos = !vids.isEmpty();
        if (!bgHasVideos) return;
        ExoPlayer p = bgPlayer();
        List<MediaItem> items = new java.util.ArrayList<>();
        for (File f : vids) items.add(MediaItem.fromUri(Uri.fromFile(f)));
        p.setMediaItems(items);
        p.prepare();
    }

    /** Shows the background video whenever no video song is on screen (idle, intro, CDG and MIDI songs). */
    private void updateBackground() {
        boolean videoSongOnScreen = mode == Mode.VIDEO || mode == Mode.YTNATIVE || mode == Mode.YOUTUBE;
        if (!store.backgroundOn()) {
            releaseBackground();
        } else {
            loadBackgroundIfNeeded();
        }
        boolean show = store.backgroundOn() && bgHasVideos && !videoSongOnScreen;
        if (show && !bgShowing) {
            if (exo != null) exo.clearVideoSurfaceView(videoSurface);
            ExoPlayer p = bgPlayer();
            p.setVideoSurfaceView(videoSurface);
            VideoSize vs = p.getVideoSize();
            fitSurface(vs.width, vs.height, true);
            p.play();
        } else if (!show && bgShowing && bgExo != null) {
            bgExo.pause();
            bgExo.clearVideoSurfaceView(videoSurface);
        }
        if (show && bgExo != null && !bgExo.isPlaying() && !paused) bgExo.play();
        bgShowing = show;
        // Let the video show through the idle and "get ready" screens.
        if (splashBg != null) splashBg.setAlpha(show ? 150 : 255);
        introText.setBackgroundColor(show ? Color.argb(150, 30, 10, 60) : Color.rgb(30, 10, 60));
    }

    /** For CDG/MIDI songs: is the background video showing? */
    private boolean startBackground() {
        updateBackground();
        return bgShowing;
    }

    /** Hands the screen to a video song. */
    private void giveSurfaceToSong() {
        if (bgExo != null && bgShowing) {
            bgExo.pause();
            bgExo.clearVideoSurfaceView(videoSurface);
        }
        bgShowing = false;
        exo().setVideoSurfaceView(videoSurface);
    }

    private void playVideo(Song s, int token) {
        mode = Mode.VIDEO;
        giveSurfaceToSong();
        ExoPlayer p = exo();
        exoUse = ExoUse.SONG;
        exoToken = token;
        p.setRepeatMode(Player.REPEAT_MODE_OFF);
        p.setVolume(1f);
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(new File(s.path))));
        applySongParams();
        p.prepare();
        p.play();
        hideAllLayers();
        mode = Mode.VIDEO;
        showBanner(nowAndNextText(), 8000);
    }

    private Song ytSong;

    /** YouTube: play the video stream directly in the app; the YouTube web player is the backup. */
    private volatile String lastYtError = "";
    private final List<Runnable> ytAttempts = new java.util.ArrayList<>();
    private int ytAttempt = 0;
    private String ytAttemptName = "";

    private void playYouTube(Song s, int token) {
        ytSong = s;
        mode = Mode.LOADING;
        hideAllLayers();
        introText.setText("Loading from YouTube…\n\n" + s.title);
        introText.setVisibility(View.VISIBLE);
        worker.execute(() -> {
            try {
                YtStreams.Result r = YtStreams.resolve(s.id);
                ui.post(() -> startYtNative(s, r, token));
            } catch (Throwable ex) {
                lastYtError = "Couldn't read the video from YouTube: " + ex;
                ui.post(() -> { if (token == playToken) playYouTubeEmbed(s, token); });
            }
        });
    }

    /** Tries several ways to play the streams; if all fail, the YouTube web player is used. */
    private void startYtNative(Song s, YtStreams.Result r, int token) {
        if (token != playToken) return;
        ytAttempts.clear();
        ytAttempt = 0;
        DataSource.Factory chunked = ChunkedHttpDataSource::new;
        if (r.videoUrl != null && r.audioUrl != null) {
            ytAttempts.add(() -> startYtSource("HD (pieces)", merged(chunked, r), r, token));
            ytAttempts.add(() -> startYtSource("HD (direct)", merged(plain(r.videoUrl), r), r, token));
        }
        if (r.muxedUrl != null) {
            ytAttempts.add(() -> startYtSource("SD (pieces)",
                    new ProgressiveMediaSource.Factory(chunked).createMediaSource(MediaItem.fromUri(r.muxedUrl)), r, token));
            ytAttempts.add(() -> startYtSource("SD (direct)",
                    new ProgressiveMediaSource.Factory(plain(r.muxedUrl)).createMediaSource(MediaItem.fromUri(r.muxedUrl)), r, token));
        }
        if (r.hlsUrl != null) {
            ytAttempts.add(() -> startYtSource("HLS",
                    new HlsMediaSource.Factory(plain(r.hlsUrl)).createMediaSource(MediaItem.fromUri(r.hlsUrl)), r, token));
        }
        nextYtAttempt(token);
    }

    private MediaSource merged(DataSource.Factory f, YtStreams.Result r) {
        ProgressiveMediaSource.Factory pf = new ProgressiveMediaSource.Factory(f);
        return new MergingMediaSource(pf.createMediaSource(MediaItem.fromUri(r.videoUrl)),
                pf.createMediaSource(MediaItem.fromUri(r.audioUrl)));
    }

    private DataSource.Factory plain(String url) {
        return new DefaultHttpDataSource.Factory()
                .setUserAgent(YtStreams.userAgentFor(url))
                .setAllowCrossProtocolRedirects(true);
    }

    private void nextYtAttempt(int token) {
        if (token != playToken) return;
        if (ytAttempt >= ytAttempts.size()) {
            if (ytSong != null) playYouTubeEmbed(ytSong, token);
            return;
        }
        ytAttempts.get(ytAttempt++).run();
    }

    private void startYtSource(String name, MediaSource src, YtStreams.Result r, int token) {
        if (token != playToken) return;
        try {
            ytAttemptName = name;
            mode = Mode.YTNATIVE;
            giveSurfaceToSong();
            ExoPlayer p = exo();
            exoUse = ExoUse.SONG;
            exoToken = token;
            p.setRepeatMode(Player.REPEAT_MODE_OFF);
            p.setVolume(1f);
            p.setMediaSource(src);
            applySongParams();
            p.prepare();
            p.play();
            final int attempt = ytAttempt;
            // Not started after 20 seconds: try the next way.
            ui.postDelayed(() -> {
                if (token == playToken && mode == Mode.YTNATIVE && ytAttempt == attempt && exo != null
                        && exo.getPlaybackState() != Player.STATE_READY && exo.getPlaybackState() != Player.STATE_ENDED) {
                    lastYtError = name + ": timed out";
                    stopExo();
                    nextYtAttempt(token);
                }
            }, 20000);
            exo.addListener(new Player.Listener() {
                @Override
                public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_READY && token == playToken && mode == Mode.YTNATIVE) {
                        introText.setVisibility(View.GONE);
                        lastYtError = "";
                        showBanner(nowAndNextText() + (r.quality.isEmpty() ? "" : "   [" + r.quality + "]"), 8000);
                        exo.removeListener(this);
                    }
                }
            });
        } catch (Exception ex) {
            lastYtError = name + ": " + ex;
            nextYtAttempt(token);
        }
    }

    private void playYouTubeEmbed(Song s, int token) {
        if (token != playToken) return;
        stopExo();
        hideAllLayers();
        webView.setVisibility(View.VISIBLE);
        mode = Mode.YOUTUBE;
        updateBackground();
        ytToken = token;
        ytSong = s;
        String html = readAsset("web/ytplayer.html").replace("__VIDEO_ID__", s.id);
        // YouTube wants embedded players in apps to identify the app (fixes errors 152/153).
        webView.loadDataWithBaseURL("https://com.diykaraoke.tv/", html, "text/html", "utf-8", null);
        showBanner(nowAndNextText(), 8000);
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private volatile int ytToken = -1;

    private class YtBridge {
        @JavascriptInterface
        public void ended() {
            ui.post(() -> { if (mode == Mode.YOUTUBE && ytToken == playToken) songFinished(playToken); });
        }

        @JavascriptInterface
        public void error(int code) {
            ui.post(() -> {
                if (mode != Mode.YOUTUBE || ytToken != playToken) return;
                String why = lastYtError.isEmpty() ? "" : "\nIn-app player: " + lastYtError;
                failAndSkip(playToken, (code == -1 ? "Can't reach YouTube — check the internet — skipping"
                        : "This YouTube video can't be played (error " + code + ") — skipping") + why);
            });
        }

        @JavascriptInterface
        public void state(int s) {
            ui.post(() -> { if (mode == Mode.YOUTUBE) paused = (s == 2); });
        }
    }

    private long audioPosition() {
        if (sfPlayer != null) return sfPlayer.positionMs();
        if (mode == Mode.CDG && exo != null && exoUse == ExoUse.SONG) {
            try { return exo.getCurrentPosition(); } catch (Exception e) { return -1; }
        }
        MediaPlayer mp = player;
        if (mp == null) return -1;
        try { return mp.getCurrentPosition(); } catch (Exception e) { return -1; }
    }

    private void stopPlayback() {
        cdgView.stop();
        lyricsView.stop();
        if (sfPlayer != null) { sfPlayer.release(); sfPlayer = null; }
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) { }
            try { player.release(); } catch (Exception ignored) { }
        }
        player = null;
        stopExo();
        if (mode == Mode.YOUTUBE) webView.loadUrl("about:blank");
        ytToken = -1;
        paused = false;
    }

    // ---------------------------------------------------------------- Controller (called from server threads)

    @Override
    public void skip() { ui.post(this::skipNow); }

    @Override
    public void togglePause() { ui.post(this::togglePauseNow); }

    @Override
    public void restart() {
        ui.post(() -> {
            if (mode == Mode.YOUTUBE) webView.evaluateJavascript("restart()", null);
            else if (sfPlayer != null) sfPlayer.seek(0);
            else if (exoSong()) exo.seekTo(0);
            else if (player != null) { try { player.seekTo(0); } catch (Exception ignored) { } }
        });
    }

    /** Applies the current key and tempo to whatever is playing. */
    private boolean applySongParams() {
        float pitch = (float) Math.pow(2, semitones / 12.0);
        try {
            if (sfPlayer != null) {
                sfPlayer.setTranspose(semitones);
                sfPlayer.setTempo(tempo);
                return true;
            }
            if (exo != null && exoUse == ExoUse.SONG) {
                exo.setPlaybackParameters(new PlaybackParameters(tempo, pitch));
                return true;
            }
            if (player != null && Build.VERSION.SDK_INT >= 23) {
                boolean wasPaused = paused;
                PlaybackParams pp = player.getPlaybackParams();
                pp.setSpeed(tempo);
                pp.setPitch(pitch);
                player.setPlaybackParams(pp);
                if (wasPaused) player.pause();
                return true;
            }
        } catch (Exception ignored) { }
        return false;
    }

    private boolean songAdjustable() {
        if (mode == Mode.YOUTUBE) { showToast("Key, tempo and voice removal need the in-app YouTube player — not available for this video"); return false; }
        if (exoSong() || ((mode == Mode.MIDI) && (player != null || sfPlayer != null))) return true;
        return false;
    }

    @Override
    public void changeKey(int delta) {
        ui.post(() -> {
            if (!songAdjustable()) return;
            int old = semitones;
            semitones = Math.max(-6, Math.min(6, delta == 0 ? 0 : semitones + delta));
            if (applySongParams()) showBanner("Key: " + (semitones > 0 ? "+" : "") + semitones, 2500);
            else { semitones = old; showToast("Key change isn't supported for this song"); }
        });
    }

    @Override
    public void changeTempo(int deltaPercent) {
        ui.post(() -> {
            if (!songAdjustable()) return;
            float old = tempo;
            int pct = Math.round(tempo * 100) + deltaPercent;
            if (deltaPercent == 0) pct = 100;
            tempo = Math.max(50, Math.min(150, pct)) / 100f;
            if (applySongParams()) showBanner("Tempo: " + Math.round(tempo * 100) + "%", 2500);
            else { tempo = old; showToast("Tempo change isn't supported for this song"); }
        });
    }

    @Override
    public void toggleVocal() {
        ui.post(() -> {
            if (!songAdjustable()) return;
            if (!exoSong()) { showToast("Voice removal isn't available for MIDI songs"); return; }
            vocalRemover.setEnabled(!vocalRemover.isEnabled());
            if (vocalRemover.isEnabled() && !vocalRemover.isStereo()) {
                showToast("This song is mono — the voice can't be removed");
            }
            showBanner(vocalRemover.isEnabled() ? "🎤 Voice removed (karaoke mode)" : "🎤 Voice restored", 3000);
        });
    }

    @Override
    public JSONObject playerState() {
        JSONObject o = new JSONObject();
        try {
            o.put("mode", mode.name());
            o.put("paused", paused);
            o.put("key", semitones);
            o.put("tempo", Math.round(tempo * 100));
            o.put("vocal", vocalRemover.isEnabled());
            o.put("ytError", lastYtError);
            o.put("url", serverUrl);
        } catch (Exception ignored) { }
        return o;
    }

    private void skipNow() {
        if (mode == Mode.IDLE) {
            if (queue.size() > 0) startNext();
            return;
        }
        playToken++;
        stopPlayback();
        queue.clearCurrent();
        startNext();
    }

    private void togglePauseNow() {
        switch (mode) {
            case MIDI:
                if (sfPlayer != null) { sfPlayer.setPaused(!paused); paused = !paused; break; }
                if (player == null) return;
                if (paused) player.start(); else player.pause();
                paused = !paused;
                break;
            case CDG:
            case VIDEO:
            case YTNATIVE:
                if (exo == null) return;
                exo.setPlayWhenReady(paused);
                paused = !paused;
                break;
            case YOUTUBE:
                webView.evaluateJavascript("togglePause()", null);
                paused = !paused;
                break;
            default:
                return;
        }
        if (paused) showBanner("⏸  Paused — press OK to continue", 600000);
        else banner.setVisibility(View.GONE);
    }

    // ---------------------------------------------------------------- remote control

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (browser != null && browser.getVisibility() == View.VISIBLE) {
            int k = event.getKeyCode();
            if (k == KeyEvent.KEYCODE_BACK) {
                if (event.getAction() == KeyEvent.ACTION_UP) browser.onBack();
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) { togglePauseNow(); return true; }
                if (k == KeyEvent.KEYCODE_MEDIA_NEXT || k == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) { skipNow(); return true; }
            }
            return super.dispatchKeyEvent(event);
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event);
        boolean playing = mode != Mode.IDLE;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (playing) togglePauseNow();
                else openBrowser();
                return true;
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (playing) skipNow();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (!playing) return true;
                long now = System.currentTimeMillis();
                if (now - lastSkipPress < 2500) {
                    lastSkipPress = 0;
                    skipNow();
                } else {
                    lastSkipPress = now;
                    showBanner("Press → again to skip this song", 2500);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (playing) showSongControls();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (playing) showBanner(nowAndNextText(), 8000);
                else rescan();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_MENU:
                openBrowser();
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (playing) {
                    long t = System.currentTimeMillis();
                    if (t - lastSkipPress < 2500) {
                        lastSkipPress = 0;
                        skipNow();
                    } else {
                        lastSkipPress = t;
                        showBanner("Press BACK again to stop this song", 2500);
                    }
                    return true;
                }
                return super.dispatchKeyEvent(event);
            default:
                return super.dispatchKeyEvent(event);
        }
    }

    /** Remote ← button: key, tempo and voice controls. Reopens after each choice so you can press several times. */
    private void showSongControls() {
        if (mode == Mode.MIDI) {
            String cur = store.get("soundfont");
            String[] items = {
                    "♯  Key up   (now " + (semitones > 0 ? "+" : "") + semitones + ")",
                    "♭  Key down",
                    "⏩  Tempo faster   (now " + Math.round(tempo * 100) + "%)",
                    "⏪  Tempo slower",
                    "🎹  MIDI sound: " + (cur.isEmpty() ? "Android built-in" : new File(cur).getName()),
                    "↺  Reset key and tempo",
                    "Close"};
            new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Song controls")
                    .setItems(items, (d, which) -> {
                        switch (which) {
                            case 0: changeKey(1); break;
                            case 1: changeKey(-1); break;
                            case 2: changeTempo(5); break;
                            case 3: changeTempo(-5); break;
                            case 4: showMidiSoundPicker(); return;
                            case 5: changeKey(0); changeTempo(0); break;
                            default: return;
                        }
                        ui.postDelayed(this::showSongControls, 300);
                    })
                    .show();
            return;
        }
        String[] items = {
                "♯  Key up   (now " + (semitones > 0 ? "+" : "") + semitones + ")",
                "♭  Key down",
                "⏩  Tempo faster   (now " + Math.round(tempo * 100) + "%)",
                "⏪  Tempo slower",
                vocalRemover.isEnabled() ? "🎤  Restore the voice" : "🎤  Remove the voice (karaoke mode)",
                "↺  Reset key and tempo",
                "Close"};
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Song controls")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: changeKey(1); break;
                        case 1: changeKey(-1); break;
                        case 2: changeTempo(5); break;
                        case 3: changeTempo(-5); break;
                        case 4: toggleVocal(); break;
                        case 5: changeKey(0); changeTempo(0); break;
                        default: return;
                    }
                    ui.postDelayed(this::showSongControls, 300);
                })
                .show();
    }

    /** Pick the MIDI sound; a playing MIDI song switches right away so you can compare. */
    private void showMidiSoundPicker() {
        List<File> fonts = library.soundFonts();
        String cur = store.get("soundfont");
        String[] items = new String[fonts.size() + 1];
        int checked = 0;
        items[0] = "Android built-in";
        for (int i = 0; i < fonts.size(); i++) {
            File f = fonts.get(i);
            items[i + 1] = f.getName() + "  (" + Math.round(f.length() / 1048576.0) + " MB)";
            if (f.getPath().equals(cur)) checked = i + 1;
        }
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(fonts.isEmpty() ? "MIDI sound — no .sf2 files found in your song folders" : "MIDI sound")
                .setSingleChoiceItems(items, checked, (d, which) -> {
                    store.put("soundfont", which == 0 ? "" : fonts.get(which - 1).getPath());
                    d.dismiss();
                    switchMidiSoundIfNeeded();
                })
                .setNegativeButton("Close", null)
                .show();
    }

    // ---------------------------------------------------------------- TV browser host

    private void openBrowser() {
        browser.open();
    }

    @Override
    public void closeBrowser() {
        browser.setVisibility(View.GONE);
        refreshSplash();
    }

    @Override
    public void addToQueue(Song s, String singer, boolean playNext) {
        QueueManager.Entry e = queue.add(s, singer);
        if (playNext) queue.move(e.key, -100);
        showToast("Added: " + s.title + (playNext ? "  (next)" : "  (#" + queue.size() + " in queue)"));
    }

    @Override
    public void rescanLibrary() {
        rescan();
    }

    @Override
    public void settingsChanged() {
        ui.post(() -> {
            serverUrl = "";
            refreshSplash();
            bgLoadedFolder = null; // reload background videos if the folder changed
            bgFailedFolder = null;
            switchMidiSoundIfNeeded();
            if (bgShowing && bgExo != null) { bgExo.pause(); bgExo.clearVideoSurfaceView(videoSurface); bgShowing = false; }
            updateBackground();
        });
    }

    // ---------------------------------------------------------------- helpers

    private File[] extractZip(File zip) throws Exception {
        File dir = new File(getCacheDir(), "zip");
        if (dir.exists()) {
            File[] old = dir.listFiles();
            if (old != null) for (File f : old) f.delete();
        }
        dir.mkdirs();
        File audio = null, cdg = null;
        try (ZipInputStream zis = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String name = new File(entry.getName()).getName();
                String lower = name.toLowerCase(Locale.ROOT);
                File out = null;
                if (lower.endsWith(".cdg")) out = cdg = new File(dir, "song.cdg");
                else if (lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".ogg") || lower.endsWith(".wav"))
                    out = audio = new File(dir, "song" + lower.substring(lower.lastIndexOf('.')));
                if (out == null) continue;
                try (OutputStream os = new FileOutputStream(out)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = zis.read(buf)) > 0) os.write(buf, 0, n);
                }
            }
        }
        if (audio == null || cdg == null) throw new Exception("zip doesn't contain both an mp3 and a cdg");
        return new File[]{audio, cdg};
    }

    private static byte[] readAll(File f) throws Exception {
        long len = f.length();
        if (len > 200L * 1024 * 1024) throw new Exception("file too large");
        byte[] buf = new byte[(int) len];
        try (InputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
        }
        return buf;
    }

    private static String localIp() {
        try {
            String fallback = null;
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        String ip = a.getHostAddress();
                        String n = ni.getName();
                        if (n.startsWith("eth") || n.startsWith("wlan")) return ip;
                        if (fallback == null) fallback = ip;
                    }
                }
            }
            return fallback;
        } catch (Exception e) {
            return null;
        }
    }

    private static Bitmap qr(String text, int size) {
        try {
            BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size);
            int w = m.getWidth(), h = m.getHeight();
            int[] px = new int[w * h];
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    px[y * w + x] = m.get(x, y) ? Color.BLACK : Color.WHITE;
            return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
        } catch (Exception e) {
            return null;
        }
    }
}
