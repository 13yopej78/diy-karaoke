package com.diykaraoke.tv;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Reduces the lead vocal of a stereo song in real time.
 * Lead vocals are usually mixed in the centre (same in left and right), so the centre is removed
 * in the voice frequency range while bass and cymbals are kept.
 */
public class VocalRemover extends BaseAudioProcessor {

    private volatile boolean enabled;
    private int channels = 0;

    // Biquad filters on the centre (mid) signal: keep lows and highs only.
    private final Biquad lowPass = new Biquad();
    private final Biquad highPass = new Biquad();

    public void setEnabled(boolean on) { enabled = on; }

    public boolean isEnabled() { return enabled; }

    /** True when the current song is stereo (voice removal needs stereo). */
    public boolean isStereo() { return channels == 2; }

    @Override
    protected AudioFormat onConfigure(AudioFormat in) throws AudioProcessor.UnhandledAudioFormatException {
        if (in.encoding != C.ENCODING_PCM_16BIT) throw new AudioProcessor.UnhandledAudioFormatException(in);
        channels = in.channelCount;
        lowPass.lowPass(in.sampleRate, 180);
        highPass.highPass(in.sampleRate, 7500);
        return in; // same format out; we only change the samples
    }

    @Override
    public void queueInput(ByteBuffer input) {
        int remaining = input.remaining();
        if (remaining == 0) return;
        ByteBuffer out = replaceOutputBuffer(remaining);
        input.order(ByteOrder.nativeOrder());
        if (!enabled || channels != 2) {
            out.put(input);
        } else {
            while (input.remaining() >= 4) {
                float l = input.getShort() / 32768f;
                float r = input.getShort() / 32768f;
                float mid = (l + r) * 0.5f;
                float side = (l - r) * 0.5f;
                float keep = lowPass.process(mid) + highPass.process(mid);
                float nl = clamp(keep + side * 1.4f);
                float nr = clamp(keep - side * 1.4f);
                out.putShort((short) (nl * 32767f));
                out.putShort((short) (nr * 32767f));
            }
            if (input.hasRemaining()) out.put(input);
        }
        out.flip();
    }

    private static float clamp(float v) {
        return v > 1f ? 1f : (v < -1f ? -1f : v);
    }

    @Override
    protected void onFlush() {
        lowPass.reset();
        highPass.reset();
    }

    /** Standard 2nd-order (RBJ) filter. */
    private static class Biquad {
        float b0, b1, b2, a1, a2, z1, z2;

        void lowPass(int rate, double f) { set(rate, f, true); }

        void highPass(int rate, double f) { set(rate, f, false); }

        private void set(int rate, double f, boolean low) {
            if (rate <= 0) rate = 44100;
            double w = 2 * Math.PI * f / rate;
            double cos = Math.cos(w), alpha = Math.sin(w) / (2 * 0.7071);
            double a0 = 1 + alpha;
            if (low) {
                b0 = (float) ((1 - cos) / 2 / a0);
                b1 = (float) ((1 - cos) / a0);
                b2 = b0;
            } else {
                b0 = (float) ((1 + cos) / 2 / a0);
                b1 = (float) (-(1 + cos) / a0);
                b2 = b0;
            }
            a1 = (float) (-2 * cos / a0);
            a2 = (float) ((1 - alpha) / a0);
            reset();
        }

        void reset() { z1 = 0; z2 = 0; }

        float process(float x) {
            float y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }
    }
}
