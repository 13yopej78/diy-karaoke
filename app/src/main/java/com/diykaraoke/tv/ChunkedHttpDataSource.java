package com.diykaraoke.tv;

import android.net.Uri;

import androidx.media3.common.C;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSpec;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Reads a YouTube stream in ~8 MB pieces using the "range=" address parameter, the way
 * YouTube's own players do. Big single requests are often slowed down or refused.
 */
public class ChunkedHttpDataSource extends BaseDataSource {
    private static final long CHUNK = 8L * 1024 * 1024;

    private Uri uri;
    private DataSpec spec;
    private long position;
    private long end = -1;       // exclusive; -1 if unknown
    private long chunkEnd;
    private HttpURLConnection conn;
    private InputStream in;
    private boolean opened;

    public ChunkedHttpDataSource() {
        super(true);
    }

    @Override
    public long open(DataSpec dataSpec) throws IOException {
        spec = dataSpec;
        uri = dataSpec.uri;
        transferInitializing(dataSpec);
        position = dataSpec.position;
        long total = totalLength(uri.toString());
        if (dataSpec.length != C.LENGTH_UNSET) end = position + dataSpec.length;
        else end = total;
        openChunk();
        opened = true;
        transferStarted(dataSpec);
        return end >= 0 ? end - position : C.LENGTH_UNSET;
    }

    private static long totalLength(String url) {
        int i = url.indexOf("clen=");
        if (i < 0) return -1;
        int e = url.indexOf('&', i);
        try { return Long.parseLong(url.substring(i + 5, e < 0 ? url.length() : e)); } catch (Exception ex) { return -1; }
    }

    private void openChunk() throws IOException {
        closeConnection();
        long last = position + CHUNK - 1;
        if (end >= 0) last = Math.min(last, end - 1);
        String base = uri.toString();
        String url = base + (base.contains("?") ? "&" : "?") + "range=" + position + "-" + last;
        conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("User-Agent", YtStreams.userAgentFor(base));
        conn.setRequestProperty("Accept", "*/*");
        conn.setRequestProperty("Origin", "https://www.youtube.com");
        conn.setRequestProperty("Referer", "https://www.youtube.com/");
        int code = conn.getResponseCode();
        if (code != 200 && code != 206) {
            closeConnection();
            throw new IOException("YouTube stream refused (HTTP " + code + ")");
        }
        long len = conn.getContentLengthLong();
        if (end < 0 && len >= 0 && len < (last - position + 1)) end = position + len; // reached the end
        chunkEnd = len >= 0 ? position + len : last + 1;
        in = conn.getInputStream();
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) return 0;
        if (end >= 0 && position >= end) return C.RESULT_END_OF_INPUT;
        if (position >= chunkEnd) openChunk();
        int want = (int) Math.min(length, chunkEnd - position);
        int n = in.read(buffer, offset, want);
        if (n < 0) {
            if (end < 0 || position >= end) return C.RESULT_END_OF_INPUT;
            openChunk(); // connection dropped early: continue where we stopped
            n = in.read(buffer, offset, (int) Math.min(length, chunkEnd - position));
            if (n < 0) return C.RESULT_END_OF_INPUT;
        }
        position += n;
        bytesTransferred(n);
        return n;
    }

    @Override
    public Uri getUri() {
        return uri;
    }

    private void closeConnection() {
        try { if (in != null) in.close(); } catch (IOException ignored) { }
        if (conn != null) conn.disconnect();
        in = null;
        conn = null;
    }

    @Override
    public void close() {
        closeConnection();
        if (opened) {
            opened = false;
            transferEnded();
        }
    }
}
