package com.rustcar.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Free, zero-API-key, zero-Play-Services automotive Search & Road Routing Engine (beta 2).
 * - Place Search: Photon (proximity-biased) + Nominatim OpenStreetMap fallback (Thai + English POIs)
 * - Reverse Geocoding: Nominatim for Long-Press destination pin labels
 * - Road Routing: OSRM driving route with full street-following polyline, turn-by-turn steps & ETA
 * - Live GPS tracking: tracks closest route index, updates remaining distance/ETA, advances turns,
 *   detects arrival, and auto-reroutes cleanly if the driver deviates off-route.
 */
public final class NativeRouteManager {

    public interface RouteListener {
        void onRouteStateChanged();
    }

    public interface SearchCallback {
        void onSearchResults(List<SearchResult> results, String errorMessage);
    }

    // Maneuver arrow kinds rendered crisply on Page 3 & Mini Map turn banners
    public static final int ARROW_STRAIGHT = 0;
    public static final int ARROW_LEFT = 1;
    public static final int ARROW_SLIGHT_LEFT = 2;
    public static final int ARROW_RIGHT = 3;
    public static final int ARROW_SLIGHT_RIGHT = 4;
    public static final int ARROW_UTURN = 5;
    public static final int ARROW_ROUNDABOUT = 6;
    public static final int ARROW_ARRIVE = 7;

    public static final class SearchResult {
        public final String name;
        public final String subtitle;
        public final double lat;
        public final double lon;
        public final float distanceMeters;

        public SearchResult(String name, String subtitle, double lat, double lon, float distanceMeters) {
            this.name = name;
            this.subtitle = subtitle;
            this.lat = lat;
            this.lon = lon;
            this.distanceMeters = distanceMeters;
        }
    }

    public static final class RouteStep {
        public final int arrowKind;
        public final String instruction;
        public final String roadName;
        public final double distanceMeters;
        public final double durationSec;
        public final double lat;
        public final double lon;

        public RouteStep(
                int arrowKind,
                String instruction,
                String roadName,
                double distanceMeters,
                double durationSec,
                double lat,
                double lon) {
            this.arrowKind = arrowKind;
            this.instruction = instruction;
            this.roadName = roadName;
            this.distanceMeters = distanceMeters;
            this.durationSec = durationSec;
            this.lat = lat;
            this.lon = lon;
        }
    }

    public static final class ActiveRoute {
        public volatile String destName;
        public final double destLat;
        public final double destLon;
        public final double[] polyLats;
        public final double[] polyLons;
        public final double[] cumRemainingMeters;
        public final RouteStep[] steps;
        public final double totalDistanceMeters;
        public final double totalDurationSec;

        // Live driving progress fields (updated smoothly on GPS fixes)
        public volatile boolean navigatingStarted = false;
        public volatile int closestPolyIndex = 0;
        public volatile int currentStepIndex = 0;
        public volatile double remainingMeters;
        public volatile double remainingSec;
        public volatile double nextTurnMeters;
        public volatile boolean arrived = false;

        public ActiveRoute(
                String destName,
                double destLat,
                double destLon,
                double[] polyLats,
                double[] polyLons,
                RouteStep[] steps,
                double totalDistanceMeters,
                double totalDurationSec) {
            this.destName = destName;
            this.destLat = destLat;
            this.destLon = destLon;
            this.polyLats = polyLats;
            this.polyLons = polyLons;
            this.steps = steps;
            this.totalDistanceMeters = Math.max(1.0, totalDistanceMeters);
            this.totalDurationSec = Math.max(1.0, totalDurationSec);
            this.remainingMeters = this.totalDistanceMeters;
            this.remainingSec = this.totalDurationSec;
            this.nextTurnMeters = (steps != null && steps.length > 0) ? steps[0].distanceMeters : this.totalDistanceMeters;

            int n = polyLats.length;
            this.cumRemainingMeters = new double[n];
            double acc = 0.0;
            float[] distBuf = new float[1];
            for (int i = n - 2; i >= 0; i--) {
                Location.distanceBetween(polyLats[i], polyLons[i], polyLats[i + 1], polyLons[i + 1], distBuf);
                acc += Math.max(0.0, distBuf[0]);
                this.cumRemainingMeters[i] = acc;
            }
            if (steps != null && steps.length > 1) {
                this.currentStepIndex = 1; // Step 0 is "depart", Step 1 is the first upcoming maneuver
            }
        }

        public RouteStep getDisplayStep() {
            if (steps == null || steps.length == 0) return null;
            int idx = Math.max(0, Math.min(steps.length - 1, currentStepIndex));
            return steps[idx];
        }

        public int getDisplayArrowKind() {
            if (arrived) return ARROW_ARRIVE;
            RouteStep s = getDisplayStep();
            return s != null ? s.arrowKind : ARROW_STRAIGHT;
        }

        public String getDisplayInstruction() {
            if (arrived) return "ถึงปลายทางแล้ว · " + destName;
            RouteStep s = getDisplayStep();
            if (s != null && s.instruction != null && !s.instruction.isEmpty()) {
                return s.instruction;
            }
            return destName;
        }

        public String getDisplayTurnDistance() {
            if (arrived) return globalUseMiles ? "0 ft" : "0 ม.";
            return formatDistanceUnit(nextTurnMeters, globalUseMiles);
        }

        public String getEtaDurationLabel() {
            if (arrived) return "ถึงแล้ว";
            int mins = Math.max(1, (int) Math.round(remainingSec / 60.0));
            if (mins >= 60) {
                int hrs = mins / 60;
                int remM = mins % 60;
                return remM > 0 ? (hrs + " ชม. " + remM + " นาที") : (hrs + " ชม.");
            }
            return mins + " นาที";
        }

        public String getEtaDistanceAndClockLabel() {
            if (arrived) return destName;
            long arriveEpoch = System.currentTimeMillis() + Math.round(remainingSec * 1000.0);
            String etaClock = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(arriveEpoch));
            return formatDistanceUnit(remainingMeters, globalUseMiles) + " · " + etaClock + " น.";
        }

        public String getCompactEtaSummary() {
            if (arrived) return "ถึงปลายทางแล้ว";
            return getEtaDurationLabel() + " · " + getEtaDistanceAndClockLabel();
        }

        public String getMiniEtaSummary() {
            if (arrived) return "ถึงแล้ว";
            int mins = Math.max(1, (int) Math.round(remainingSec / 60.0));
            String durTxt = (mins >= 60) ? ((mins / 60) + " ชม. " + (mins % 60) + " น.") : (mins + " นาที");
            return durTxt + " · " + formatDistanceUnit(remainingMeters, globalUseMiles);
        }
    }

    private static volatile boolean globalUseMiles = false;

    private static final String PREFS_RECENT = "driveos_recent_dests";
    private static final String KEY_RECENTS_JSON = "recents_v1";
    private static final int MAX_RECENTS = 6;
    private static final int CONNECT_TIMEOUT_MS = 6_000;
    private static final int READ_TIMEOUT_MS = 8_000;
    private static final long REROUTE_COOLDOWN_MS = 14_000L;
    private static final double OFF_ROUTE_THRESHOLD_M = 85.0;
    private static final String USER_AGENT =
            "DriveOS-Launcher/beta-gmap-10 (Android Automotive; https://github.com/aos2458/launcher-driver-os)";

    private final Context appCtx;
    private final RouteListener listener;
    private final NavVoiceGuide voiceGuide;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService netExec = Executors.newFixedThreadPool(2);
    private final float[] distTmp = new float[1];

    // Real Google Maps Route Preferences (synced live from Navigation Setting)
    private volatile boolean avoidTolls = false;
    private volatile boolean avoidHighways = false;
    private volatile boolean avoidFerries = false;
    private volatile boolean autoRerouteEnabled = true;

    private volatile ActiveRoute activeRoute = null;
    private volatile boolean routingInProgress = false;
    private volatile String routingStatusLabel = "";
    private volatile int routeRequestGen = 0;
    private volatile long offRouteSinceMs = 0L;
    private volatile long lastRerouteMs = 0L;
    private volatile boolean destroyed = false;

    public NativeRouteManager(Context context, RouteListener listener) {
        this.appCtx = context.getApplicationContext();
        this.listener = listener;
        this.voiceGuide = new NavVoiceGuide(this.appCtx);
    }

    public void applyRouteOptions(
            boolean avoidTolls,
            boolean avoidHighways,
            boolean avoidFerries,
            boolean useMiles,
            int voiceMode,
            boolean autoReroute,
            double curLat,
            double curLon,
            boolean hasFix) {
        boolean exclChanged = (this.avoidTolls != avoidTolls)
                || (this.avoidHighways != avoidHighways)
                || (this.avoidFerries != avoidFerries);
        this.avoidTolls = avoidTolls;
        this.avoidHighways = avoidHighways;
        this.avoidFerries = avoidFerries;
        this.autoRerouteEnabled = autoReroute;
        globalUseMiles = useMiles;
        voiceGuide.setUseMiles(useMiles);
        voiceGuide.setVoiceMode(voiceMode);

        // If user toggled Avoid Tolls / Highways / Ferries while a route is active, immediately recalculate!
        ActiveRoute cur = activeRoute;
        if (exclChanged && cur != null && !cur.arrived && hasFix) {
            requestOsrmRoute(curLat, curLon, cur.destLat, cur.destLon, cur.destName, cur.navigatingStarted);
        } else {
            notifyListener();
        }
    }

    public int getVoiceMode() {
        return voiceGuide.getVoiceMode();
    }

    public boolean isUsingMiles() {
        return globalUseMiles;
    }

    public boolean isVoiceMuted() {
        return voiceGuide.isMuted();
    }

    public boolean toggleVoiceMute() {
        boolean muted = voiceGuide.toggleMute();
        notifyListener();
        return muted;
    }

    public void speakTrafficHazard(String phrase, float distanceMeters) {
        voiceGuide.announceTrafficHazard(phrase, distanceMeters);
    }

    public void speakReportConfirmed(String titleTh) {
        voiceGuide.announceReportConfirmed(titleTh);
    }

    public boolean startActiveNavigation() {
        ActiveRoute r = activeRoute;
        if (r == null) return false;
        r.navigatingStarted = true;
        voiceGuide.announceNavigationStart(r.destName, r.getDisplayInstruction());
        notifyListener();
        return true;
    }

    public ActiveRoute getActiveRoute() {
        return activeRoute;
    }

    public boolean isRoutingInProgress() {
        return routingInProgress;
    }

    public String getRoutingStatusLabel() {
        return routingStatusLabel;
    }

    public void clearRoute() {
        routeRequestGen++;
        activeRoute = null;
        routingInProgress = false;
        routingStatusLabel = "";
        offRouteSinceMs = 0L;
        voiceGuide.stopSpeaking();
        voiceGuide.resetRouteTracking();
        notifyListener();
    }

    public void destroy() {
        destroyed = true;
        routeRequestGen++;
        voiceGuide.destroy();
        try {
            netExec.shutdownNow();
        } catch (Throwable ignored) {}
    }

    public List<SearchResult> loadRecentDestinations(double fromLat, double fromLon) {
        ArrayList<SearchResult> out = new ArrayList<>();
        try {
            SharedPreferences sp = appCtx.getSharedPreferences(PREFS_RECENT, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY_RECENTS_JSON, "[]");
            JSONArray arr = new JSONArray(raw);
            float[] buf = new float[1];
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String name = o.optString("n", "").trim();
                String sub = o.optString("s", "").trim();
                double lat = o.optDouble("a", Double.NaN);
                double lon = o.optDouble("o", Double.NaN);
                if (name.isEmpty() || Double.isNaN(lat) || Double.isNaN(lon)) continue;
                Location.distanceBetween(fromLat, fromLon, lat, lon, buf);
                out.add(new SearchResult(name, sub, lat, lon, buf[0]));
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private void saveRecentDestination(String name, String subtitle, double lat, double lon) {
        if (name == null || name.trim().isEmpty()) return;
        try {
            SharedPreferences sp = appCtx.getSharedPreferences(PREFS_RECENT, Context.MODE_PRIVATE);
            JSONArray oldArr = new JSONArray(sp.getString(KEY_RECENTS_JSON, "[]"));
            JSONArray next = new JSONArray();
            JSONObject cur = new JSONObject();
            cur.put("n", name.trim());
            cur.put("s", subtitle != null ? subtitle.trim() : "");
            cur.put("a", lat);
            cur.put("o", lon);
            next.put(cur);

            for (int i = 0; i < oldArr.length() && next.length() < MAX_RECENTS; i++) {
                JSONObject o = oldArr.optJSONObject(i);
                if (o == null) continue;
                if (name.trim().equalsIgnoreCase(o.optString("n", ""))) continue;
                next.put(o);
            }
            sp.edit().putString(KEY_RECENTS_JSON, next.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public void searchPlacesAsync(
            final String query,
            final double nearLat,
            final double nearLon,
            final SearchCallback cb) {
        if (cb == null) return;
        final String clean = query != null ? query.trim() : "";
        if (clean.isEmpty()) {
            mainHandler.post(() -> cb.onSearchResults(loadRecentDestinations(nearLat, nearLon), ""));
            return;
        }
        netExec.execute(() -> {
            if (destroyed) return;
            ArrayList<SearchResult> results = new ArrayList<>();
            String err = "";
            try {
                fetchPhotonResults(clean, nearLat, nearLon, results);
            } catch (Throwable t) {
                err = "ค้นหาไม่สำเร็จ กรุณาตรวจสอบอินเทอร์เน็ต";
            }
            if (results.size() < 3) {
                try {
                    fetchNominatimResults(clean, nearLat, nearLon, results);
                    if (!results.isEmpty()) err = "";
                } catch (Throwable t) {
                    if (results.isEmpty() && err.isEmpty()) {
                        err = "ค้นหาไม่สำเร็จ กรุณาตรวจสอบอินเทอร์เน็ต";
                    }
                }
            }
            final String finalErr = results.isEmpty() ? (err.isEmpty() ? "ไม่พบสถานที่ที่ค้นหา" : err) : "";
            mainHandler.post(() -> {
                if (!destroyed) cb.onSearchResults(results, finalErr);
            });
        });
    }

    public void navigateToPlace(
            final double fromLat,
            final double fromLon,
            final double toLat,
            final double toLon,
            final String destName,
            final String destSubtitle,
            final boolean saveToRecents) {
        final String label = (destName != null && !destName.trim().isEmpty())
                ? destName.trim()
                : String.format(Locale.US, "%.4f, %.4f", toLat, toLon);
        if (saveToRecents) {
            saveRecentDestination(label, destSubtitle, toLat, toLon);
        }
        requestOsrmRoute(fromLat, fromLon, toLat, toLon, label, false);
    }

    public void navigateToPinnedLocation(
            final double fromLat,
            final double fromLon,
            final double toLat,
            final double toLon) {
        final String fallbackLbl = String.format(Locale.US, "หมุดปลายทาง (%.4f, %.4f)", toLat, toLon);
        final int gen = requestOsrmRoute(fromLat, fromLon, toLat, toLon, fallbackLbl, false);

        // Resolve human-readable Thai/English street/place name asynchronously
        netExec.execute(() -> {
            if (destroyed) return;
            try {
                String url = String.format(Locale.US,
                        "https://nominatim.openstreetmap.org/reverse?lat=%.6f&lon=%.6f&format=json&accept-language=th,en&zoom=17",
                        toLat, toLon);
                String body = httpGetText(url);
                if (body == null || body.isEmpty()) return;
                JSONObject o = new JSONObject(body);
                String name = o.optString("name", "").trim();
                JSONObject addr = o.optJSONObject("address");
                if (name.isEmpty() && addr != null) {
                    name = firstNonEmpty(
                            addr.optString("road", ""),
                            addr.optString("suburb", ""),
                            addr.optString("city_district", ""),
                            addr.optString("town", ""),
                            addr.optString("city", ""));
                }
                if (name.isEmpty()) {
                    String disp = o.optString("display_name", "").trim();
                    int comma = disp.indexOf(',');
                    name = (comma > 0) ? disp.substring(0, comma).trim() : disp;
                }
                if (!name.isEmpty() && gen == routeRequestGen) {
                    ActiveRoute r = activeRoute;
                    if (r != null) {
                        r.destName = name;
                        saveRecentDestination(name, String.format(Locale.US, "%.4f, %.4f", toLat, toLon), toLat, toLon);
                        notifyListener();
                    }
                }
            } catch (Throwable ignored) {}
        });
    }

    private int requestOsrmRoute(
            final double fromLat,
            final double fromLon,
            final double toLat,
            final double toLon,
            final String destName,
            final boolean isReroute) {
        final int gen = ++routeRequestGen;
        routingInProgress = true;
        routingStatusLabel = isReroute ? "กำลังคำนวณเส้นทางใหม่..." : ("กำลังคำนวณเส้นทางไป " + destName + "...");
        notifyListener();

        netExec.execute(() -> {
            if (destroyed || gen != routeRequestGen) return;
            ActiveRoute built = null;
            try {
                String baseUrl = String.format(Locale.US,
                        "https://router.project-osrm.org/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson&steps=true",
                        fromLon, fromLat, toLon, toLat);
                String excludeParam = buildOsrmExcludeParam();
                if (!excludeParam.isEmpty()) {
                    String bodyExcl = httpGetText(baseUrl + "&exclude=" + excludeParam);
                    if (bodyExcl != null && !bodyExcl.isEmpty()) {
                        built = parseOsrmResponse(bodyExcl, destName, toLat, toLon);
                    }
                }
                if (built == null) {
                    // Fallback gracefully if OSRM server does not support the specific exclude combination
                    String body = httpGetText(baseUrl);
                    if (body != null && !body.isEmpty()) {
                        built = parseOsrmResponse(body, destName, toLat, toLon);
                    }
                }
            } catch (Throwable ignored) {}

            // Offline/network fallback: draw direct bearing line if OSRM server is unreachable
            if (built == null) {
                float[] direct = new float[1];
                Location.distanceBetween(fromLat, fromLon, toLat, toLon, direct);
                double dM = Math.max(10.0, direct[0]);
                double estSec = Math.max(60.0, dM / 12.5); // ~45 km/h average urban estimate
                RouteStep[] fallbackSteps = new RouteStep[]{
                        new RouteStep(ARROW_STRAIGHT, "มุ่งหน้าสู่ " + destName, destName, dM, estSec, toLat, toLon)
                };
                built = new ActiveRoute(
                        destName, toLat, toLon,
                        new double[]{fromLat, toLat},
                        new double[]{fromLon, toLon},
                        fallbackSteps, dM, estSec);
            }

            if (destroyed || gen != routeRequestGen) return;
            if (isReroute) {
                built.navigatingStarted = true;
            }
            activeRoute = built;
            routingInProgress = false;
            routingStatusLabel = "";
            offRouteSinceMs = 0L;
            if (!isReroute) {
                voiceGuide.resetRouteTracking();
            }
            notifyListener();
        });
        return gen;
    }

    /**
     * Updates live remaining distance, ETA, upcoming maneuver step, arrival status,
     * and triggers smooth auto-reroute if the car deviates off-route while driving.
     */
    public boolean updateLiveGps(double carLat, double carLon, boolean hasFix) {
        ActiveRoute r = activeRoute;
        if (r == null || !hasFix || r.polyLats.length < 2) return false;

        // 1. Check arrival (< 35m from destination)
        Location.distanceBetween(carLat, carLon, r.destLat, r.destLon, distTmp);
        if (distTmp[0] <= 35f) {
            if (!r.arrived) {
                r.arrived = true;
                r.remainingMeters = 0.0;
                r.remainingSec = 0.0;
                r.nextTurnMeters = 0.0;
                if (r.navigatingStarted) {
                    voiceGuide.onLiveProgress(r.currentStepIndex, 0.0, "", true);
                }
                notifyListener();
                return true;
            }
            return false;
        }

        // 2. Find closest vertex on route polyline (search forward window first, then full fallback)
        int bestIdx = r.closestPolyIndex;
        double bestDist = Double.MAX_VALUE;
        int n = r.polyLats.length;
        int start = Math.max(0, r.closestPolyIndex - 6);
        int end = Math.min(n - 1, r.closestPolyIndex + 45);
        for (int i = start; i <= end; i++) {
            Location.distanceBetween(carLat, carLon, r.polyLats[i], r.polyLons[i], distTmp);
            if (distTmp[0] < bestDist) {
                bestDist = distTmp[0];
                bestIdx = i;
            }
        }
        if (bestDist > OFF_ROUTE_THRESHOLD_M) {
            for (int i = 0; i < n; i++) {
                Location.distanceBetween(carLat, carLon, r.polyLats[i], r.polyLons[i], distTmp);
                if (distTmp[0] < bestDist) {
                    bestDist = distTmp[0];
                    bestIdx = i;
                }
            }
        }

        r.closestPolyIndex = bestIdx;
        double remM = r.cumRemainingMeters[bestIdx] + Math.min(bestDist, 60.0);
        r.remainingMeters = Math.max(0.0, remM);
        double ratio = Math.max(0.0, Math.min(1.0, remM / Math.max(1.0, r.totalDistanceMeters)));
        r.remainingSec = Math.max(30.0, r.totalDurationSec * ratio);

        // 3. Advance upcoming Turn-by-Turn step cleanly as the car passes each maneuver point
        if (r.steps != null && r.steps.length > 0) {
            int cur = Math.max(0, Math.min(r.steps.length - 1, r.currentStepIndex));
            while (cur < r.steps.length - 1) {
                RouteStep st = r.steps[cur];
                Location.distanceBetween(carLat, carLon, st.lat, st.lon, distTmp);
                if (distTmp[0] < 28f) {
                    cur++;
                } else {
                    break;
                }
            }
            r.currentStepIndex = cur;
            RouteStep activeStep = r.steps[cur];
            Location.distanceBetween(carLat, carLon, activeStep.lat, activeStep.lon, distTmp);
            r.nextTurnMeters = Math.max(0.0, distTmp[0]);
            if (r.navigatingStarted) {
                voiceGuide.onLiveProgress(cur, r.nextTurnMeters, activeStep.instruction, false);
            }
        }

        // 4. Smart Auto-Reroute if enabled and car deviates > 85m off-route for >= 4 seconds
        long now = SystemClock.elapsedRealtime();
        if (autoRerouteEnabled && bestDist > OFF_ROUTE_THRESHOLD_M) {
            if (offRouteSinceMs == 0L) {
                offRouteSinceMs = now;
            } else if (!routingInProgress
                    && (now - offRouteSinceMs) >= 4_000L
                    && (now - lastRerouteMs) >= REROUTE_COOLDOWN_MS) {
                lastRerouteMs = now;
                offRouteSinceMs = 0L;
                if (r.navigatingStarted) {
                    voiceGuide.announceRerouting();
                }
                requestOsrmRoute(carLat, carLon, r.destLat, r.destLon, r.destName, true);
            }
        } else {
            offRouteSinceMs = 0L;
        }
        return true;
    }

    // -------------------------------------------------------------------------
    // JSON Parsers & HTTP Helpers
    // -------------------------------------------------------------------------

    private void fetchPhotonResults(
            String query, double nearLat, double nearLon, List<SearchResult> out) throws Exception {
        String enc = URLEncoder.encode(query, "UTF-8");
        String url = String.format(Locale.US,
                "https://photon.komoot.io/api/?q=%s&lat=%.5f&lon=%.5f&limit=6",
                enc, nearLat, nearLon);
        String body = httpGetText(url);
        if (body == null || body.isEmpty()) return;
        JSONObject root = new JSONObject(body);
        JSONArray features = root.optJSONArray("features");
        if (features == null) return;
        float[] buf = new float[1];
        for (int i = 0; i < features.length(); i++) {
            JSONObject f = features.optJSONObject(i);
            if (f == null) continue;
            JSONObject geom = f.optJSONObject("geometry");
            JSONObject props = f.optJSONObject("properties");
            if (geom == null || props == null) continue;
            JSONArray coords = geom.optJSONArray("coordinates");
            if (coords == null || coords.length() < 2) continue;
            double lon = coords.optDouble(0, Double.NaN);
            double lat = coords.optDouble(1, Double.NaN);
            if (Double.isNaN(lat) || Double.isNaN(lon)) continue;

            String name = firstNonEmpty(
                    props.optString("name", ""),
                    props.optString("street", ""),
                    props.optString("city", ""));
            if (name.isEmpty()) continue;

            StringBuilder sub = new StringBuilder();
            appendSep(sub, props.optString("street", ""));
            appendSep(sub, props.optString("district", ""));
            appendSep(sub, props.optString("city", ""));
            appendSep(sub, props.optString("state", ""));
            if (sub.length() == 0) {
                appendSep(sub, props.optString("country", ""));
            }

            if (isDuplicateNear(out, lat, lon)) continue;
            Location.distanceBetween(nearLat, nearLon, lat, lon, buf);
            out.add(new SearchResult(name, sub.toString(), lat, lon, buf[0]));
        }
    }

    private void fetchNominatimResults(
            String query, double nearLat, double nearLon, List<SearchResult> out) throws Exception {
        String enc = URLEncoder.encode(query, "UTF-8");
        String url = String.format(Locale.US,
                "https://nominatim.openstreetmap.org/search?q=%s&format=json&limit=6&accept-language=th,en",
                enc);
        String body = httpGetText(url);
        if (body == null || body.isEmpty()) return;
        JSONArray arr = new JSONArray(body);
        float[] buf = new float[1];
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            double lat = o.optDouble("lat", Double.NaN);
            double lon = o.optDouble("lon", Double.NaN);
            if (Double.isNaN(lat) || Double.isNaN(lon)) continue;
            String disp = o.optString("display_name", "").trim();
            if (disp.isEmpty()) continue;
            String name = o.optString("name", "").trim();
            String sub = disp;
            int comma = disp.indexOf(',');
            if (name.isEmpty()) {
                name = (comma > 0) ? disp.substring(0, comma).trim() : disp;
            }
            if (comma > 0 && disp.length() > comma + 1) {
                sub = disp.substring(comma + 1).trim();
            }
            if (isDuplicateNear(out, lat, lon)) continue;
            Location.distanceBetween(nearLat, nearLon, lat, lon, buf);
            out.add(new SearchResult(name, sub, lat, lon, buf[0]));
        }
    }

    private static ActiveRoute parseOsrmResponse(
            String json, String destName, double destLat, double destLon) throws Exception {
        JSONObject root = new JSONObject(json);
        if (!"Ok".equalsIgnoreCase(root.optString("code", ""))) return null;
        JSONArray routes = root.optJSONArray("routes");
        if (routes == null || routes.length() == 0) return null;
        JSONObject rt = routes.optJSONObject(0);
        if (rt == null) return null;

        double totalDist = rt.optDouble("distance", 0.0);
        double totalDur = rt.optDouble("duration", 0.0);
        JSONObject geom = rt.optJSONObject("geometry");
        JSONArray coords = (geom != null) ? geom.optJSONArray("coordinates") : null;
        if (coords == null || coords.length() < 2) return null;

        int n = coords.length();
        double[] lats = new double[n];
        double[] lons = new double[n];
        for (int i = 0; i < n; i++) {
            JSONArray pt = coords.optJSONArray(i);
            if (pt == null || pt.length() < 2) continue;
            lons[i] = pt.optDouble(0);
            lats[i] = pt.optDouble(1);
        }

        ArrayList<RouteStep> stepList = new ArrayList<>();
        JSONArray legs = rt.optJSONArray("legs");
        if (legs != null && legs.length() > 0) {
            JSONObject leg = legs.optJSONObject(0);
            JSONArray stepsArr = (leg != null) ? leg.optJSONArray("steps") : null;
            if (stepsArr != null) {
                for (int i = 0; i < stepsArr.length(); i++) {
                    JSONObject st = stepsArr.optJSONObject(i);
                    if (st == null) continue;
                    JSONObject man = st.optJSONObject("maneuver");
                    String type = (man != null) ? man.optString("type", "") : "";
                    String mod = (man != null) ? man.optString("modifier", "") : "";
                    String road = st.optString("name", "").trim();
                    double sDist = st.optDouble("distance", 0.0);
                    double sDur = st.optDouble("duration", 0.0);
                    double sLat = destLat;
                    double sLon = destLon;
                    JSONArray loc = (man != null) ? man.optJSONArray("location") : null;
                    if (loc != null && loc.length() >= 2) {
                        sLon = loc.optDouble(0, destLon);
                        sLat = loc.optDouble(1, destLat);
                    }
                    int arrow = classifyArrow(type, mod);
                    String instr = formatThaiInstruction(type, mod, road, destName);
                    stepList.add(new RouteStep(arrow, instr, road, sDist, sDur, sLat, sLon));
                }
            }
        }
        return new ActiveRoute(
                destName, destLat, destLon, lats, lons,
                stepList.toArray(new RouteStep[0]), totalDist, totalDur);
    }

    private static int classifyArrow(String type, String modifier) {
        String t = type != null ? type.toLowerCase(Locale.US) : "";
        String m = modifier != null ? modifier.toLowerCase(Locale.US) : "";
        if ("arrive".equals(t)) return ARROW_ARRIVE;
        if ("roundabout".equals(t) || "rotary".equals(t) || "exit roundabout".equals(t) || "exit rotary".equals(t)) {
            return ARROW_ROUNDABOUT;
        }
        if ("uturn".equals(m)) return ARROW_UTURN;
        if (m.contains("slight left")) return ARROW_SLIGHT_LEFT;
        if (m.contains("left")) return ARROW_LEFT;
        if (m.contains("slight right")) return ARROW_SLIGHT_RIGHT;
        if (m.contains("right")) return ARROW_RIGHT;
        return ARROW_STRAIGHT;
    }

    private static String formatThaiInstruction(String type, String modifier, String road, String destName) {
        String t = type != null ? type.toLowerCase(Locale.US) : "";
        String m = modifier != null ? modifier.toLowerCase(Locale.US) : "";
        String rSuffix = (road != null && !road.isEmpty()) ? (" " + road) : "";
        if ("arrive".equals(t)) return "ถึงปลายทาง " + destName;
        if ("depart".equals(t)) return "มุ่งหน้า" + (rSuffix.isEmpty() ? ("สู่ " + destName) : rSuffix);
        if ("roundabout".equals(t) || "rotary".equals(t)) return "เข้าวงเวียน" + rSuffix;
        if ("exit roundabout".equals(t) || "exit rotary".equals(t)) return "ออกจากวงเวียน" + rSuffix;
        if ("uturn".equals(m)) return "กลับรถ" + rSuffix;
        if (m.contains("sharp left")) return "เลี้ยวซ้ายหักศอก" + rSuffix;
        if (m.contains("slight left")) return "เบี่ยงซ้าย" + rSuffix;
        if (m.contains("left")) return "เลี้ยวซ้าย" + rSuffix;
        if (m.contains("sharp right")) return "เลี้ยวขวาหักศอก" + rSuffix;
        if (m.contains("slight right")) return "เบี่ยงขวา" + rSuffix;
        if (m.contains("right")) return "เลี้ยวขวา" + rSuffix;
        if ("merge".equals(t)) return "เข้าสู่" + (rSuffix.isEmpty() ? "ทางหลัก" : rSuffix);
        if ("on ramp".equals(t) || "off ramp".equals(t)) return "ใช้ทางเชื่อม" + rSuffix;
        return "ตรงไป" + rSuffix;
    }

    private String buildOsrmExcludeParam() {
        StringBuilder sb = new StringBuilder();
        if (avoidTolls) sb.append("toll");
        if (avoidHighways) {
            if (sb.length() > 0) sb.append(',');
            sb.append("motorway");
        }
        if (avoidFerries) {
            if (sb.length() > 0) sb.append(',');
            sb.append("ferry");
        }
        return sb.toString();
    }

    public static String formatDistanceTh(double meters) {
        return formatDistanceUnit(meters, globalUseMiles);
    }

    public static String formatDistanceUnit(double meters, boolean milesMode) {
        if (milesMode) {
            double miles = meters / 1609.344;
            if (miles < 0.2) {
                int ft = Math.max(50, ((int) Math.round((meters * 3.28084) / 50.0)) * 50);
                if (meters < 20.0) ft = Math.max(0, (int) Math.round(meters * 3.28084));
                return ft + " ft";
            }
            if (miles < 100.0) {
                return String.format(Locale.US, "%.1f mi", miles);
            }
            return String.format(Locale.US, "%.0f mi", miles);
        }
        if (meters < 1000.0) {
            int m = Math.max(10, ((int) Math.round(meters / 10.0)) * 10);
            if (meters < 50.0) m = Math.max(0, (int) Math.round(meters));
            return m + " ม.";
        }
        double km = meters / 1000.0;
        if (km < 100.0) {
            return String.format(Locale.US, "%.1f กม.", km);
        }
        return String.format(Locale.US, "%.0f กม.", km);
    }

    private static boolean isDuplicateNear(List<SearchResult> list, double lat, double lon) {
        float[] buf = new float[1];
        for (int i = 0; i < list.size(); i++) {
            SearchResult r = list.get(i);
            Location.distanceBetween(r.lat, r.lon, lat, lon, buf);
            if (buf[0] < 80f) return true;
        }
        return false;
    }

    private static void appendSep(StringBuilder sb, String part) {
        if (part == null) return;
        String t = part.trim();
        if (t.isEmpty()) return;
        if (sb.length() > 0) sb.append(", ");
        sb.append(t);
    }

    private static String firstNonEmpty(String... vals) {
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }

    private String httpGetText(String urlStr) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "application/json");
            if (conn.getResponseCode() != 200) return null;
            in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[4096];
            int read;
            while ((read = in.read(buf)) != -1) {
                bos.write(buf, 0, read);
                if (bos.size() > 512 * 1024) break;
            }
            return bos.toString("UTF-8");
        } finally {
            if (in != null) {
                try { in.close(); } catch (Throwable ignored) {}
            }
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    private void notifyListener() {
        mainHandler.post(() -> {
            if (!destroyed && listener != null) {
                listener.onRouteStateChanged();
            }
        });
    }
}
