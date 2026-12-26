package com.diykaraoke.tv;

import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.Map;

/** Finds the direct video/audio stream addresses of a YouTube video (via NewPipe Extractor). */
public class YtStreams {

    public static class Result {
        public String videoUrl;   // video-only stream (needs audioUrl)
        public String audioUrl;
        public String muxedUrl;   // video+audio in one stream
        public String hlsUrl;
        public String quality = "";
    }

    private static boolean initialized;

    private static synchronized void init() {
        if (initialized) return;
        NewPipe.init(new SimpleDownloader());
        initialized = true;
    }

    public static Result resolve(String videoId) throws Exception {
        init();
        StreamInfo info = StreamInfo.getInfo("https://www.youtube.com/watch?v=" + videoId);
        Result r = new Result();

        VideoStream bestVideo = null;
        int bestRes = 0;
        for (VideoStream v : info.getVideoOnlyStreams()) {
            if (v.getDeliveryMethod() != DeliveryMethod.PROGRESSIVE_HTTP || !v.isUrl()) continue;
            int res = height(v.getResolution());
            if (res > 1080) continue;
            boolean mp4 = v.getFormat() == MediaFormat.MPEG_4;
            if (res > bestRes || (res == bestRes && mp4)) {
                bestRes = res;
                bestVideo = v;
            }
        }
        AudioStream bestAudio = null;
        int bestRate = -1;
        for (AudioStream a : info.getAudioStreams()) {
            if (a.getDeliveryMethod() != DeliveryMethod.PROGRESSIVE_HTTP || !a.isUrl()) continue;
            int rate = a.getAverageBitrate();
            boolean m4a = a.getFormat() == MediaFormat.M4A;
            int score = rate + (m4a ? 1 : 0);
            if (score > bestRate) {
                bestRate = score;
                bestAudio = a;
            }
        }
        if (bestVideo != null && bestAudio != null) {
            r.videoUrl = bestVideo.getContent();
            r.audioUrl = bestAudio.getContent();
            r.quality = bestVideo.getResolution();
        }
        int bestMux = 0;
        for (VideoStream v : info.getVideoStreams()) {
            if (v.getDeliveryMethod() != DeliveryMethod.PROGRESSIVE_HTTP || !v.isUrl()) continue;
            int res = height(v.getResolution());
            if (res >= bestMux) {
                bestMux = res;
                r.muxedUrl = v.getContent();
                if (r.videoUrl == null) r.quality = v.getResolution();
            }
        }
        String hls = info.getHlsUrl();
        if (hls != null && !hls.isEmpty()) r.hlsUrl = hls;

        if (r.videoUrl == null && r.muxedUrl == null && r.hlsUrl == null) {
            throw new Exception("no playable stream found");
        }
        return r;
    }

    private static int height(String resolution) {
        if (resolution == null) return 0;
        StringBuilder sb = new StringBuilder();
        for (char c : resolution.toCharArray()) {
            if (Character.isDigit(c)) sb.append(c); else break;
        }
        try { return Integer.parseInt(sb.toString()); } catch (Exception e) { return 0; }
    }

    /** User-Agent to use for a stream address (YouTube checks it matches the client that asked). */
    public static String userAgentFor(String url) {
        String client = "";
        int i = url.indexOf("&c=");
        if (i < 0) i = url.indexOf("?c=");
        if (i >= 0) {
            int end = url.indexOf('&', i + 3);
            client = url.substring(i + 3, end < 0 ? url.length() : end).toUpperCase();
        }
        String helper = "org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper";
        if (client.startsWith("ANDROID")) {
            String ua = callHelper(helper, "getAndroidUserAgent");
            return ua != null ? ua : "com.google.android.youtube/19.28.35 (Linux; U; Android 12; US) gzip";
        }
        if (client.startsWith("IOS")) {
            String ua = callHelper(helper, "getIosUserAgent");
            return ua != null ? ua : "com.google.ios.youtube/19.28.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X; US)";
        }
        return YouTube.UA;
    }

    private static String callHelper(String cls, String method) {
        try {
            Class<?> c = Class.forName(cls);
            for (java.lang.reflect.Method m : c.getMethods()) {
                if (!m.getName().equals(method)) continue;
                Object[] args = new Object[m.getParameterTypes().length];
                Object r = m.invoke(null, args);
                if (r instanceof String) return (String) r;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /** Minimal HTTP client that NewPipe Extractor uses to talk to YouTube. */
    static class SimpleDownloader extends Downloader {
        @Override
        public Response execute(Request request) throws IOException, ReCaptchaException {
            HttpURLConnection c = (HttpURLConnection) new URL(request.url()).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setInstanceFollowRedirects(true);
            c.setRequestMethod(request.httpMethod());
            boolean hasUa = false;
            for (Map.Entry<String, List<String>> h : request.headers().entrySet()) {
                if (h.getKey().equalsIgnoreCase("User-Agent")) hasUa = true;
                for (String v : h.getValue()) c.addRequestProperty(h.getKey(), v);
            }
            if (!hasUa) c.setRequestProperty("User-Agent", YouTube.UA);
            byte[] data = request.dataToSend();
            if (data != null) {
                c.setDoOutput(true);
                try (OutputStream os = c.getOutputStream()) { os.write(data); }
            }
            int code = c.getResponseCode();
            if (code == 429) throw new ReCaptchaException("YouTube asked for a captcha (too many requests)", request.url());
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String body = null;
            if (in != null) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                in.close();
                body = bo.toString("UTF-8");
            }
            Map<String, List<String>> headers = new java.util.HashMap<>();
            for (Map.Entry<String, List<String>> h : c.getHeaderFields().entrySet()) {
                if (h.getKey() != null) headers.put(h.getKey(), h.getValue());
            }
            return new Response(code, c.getResponseMessage(), headers, body, c.getURL().toString());
        }
    }
}
