package com.rustcar.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.Locale;

/**
 * Lightweight Built-in Thai Turn-by-Turn Voice Guidance Engine (beta gmap 16).
 * - Supports Google Maps 3-mode voice settings: All Voice (0), Alerts Only (1), Muted (2).
 * - Uses Android's built-in TextToSpeech (zero extra APK weight, zero RAM until navigation starts).
 * - Automatically ducks background music/radio while speaking and restores volume immediately after.
 * - Smart non-spam per-step triggers (start, 500m approach, 120m imminent turn, reroute, arrival).
 */
public final class NavVoiceGuide {

    public static final int VOICE_ALL = 0;
    public static final int VOICE_ALERTS_ONLY = 1;
    public static final int VOICE_MUTED = 2;

    private static final String PREFS_NAME = "driveos_gmap_prefs";
    private static final String KEY_VOICE_MUTED = "gmap_voice_muted_v7";
    private static final String KEY_VOICE_MODE = "gmap_voice_mode_v9";

    private final Context appCtx;
    private final AudioManager audioManager;

    private TextToSpeech tts;
    private boolean ttsReady = false;
    private boolean ttsInitializing = false;
    private volatile int voiceMode = VOICE_ALL;
    private volatile boolean useMiles = false;
    private volatile boolean destroyed = false;
    private String pendingUtterance = null;
    private AudioFocusRequest focusRequestObj = null;

    // Non-spam step tracking
    private int lastAnnouncedStep = -1;
    private int lastAnnouncedStage = 0; // 0=none, 1=500m, 2=120m
    private boolean announcedArrival = false;

    private final AudioManager.OnAudioFocusChangeListener focusListener = focusChange -> {};

    public NavVoiceGuide(Context context) {
        this.appCtx = context.getApplicationContext();
        this.audioManager = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
        try {
            SharedPreferences sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            if (sp.contains(KEY_VOICE_MODE)) {
                this.voiceMode = Math.max(VOICE_ALL, Math.min(VOICE_MUTED, sp.getInt(KEY_VOICE_MODE, VOICE_ALL)));
            } else {
                this.voiceMode = sp.getBoolean(KEY_VOICE_MUTED, false) ? VOICE_MUTED : VOICE_ALL;
            }
        } catch (Throwable ignored) {}
    }

    public int getVoiceMode() {
        return voiceMode;
    }

    public void setVoiceMode(int mode) {
        int clean = Math.max(VOICE_ALL, Math.min(VOICE_MUTED, mode));
        this.voiceMode = clean;
        try {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putInt(KEY_VOICE_MODE, clean)
                    .putBoolean(KEY_VOICE_MUTED, clean == VOICE_MUTED)
                    .apply();
        } catch (Throwable ignored) {}
        if (clean == VOICE_MUTED) {
            stopSpeaking();
        }
    }

    public void setUseMiles(boolean miles) {
        this.useMiles = miles;
    }

    public boolean isMuted() {
        return voiceMode == VOICE_MUTED;
    }

    public boolean toggleMute() {
        setVoiceMode(voiceMode == VOICE_MUTED ? VOICE_ALL : VOICE_MUTED);
        return voiceMode == VOICE_MUTED;
    }

    public void resetRouteTracking() {
        lastAnnouncedStep = -1;
        lastAnnouncedStage = 0;
        announcedArrival = false;
    }

    public void announceNavigationStart(String destName, String firstInstruction) {
        resetRouteTracking();
        if (voiceMode != VOICE_ALL || destroyed) return;
        StringBuilder sb = new StringBuilder();
        sb.append("เริ่มนำทาง");
        if (destName != null && !destName.trim().isEmpty()) {
            sb.append("ไปยัง ").append(destName.trim());
        }
        if (firstInstruction != null && !firstInstruction.trim().isEmpty()) {
            sb.append(" ").append(firstInstruction.trim());
        }
        speakNow(sb.toString());
    }

    public void announceRerouting() {
        resetRouteTracking();
        if (voiceMode == VOICE_MUTED || destroyed) return;
        speakNow("กำลังคำนวณเส้นทางใหม่");
    }

    public void announceTrafficHazard(String phrase, float distanceMeters) {
        if (voiceMode == VOICE_MUTED || destroyed || phrase == null || phrase.trim().isEmpty()) return;
        String distPhrase;
        if (useMiles) {
            int ft = Math.max(100, ((int) Math.round((distanceMeters * 3.28084) / 50.0)) * 50);
            distPhrase = ft + " ฟุต";
        } else {
            int rounded = Math.max(50, ((Math.round(distanceMeters) + 25) / 50) * 50);
            distPhrase = rounded + " เมตร";
        }
        speakNow("ระวัง " + phrase.trim() + " ในระยะ " + distPhrase);
    }

    public void announceReportConfirmed(String titleTh) {
        if (voiceMode == VOICE_MUTED || destroyed || titleTh == null || titleTh.trim().isEmpty()) return;
        speakNow("รายงาน " + titleTh.trim() + " บนแผนที่แล้ว");
    }

    public void onLiveProgress(int stepIndex, double nextTurnMeters, String instruction, boolean arrived) {
        if (voiceMode != VOICE_ALL || destroyed) return;
        if (arrived) {
            if (!announcedArrival) {
                announcedArrival = true;
                speakNow("ถึงจุดหมายแล้ว");
            }
            return;
        }
        if (stepIndex != lastAnnouncedStep) {
            lastAnnouncedStep = stepIndex;
            lastAnnouncedStage = 0;
        }
        if (instruction == null || instruction.trim().isEmpty()) return;

        if (nextTurnMeters <= 125.0 && lastAnnouncedStage < 2) {
            lastAnnouncedStage = 2;
            if (nextTurnMeters <= 45.0) {
                speakNow(instruction.trim());
            } else {
                speakNow((useMiles ? "อีก 300 ฟุต " : "อีก 100 เมตร ") + instruction.trim());
            }
        } else if (nextTurnMeters <= 520.0 && nextTurnMeters > 220.0 && lastAnnouncedStage < 1) {
            lastAnnouncedStage = 1;
            speakNow((useMiles ? "อีก 0.3 ไมล์ " : "อีก 500 เมตร ") + instruction.trim());
        }
    }

    public void stopSpeaking() {
        pendingUtterance = null;
        if (tts != null) {
            try { tts.stop(); } catch (Throwable ignored) {}
        }
        abandonDuckFocus();
    }

    public void destroy() {
        destroyed = true;
        stopSpeaking();
        TextToSpeech t = tts;
        tts = null;
        ttsReady = false;
        if (t != null) {
            try { t.shutdown(); } catch (Throwable ignored) {}
        }
    }

    private void speakNow(final String text) {
        if (destroyed || voiceMode == VOICE_MUTED || text == null || text.trim().isEmpty()) return;
        if (!ttsReady) {
            pendingUtterance = text;
            ensureTtsInit();
            return;
        }
        try {
            requestDuckFocus();
            Bundle params = new Bundle();
            params.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC);
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, "driveos_nav_" + System.currentTimeMillis());
        } catch (Throwable ignored) {
            abandonDuckFocus();
        }
    }

    private void ensureTtsInit() {
        if (ttsInitializing || ttsReady || destroyed) return;
        ttsInitializing = true;
        try {
            tts = new TextToSpeech(appCtx, status -> {
                ttsInitializing = false;
                if (destroyed) {
                    if (tts != null) {
                        try { tts.shutdown(); } catch (Throwable ignored) {}
                        tts = null;
                    }
                    return;
                }
                if (status == TextToSpeech.SUCCESS && tts != null) {
                    try {
                        int res = tts.setLanguage(new Locale("th", "TH"));
                        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                            tts.setLanguage(Locale.getDefault());
                        }
                        tts.setSpeechRate(1.02f);
                        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                            @Override
                            public void onStart(String utteranceId) {}

                            @Override
                            public void onDone(String utteranceId) {
                                abandonDuckFocus();
                            }

                            @Override
                            @SuppressWarnings("deprecation")
                            public void onError(String utteranceId) {
                                abandonDuckFocus();
                            }
                        });
                        ttsReady = true;
                        String pending = pendingUtterance;
                        pendingUtterance = null;
                        if (pending != null && voiceMode != VOICE_MUTED) {
                            speakNow(pending);
                        }
                    } catch (Throwable ignored) {
                        ttsReady = false;
                    }
                }
            });
        } catch (Throwable ignored) {
            ttsInitializing = false;
            ttsReady = false;
        }
    }

    @SuppressWarnings("deprecation")
    private void requestDuckFocus() {
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                if (focusRequestObj == null) {
                    AudioAttributes attrs = new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build();
                    focusRequestObj = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                            .setAudioAttributes(attrs)
                            .setOnAudioFocusChangeListener(focusListener)
                            .build();
                }
                audioManager.requestAudioFocus(focusRequestObj);
            } else {
                audioManager.requestAudioFocus(
                        focusListener,
                        AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
            }
        } catch (Throwable ignored) {}
    }

    @SuppressWarnings("deprecation")
    private void abandonDuckFocus() {
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                if (focusRequestObj != null) {
                    audioManager.abandonAudioFocusRequest(focusRequestObj);
                }
            } else {
                audioManager.abandonAudioFocus(focusListener);
            }
        } catch (Throwable ignored) {}
    }
}
