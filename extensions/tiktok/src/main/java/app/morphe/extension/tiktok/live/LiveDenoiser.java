/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.live;

/**
 * Background noise suppression for a mono 16-bit stream, applied in place. Each 20 ms block is
 * taken to the frequency domain, where the noise level of each band is tracked from its quietest
 * moments and the bands the voice does not rise above are turned down (a Wiener filter with a
 * decision directed SNR, which keeps the leftover noise from warbling). The output runs one
 * half block behind the input.
 */
// ponytail: statistical suppressor, steady noise (fans, hum, traffic) only; a neural model
// such as RNNoise for keyboards and barking, if this falls short.
final class LiveDenoiser {
    /** Leftover noise level per strength, as a gain: Standard about 14 dB down, Strong about 24 dB. */
    static final float STANDARD = 0.2f;
    static final float STRONG = 0.06f;

    // The minimum of a band's smoothed power sits below its mean, so the tracked floor is scaled up.
    private static final float MINIMUM_BIAS = 2f;
    private static final float SMOOTHING = 0.7f;
    private static final float PRIOR_WEIGHT = 0.98f;
    // How fast the tracked noise floor may climb when the noise gets louder, in dB per second.
    private static final double RISE_DB_PER_SECOND = 5;

    final int rate;
    final float floor;
    private final int size;
    private final int hop;
    private final float rise;
    private final float[] window;
    private final float[] frame;
    private final float[] overlap;
    private final float[] re;
    private final float[] im;
    private final float[] power;
    private final float[] noise;
    private final float[] snr;
    private final short[] pending;
    private final short[] ready;
    private int position;
    private boolean primed;

    LiveDenoiser(int rate, float floor) {
        this.rate = rate;
        this.floor = floor;
        int size = 256;
        while (size < rate / 50) size <<= 1;
        this.size = size;
        hop = size / 2;
        rise = (float) Math.pow(10, RISE_DB_PER_SECOND / 10 * hop / rate);
        window = new float[size];
        for (int i = 0; i < size; i++) {
            // A square root Hann window on both sides, so overlapped halves add back to the input.
            window[i] = (float) Math.sqrt(0.5 * (1 - Math.cos(2 * Math.PI * i / size)));
        }
        frame = new float[size];
        overlap = new float[hop];
        re = new float[size];
        im = new float[size];
        int bands = size / 2 + 1;
        power = new float[bands];
        noise = new float[bands];
        snr = new float[bands];
        pending = new short[hop];
        ready = new short[hop];
    }

    /** Takes one input sample and returns the output sample half a block behind it. */
    short next(short sample) {
        short out = ready[position];
        pending[position] = sample;
        if (++position == hop) {
            position = 0;
            process();
        }
        return out;
    }

    private void process() {
        System.arraycopy(frame, hop, frame, 0, hop);
        for (int i = 0; i < hop; i++) frame[hop + i] = pending[i];
        for (int i = 0; i < size; i++) {
            re[i] = frame[i] * window[i];
            im[i] = 0;
        }
        fft(re, im, false);
        int half = size / 2;
        for (int k = 0; k <= half; k++) {
            float p = re[k] * re[k] + im[k] * im[k];
            // The first block starts the tracking, so the floor never has to climb up from zero.
            power[k] = primed ? SMOOTHING * power[k] + (1 - SMOOTHING) * p : p;
            noise[k] = primed && power[k] >= noise[k] ? noise[k] * rise : power[k];
            float posterior = p / (MINIMUM_BIAS * noise[k] + 1e-3f);
            float prior = PRIOR_WEIGHT * snr[k] + (1 - PRIOR_WEIGHT) * Math.max(posterior - 1, 0);
            float gain = Math.max(prior / (1 + prior), floor);
            snr[k] = gain * gain * posterior;
            re[k] *= gain;
            im[k] *= gain;
            if (k > 0 && k < half) {
                re[size - k] *= gain;
                im[size - k] *= gain;
            }
        }
        primed = true;
        fft(re, im, true);
        for (int i = 0; i < hop; i++) {
            float value = overlap[i] + re[i] * window[i] / size;
            overlap[i] = re[i + hop] * window[i + hop] / size;
            ready[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(value)));
        }
    }

    /** In place radix 2 FFT; the inverse leaves the result scaled by the length. */
    static void fft(float[] re, float[] im, boolean inverse) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                float t = re[i]; re[i] = re[j]; re[j] = t;
                t = im[i]; im[i] = im[j]; im[j] = t;
            }
        }
        for (int length = 2; length <= n; length <<= 1) {
            double angle = 2 * Math.PI / length * (inverse ? 1 : -1);
            int half = length / 2;
            for (int k = 0; k < half; k++) {
                float wr = (float) Math.cos(angle * k);
                float wi = (float) Math.sin(angle * k);
                for (int i = k; i < n; i += length) {
                    int j = i + half;
                    float tr = re[j] * wr - im[j] * wi;
                    float ti = re[j] * wi + im[j] * wr;
                    re[j] = re[i] - tr;
                    im[j] = im[i] - ti;
                    re[i] += tr;
                    im[i] += ti;
                }
            }
        }
    }
}
