package com.rustcar.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Built-in Google-Maps-Style Traffic Incident & Live Road Hazard Manager (beta gmap 8).
 * - Supports 6 instant 1-tap driver report categories (Jam, Crash, Police/Camera, Roadwork, Hazard, Flood)
 * - Persists active reports in SharedPreferences with category-specific expiry TTLs
 * - Tracks live GPS proximity to warn drivers visually & audibly (TTS) when approaching reported incidents
 * - Zero external dependencies, thread-safe snapshots for 60 FPS Canvas rendering
 */
public final class TrafficIncidentManager {

    public static final int TYPE_JAM = 0;
    public static final int TYPE_CRASH = 1;
    public static final int TYPE_POLICE = 2;
    public static final int TYPE_ROADWORK = 3;
    public static final int TYPE_HAZARD = 4;
    public static final int TYPE_FLOOD = 5;
    public static final int TYPE_COUNT = 6;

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

        public Incident(String id, int type, double lat, double lon, long createdMs, long expiresMs, int confirms) {
            this.id = id;
            this.type = clampType(type);
            this.lat = lat;
            this.lon = lon;
            this.createdMs = createdMs;
            this.expiresMs = expiresMs;
            this.confirms = Math.max(1, confirms);
        }

        public String getTitleTh() {
            return labelForType(type);
        }

        public String getVoiceWarningTh() {
            return voicePhraseForType(type);
        }

        public int getAccentColor() {
            return colorForType(type);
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

    private static final String PREFS_NAME = "driveos_traffic_reports_v8";
    private static final String KEY_ITEMS_JSON = "incidents_json";
    private static final int MAX_INCIDENTS = 24;
    private static final float PROXIMITY_WARN_RADIUS_M = 480f;
    private static final long VOICE_COOLDOWN_PER_ID_MS = 180_000L; // 3 min

    private final Context appCtx;
    private final Listener listener;
    private final List<Incident> incidents = new ArrayList<>();
    private final Map<String, Long> spokenAlertTimes = new HashMap<>();
    private final float[] distTmp = new float[1];

    private volatile NearbyAlert activeNearbyAlert = null;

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
            case TYPE_JAM:      return "รถติด / ชะลอตัว";
            case TYPE_CRASH:    return "อุบัติเหตุ";
            case TYPE_POLICE:   return "ด่านตรวจ / กล้อง";
            case TYPE_ROADWORK: return "ก่อสร้าง / ซ่อมถนน";
            case TYPE_HAZARD:   return "รถเสีย / สิ่งกีดขวาง";
            case TYPE_FLOOD:    return "น้ำท่วม / ถนนลื่น";
            default:            return "เหตุการณ์จราจร";
        }
    }

    public static String shortBadgeForType(int type) {
        switch (type) {
            case TYPE_JAM:      return "รถติด";
            case TYPE_CRASH:    return "อุบัติเหตุ";
            case TYPE_POLICE:   return "ด่านตรวจ";
            case TYPE_ROADWORK: return "ก่อสร้าง";
            case TYPE_HAZARD:   return "สิ่งกีดขวาง";
            case TYPE_FLOOD:    return "น้ำท่วม";
            default:            return "จราจร";
        }
    }

    public static String voicePhraseForType(int type) {
        switch (type) {
            case TYPE_JAM:      return "จราจรติดขัดข้างหน้า";
            case TYPE_CRASH:    return "อุบัติเหตุข้างหน้า โปรดใช้ความระมัดระวัง";
            case TYPE_POLICE:   return "ด่านตรวจหรือกล้องจับความเร็วข้างหน้า";
            case TYPE_ROADWORK: return "งานก่อสร้างปิดช่องทางข้างหน้า";
            case TYPE_HAZARD:   return "รถจอดเสียหรือสิ่งกีดขวางบนถนนข้างหน้า";
            case TYPE_FLOOD:    return "น้ำท่วมขังหรือถนนลื่นข้างหน้า";
            default:            return "เหตุการณ์จราจรข้างหน้า";
        }
    }

    public static int colorForType(int type) {
        switch (type) {
            case TYPE_JAM:      return 0xFFEF4444;
            case TYPE_CRASH:    return 0xFFDC2626;
            case TYPE_POLICE:   return 0xFF38B6FF;
            case TYPE_ROADWORK: return 0xFFF97316;
            case TYPE_HAZARD:   return 0xFFEAB308;
            case TYPE_FLOOD:    return 0xFF06B6D4;
            default:            return 0xFFF59E0B;
        }
    }

    private static long ttlMsForType(int type) {
        switch (type) {
            case TYPE_ROADWORK: return 120L * 60_000L; // 2 hours
            case TYPE_FLOOD:    return 90L * 60_000L;  // 90 min
            case TYPE_CRASH:
            case TYPE_POLICE:   return 60L * 60_000L;  // 60 min
            default:            return 45L * 60_000L;  // 45 min
        }
    }

    public synchronized Incident reportIncident(int type, double lat, double lon) {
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
        Incident added = new Incident(id, cleanType, lat, lon, now, now + ttl, 1);
        incidents.add(0, added);
        while (incidents.size() > MAX_INCIDENTS) {
            incidents.remove(incidents.size() - 1);
        }
        // Don't immediately voice-warn the driver about the pin they literally just dropped
        spokenAlertTimes.put(id, now);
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
            saveToPrefsLocked();
            notifyChanged();
        }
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

    /**
     * Checks live GPS against active reported traffic incidents.
     * Returns an incident when a fresh voice alert should be spoken, or null otherwise.
     */
    public synchronized NearbyAlert updateProximity(double carLat, double carLon, boolean hasFix) {
        long now = System.currentTimeMillis();
        if (pruneExpiredLocked(now)) {
            saveToPrefsLocked();
        }
        if (!hasFix || incidents.isEmpty()) {
            activeNearbyAlert = null;
            return null;
        }

        Incident closest = null;
        float closestDist = Float.MAX_VALUE;
        for (int i = 0; i < incidents.size(); i++) {
            Incident inc = incidents.get(i);
            Location.distanceBetween(carLat, carLon, inc.lat, inc.lon, distTmp);
            if (distTmp[0] <= PROXIMITY_WARN_RADIUS_M && distTmp[0] < closestDist) {
                closestDist = distTmp[0];
                closest = inc;
            }
        }

        if (closest == null) {
            activeNearbyAlert = null;
            return null;
        }

        NearbyAlert alert = new NearbyAlert(closest, closestDist);
        activeNearbyAlert = alert;

        Long lastSpoken = spokenAlertTimes.get(closest.id);
        if (lastSpoken == null || (now - lastSpoken) >= VOICE_COOLDOWN_PER_ID_MS) {
            spokenAlertTimes.put(closest.id, now);
            return alert; // Fresh voice trigger!
        }
        return null;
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
                if (id.isEmpty() || Double.isNaN(lat) || Double.isNaN(lon)) continue;
                incidents.add(new Incident(id, t, lat, lon, cr, exp, cf));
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
