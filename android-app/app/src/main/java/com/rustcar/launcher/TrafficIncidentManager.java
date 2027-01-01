package com.rustcar.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Built-in Google-Maps-Style Traffic Incident, Road Sign & Ahead Verification Manager (beta gmap 19).
 * - 8 automotive warning categories (Jam, Crash, Police, Roadwork, Hazard, Flood, Speed Camera, Lane Closed)
 * - Rich Thai congestion cause messages ("จราจรข้างหน้าติดขัด" + exact reason)
 * - 1,000m ahead proximity detection along active route & forward heading cone
 * - Interactive Google-Maps-style Ahead Verification Prompt ("เหตุการณ์นี้ยังเกิดขึ้นอยู่หรือไม่? ใช่ / ไม่ใช่")
 *   with 15s auto-dismiss countdown, anti-nag voting cooldown, & real live congestion slowdown detection
 * - Persists community reports in SharedPreferences with category-specific expiry TTLs
 */
public final class TrafficIncidentManager {

    public static final int TYPE_JAM = 0;
    public static final int TYPE_CRASH = 1;
    public static final int TYPE_POLICE = 2;
    public static final int TYPE_ROADWORK = 3;
    public static final int TYPE_HAZARD = 4;
    public static final int TYPE_FLOOD = 5;
    public static final int TYPE_SPEED_CAMERA = 6;
    public static final int TYPE_LANE_CLOSED = 7;
    public static final int TYPE_COUNT = 8;

    public static final long PROMPT_DURATION_MS = 16_000L;

    public interface Listener {
        void onIncidentsChanged();
    }

    public static final class Incident {
        public final String id;
        public final int type;
        public final double lat;
        public final double lon;
        public final long createdMs;
        public volatile long expiresMs;
        public volatile int confirms;
        public final String customCauseTh;

        public Incident(String id, int type, double lat, double lon, long createdMs, long expiresMs, int confirms) {
            this(id, type, lat, lon, createdMs, expiresMs, confirms, "");
        }

        public Incident(
                String id, int type, double lat, double lon,
                long createdMs, long expiresMs, int confirms, String customCauseTh) {
            this.id = id;
            this.type = clampType(type);
            this.lat = lat;
            this.lon = lon;
            this.createdMs = createdMs;
            this.expiresMs = expiresMs;
            this.confirms = Math.max(1, confirms);
            this.customCauseTh = (customCauseTh != null) ? customCauseTh.trim() : "";
        }

        public String getTitleTh() {
            return labelForType(type);
        }

        public String getAlertHeadlineTh() {
            return alertHeadlineForType(type);
        }

        public String getCauseTh() {
            if (!customCauseTh.isEmpty()) return customCauseTh;
            return causeForType(type);
        }

        public String getVoiceWarningTh() {
            return voicePhraseForType(type);
        }

        public int getAccentColor() {
            return colorForType(type);
        }

        public String getAgeLabelTh(long nowEpochMs) {
            long minsAgo = Math.max(0L, (nowEpochMs - createdMs) / 60_000L);
            if (minsAgo <= 0L) return "เมื่อสักครู่";
            if (minsAgo < 60L) return minsAgo + " นาทีที่แล้ว";
            return (minsAgo / 60L) + " ชม. ที่แล้ว";
        }
    }

    public static final class NearbyAlert {
        public final Incident incident;
        public final float distanceMeters;

        public NearbyAlert(Incident incident, float distanceMeters) {
            this.incident = incident;
            this.distanceMeters = distanceMeters;
        }
    }

    /**
     * Interactive Google-Maps-style Ahead Alert Popup state ("ยังเกิดขึ้นอยู่หรือไม่? | ใช่ / ไม่ใช่").
     * Can represent either an active Incident ahead, a real mapped RoadSign ahead (e.g. speed camera /
     * construction), or a real-time detected congestion slowdown asking the driver to confirm traffic jam.
     */
    public static final class AheadPrompt {
        public final String promptId;
        public final String incidentId; // non-empty when backed by a persisted Incident
        public final int visualType;    // TYPE_JAM..TYPE_LANE_CLOSED
        public final int accentColor;
        public final String headlineTh;
        public final String causeTh;
        public final String questionTh;
        public final String yesLabelTh;
        public final String noLabelTh;
        public final double lat;
        public final double lon;
        public final boolean isSlowdownProposal;
        public final boolean interactiveYesNo;
        public final long shownUptimeMs;
        public final long durationMs;
        public volatile float distanceMeters;
        public volatile int confirms;

        public AheadPrompt(
                String promptId,
                String incidentId,
                int visualType,
                int accentColor,
                String headlineTh,
                String causeTh,
                String questionTh,
                String yesLabelTh,
                String noLabelTh,
                double lat,
                double lon,
                float distanceMeters,
                int confirms,
                boolean isSlowdownProposal,
                boolean interactiveYesNo,
                long shownUptimeMs,
                long durationMs) {
            this.promptId = promptId;
            this.incidentId = incidentId != null ? incidentId : "";
            this.visualType = clampType(visualType);
            this.accentColor = accentColor;
            this.headlineTh = headlineTh != null ? headlineTh : "";
            this.causeTh = causeTh != null ? causeTh : "";
            this.questionTh = questionTh != null ? questionTh : "";
            this.yesLabelTh = yesLabelTh != null ? yesLabelTh : "ใช่";
            this.noLabelTh = noLabelTh != null ? noLabelTh : "ไม่ใช่";
            this.lat = lat;
            this.lon = lon;
            this.distanceMeters = distanceMeters;
            this.confirms = confirms;
            this.isSlowdownProposal = isSlowdownProposal;
            this.interactiveYesNo = interactiveYesNo;
            this.shownUptimeMs = shownUptimeMs;
            this.durationMs = Math.max(6_000L, durationMs);
        }

        public float getRemainingFraction(long nowUptimeMs) {
            long elapsed = Math.max(0L, nowUptimeMs - shownUptimeMs);
            if (elapsed >= durationMs) return 0f;
            return Math.max(0f, Math.min(1f, 1f - ((float) elapsed / (float) durationMs)));
        }

        public boolean isExpired(long nowUptimeMs) {
            return (nowUptimeMs - shownUptimeMs) >= durationMs;
        }
    }

    private static final String PREFS_NAME = "driveos_traffic_reports_v8";
    private static final String KEY_ITEMS_JSON = "incidents_json";
    private static final int MAX_INCIDENTS = 28;
    private static final float PROXIMITY_WARN_RADIUS_M = 1_000f;
    private static final float STATIONARY_WARN_RADIUS_M = 480f;
    private static final float ROAD_SIGN_WARN_RADIUS_M = 550f;
    private static final long VOICE_COOLDOWN_PER_ID_MS = 180_000L; // 3 min
    private static final long PROMPT_COOLDOWN_PER_ID_MS = 12L * 60_000L; // 12 min
    private static final long SLOWDOWN_COOLDOWN_MS = 8L * 60_000L; // 8 min

    private final Context appCtx;
    private final Listener listener;
    private final List<Incident> incidents = new ArrayList<>();
    private final Map<String, Long> spokenAlertTimes = new HashMap<>();
    private final Map<String, Long> promptCooldownTimes = new HashMap<>();
    private final float[] distTmp = new float[2];

    private volatile NearbyAlert activeNearbyAlert = null;
    private volatile AheadPrompt activeAheadPrompt = null;

    // Real congestion slowdown detector state (detects real highway speed drop while navigating)
    private long lastFastSpeedUptimeMs = 0L;
    private long slowStartUptimeMs = 0L;
    private long lastSlowdownPromptMs = 0L;

    public TrafficIncidentManager(Context context, Listener listener) {
        this.appCtx = context.getApplicationContext();
        this.listener = listener;
        loadFromPrefs();
    }

    public static int clampType(int type) {
        return Math.max(0, Math.min(TYPE_COUNT - 1, type));
    }

    public static String labelForType(int type) {
        switch (type) {
            case TYPE_JAM:          return "รถติด / ชะลอตัว";
            case TYPE_CRASH:        return "อุบัติเหตุ";
            case TYPE_POLICE:       return "ด่านตรวจ";
            case TYPE_ROADWORK:     return "ก่อสร้าง / ซ่อมถนน";
            case TYPE_HAZARD:       return "รถเสีย / สิ่งกีดขวาง";
            case TYPE_FLOOD:        return "น้ำท่วม / ถนนลื่น";
            case TYPE_SPEED_CAMERA: return "กล้องจับความเร็ว";
            case TYPE_LANE_CLOSED:  return "ปิดช่องจราจร";
            default:                return "เหตุการณ์จราจร";
        }
    }

    public static String alertHeadlineForType(int type) {
        switch (type) {
            case TYPE_JAM:          return "จราจรข้างหน้าติดขัด";
            case TYPE_CRASH:        return "จราจรติดขัดจากอุบัติเหตุ";
            case TYPE_POLICE:       return "ด่านตรวจข้างหน้า";
            case TYPE_ROADWORK:     return "จราจรชะลอตัวจากก่อสร้าง";
            case TYPE_HAZARD:       return "สิ่งกีดขวางบนถนนข้างหน้า";
            case TYPE_FLOOD:        return "น้ำท่วม / ถนนลื่นข้างหน้า";
            case TYPE_SPEED_CAMERA: return "กล้องจับความเร็วข้างหน้า";
            case TYPE_LANE_CLOSED:  return "จราจรติดขัดจากปิดช่องทาง";
            default:                return "แจ้งเตือนจราจรข้างหน้า";
        }
    }

    public static String causeForType(int type) {
        switch (type) {
            case TYPE_JAM:          return "สาเหตุ: ปริมาณรถหนาแน่น การจราจรชะลอตัว";
            case TYPE_CRASH:        return "สาเหตุ: อุบัติเหตุรถชน กีดขวางช่องจราจร";
            case TYPE_POLICE:       return "สาเหตุ: จุดตรวจจราจรข้างหน้า โปรดชะลอความเร็ว";
            case TYPE_ROADWORK:     return "สาเหตุ: งานก่อสร้าง / ปิดซ่อมผิวถนน";
            case TYPE_HAZARD:       return "สาเหตุ: รถจอดเสียหรือวัตถุกีดขวางในเลน";
            case TYPE_FLOOD:        return "สาเหตุ: น้ำท่วมขังผิวถนน ระวังถนนลื่น";
            case TYPE_SPEED_CAMERA: return "สาเหตุ: จุดตรวจจับความเร็ว โปรดคุมความเร็ว";
            case TYPE_LANE_CLOSED:  return "สาเหตุ: ปิดช่องจราจร รถเบี่ยงเข้าเลนชะลอตัว";
            default:                return "สาเหตุ: เหตุการณ์จราจรบนเส้นทางข้างหน้า";
        }
    }

    public static String shortBadgeForType(int type) {
        switch (type) {
            case TYPE_JAM:          return "รถติด";
            case TYPE_CRASH:        return "อุบัติเหตุ";
            case TYPE_POLICE:       return "ด่านตรวจ";
            case TYPE_ROADWORK:     return "ก่อสร้าง";
            case TYPE_HAZARD:       return "สิ่งกีดขวาง";
            case TYPE_FLOOD:        return "น้ำท่วม";
            case TYPE_SPEED_CAMERA: return "กล้องจับเร็ว";
            case TYPE_LANE_CLOSED:  return "ปิดเลน";
            default:                return "จราจร";
        }
    }

    public static String voicePhraseForType(int type) {
        switch (type) {
            case TYPE_JAM:          return "จราจรข้างหน้าติดขัด โปรดระวังรถชะลอตัว";
            case TYPE_CRASH:        return "ข้างหน้ามีอุบัติเหตุ จราจรติดขัด โปรดใช้ความระมัดระวัง";
            case TYPE_POLICE:       return "ข้างหน้ามีด่านตรวจ โปรดชะลอความเร็ว";
            case TYPE_ROADWORK:     return "ข้างหน้ามีงานก่อสร้าง จราจรชะลอตัว";
            case TYPE_HAZARD:       return "ข้างหน้ามีรถจอดเสียหรือสิ่งกีดขวางบนถนน";
            case TYPE_FLOOD:        return "ข้างหน้ามีน้ำท่วมขังหรือถนนลื่น โปรดชะลอความเร็ว";
            case TYPE_SPEED_CAMERA: return "ข้างหน้ามีกล้องตรวจจับความเร็ว";
            case TYPE_LANE_CLOSED:  return "ข้างหน้ามีการปิดช่องจราจร โปรดเตรียมเปลี่ยนเลน";
            default:                return "เหตุการณ์จราจรข้างหน้า";
        }
    }

    public static int colorForType(int type) {
        switch (type) {
            case TYPE_JAM:          return 0xFFEF4444;
            case TYPE_CRASH:        return 0xFFDC2626;
            case TYPE_POLICE:       return 0xFF38B6FF;
            case TYPE_ROADWORK:     return 0xFFF97316;
            case TYPE_HAZARD:       return 0xFFEAB308;
            case TYPE_FLOOD:        return 0xFF06B6D4;
            case TYPE_SPEED_CAMERA: return 0xFF60A5FA;
            case TYPE_LANE_CLOSED:  return 0xFFFB923C;
            default:                return 0xFFF59E0B;
        }
    }

    private static long ttlMsForType(int type) {
        switch (type) {
            case TYPE_ROADWORK:
            case TYPE_LANE_CLOSED:  return 120L * 60_000L; // 2 hours
            case TYPE_FLOOD:        return 90L * 60_000L;  // 90 min
            case TYPE_CRASH:
            case TYPE_POLICE:
            case TYPE_SPEED_CAMERA: return 60L * 60_000L;  // 60 min
            default:                return 45L * 60_000L;  // 45 min
        }
    }

    public synchronized Incident reportIncident(int type, double lat, double lon) {
        return reportIncidentWithCause(type, lat, lon, "");
    }

    public synchronized Incident reportIncidentWithCause(int type, double lat, double lon, String customCause) {
        long now = System.currentTimeMillis();
        pruneExpiredLocked(now);
        int cleanType = clampType(type);
        long ttl = ttlMsForType(cleanType);

        // Merge with an existing nearby report of the same type within 120m to avoid duplicate pins
        for (int i = 0; i < incidents.size(); i++) {
            Incident ex = incidents.get(i);
            if (ex.type == cleanType) {
                Location.distanceBetween(lat, lon, ex.lat, ex.lon, distTmp);
                if (distTmp[0] <= 120f) {
                    ex.expiresMs = now + ttl;
                    ex.confirms = ex.confirms + 1;
                    saveToPrefsLocked();
                    notifyChanged();
                    return ex;
                }
            }
        }

        String id = "inc_" + now + "_" + cleanType;
        Incident added = new Incident(id, cleanType, lat, lon, now, now + ttl, 1, customCause);
        incidents.add(0, added);
        while (incidents.size() > MAX_INCIDENTS) {
            incidents.remove(incidents.size() - 1);
        }
        // Don't double-speak TTS for the pin we just dropped (confirmation TTS already fires)
        spokenAlertTimes.put(id, now);
        // Snooze auto-popup briefly for the exact pin the user literally just dropped (still tappable on map/pill!)
        promptCooldownTimes.put(id, now);
        saveToPrefsLocked();
        notifyChanged();
        return added;
    }

    public synchronized void confirmIncident(String id) {
        if (id == null) return;
        long now = System.currentTimeMillis();
        for (int i = 0; i < incidents.size(); i++) {
            Incident ex = incidents.get(i);
            if (id.equals(ex.id)) {
                ex.confirms = ex.confirms + 1;
                ex.expiresMs = now + ttlMsForType(ex.type);
                promptCooldownTimes.put(id, now);
                saveToPrefsLocked();
                notifyChanged();
                return;
            }
        }
    }

    public synchronized void dismissIncident(String id) {
        if (id == null) return;
        boolean removed = false;
        for (int i = incidents.size() - 1; i >= 0; i--) {
            if (id.equals(incidents.get(i).id)) {
                incidents.remove(i);
                removed = true;
            }
        }
        if (removed) {
            NearbyAlert cur = activeNearbyAlert;
            if (cur != null && id.equals(cur.incident.id)) {
                activeNearbyAlert = null;
            }
            AheadPrompt curP = activeAheadPrompt;
            if (curP != null && id.equals(curP.incidentId)) {
                activeAheadPrompt = null;
            }
            saveToPrefsLocked();
            notifyChanged();
        }
    }

    /** Driver tapped "ใช่ / ยังอยู่" on the Google-Maps-style Ahead Alert Card. */
    public synchronized String voteActivePromptYes(double carLat, double carLon) {
        AheadPrompt p = activeAheadPrompt;
        if (p == null) return "";
        long now = System.currentTimeMillis();
        promptCooldownTimes.put(p.promptId, now);
        activeAheadPrompt = null;

        if (p.isSlowdownProposal) {
            reportIncidentWithCause(TYPE_JAM, carLat, carLon,
                    "สาเหตุ: การจราจรชะลอตัว (ยืนยันโดยผู้ขับขี่)");
            return "ขอบคุณ! ปักหมุดแจ้งเตือนรถติดแล้ว";
        }
        if (!p.incidentId.isEmpty()) {
            confirmIncident(p.incidentId);
            return "ขอบคุณ! ยืนยันว่าเหตุการณ์ยังเกิดขึ้นอยู่";
        }
        // Real road sign confirmed (e.g. OSM speed camera / construction)
        notifyChanged();
        return "ขอบคุณที่ช่วยยืนยันข้อมูลเส้นทาง";
    }

    /** Driver tapped "ไม่ใช่ / เคลียร์แล้ว" on the Google-Maps-style Ahead Alert Card. */
    public synchronized String voteActivePromptNo() {
        AheadPrompt p = activeAheadPrompt;
        if (p == null) return "";
        long now = System.currentTimeMillis();
        promptCooldownTimes.put(p.promptId, now);
        activeAheadPrompt = null;

        if (p.isSlowdownProposal) {
            lastSlowdownPromptMs = now;
            notifyChanged();
            return "รับทราบ ไม่แสดงการแจ้งเตือนนี้";
        }
        if (!p.incidentId.isEmpty()) {
            dismissIncident(p.incidentId);
            return "อัปเดตแล้ว: นำเหตุการณ์ที่เคลียร์แล้วออก";
        }
        notifyChanged();
        return "รับทราบ ซ่อนการแจ้งเตือนนี้แล้ว";
    }

    /** Driver tapped X close on the popup card (snoozes without deleting the incident). */
    public synchronized void snoozeActivePrompt() {
        AheadPrompt p = activeAheadPrompt;
        if (p == null) return;
        promptCooldownTimes.put(p.promptId, System.currentTimeMillis());
        activeAheadPrompt = null;
        notifyChanged();
    }

    /**
     * Opens the Google-Maps-style Interactive Verification Card immediately for a tapped
     * map warning pin or top hazard pill ("เหตุการณ์นี้ยังเกิดขึ้นอยู่หรือไม่? | ใช่ / ไม่ใช่").
     */
    public synchronized void openPromptForIncident(Incident inc, double carLat, double carLon) {
        if (inc == null) return;
        Location.distanceBetween(carLat, carLon, inc.lat, inc.lon, distTmp);
        float dist = Math.max(0f, distTmp[0]);
        long nowEpoch = System.currentTimeMillis();
        long nowUp = SystemClock.uptimeMillis();
        String causeLine = inc.getCauseTh() + "  |  " + inc.getAgeLabelTh(nowEpoch);
        if (inc.confirms > 1) {
            causeLine += "  |  ยืนยัน " + inc.confirms;
        }
        activeAheadPrompt = new AheadPrompt(
                inc.id,
                inc.id,
                inc.type,
                inc.getAccentColor(),
                inc.getAlertHeadlineTh(),
                causeLine,
                "เหตุการณ์นี้ยังเกิดขึ้นอยู่หรือไม่?",
                "ใช่ ยังอยู่",
                "ไม่ใช่ เคลียร์แล้ว",
                inc.lat,
                inc.lon,
                dist,
                inc.confirms,
                false,
                true,
                nowUp,
                PROMPT_DURATION_MS);
        notifyChanged();
    }

    public synchronized void openPromptForRoadSign(NativeRouteManager.RoadSign sign, double carLat, double carLon) {
        if (sign == null) return;
        Location.distanceBetween(carLat, carLon, sign.lat, sign.lon, distTmp);
        float dist = Math.max(0f, distTmp[0]);
        long nowUp = SystemClock.uptimeMillis();
        int visType = roadSignToVisualType(sign.kind);
        boolean askConfirm = (sign.kind == NativeRouteManager.RoadSign.KIND_SPEED_CAMERA
                || sign.kind == NativeRouteManager.RoadSign.KIND_CONSTRUCTION);
        activeAheadPrompt = new AheadPrompt(
                sign.id,
                "",
                visType,
                sign.getAccentColor(),
                sign.titleTh,
                sign.detailTh,
                askConfirm ? "ป้าย/จุดนี้ยังเกิดขึ้นจริงอยู่หรือไม่?" : "โปรดเพิ่มความระมัดระวังข้างหน้า",
                askConfirm ? "ใช่ ยังมีอยู่" : "รับทราบ",
                askConfirm ? "ไม่มีแล้ว" : "ปิด",
                sign.lat,
                sign.lon,
                dist,
                1,
                false,
                askConfirm,
                nowUp,
                PROMPT_DURATION_MS);
        notifyChanged();
    }

    public synchronized List<Incident> getActiveIncidentsSnapshot() {
        long now = System.currentTimeMillis();
        if (pruneExpiredLocked(now)) {
            saveToPrefsLocked();
        }
        if (incidents.isEmpty()) return Collections.emptyList();
        return new ArrayList<>(incidents);
    }

    public NearbyAlert getActiveNearbyAlert() {
        return activeNearbyAlert;
    }

    public AheadPrompt getActiveAheadPrompt() {
        AheadPrompt p = activeAheadPrompt;
        if (p != null && p.isExpired(SystemClock.uptimeMillis())) {
            synchronized (this) {
                if (activeAheadPrompt == p) {
                    promptCooldownTimes.put(p.promptId, System.currentTimeMillis());
                    activeAheadPrompt = null;
                }
            }
            return null;
        }
        return p;
    }

    /** Legacy 3-arg overload preserved for compatibility. */
    public synchronized NearbyAlert updateProximity(double carLat, double carLon, boolean hasFix) {
        return updateProximityAndAlerts(carLat, carLon, 0f, 0f, hasFix, null);
    }

    /**
     * Full Google-Maps-Style Ahead Proximity & Alert Engine:
     * 1. Tracks active community incidents up to 1,000m ahead (heading-cone / route-aware).
     * 2. Tracks real route RoadSigns (speed cameras, construction, sharp curves, railway, tolls) ahead.
     * 3. Automatically pops up the interactive "ยังเกิดขึ้นอยู่หรือไม่? | ใช่ / ไม่ใช่" card.
     * 4. Detects real highway congestion slowdowns during active navigation and asks driver to verify.
     * Returns a NearbyAlert when a fresh Thai voice warning should be spoken, or null otherwise.
     */
    public synchronized NearbyAlert updateProximityAndAlerts(
            double carLat,
            double carLon,
            float speedKmh,
            float headingDeg,
            boolean hasFix,
            NativeRouteManager.ActiveRoute activeRoute) {
        long nowEpoch = System.currentTimeMillis();
        long nowUp = SystemClock.uptimeMillis();
        if (pruneExpiredLocked(nowEpoch)) {
            saveToPrefsLocked();
        }

        // Expire active prompt cleanly if its countdown finished
        if (activeAheadPrompt != null && activeAheadPrompt.isExpired(nowUp)) {
            promptCooldownTimes.put(activeAheadPrompt.promptId, nowEpoch);
            activeAheadPrompt = null;
        }

        if (!hasFix) {
            activeNearbyAlert = null;
            return null;
        }

        boolean moving = speedKmh >= 6f;
        float maxRadius = moving ? PROXIMITY_WARN_RADIUS_M : STATIONARY_WARN_RADIUS_M;

        // Refresh live distance on currently visible prompt
        if (activeAheadPrompt != null) {
            Location.distanceBetween(carLat, carLon, activeAheadPrompt.lat, activeAheadPrompt.lon, distTmp);
            activeAheadPrompt.distanceMeters = Math.max(0f, distTmp[0]);
        }

        // 1. Scan active community/reported incidents ahead
        Incident closest = null;
        float closestDist = Float.MAX_VALUE;
        for (int i = 0; i < incidents.size(); i++) {
            Incident inc = incidents.get(i);
            Location.distanceBetween(carLat, carLon, inc.lat, inc.lon, distTmp);
            float dist = distTmp[0];
            if (dist > maxRadius) continue;

            // If moving > 12 km/h, prefer incidents within +/- 75 deg forward cone (or within 140m)
            if (speedKmh >= 12f && dist > 140f) {
                float bearingTo = normalizeDeg(distTmp[1]);
                float diff = Math.abs(shortestAngleDiff(headingDeg, bearingTo));
                if (diff > 82f) continue;
            }
            if (dist < closestDist) {
                closestDist = dist;
                closest = inc;
            }
        }

        NearbyAlert voiceTrigger = null;
        if (closest != null) {
            NearbyAlert alert = new NearbyAlert(closest, closestDist);
            activeNearbyAlert = alert;

            // Auto-popup Google Maps verification card if not on cooldown
            if (activeAheadPrompt == null && isPromptAllowedLocked(closest.id, nowEpoch)) {
                openPromptForIncident(closest, carLat, carLon);
            }

            Long lastSpoken = spokenAlertTimes.get(closest.id);
            if (lastSpoken == null || (nowEpoch - lastSpoken) >= VOICE_COOLDOWN_PER_ID_MS) {
                spokenAlertTimes.put(closest.id, nowEpoch);
                voiceTrigger = alert;
            }
        } else {
            activeNearbyAlert = null;
        }

        // 2. Scan real mapped RoadSigns ahead on active route (speed camera, construction, sharp curve, railway, toll)
        if (activeAheadPrompt == null && activeRoute != null && activeRoute.navigatingStarted) {
            List<NativeRouteManager.RoadSign> signs = activeRoute.roadSigns;
            if (signs != null && !signs.isEmpty()) {
                NativeRouteManager.RoadSign bestSign = null;
                float bestDist = Float.MAX_VALUE;
                int curPoly = activeRoute.closestPolyIndex;
                for (int i = 0; i < signs.size(); i++) {
                    NativeRouteManager.RoadSign s = signs.get(i);
                    if (s.polyIndex < curPoly - 2) continue; // Already passed!
                    Location.distanceBetween(carLat, carLon, s.lat, s.lon, distTmp);
                    float d = distTmp[0];
                    if (d <= ROAD_SIGN_WARN_RADIUS_M && d >= 35f && d < bestDist
                            && isPromptAllowedLocked(s.id, nowEpoch)) {
                        bestDist = d;
                        bestSign = s;
                    }
                }
                if (bestSign != null) {
                    openPromptForRoadSign(bestSign, carLat, carLon);
                    if (voiceTrigger == null) {
                        Long lastSpoken = spokenAlertTimes.get(bestSign.id);
                        if (lastSpoken == null || (nowEpoch - lastSpoken) >= VOICE_COOLDOWN_PER_ID_MS) {
                            spokenAlertTimes.put(bestSign.id, nowEpoch);
                            Incident synth = new Incident(
                                    bestSign.id, roadSignToVisualType(bestSign.kind),
                                    bestSign.lat, bestSign.lon, nowEpoch, nowEpoch + 60_000L, 1, bestSign.detailTh);
                            voiceTrigger = new NearbyAlert(synth, bestDist);
                        }
                    }
                }
            }
        }

        // 3. Real highway congestion slowdown detector (only during active navigation when speed drops sharply)
        if (activeRoute != null && activeRoute.navigatingStarted && !activeRoute.arrived
                && activeRoute.remainingMeters > 120.0) {
            if (speedKmh >= 34f) {
                lastFastSpeedUptimeMs = nowUp;
                slowStartUptimeMs = 0L;
            } else if (speedKmh < 12f && lastFastSpeedUptimeMs > 0L
                    && (nowUp - lastFastSpeedUptimeMs) < 120_000L) {
                if (slowStartUptimeMs == 0L) {
                    slowStartUptimeMs = nowUp;
                } else if ((nowUp - slowStartUptimeMs) >= 18_000L
                        && activeAheadPrompt == null
                        && closest == null
                        && (nowEpoch - lastSlowdownPromptMs) >= SLOWDOWN_COOLDOWN_MS) {
                    lastSlowdownPromptMs = nowEpoch;
                    slowStartUptimeMs = 0L;
                    String pId = "slowdown_" + nowEpoch;
                    activeAheadPrompt = new AheadPrompt(
                            pId,
                            "",
                            TYPE_JAM,
                            colorForType(TYPE_JAM),
                            "การจราจรชะลอตัวบนเส้นทาง",
                            "ความเร็วลดลงผิดปกติจากเส้นทางปกติ",
                            "จราจรข้างหน้ารถติดใช่หรือไม่?",
                            "ใช่ รถติด",
                            "ไม่ใช่",
                            carLat,
                            carLon,
                            0f,
                            0,
                            true,
                            true,
                            nowUp,
                            PROMPT_DURATION_MS);
                    notifyChanged();
                }
            } else {
                slowStartUptimeMs = 0L;
            }
        } else {
            slowStartUptimeMs = 0L;
        }

        return voiceTrigger;
    }

    private boolean isPromptAllowedLocked(String id, long nowEpoch) {
        if (id == null || id.isEmpty()) return false;
        Long prev = promptCooldownTimes.get(id);
        return prev == null || (nowEpoch - prev) >= PROMPT_COOLDOWN_PER_ID_MS;
    }

    private static int roadSignToVisualType(int signKind) {
        switch (signKind) {
            case NativeRouteManager.RoadSign.KIND_SPEED_CAMERA: return TYPE_SPEED_CAMERA;
            case NativeRouteManager.RoadSign.KIND_CONSTRUCTION: return TYPE_ROADWORK;
            case NativeRouteManager.RoadSign.KIND_TOLL:         return TYPE_POLICE;
            default:                                            return TYPE_HAZARD;
        }
    }

    private static float normalizeDeg(float deg) {
        float d = deg % 360f;
        return d < 0f ? d + 360f : d;
    }

    private static float shortestAngleDiff(float fromDeg, float toDeg) {
        float diff = (toDeg - fromDeg + 540f) % 360f - 180f;
        return diff < -180f ? diff + 360f : diff;
    }

    private boolean pruneExpiredLocked(long now) {
        boolean changed = false;
        for (int i = incidents.size() - 1; i >= 0; i--) {
            if (incidents.get(i).expiresMs <= now) {
                incidents.remove(i);
                changed = true;
            }
        }
        return changed;
    }

    private synchronized void loadFromPrefs() {
        incidents.clear();
        long now = System.currentTimeMillis();
        try {
            SharedPreferences sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY_ITEMS_JSON, "[]");
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length() && incidents.size() < MAX_INCIDENTS; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                long exp = o.optLong("e", 0L);
                if (exp <= now) continue;
                String id = o.optString("i", "");
                int t = o.optInt("t", TYPE_JAM);
                double lat = o.optDouble("a", Double.NaN);
                double lon = o.optDouble("o", Double.NaN);
                long cr = o.optLong("c", now);
                int cf = o.optInt("n", 1);
                String cs = o.optString("r", "");
                if (id.isEmpty() || Double.isNaN(lat) || Double.isNaN(lon)) continue;
                incidents.add(new Incident(id, t, lat, lon, cr, exp, cf, cs));
            }
        } catch (Throwable ignored) {}
    }

    private void saveToPrefsLocked() {
        try {
            JSONArray arr = new JSONArray();
            for (int i = 0; i < incidents.size(); i++) {
                Incident inc = incidents.get(i);
                JSONObject o = new JSONObject();
                o.put("i", inc.id);
                o.put("t", inc.type);
                o.put("a", inc.lat);
                o.put("o", inc.lon);
                o.put("c", inc.createdMs);
                o.put("e", inc.expiresMs);
                o.put("n", inc.confirms);
                if (!inc.customCauseTh.isEmpty()) o.put("r", inc.customCauseTh);
                arr.put(o);
            }
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_ITEMS_JSON, arr.toString())
                    .apply();
        } catch (Throwable ignored) {}
    }

    private void notifyChanged() {
        if (listener != null) {
            listener.onIncidentsChanged();
        }
    }
}
