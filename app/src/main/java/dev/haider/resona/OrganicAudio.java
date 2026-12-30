package dev.haider.resona;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One writer on ExoPlayer's playback thread. The UI reads a single packed value,
 * never the audio buffer. Only the audible window is published, since Media3
 * can feed the sink hundreds of milliseconds ahead of the speakers.
 */
public final class OrganicAudio {
    public static final OrganicAudio INSTANCE = new OrganicAudio();
    private final AtomicInteger viewers = new AtomicInteger();
    private volatile int levels;
    private final long[] times = new long[128];
    private final int[] samples = new int[times.length];
    private int head, count, rate, channels, frames, window;
    private float bassAlpha, midAlpha;
    private float low, body, bassPower, midPower, highPower;
    private long windowStart;
    private boolean active;

    public void attach() { viewers.incrementAndGet(); }
    public void detach() { viewers.decrementAndGet(); }
    public int read() { return viewers.get() > 0 ? levels : 0; }

    public void configure(int sampleRate, int channelCount) {
        clear();
        rate = sampleRate;
        channels = channelCount;
        if (rate <= 0) return;
        window = Math.max(1, rate / 50);
        bassAlpha = (float) (1 - Math.exp(-2 * Math.PI * 170 / rate));
        midAlpha = (float) (1 - Math.exp(-2 * Math.PI * 2600 / rate));
    }

    public void clear() {
        levels = head = count = frames = 0;
        low = body = bassPower = midPower = highPower = 0;
        active = false;
    }

    // Absolute reads leave position, limit, byte order and sample values intact.
    public void consume(ByteBuffer pcm, int start, int end, long timeUs) {
        if (viewers.get() == 0 || rate <= 0 || channels < 1 || channels > 2) {
            if (active) clear();
            return;
        }
        active = true;
        int step = 2 * channels;
        for (int i = start; i <= end - step; i += step) {
            if (frames == 0) windowStart = timeUs + (i - start) / step * 1000000L / rate;
            int left = (pcm.get(i) & 255) | (pcm.get(i + 1) << 8);
            float value = left / 32768f;
            if (channels == 2) {
                int right = (pcm.get(i + 2) & 255) | (pcm.get(i + 3) << 8);
                value = (left + right) / 65536f;
            }
            low += (value - low) * bassAlpha;
            body += (value - body) * midAlpha;
            float mid = body - low;
            float high = value - body;
            bassPower += low * low;
            midPower += mid * mid;
            highPower += high * high;
            if (++frames == window) {
                int bands = scale(bassPower, 6) | (scale(midPower, 7) << 8) | (scale(highPower, 13) << 16);
                if (count == times.length) pop();
                int tail = (head + count) % times.length;
                times[tail] = windowStart;
                samples[tail] = bands;
                count++;
                frames = 0;
                bassPower = midPower = highPower = 0;
            }
        }
    }

    private int scale(float power, float gain) {
        double rms = Math.sqrt(power / window);
        return (int) (255 * (1 - Math.exp(-gain * Math.max(0, rms - .001))));
    }

    private void pop() {
        head = (head + 1) % times.length;
        count--;
    }

    public void playhead(long positionUs) {
        if (!active || positionUs == Long.MIN_VALUE) return;
        while (count > 0 && times[head] <= positionUs) {
            levels = samples[head];
            pop();
        }
    }
}
