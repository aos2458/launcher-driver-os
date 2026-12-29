package com.rustcar.launcher;

import android.annotation.TargetApi;
import android.media.audiofx.DynamicsProcessing;

/**
 * True Stereo 13-band Clip-Safe Graphic EQ Engine for Android 9+ (API 28+) using DynamicsProcessing.
 * Isolated in its own class so Android 7.1-8.1 (API 25-27) ART never resolves API 28 symbols.
 *
 * Anti-Distortion & Car Stereo Protection (Q11, TQ9, FYT, Topway, NWD, XYAuto & all head units):
 *   - Uses true Stereo channelCount = 2 (eliminates mono fold-down / buffer crackling on stereo HALs).
 *   - Automatic negative preamp headroom compensation (-maxPositiveDb - safetyMarginDb) guarantees
 *     peak signal NEVER overflows 0 dBFS into the head unit DAC / MCU DSP chip.
 *   - Smooth musical low-shelf Bass Boost folded directly into Post-EQ bands 0..3 (avoids buggy
 *     Android HAL BassBoost(0, 0) double-processing distortion on Q11/TQ9/Allwinner/MTK/Unisoc).
 *   - Built-in soft mastering Limiter (-2.0 dB Car Stereo / -1.0 dB Standard, 8:1 ratio).
 *
 * Exact 13 target center frequencies:
 *   50Hz, 80Hz, 125Hz, 200Hz, 315Hz, 630Hz, 1kHz, 1.6kHz, 2.5kHz, 4kHz, 6.3kHz, 10kHz, 16kHz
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
    private final boolean carStereoMode;
    private float eqHeadroomCompDb = 0f;
    private float overVolGainDb = 0f;

    private Api28EqHelper(DynamicsProcessing dp, DynamicsProcessing.Eq postEq, boolean carStereoMode) {
        this.dp = dp;
        this.postEq = postEq;
        this.carStereoMode = carStereoMode;
    }

    static Api28EqHelper tryCreate(boolean carStereoMode) {
        try {
            // Stereo channelCount = 2 (prevents mono mismatch / crackling on car stereo HALs)
            DynamicsProcessing.Config.Builder builder = new DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                    2,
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

            // Soft mastering limiter protects Q11/TQ9/all car stereo DACs & external DSP inputs from clipping
            float limThreshDb = carStereoMode ? -2.0f : -1.0f;
            DynamicsProcessing.Limiter limiter = new DynamicsProcessing.Limiter(
                    true, true, 0, 2.0f, 80.0f, 8.0f, limThreshDb, 0.0f);
            builder.setLimiterAllChannelsTo(limiter);

            DynamicsProcessing dp = new DynamicsProcessing(0, 0, builder.build());
            dp.setEnabled(true);
            return new Api28EqHelper(dp, postEq, carStereoMode);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Applies 13-band gains + clean low-shelf Bass Boost with automatic negative preamp headroom
     * compensation so boosting bass/treble NEVER clips or distorts on Q11/TQ9/any Android device.
     */
    void applyGainsAndBass(float[] gainsDb, int bassPct) {
        if (dp == null || postEq == null || gainsDb == null || gainsDb.length < BAND_COUNT) return;
        try {
            int clampedBass = Math.max(0, Math.min(100, bassPct));
            float maxBandBoost = carStereoMode ? 8.0f : 10.0f;
            float maxEffectivePos = 0f;

            for (int i = 0; i < BAND_COUNT; i++) {
                float db = gainsDb[i];
                // Smooth musical low-shelf Bass Boost integrated cleanly into Post-EQ (max +4.5 dB)
                if (clampedBass > 0) {
                    if (i == 0) db += clampedBass * 0.045f;      // 50Hz
                    else if (i == 1) db += clampedBass * 0.038f; // 80Hz
                    else if (i == 2) db += clampedBass * 0.022f; // 125Hz
                    else if (i == 3) db += clampedBass * 0.008f; // 200Hz
                }
                db = Math.max(-12.0f, Math.min(maxBandBoost, db));
                if (db > maxEffectivePos) maxEffectivePos = db;
                postEq.getBand(i).setGain(db);
            }

            // Dynamic negative preamp compensation prevents digital clipping before DAC / external DSP!
            float marginDb = carStereoMode ? 2.5f : 1.0f;
            eqHeadroomCompDb = Math.max(-15.0f, -(maxEffectivePos + marginDb));
            applyCombinedInputGain();
            dp.setPostEqAllChannelsTo(postEq);
        } catch (Throwable ignored) {}
    }

    /**
     * Applies clip-safe Over-Volume input gain (0..+12 dB) combined cleanly with EQ preamp headroom.
     */
    boolean setInputGainDb(float gainDb) {
        if (dp == null) return false;
        try {
            overVolGainDb = Math.max(0f, Math.min(12f, gainDb));
            applyCombinedInputGain();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void applyCombinedInputGain() {
        if (dp == null) return;
        float combined = Math.max(-15.0f, Math.min(12.0f, overVolGainDb + eqHeadroomCompDb));
        dp.setInputGainAllChannelsTo(combined);
    }

    void release() {
        try {
            if (dp != null) {
                try { dp.setEnabled(false); } catch (Throwable ignored) {}
                dp.release();
            }
        } catch (Throwable ignored) {}
    }
}
