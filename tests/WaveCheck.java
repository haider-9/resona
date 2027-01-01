import dev.haider.resona.OrganicAudio;
import dev.haider.resona.WaveMotion;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

class WaveCheck {
    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    static ByteBuffer tone(int hz, int rate, int channels) {
        ByteBuffer data = ByteBuffer.allocateDirect(rate / 5 * channels * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < rate / 5; i++) {
            short value = (short)(6000 * Math.sin(2 * Math.PI * i * hz / rate));
            for (int c = 0; c < channels; c++) data.putShort(value);
        }
        return data.flip().asReadOnlyBuffer();
    }

    static void band(int hz, int index, int rate, int channels) {
        OrganicAudio meter = new OrganicAudio();
        meter.configure(rate, channels);
        ByteBuffer input = tone(hz, rate, channels);
        int hash = input.hashCode();
        int length = input.remaining();
        meter.consume(input, 0, length, 0);
        meter.attach();
        meter.playhead(1_000_000);
        check(meter.read() == 0, "inactive meter analyzed samples");
        int split = length / 2;
        meter.consume(input, 0, split, 500_000);
        meter.consume(input, split, length, 600_000);
        check(input.position() == 0 && input.limit() == length && input.hashCode() == hash, "audio modified");
        meter.playhead(499_999);
        check(meter.read() == 0, "buffered sound published too early");
        meter.playhead(685_000);
        int levels = meter.read();
        int[] values = {levels & 255, (levels >> 8) & 255, (levels >> 16) & 255};
        for (int i = 0; i < values.length; i++) {
            if (index < 0) check(values[i] == 0, "silence");
            else if (i != index) check(values[index] > values[i], "wrong dominant band for " + hz);
        }
        meter.detach();
        check(meter.read() == 0, "levels visible after detach");
        meter.clear();
        meter.attach();
        check(meter.read() == 0, "stale levels after flush");
    }

    public static void main(String[] args) {
        for (int rate : new int[]{44100, 48000}) for (int channels : new int[]{1, 2}) {
            band(0, -1, rate, channels);
            band(55, 0, rate, channels);
            band(800, 1, rate, channels);
            band(9500, 2, rate, channels);
        }
        for (int fps : new int[] {15, 30, 60}) {
            WaveMotion motion = new WaveMotion();
            float dt = 1f / fps;
            for (int i = 0; i < fps; i++) motion.update(0, true, dt, 1, 1);
            float degrees = 0;
            for (int i = 0; i < fps * 8; i++) degrees = WaveMotion.advanceDisc(degrees, dt, 1);
            check(Math.abs(degrees - 180) < .1, "record rotation changed with frame rate");
            check(WaveMotion.advanceDisc(359, .1f, 1) < 2, "record wrap");
            check(WaveMotion.advanceDisc(0, 30, 1) <= 2.25f, "record jumped after suspension");
            check(WaveMotion.advanceDisc(90, 0, 1) == 90, "record pause");
            check(motion.amount() > .98 && motion.pulse() == 0, "idle motion");
            float idle = motion.reach(0, 0);
            for (int i = 0; i < fps / 4; i++) motion.update(255, true, dt, 1, 1);
            check(motion.pulse() > .55 && motion.reach(0, 0) != idle, "bass pulse");
            for (int i = 0; i < 300; i++) {
                motion.update(i * 123459, true, dt, 2, 2);
                for (int layer = 0; layer < 3; layer++) {
                    check(Math.abs(motion.reach(0, layer) - motion.reach((float)(2*Math.PI), layer)) < .0001,
                        "broken seam");
                    for (int k = 0; k < 96; k++) {
                        float value = motion.reach(k * 6.2831853f / 96, layer);
                        check(value >= 0 && value <= 1, "out-of-bounds displacement");
                    }
                }
            }
            for (int i = 0; i < fps; i++) motion.update(0xffffff, false, dt, 1, 1);
            check(motion.amount() == 0, "animation did not settle");
        }
        System.out.println("Passed audio bands, sample integrity, timing, visibility, contour and pause tests");
    }
}
