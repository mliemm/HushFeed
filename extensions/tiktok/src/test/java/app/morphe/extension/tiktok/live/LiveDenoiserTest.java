/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.live;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Random;

public class LiveDenoiserTest {
    private static final int RATE = 16000;

    @Test public void theFftRoundTripsASignal() {
        Random random = new Random(1);
        float[] re = new float[512];
        float[] im = new float[512];
        float[] original = new float[512];
        for (int i = 0; i < re.length; i++) original[i] = re[i] = random.nextFloat() - 0.5f;
        LiveDenoiser.fft(re, im, false);
        LiveDenoiser.fft(re, im, true);
        for (int i = 0; i < re.length; i++) assertEquals(original[i], re[i] / re.length, 1e-4);
    }

    @Test public void steadyNoiseIsTurnedDownAndAToneComesThrough() {
        LiveDenoiser denoiser = new LiveDenoiser(RATE, LiveDenoiser.STANDARD);
        Random random = new Random(2);
        // Two seconds of noise, then a second of a 440 Hz tone over the same noise.
        short[] input = new short[RATE * 3];
        for (int i = 0; i < input.length; i++) {
            double tone = i >= RATE * 2 ? 8000 * Math.sin(2 * Math.PI * 440 * i / RATE) : 0;
            input[i] = (short) (random.nextGaussian() * 1000 + tone);
        }
        short[] output = new short[input.length];
        for (int i = 0; i < input.length; i++) output[i] = denoiser.next(input[i]);

        double noiseIn = rms(input, RATE, RATE * 2);
        double noiseOut = rms(output, RATE, RATE * 2);
        assertTrue("noise " + noiseIn + " -> " + noiseOut, noiseOut < noiseIn * 0.35);
        double toneIn = rms(input, RATE * 2 + RATE / 4, RATE * 3);
        double toneOut = rms(output, RATE * 2 + RATE / 4, RATE * 3);
        assertTrue("tone " + toneIn + " -> " + toneOut, toneOut > toneIn * 0.8);
    }

    @Test public void strongLeavesLessNoiseThanStandard() {
        assertTrue(noiseLeft(LiveDenoiser.STRONG) < noiseLeft(LiveDenoiser.STANDARD) * 0.8);
    }

    @Test public void silenceStaysSilent() {
        LiveDenoiser denoiser = new LiveDenoiser(48000, LiveDenoiser.STRONG);
        for (int i = 0; i < 48000; i++) assertEquals(0, denoiser.next((short) 0));
    }

    private static double noiseLeft(float floor) {
        LiveDenoiser denoiser = new LiveDenoiser(RATE, floor);
        Random random = new Random(3);
        short[] output = new short[RATE * 2];
        for (int i = 0; i < output.length; i++) output[i] = denoiser.next((short) (random.nextGaussian() * 1000));
        return rms(output, RATE, RATE * 2);
    }

    private static double rms(short[] samples, int from, int to) {
        double sum = 0;
        for (int i = from; i < to; i++) sum += (double) samples[i] * samples[i];
        return Math.sqrt(sum / (to - from));
    }
}
