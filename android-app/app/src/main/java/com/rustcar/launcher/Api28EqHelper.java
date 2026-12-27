package com.rustcar.launcher;

import android.annotation.TargetApi;
import android.media.audiofx.DynamicsProcessing;

/**
 * True 13-band Graphic EQ engine for Android 9+ (API 28+) using DynamicsProcessing Post-EQ.
 * Isolated in its own class so Android 7.1-8.1 (API 25-27) ART never resolves API 28 symbols.
 *
 * Exact 13 target center frequencies:
 *   50Hz, 80Hz, 125Hz, 200Hz, 315Hz, 630Hz, 1kHz, 1.6kHz, 2.5kHz, 4kHz, 6.3kHz, 10kHz, 16kHz
 * Upper cutoff frequencies are placed at the geometric midpoints between adjacent centers.
 */
@TargetApi(28)
final class Api28EqHelper {

    static final int BAND_COUNT = 13;

    private static final float[] CUTOFFS_HZ = {
            63f, 100f, 158f, 251f, 445f, 794f, 1265f,
            2000f, 3162f, 5020f, 7937f, 12649f, 20000f
    };

    private final DynamicsProcessing dp;
    private final DynamicsProcessing.Eq postEq;

    private Api28EqHelper(DynamicsProcessing dp, DynamicsProcessing.Eq postEq) {
        this.dp = dp;
        this.postEq = postEq;
    }

    static Api28EqHelper tryCreate() {
        try {
            DynamicsProcessing.Config.Builder builder = new DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                    1,
                    false, 0,
                    false, 0,
                    true, BAND_COUNT,
                    true);

            DynamicsProcessing.Eq postEq = new DynamicsProcessing.Eq(true, true, BAND_COUNT);
            for (int i = 0; i < BAND_COUNT; i++) {
                DynamicsProcessing.EqBand band = postEq.getBand(i);
                band.setEnabled(true);
                band.setCutoffFrequency(CUTOFFS_HZ[i]);
                band.setGain(0f);
            }
            builder.setPostEqAllChannelsTo(postEq);

            // Gentle soft limiter prevents digital clipping when boosting bass/treble up to +12dB
            DynamicsProcessing.Limiter limiter = new DynamicsProcessing.Limiter(
                    true, true, 0, 1.0f, 60.0f, 10.0f, -0.5f, 0.0f);
            builder.setLimiterAllChannelsTo(limiter);

            DynamicsProcessing dp = new DynamicsProcessing(0, 0, builder.build());
            dp.setEnabled(true);
            return new Api28EqHelper(dp, postEq);
        } catch (Throwable ignored) {
            return null;
        }
    }

    void applyGainsDb(float[] gainsDb) {
        if (dp == null || postEq == null || gainsDb == null || gainsDb.length < BAND_COUNT) return;
        try {
            for (int i = 0; i < BAND_COUNT; i++) {
                float db = Math.max(-12f, Math.min(12f, gainsDb[i]));
                postEq.getBand(i).setGain(db);
            }
            dp.setPostEqAllChannelsTo(postEq);
        } catch (Throwable ignored) {}
    }

    /**
     * Applies clip-safe Over-Volume input gain (0..+12 dB) ahead of the built-in -0.5 dB 10:1 soft limiter.
     */
    boolean setInputGainDb(float gainDb) {
        if (dp == null) return false;
        try {
            float clamped = Math.max(0f, Math.min(12f, gainDb));
            dp.setInputGainAllChannelsTo(clamped);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    void release() {
        try {
            if (dp != null) dp.release();
        } catch (Throwable ignored) {}
    }
}
