package dev.haider.resona;

/** Frame-rate independent envelopes. All time values are seconds. */
public final class WaveMotion {
    private float bass, mid, treble, pulse, onset, phase, exposure;

    private static float follow(float value, float target, float attack, float release, float dt) {
        float speed = target > value ? attack : release;
        return value + (target - value) * (1f - (float)Math.exp(-dt * speed));
    }

    public void update(int levels, boolean playing, float dt, float sensitivity, float speed) {
        dt = Math.min(.1f, Math.max(0, dt));
        if (!playing) levels = 0;
        float previous = bass;
        bass = follow(bass, Math.min(1, (levels & 255) * sensitivity / 255f), 23, 6, dt);
        mid = follow(mid, Math.min(1, ((levels >> 8) & 255) * sensitivity / 255f), 17, 5, dt);
        treble = follow(treble, Math.min(1, ((levels >> 16) & 255) * sensitivity / 255f), 27, 8, dt);
        float rise = Math.max(0, bass - previous) / Math.max(.005f, dt);
        onset = follow(onset, Math.min(1, rise * .22f), 32, 6, dt);
        pulse = follow(pulse, Math.min(1, .68f * bass + .26f * mid + .66f * onset), 20, 5, dt);
        phase = (phase + dt * speed * (.68f + .62f * mid + .7f * pulse + onset)) % (float)(Math.PI * 20);
        exposure = follow(exposure, playing ? 1 : 0, 10, 11, dt);
        if (!playing && exposure < .01f) exposure = 0;
    }

    // One revolution every 16 seconds at normal speed. Never jump after a missed frame.
    public static float advanceDisc(float degrees, float dt, float speed) {
        return (degrees + 22.5f * Math.max(0, Math.min(dt, .1f)) * speed) % 360f;
    }

    public float amount() { return exposure; }
    public float pulse() { return pulse; }

    // Integer spatial frequencies keep the join around the rounded rectangle seamless.
    public float reach(float angle, int layer) {
        float offset = .72f * layer;
        double swell = Math.sin(3 * angle + phase + offset);
        double drift = Math.sin(5 * angle - phase * .7 - offset * 1.3);
        double ripple = Math.sin(9 * angle + phase * 1.6 + offset * 2);
        double wave = .38 + .21 * pulse + .19 * swell + (.10 + .09 * mid) * drift +
            (.015 + .08 * treble) * ripple + .06 * onset;
        return (float)Math.max(.045, Math.min(1, wave));
    }
}
