package com.diykaraoke.tv;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

/**
 * Plays MIDI songs through a SoundFont (.sf2) file, for fuller instrument sounds than
 * Android's built-in MIDI player. Key and tempo changes are exact (no audio stretching).
 */
public class SoundFontPlayer {
    static {
        System.loadLibrary("sfsynth");
    }

    private static native long nLoadFont(String path, int rate);
    private static native void nFreeFont(long font);
    private static native long nCreate(long font, byte[] midi, int rate);
    private static native void nDestroy(long player);
    private static native int nRender(long player, short[] out, int frames);
    private static native void nSeek(long player, double ms);
    private static native void nSetTranspose(long player, int semitones);
    private static native void nSetTempo(long player, double tempo);
    private static native double nPosition(long player);

    public static final int RATE = 44100;
    private static final int FRAMES = 1024;

    // The loaded SoundFont is kept between songs (loading takes a moment).
    private static long font = 0;
    private static String fontPath = null;

    /** Loads the SoundFont if it isn't loaded yet. Call from a background thread. */
    public static synchronized boolean ensureFont(String path) {
        if (path.equals(fontPath) && font != 0) return true;
        if (font != 0) { nFreeFont(font); font = 0; fontPath = null; }
        font = nLoadFont(path, RATE);
        if (font == 0) return false;
        fontPath = path;
        return true;
    }

    public interface Listener { void onEnded(); }

    private final Object lock = new Object();
    private long handle;
    private AudioTrack track;
    private Thread thread;
    private volatile boolean running;
    private volatile boolean paused;
    private volatile double tempo = 1.0;
    private long framesWritten = 0;
    private double msAtWrite = 0;

    /** Creates a player for one song. The SoundFont must already be loaded with ensureFont(). */
    public static SoundFontPlayer create(byte[] midi) {
        synchronized (SoundFontPlayer.class) {
            if (font == 0) return null;
            long h = nCreate(font, midi, RATE);
            if (h == 0) return null;
            SoundFontPlayer p = new SoundFontPlayer();
            p.handle = h;
            return p;
        }
    }

    public void start(Listener listener) {
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        track = new AudioTrack(AudioManager.STREAM_MUSIC, RATE, AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(min, FRAMES * 4 * 4), AudioTrack.MODE_STREAM);
        track.play();
        running = true;
        thread = new Thread(() -> {
            short[] buf = new short[FRAMES * 2];
            while (running) {
                if (paused) {
                    try { Thread.sleep(30); } catch (InterruptedException e) { break; }
                    continue;
                }
                int n;
                synchronized (lock) {
                    if (handle == 0) break;
                    n = nRender(handle, buf, FRAMES);
                    msAtWrite = nPosition(handle);
                }
                if (n <= 0) {
                    running = false;
                    if (listener != null) listener.onEnded();
                    break;
                }
                track.write(buf, 0, n * 2);
                framesWritten += n;
            }
        }, "soundfont-player");
        thread.start();
    }

    /** Song position in ms (original tempo), corrected for audio still waiting in the buffer. */
    public long positionMs() {
        AudioTrack t = track;
        if (t == null) return 0;
        long played;
        try { played = t.getPlaybackHeadPosition() & 0xFFFFFFFFL; } catch (Exception e) { played = framesWritten; }
        long buffered = Math.max(0, framesWritten - played);
        return (long) Math.max(0, msAtWrite - buffered * 1000.0 / RATE * tempo);
    }

    public void setPaused(boolean p) {
        paused = p;
        if (track == null) return;
        try { if (p) track.pause(); else track.play(); } catch (Exception ignored) { }
    }

    public boolean isPaused() { return paused; }

    public void setTranspose(int semitones) {
        synchronized (lock) { if (handle != 0) nSetTranspose(handle, semitones); }
    }

    public void setTempo(double t) {
        tempo = t;
        synchronized (lock) { if (handle != 0) nSetTempo(handle, t); }
    }

    public void seek(double ms) {
        synchronized (lock) {
            if (handle == 0) return;
            nSeek(handle, ms);
            msAtWrite = ms;
        }
        if (track != null) {
            try { track.pause(); track.flush(); framesWritten = 0; track.play(); if (paused) track.pause(); } catch (Exception ignored) { }
        }
    }

    public void release() {
        running = false;
        if (thread != null) {
            try { thread.join(500); } catch (InterruptedException ignored) { }
        }
        synchronized (lock) {
            if (handle != 0) { nDestroy(handle); handle = 0; }
        }
        if (track != null) {
            try { track.stop(); } catch (Exception ignored) { }
            track.release();
            track = null;
        }
    }
}
