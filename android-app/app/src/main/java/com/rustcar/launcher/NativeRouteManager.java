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

    public interface PlaceDetailsCallback {
        void onPlaceDetailsResolved(PlaceDetails details);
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

    public static final class PlaceDetails {
        public final String name;
        public final String category;
        public final String address;
        public final float rating;
        public final int reviewCount;
        public final String openStatus;
        public final String phone;
        public final double lat;
        public final double lon;
        public final float distanceMeters;
        public final boolean isPoiPin;
        public final String plusCode;
        public final String[] photoUrls;

        public PlaceDetails(
                String name,
                String category,
                String address,
                float rating,
                int reviewCount,
                String openStatus,
                String phone,
                double lat,
                double lon,
                float distanceMeters,
                boolean isPoiPin) {
            this(name, category, address, rating, reviewCount, openStatus, phone,
                    lat, lon, distanceMeters, isPoiPin, "", new String[0]);
        }

        public PlaceDetails(
                String name,
                String category,
                String address,
                float rating,
                int reviewCount,
                String openStatus,
                String phone,
                double lat,
                double lon,
                float distanceMeters,
                boolean isPoiPin,
                String plusCode,
                String[] photoUrls) {
            this.name = name != null ? name : "";
            this.category = category != null ? category : "";
            this.address = address != null ? address : "";
            this.rating = rating;
            this.reviewCount = reviewCount;
            this.openStatus = openStatus != null ? openStatus : "";
            this.phone = phone != null ? phone : "";
            this.lat = lat;
            this.lon = lon;
            this.distanceMeters = distanceMeters;
            this.isPoiPin = isPoiPin;
            this.plusCode = plusCode != null ? plusCode : "";
            this.photoUrls = photoUrls != null ? photoUrls : new String[0];
        }

        public int getEstDriveMinutes() {
            return Math.max(1, Math.round(distanceMeters / 720f));
        }
    }

    public static final class SearchResult {
        public final String name;
        public final String subtitle;
        public final String category;
        public final float rating;
        public final int reviewCount;
        public final String phone;
        public final String openStatus;
        public final double lat;
        public final double lon;
        public final float distanceMeters;
        public final boolean isQuerySuggestion;
        public final String plusCode;
        public final String[] photoUrls;

        public SearchResult(String name, String subtitle, double lat, double lon, float distanceMeters) {
            this(name, subtitle, "", 0f, 0, "", "", lat, lon, distanceMeters, false, "", new String[0]);
        }

        public SearchResult(
                String name,
                String subtitle,
                String category,
                float rating,
                int reviewCount,
                String phone,
                String openStatus,
                double lat,
                double lon,
                float distanceMeters,
                boolean isQuerySuggestion) {
            this(name, subtitle, category, rating, reviewCount, phone, openStatus,
                    lat, lon, distanceMeters, isQuerySuggestion, "", new String[0]);
        }

        public SearchResult(
                String name,
                String subtitle,
                String category,
                float rating,
                int reviewCount,
                String phone,
                String openStatus,
                double lat,
                double lon,
                float distanceMeters,
                boolean isQuerySuggestion,
                String plusCode,
                String[] photoUrls) {
            this.name = name != null ? name : "";
            this.subtitle = subtitle != null ? subtitle : "";
            this.category = category != null ? category : "";
            this.rating = rating;
            this.reviewCount = reviewCount;
            this.phone = phone != null ? phone : "";
            this.openStatus = openStatus != null ? openStatus : "";
            this.lat = lat;
            this.lon = lon;
            this.distanceMeters = distanceMeters;
            this.isQuerySuggestion = isQuerySuggestion;
            this.plusCode = plusCode != null ? plusCode : "";
            this.photoUrls = photoUrls != null ? photoUrls : new String[0];
        }
    }

    public static final class RoadSign {
        public static final int KIND_SHARP_LEFT = 0;
        public static final int KIND_SHARP_RIGHT = 1;
        public static final int KIND_SPEED_CAMERA = 2;
        public static final int KIND_TOLL = 3;
        public static final int KIND_RAILWAY = 4;
        public static final int KIND_CONSTRUCTION = 5;
        public static final int KIND_UTURN = 6;
        public static final int KIND_ROUNDABOUT = 7;

        public final String id;
        public final int kind;
        public final double lat;
        public final double lon;
        public final int polyIndex;
        public final String titleTh;
        public final String detailTh;

        public RoadSign(
                String id, int kind, double lat, double lon, int polyIndex, String titleTh, String detailTh) {
            this.id = id != null ? id : "";
            this.kind = kind;
            this.lat = lat;
            this.lon = lon;
            this.polyIndex = polyIndex;
            this.titleTh = titleTh != null ? titleTh : "";
            this.detailTh = detailTh != null ? detailTh : "";
        }

        public int getAccentColor() {
            switch (kind) {
                case KIND_SPEED_CAMERA: return 0xFF60A5FA;
                case KIND_TOLL:         return 0xFF38BDF8;
                case KIND_CONSTRUCTION: return 0xFFF97316;
                case KIND_RAILWAY:      return 0xFFEF4444;
                default:                return 0xFFF59E0B;
            }
        }
    }

    public static final class AltRoute {
        public final double[] polyLats;
        public final double[] polyLons;
        public final RouteStep[] steps;
        public final double totalDistanceMeters;
        public final double totalDurationSec;
        public final String deltaLabelTh;
        public final double labelLat;
        public final double labelLon;

        public AltRoute(
                double[] polyLats,
                double[] polyLons,
                RouteStep[] steps,
                double totalDistanceMeters,
                double totalDurationSec,
                String deltaLabelTh,
                double labelLat,
                double labelLon) {
            this.polyLats = polyLats;
            this.polyLons = polyLons;
            this.steps = steps;
            this.totalDistanceMeters = Math.max(1.0, totalDistanceMeters);
            this.totalDurationSec = Math.max(1.0, totalDurationSec);
            this.deltaLabelTh = deltaLabelTh != null ? deltaLabelTh : "";
            this.labelLat = labelLat;
            this.labelLon = labelLon;
        }
    }

    public static final class RouteStep {
        public final int arrowKind;
        public final String instruction;
        public final String roadName;
        public final String highwayRef;
        public final double distanceMeters;
        public final double durationSec;
        public final double lat;
        public final double lon;
        public int polyIndex = 0;

        public RouteStep(
                int arrowKind,
                String instruction,
                String roadName,
                double distanceMeters,
                double durationSec,
                double lat,
                double lon) {
            this(arrowKind, instruction, roadName, "", distanceMeters, durationSec, lat, lon);
        }

        public RouteStep(
                int arrowKind,
                String instruction,
                String roadName,
                String highwayRef,
                double distanceMeters,
                double durationSec,
                double lat,
                double lon) {
            this.arrowKind = arrowKind;
            this.instruction = instruction;
            this.roadName = roadName != null ? roadName : "";
            this.highwayRef = (highwayRef != null && !highwayRef.isEmpty())
                    ? highwayRef : extractHighwayRefFromRoad(this.roadName);
            this.distanceMeters = distanceMeters;
            this.durationSec = durationSec;
            this.lat = lat;
            this.lon = lon;
        }

        private static String extractHighwayRefFromRoad(String road) {
            if (road == null || road.isEmpty()) return "";
            String[] toks = road.split("[\\s,/]+");
            for (int i = 0; i < toks.length; i++) {
                String t = toks[i].trim();
                if (t.matches("\\d{1,4}") || t.matches("[ก-ฮ]{1,3}\\.\\d{3,4}")) {
                    return t;
                }
            }
            return "";
        }

        public String getShortActionLabel() {
            if (roadName != null && !roadName.isEmpty()) return roadName;
            if (instruction != null && !instruction.isEmpty()) return instruction;
            switch (arrowKind) {
                case ARROW_LEFT:         return "เลี้ยวซ้าย";
                case ARROW_SLIGHT_LEFT:  return "เบี่ยงซ้าย";
                case ARROW_RIGHT:        return "เลี้ยวขวา";
                case ARROW_SLIGHT_RIGHT: return "เบี่ยงขวา";
                case ARROW_UTURN:        return "กลับรถ";
                case ARROW_ROUNDABOUT:   return "เข้าวงเวียน";
                case ARROW_ARRIVE:       return "ถึงปลายทาง";
                default:                 return "ตรงไป";
            }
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
        public volatile List<RoadSign> roadSigns = new ArrayList<>();
        public volatile List<AltRoute> altRoutes = new ArrayList<>();
        public volatile String destOpenStatus = "";
        public volatile boolean closedWarningDismissed = false;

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
            if (steps != null && steps.length > 0 && n >= 2) {
                // Map every RouteStep monotonically to its exact polyline vertex for 3D on-road turn arrows
                int searchFrom = 0;
                for (int s = 0; s < steps.length; s++) {
                    RouteStep st = steps[s];
                    int bestIdx = searchFrom;
                    double bestD2 = Double.MAX_VALUE;
                    for (int k = searchFrom; k < n; k++) {
                        double dLat = polyLats[k] - st.lat;
                        double dLon = polyLons[k] - st.lon;
                        double d2 = dLat * dLat + dLon * dLon;
                        if (d2 < bestD2) {
                            bestD2 = d2;
                            bestIdx = k;
                        }
                    }
                    st.polyIndex = bestIdx;
                    searchFrom = bestIdx;
                }
            }
            if (steps != null && steps.length > 1) {
                this.currentStepIndex = 1; // Step 0 is "depart", Step 1 is the first upcoming maneuver
            }
            this.roadSigns = buildInitialRoadSigns(polyLats, polyLons, this.cumRemainingMeters, steps);
        }

        public RouteStep getDisplayStep() {
            if (steps == null || steps.length == 0) return null;
            int idx = Math.max(0, Math.min(steps.length - 1, currentStepIndex));
            return steps[idx];
        }

        public RouteStep getNextAfterDisplayStep() {
            if (arrived || steps == null || steps.length < 2) return null;
            int nextIdx = Math.max(0, currentStepIndex) + 1;
            if (nextIdx >= steps.length) return null;
            return steps[nextIdx];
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

        public String getDisplayHighwayRef() {
            if (arrived) return "";
            RouteStep s = getDisplayStep();
            return (s != null && s.highwayRef != null) ? s.highwayRef : "";
        }

        public String getCurrentRoadName() {
            if (steps == null || steps.length == 0) return "";
            int idx = Math.max(0, Math.min(steps.length - 1, currentStepIndex - 1));
            RouteStep prev = steps[idx];
            if (prev != null) {
                if (prev.roadName != null && !prev.roadName.isEmpty()) return prev.roadName;
                if (prev.highwayRef != null && !prev.highwayRef.isEmpty()) return "ทางหลวง " + prev.highwayRef;
            }
            RouteStep cur = getDisplayStep();
            if (cur != null) {
                if (cur.roadName != null && !cur.roadName.isEmpty()) return cur.roadName;
                if (cur.highwayRef != null && !cur.highwayRef.isEmpty()) return "ทางหลวง " + cur.highwayRef;
            }
            return "";
        }

        public boolean shouldShowClosedArrivalWarning() {
            if (closedWarningDismissed || arrived || destOpenStatus == null || destOpenStatus.isEmpty()) {
                return false;
            }
            return destOpenStatus.startsWith("ปิด") || destOpenStatus.startsWith("Closed");
        }

        public String getArrivalClockOnly() {
            long arriveEpoch = System.currentTimeMillis() + Math.round(remainingSec * 1000.0);
            return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(arriveEpoch)) + " น.";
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
            "DriveOS-Launcher/beta-gmap-18 (Android Automotive; https://github.com/aos2458/launcher-driver-os)";
    private static final String GMAP_WEB_UA =
            "Mozilla/5.0 (Linux; Android 11; DriveOS beta-gmap-18) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    private final Context appCtx;
    private final RouteListener listener;
    private final NavVoiceGuide voiceGuide;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService netExec = Executors.newFixedThreadPool(4);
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

    /**
     * Real-time Google Maps type-ahead autocomplete (handles Thai typos, abbreviations, partial names, and local POIs).
     */
    public void suggestPlacesAsync(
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
            ArrayList<SearchResult> out = new ArrayList<>();
            SearchResult coordMatch = tryParseDirectCoordinates(clean, nearLat, nearLon);
            if (coordMatch != null) {
                out.add(coordMatch);
            }
            try {
                fetchGoogleSuggestResults(clean, nearLat, nearLon, out);
            } catch (Throwable ignored) {}
            if (out.isEmpty()) {
                try {
                    fetchGoogleMapsSearchResults(clean, nearLat, nearLon, 18000, 6, out);
                } catch (Throwable ignored) {}
            }
            if (out.isEmpty()) {
                try {
                    fetchArcGisResults(clean, nearLat, nearLon, out);
                } catch (Throwable ignored) {}
            }
            mainHandler.post(() -> {
                if (!destroyed) cb.onSearchResults(out, "");
            });
        });
    }

    /**
     * Full Google Maps-grade place search:
     * 1. Direct lat/lon coordinate detection
     * 2. Real Google Maps Place Search (fuzzy Thai/English, typos, abbreviations, local shops, ratings, hours, phones)
     * 3. ArcGIS World GeocodeServer fallback
     * 4. Photon + Nominatim OSM fallback
     */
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

            SearchResult coordMatch = tryParseDirectCoordinates(clean, nearLat, nearLon);
            if (coordMatch != null) {
                results.add(coordMatch);
            }

            try {
                fetchGoogleMapsSearchResults(clean, nearLat, nearLon, 25000, 10, results);
            } catch (Throwable t) {
                err = "ค้นหาไม่สำเร็จ กรุณาตรวจสอบอินเทอร์เน็ต";
            }

            if (results.size() < 2) {
                try {
                    fetchGoogleSuggestDirectCoords(clean, nearLat, nearLon, results);
                } catch (Throwable ignored) {}
            }

            if (results.size() < 2) {
                try {
                    fetchArcGisResults(clean, nearLat, nearLon, results);
                    if (!results.isEmpty()) err = "";
                } catch (Throwable ignored) {}
            }

            if (results.isEmpty()) {
                try {
                    fetchPhotonResults(clean, nearLat, nearLon, results);
                    if (!results.isEmpty()) err = "";
                } catch (Throwable ignored) {}
            }

            if (results.isEmpty()) {
                try {
                    fetchNominatimResults(clean, nearLat, nearLon, results);
                    if (!results.isEmpty()) err = "";
                } catch (Throwable t) {
                    if (err.isEmpty()) {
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

    /**
     * Long-press Google Maps pin inspection:
     * Snaps to existing Google Maps POI pins at (pinLat, pinLon) via Google Maps reveal,
     * enriches with real star rating, review count, live open/closed hours, and phone number!
     */
    public void inspectLocationAsync(
            final double pinLat,
            final double pinLon,
            final int mapZoomInt,
            final double carLat,
            final double carLon,
            final PlaceDetailsCallback cb) {
        if (cb == null) return;
        netExec.execute(() -> {
            if (destroyed) return;
            PlaceDetails resolved = null;
            try {
                resolved = fetchGooglePinRevealAndEnrich(pinLat, pinLon, mapZoomInt, carLat, carLon);
            } catch (Throwable ignored) {}

            if (resolved == null) {
                try {
                    resolved = fetchNominatimReversePlace(pinLat, pinLon, carLat, carLon);
                } catch (Throwable ignored) {}
            }

            if (resolved == null) {
                float[] dBuf = new float[1];
                Location.distanceBetween(carLat, carLon, pinLat, pinLon, dBuf);
                String coord = String.format(Locale.US, "%.5f, %.5f", pinLat, pinLon);
                resolved = new PlaceDetails("หมุดที่เลือก", "", coord, 0f, 0, "", "", pinLat, pinLon, dBuf[0], false);
            }
            final PlaceDetails finalPlace = resolved;
            mainHandler.post(() -> {
                if (!destroyed) cb.onPlaceDetailsResolved(finalPlace);
            });
        });
    }

    public interface PhotoCallback {
        void onPhotoLoaded(android.graphics.Bitmap bitmap);
    }

    public void loadPlacePhotoAsync(final String photoUrl, final PhotoCallback cb) {
        if (cb == null || photoUrl == null || photoUrl.trim().isEmpty()) return;
        netExec.execute(() -> {
            if (destroyed) return;
            android.graphics.Bitmap bmp = null;
            HttpURLConnection conn = null;
            try {
                String u = photoUrl.trim();
                if (u.startsWith("//")) u = "https:" + u;
                conn = (HttpURLConnection) new URL(u).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setRequestProperty("User-Agent", GMAP_WEB_UA);
                if (conn.getResponseCode() == 200) {
                    InputStream in = conn.getInputStream();
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int r;
                    int total = 0;
                    while ((r = in.read(buf)) > 0 && total < 320 * 1024) {
                        baos.write(buf, 0, r);
                        total += r;
                    }
                    in.close();
                    byte[] bytes = baos.toByteArray();
                    android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
                    opts.inPreferredConfig = android.graphics.Bitmap.Config.RGB_565;
                    bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
                }
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) {
                    try { conn.disconnect(); } catch (Throwable ignored) {}
                }
            }
            final android.graphics.Bitmap finalBmp = bmp;
            mainHandler.post(() -> {
                if (!destroyed) cb.onPhotoLoaded(finalBmp);
            });
        });
    }

    public void dismissClosedArrivalWarning() {
        ActiveRoute r = activeRoute;
        if (r != null) {
            r.closedWarningDismissed = true;
            notifyListener();
        }
    }

    /** Promotes an Alternate Route (from map callout pill tap) to the Primary Active Route seamlessly! */
    public boolean selectAlternateRoute(int altIndex) {
        ActiveRoute cur = activeRoute;
        if (cur == null || cur.altRoutes == null || altIndex < 0 || altIndex >= cur.altRoutes.size()) {
            return false;
        }
        AltRoute chosen = cur.altRoutes.get(altIndex);
        ActiveRoute next = new ActiveRoute(
                cur.destName, cur.destLat, cur.destLon,
                chosen.polyLats, chosen.polyLons, chosen.steps,
                chosen.totalDistanceMeters, chosen.totalDurationSec);
        next.navigatingStarted = cur.navigatingStarted;
        next.destOpenStatus = cur.destOpenStatus;
        next.closedWarningDismissed = cur.closedWarningDismissed;

        // Rebuild alternate list containing the previous primary + remaining alternates with fresh delta labels!
        ArrayList<AltRoute> newAlts = new ArrayList<>();
        double[] prevPt = findBestAltLabelPoint(cur.polyLats, cur.polyLons, chosen.polyLats, chosen.polyLons);
        newAlts.add(new AltRoute(
                cur.polyLats, cur.polyLons, cur.steps,
                cur.totalDistanceMeters, cur.totalDurationSec,
                formatAltDeltaTh(cur.totalDurationSec - chosen.totalDurationSec),
                prevPt[0], prevPt[1]));
        for (int i = 0; i < cur.altRoutes.size(); i++) {
            if (i == altIndex) continue;
            AltRoute other = cur.altRoutes.get(i);
            double[] pt = findBestAltLabelPoint(other.polyLats, other.polyLons, chosen.polyLats, chosen.polyLons);
            newAlts.add(new AltRoute(
                    other.polyLats, other.polyLons, other.steps,
                    other.totalDistanceMeters, other.totalDurationSec,
                    formatAltDeltaTh(other.totalDurationSec - chosen.totalDurationSec),
                    pt[0], pt[1]));
        }
        next.altRoutes = newAlts;
        activeRoute = next;
        voiceGuide.resetRouteTracking();
        notifyListener();
        fetchRouteRoadSignsAsync(next, routeRequestGen);
        return true;
    }

    public void navigateToPlace(
            final double fromLat,
            final double fromLon,
            final double toLat,
            final double toLon,
            final String destName,
            final String destSubtitle,
            final boolean saveToRecents) {
        navigateToPlace(fromLat, fromLon, toLat, toLon, destName, destSubtitle, saveToRecents, "", false);
    }

    public void navigateToPlace(
            final double fromLat,
            final double fromLon,
            final double toLat,
            final double toLon,
            final String destName,
            final String destSubtitle,
            final boolean saveToRecents,
            final String destOpenStatus,
            final boolean startNavImmediately) {
        final String label = (destName != null && !destName.trim().isEmpty())
                ? destName.trim()
                : String.format(Locale.US, "%.4f, %.4f", toLat, toLon);
        if (saveToRecents) {
            saveRecentDestination(label, destSubtitle, toLat, toLon);
        }
        requestOsrmRoute(fromLat, fromLon, toLat, toLon, label, false, destOpenStatus, startNavImmediately);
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
        return requestOsrmRoute(fromLat, fromLon, toLat, toLon, destName, isReroute, "", isReroute);
    }

    private int requestOsrmRoute(
            final double fromLat,
            final double fromLon,
            final double toLat,
            final double toLon,
            final String destName,
            final boolean isReroute,
            final String destOpenStatus,
            final boolean autoStartNav) {
        final int gen = ++routeRequestGen;
        routingInProgress = true;
        routingStatusLabel = isReroute ? "กำลังคำนวณเส้นทางใหม่..." : ("กำลังคำนวณเส้นทางไป " + destName + "...");
        notifyListener();

        netExec.execute(() -> {
            if (destroyed || gen != routeRequestGen) return;
            ActiveRoute built = null;
            try {
                String baseUrl = String.format(Locale.US,
                        "https://router.project-osrm.org/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson&steps=true&alternatives=true",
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
            if (destOpenStatus != null && !destOpenStatus.isEmpty()) {
                built.destOpenStatus = destOpenStatus;
            }
            if (isReroute || autoStartNav) {
                built.navigatingStarted = true;
            }
            activeRoute = built;
            routingInProgress = false;
            routingStatusLabel = "";
            offRouteSinceMs = 0L;
            if (!isReroute) {
                voiceGuide.resetRouteTracking();
                if (autoStartNav) {
                    voiceGuide.announceNavigationStart(built.destName, built.getEtaDurationLabel());
                }
            }
            notifyListener();
            fetchRouteRoadSignsAsync(built, gen);
        });
        return gen;
    }

    /**
     * Derives real geometric highway warning signs directly from the OSRM route (U-turns, roundabouts,
     * and sharp open-road curves >= 64 deg) with generous spacing so the map stays clean & authoritative.
     */
    private static List<RoadSign> buildInitialRoadSigns(
            double[] lats, double[] lons, double[] cumRem, RouteStep[] steps) {
        ArrayList<RoadSign> out = new ArrayList<>();
        if (lats == null || lons == null || lats.length < 3) return out;
        int n = lats.length;

        // 1. Authoritative U-turn & Roundabout warning signs from real OSRM maneuver steps
        if (steps != null) {
            for (int i = 1; i < steps.length && out.size() < 12; i++) {
                RouteStep st = steps[i];
                if (st.arrowKind == ARROW_UTURN) {
                    out.add(new RoadSign(
                            "rs_uturn_" + st.polyIndex, RoadSign.KIND_UTURN,
                            st.lat, st.lon, st.polyIndex,
                            "จุดกลับรถข้างหน้า",
                            "ชะลอความเร็ว เตรียมชิดช่องทางกลับรถ"));
                } else if (st.arrowKind == ARROW_ROUNDABOUT) {
                    out.add(new RoadSign(
                            "rs_rab_" + st.polyIndex, RoadSign.KIND_ROUNDABOUT,
                            st.lat, st.lon, st.polyIndex,
                            "วงเวียนข้างหน้า",
                            "โปรดลดความเร็วและให้ทางรถในวงเวียน"));
                }
            }
        }

        // 2. Real open-road sharp curve detector (>= 64 deg bend over ~55m chord, skipping turn intersections)
        double lastCurveRem = Double.MAX_VALUE;
        for (int i = 2; i < n - 2 && out.size() < 16; i++) {
            double hereRem = cumRem[i];
            if (lastCurveRem - hereRem < 480.0) continue;

            // Find vertex ~45m behind and ~45m ahead
            int prevIdx = i - 1;
            while (prevIdx > 0 && (cumRem[prevIdx] - hereRem) < 42.0) prevIdx--;
            int nextIdx = i + 1;
            while (nextIdx < n - 1 && (hereRem - cumRem[nextIdx]) < 42.0) nextIdx++;
            if ((cumRem[prevIdx] - hereRem) < 28.0 || (hereRem - cumRem[nextIdx]) < 28.0) continue;

            // Skip vertices right on top of a normal intersection step (already gets a 3D white turn arrow!)
            boolean nearStep = false;
            if (steps != null) {
                for (int s = 0; s < steps.length; s++) {
                    if (Math.abs(steps[s].polyIndex - i) <= 2) {
                        nearStep = true;
                        break;
                    }
                }
            }
            if (nearStep) continue;

            double inBear = bearingBetweenDeg(lats[prevIdx], lons[prevIdx], lats[i], lons[i]);
            double outBear = bearingBetweenDeg(lats[i], lons[i], lats[nextIdx], lons[nextIdx]);
            double delta = ((outBear - inBear + 540.0) % 360.0) - 180.0;
            if (delta < -180.0) delta += 360.0;
            double absDelta = Math.abs(delta);
            if (absDelta >= 64.0 && absDelta <= 148.0) {
                boolean turnRight = delta > 0.0;
                out.add(new RoadSign(
                        "rs_curve_" + i,
                        turnRight ? RoadSign.KIND_SHARP_RIGHT : RoadSign.KIND_SHARP_LEFT,
                        lats[i], lons[i], i,
                        turnRight ? "โค้งหักศอกขวาข้างหน้า" : "โค้งหักศอกซ้ายข้างหน้า",
                        "โปรดลดความเร็วก่อนเข้าโค้งอันตราย"));
                lastCurveRem = hereRem;
            }
        }
        return out;
    }

    private static double bearingBetweenDeg(double lat1, double lon1, double lat2, double lon2) {
        double dLon = Math.toRadians(lon2 - lon1);
        double r1 = Math.toRadians(lat1);
        double r2 = Math.toRadians(lat2);
        double y = Math.sin(dLon) * Math.cos(r2);
        double x = Math.cos(r1) * Math.sin(r2) - Math.sin(r1) * Math.cos(r2) * Math.cos(dLon);
        double deg = Math.toDegrees(Math.atan2(y, x));
        return (deg + 360.0) % 360.0;
    }

    /**
     * Lightweight background Overpass lookup for REAL mapped Thai road warning signs along the route
     * (speed cameras, toll booths, railway crossings, active road construction), filtered within 48m of route.
     */
    private void fetchRouteRoadSignsAsync(final ActiveRoute route, final int gen) {
        if (route == null || route.polyLats == null || route.polyLats.length < 2) return;
        netExec.execute(() -> {
            if (destroyed || gen != routeRequestGen) return;
            try {
                double minLat = 90.0, maxLat = -90.0, minLon = 180.0, maxLon = -180.0;
                int n = route.polyLats.length;
                int step = Math.max(1, n / 120);
                for (int i = 0; i < n; i += step) {
                    double la = route.polyLats[i];
                    double lo = route.polyLons[i];
                    if (la < minLat) minLat = la;
                    if (la > maxLat) maxLat = la;
                    if (lo < minLon) minLon = lo;
                    if (lo > maxLon) maxLon = lo;
                }
                // Skip overly massive cross-country bbox (> 2.2 deg span) to keep Overpass query fast & polite
                if ((maxLat - minLat) > 2.2 || (maxLon - minLon) > 2.2) return;
                minLat -= 0.004; maxLat += 0.004;
                minLon -= 0.004; maxLon += 0.004;

                String q = String.format(Locale.US,
                        "[out:json][timeout:4];("
                                + "node[\"highway\"=\"speed_camera\"](%.5f,%.5f,%.5f,%.5f);"
                                + "node[\"barrier\"=\"toll_booth\"](%.5f,%.5f,%.5f,%.5f);"
                                + "node[\"railway\"=\"level_crossing\"](%.5f,%.5f,%.5f,%.5f);"
                                + "node[\"highway\"=\"construction\"](%.5f,%.5f,%.5f,%.5f);"
                                + ");out body 24;",
                        minLat, minLon, maxLat, maxLon,
                        minLat, minLon, maxLat, maxLon,
                        minLat, minLon, maxLat, maxLon,
                        minLat, minLon, maxLat, maxLon);
                String url = "https://overpass-api.de/api/interpreter?data=" + URLEncoder.encode(q, "UTF-8");
                String body = httpGetText(url);
                if (body == null || body.isEmpty() || destroyed || gen != routeRequestGen) return;

                JSONObject root = new JSONObject(body);
                JSONArray els = root.optJSONArray("elements");
                if (els == null || els.length() == 0) return;

                ArrayList<RoadSign> merged = new ArrayList<>(route.roadSigns);
                float[] dBuf = new float[1];
                int added = 0;
                for (int i = 0; i < els.length() && added < 16; i++) {
                    JSONObject el = els.optJSONObject(i);
                    if (el == null) continue;
                    double nLat = el.optDouble("lat", Double.NaN);
                    double nLon = el.optDouble("lon", Double.NaN);
                    if (Double.isNaN(nLat) || Double.isNaN(nLon)) continue;

                    // Verify node lies genuinely on/along this route (within 48m of polyline)
                    int bestPolyIdx = -1;
                    float bestM = 48f;
                    int stride = Math.max(1, n / 350);
                    for (int k = 0; k < n; k += stride) {
                        if (Math.abs(route.polyLats[k] - nLat) > 0.0012
                                || Math.abs(route.polyLons[k] - nLon) > 0.0012) continue;
                        Location.distanceBetween(nLat, nLon, route.polyLats[k], route.polyLons[k], dBuf);
                        if (dBuf[0] < bestM) {
                            bestM = dBuf[0];
                            bestPolyIdx = k;
                        }
                    }
                    if (bestPolyIdx < 0) continue;

                    JSONObject tags = el.optJSONObject("tags");
                    if (tags == null) continue;
                    long elId = el.optLong("id", i);
                    String hw = tags.optString("highway", "");
                    String bar = tags.optString("barrier", "");
                    String rw = tags.optString("railway", "");
                    String name = tags.optString("name", "").trim();
                    String maxSpd = tags.optString("maxspeed", "").trim();

                    RoadSign rs = null;
                    if ("speed_camera".equals(hw)) {
                        String det = !maxSpd.isEmpty()
                                ? ("จำกัดความเร็ว " + maxSpd + " กม./ชม. | ข้อมูลจุดกล้องบนเส้นทาง")
                                : "จุดกล้องตรวจจับความเร็ว โปรดควบคุมความเร็ว";
                        rs = new RoadSign("osm_cam_" + elId, RoadSign.KIND_SPEED_CAMERA,
                                nLat, nLon, bestPolyIdx, "กล้องจับความเร็วข้างหน้า", det);
                    } else if ("toll_booth".equals(bar)) {
                        String det = !name.isEmpty() ? ("ด่าน" + name + " | เตรียมชะลอเข้าช่องเก็บเงิน")
                                : "เตรียมชะลอความเร็วเข้าช่องทางด่านเก็บค่าผ่านทาง";
                        rs = new RoadSign("osm_toll_" + elId, RoadSign.KIND_TOLL,
                                nLat, nLon, bestPolyIdx, "ด่านเก็บค่าผ่านทางข้างหน้า", det);
                    } else if ("level_crossing".equals(rw)) {
                        rs = new RoadSign("osm_rail_" + elId, RoadSign.KIND_RAILWAY,
                                nLat, nLon, bestPolyIdx, "ทางข้ามทางรถไฟข้างหน้า",
                                "โปรดชะลอความเร็วและสังเกตสัญญาณรถไฟ");
                    } else if ("construction".equals(hw)) {
                        rs = new RoadSign("osm_con_" + elId, RoadSign.KIND_CONSTRUCTION,
                                nLat, nLon, bestPolyIdx, "จราจรชะลอตัวจากเขตก่อสร้าง",
                                "สาเหตุ: งานก่อสร้าง/ซ่อมบำรุงถนนตามแผนที่เส้นทาง");
                    }
                    if (rs != null) {
                        merged.add(rs);
                        added++;
                    }
                }
                if (added > 0 && !destroyed && gen == routeRequestGen) {
                    route.roadSigns = merged;
                    notifyListener();
                }
            } catch (Throwable ignored) {}
        });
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
    // Google Maps Live Search, Autocomplete, Pin Reveal & Fallback Parsers
    // -------------------------------------------------------------------------

    private static SearchResult tryParseDirectCoordinates(String q, double nearLat, double nearLon) {
        if (q == null) return null;
        String norm = q.trim().replace(" ", ",");
        String[] parts = norm.split(",+");
        if (parts.length != 2) return null;
        try {
            double lat = Double.parseDouble(parts[0].trim());
            double lon = Double.parseDouble(parts[1].trim());
            if (lat < -85.0 || lat > 85.0 || lon < -180.0 || lon > 180.0) return null;
            float[] buf = new float[1];
            Location.distanceBetween(nearLat, nearLon, lat, lon, buf);
            String label = String.format(Locale.US, "%.5f, %.5f", lat, lon);
            return new SearchResult("พิกัด " + label, "ตำแหน่งพิกัด GPS", "พิกัด", 0f, 0, "", "", lat, lon, buf[0], false);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void fetchGoogleSuggestResults(
            String query, double nearLat, double nearLon, List<SearchResult> out) throws Exception {
        String enc = URLEncoder.encode(query, "UTF-8");
        String url = String.format(Locale.US,
                "https://www.google.com/s?tbm=map&gs_ri=maps&suggest=p&authuser=0&hl=th&gl=th"
                        + "&pb=!2i14!4m12!1m3!1d15000!2d%.6f!3d%.6f!2m3!1f0!2f0!3f0!3m2!1i1024!2i600!4f13.1"
                        + "!7i8!10b1!12m1!1e1!16b0!17m1!3e1!20m1!2e1&q=%s",
                nearLon, nearLat, enc);
        String body = httpGetText(url, true);
        JSONArray root = parseGmapJsonArray(body);
        if (root == null || root.length() == 0) return;
        JSONArray first = root.optJSONArray(0);
        JSONArray items = (first != null && first.length() > 1) ? first.optJSONArray(1) : null;
        if (items == null) return;
        float[] buf = new float[1];
        for (int i = 0; i < items.length() && out.size() < 8; i++) {
            JSONArray it = items.optJSONArray(i);
            JSONArray c = (it != null && it.length() > 22) ? it.optJSONArray(22) : null;
            if (c == null) continue;
            JSONArray titleArr = c.optJSONArray(1);
            JSONArray fullArr = c.optJSONArray(0);
            String title = (titleArr != null && titleArr.length() > 0) ? titleArr.optString(0, "").trim() : "";
            if (title.isEmpty() && fullArr != null && fullArr.length() > 0) {
                title = fullArr.optString(0, "").trim();
            }
            if (title.isEmpty()) continue;
            JSONArray subArr = c.optJSONArray(2);
            String sub = (subArr != null && subArr.length() > 0) ? subArr.optString(0, "").trim() : "";
            JSONArray coordArr = (c.length() > 11) ? c.optJSONArray(11) : null;
            double lat = Double.NaN;
            double lon = Double.NaN;
            if (coordArr != null && coordArr.length() > 3) {
                lat = coordArr.optDouble(2, Double.NaN);
                lon = coordArr.optDouble(3, Double.NaN);
            }
            if (!Double.isNaN(lat) && !Double.isNaN(lon)) {
                if (isDuplicateNear(out, lat, lon)) continue;
                Location.distanceBetween(nearLat, nearLon, lat, lon, buf);
                out.add(new SearchResult(title, sub, "", 0f, 0, "", "", lat, lon, buf[0], false));
            } else {
                String cleanSub = "ดูสาขา".equals(sub) ? "ค้นหาสาขาใกล้เคียงทั้งหมด" : (sub.isEmpty() ? "แตะเพื่อค้นหาใน Google Maps" : sub);
                out.add(new SearchResult(title, cleanSub, "", 0f, 0, "", "", Double.NaN, Double.NaN, -1f, true));
            }
        }
    }

    private void fetchGoogleSuggestDirectCoords(
            String query, double nearLat, double nearLon, List<SearchResult> out) throws Exception {
        ArrayList<SearchResult> tmp = new ArrayList<>();
        fetchGoogleSuggestResults(query, nearLat, nearLon, tmp);
        for (int i = 0; i < tmp.size(); i++) {
            SearchResult r = tmp.get(i);
            if (!r.isQuerySuggestion && !Double.isNaN(r.lat) && !Double.isNaN(r.lon)
                    && !isDuplicateNear(out, r.lat, r.lon)) {
                out.add(r);
            }
        }
    }

    private void fetchGoogleMapsSearchResults(
            String query, double nearLat, double nearLon, int radiusMeters, int limit, List<SearchResult> out) throws Exception {
        String enc = URLEncoder.encode(query, "UTF-8");
        String url = String.format(Locale.US,
                "https://www.google.com/search?tbm=map&authuser=0&hl=th&gl=th&q=%s"
                        + "&pb=!4m12!1m3!1d%d!2d%.6f!3d%.6f!2m3!1f0!2f0!3f0!3m2!1i1024!2i600!4f13.1!7i%d!10b1",
                enc, radiusMeters, nearLon, nearLat, limit);
        String body = httpGetText(url, true);
        JSONArray root = parseGmapJsonArray(body);
        if (root == null || root.length() == 0) return;
        JSONArray first = root.optJSONArray(0);
        JSONArray items = (first != null && first.length() > 1) ? first.optJSONArray(1) : null;
        if (items == null) return;
        float[] buf = new float[1];
        for (int i = 0; i < items.length(); i++) {
            JSONArray it = items.optJSONArray(i);
            JSONArray p = (it != null && it.length() > 14) ? it.optJSONArray(14) : null;
            if (p == null) continue;
            SearchResult r = parseGmapPlaceArray(p, nearLat, nearLon, buf);
            if (r != null && !isDuplicateNear(out, r.lat, r.lon)) {
                out.add(r);
            }
        }
    }

    private PlaceDetails fetchGooglePinRevealAndEnrich(
            double pinLat, double pinLon, int mapZoomInt, double carLat, double carLon) throws Exception {
        int safeZoom = Math.max(11, Math.min(20, mapZoomInt));
        String url = String.format(Locale.US,
                "https://www.google.com/maps/preview/reveal?authuser=0&hl=th&gl=th"
                        + "&pb=!2m2!1d%.6f!2d%.6f!3m2!2d%.6f!3d%.6f!4m2!1i1024!2i600!5m1!2f%d",
                pinLon, pinLat, pinLon, pinLat, safeZoom);
        String body = httpGetText(url, true);
        JSONArray root = parseGmapJsonArray(body);
        if (root == null || root.length() == 0) return null;

        String name = "";
        String addr = "";
        String cat = "";
        double snappedLat = pinLat;
        double snappedLon = pinLon;

        JSONArray r0 = root.optJSONArray(0);
        if (r0 != null) {
            name = r0.optString(0, "").trim();
            addr = r0.optString(1, "").trim();
        }
        JSONArray r1 = (root.length() > 1) ? root.optJSONArray(1) : null;
        if (r1 != null && r1.length() > 2) {
            JSONArray c1 = r1.optJSONArray(2);
            if (c1 != null && c1.length() > 3) {
                double la = c1.optDouble(2, Double.NaN);
                double lo = c1.optDouble(3, Double.NaN);
                if (!Double.isNaN(la) && !Double.isNaN(lo)) {
                    snappedLat = la;
                    snappedLon = lo;
                }
            }
        }
        JSONArray p = (root.length() > 2) ? root.optJSONArray(2) : null;
        if (p != null) {
            String pName = (p.length() > 11) ? p.optString(11, "").trim() : "";
            if (!pName.isEmpty()) name = pName;
            JSONArray cats = (p.length() > 13) ? p.optJSONArray(13) : null;
            if (cats != null && cats.length() > 0) cat = cats.optString(0, "").trim();
            String pAddr = (p.length() > 39) ? p.optString(39, "").trim() : "";
            if (pAddr.isEmpty() && p.length() > 18) pAddr = p.optString(18, "").trim();
            if (!pAddr.isEmpty()) addr = pAddr;
            JSONArray pCoord = (p.length() > 9) ? p.optJSONArray(9) : null;
            if (pCoord != null && pCoord.length() > 3) {
                double la = pCoord.optDouble(2, Double.NaN);
                double lo = pCoord.optDouble(3, Double.NaN);
                if (!Double.isNaN(la) && !Double.isNaN(lo)) {
                    snappedLat = la;
                    snappedLon = lo;
                }
            }
        }

        boolean isPoiPin = !cat.isEmpty();
        float rating = 0f;
        int reviews = 0;
        String phone = "";
        String hours = "";
        String plusCode = "";
        ArrayList<String> photos = new ArrayList<>();

        // Extract Plus Code from rev[9][1][0] and real Google Street View HD thumbnail from rev[2][37]
        if (root.length() > 9) {
            JSONArray r9 = root.optJSONArray(9);
            if (r9 != null && r9.length() > 1) {
                JSONArray r91 = r9.optJSONArray(1);
                if (r91 != null && r91.length() > 0) {
                    plusCode = r91.optString(0, "").trim();
                }
            }
        }
        if (p != null) {
            extractPhotoUrlsFromPlaceArray(p, photos);
        }

        // Enrich real Google Maps POI pin with rating, reviews, live open/closed hours, Plus Code, photos & phone!
        if (!name.isEmpty()) {
            try {
                ArrayList<SearchResult> enriched = new ArrayList<>();
                fetchGoogleMapsSearchResults(name, snappedLat, snappedLon, 1800, 4, enriched);
                float[] checkDist = new float[1];
                for (int i = 0; i < enriched.size(); i++) {
                    SearchResult cand = enriched.get(i);
                    Location.distanceBetween(snappedLat, snappedLon, cand.lat, cand.lon, checkDist);
                    if (checkDist[0] <= 260f || cand.name.equalsIgnoreCase(name)) {
                        if (!cand.name.isEmpty()) name = cand.name;
                        if (!cand.category.isEmpty()) {
                            cat = cand.category;
                            isPoiPin = true;
                        }
                        if (!cand.subtitle.isEmpty()) addr = cand.subtitle;
                        if (cand.rating > 0.1f) {
                            rating = cand.rating;
                            reviews = cand.reviewCount;
                        }
                        if (!cand.phone.isEmpty()) phone = cand.phone;
                        if (!cand.openStatus.isEmpty()) hours = cand.openStatus;
                        if (plusCode.isEmpty() && !cand.plusCode.isEmpty()) plusCode = cand.plusCode;
                        if (cand.photoUrls != null) {
                            for (int pi = 0; pi < cand.photoUrls.length && photos.size() < 4; pi++) {
                                if (!photos.contains(cand.photoUrls[pi])) photos.add(cand.photoUrls[pi]);
                            }
                        }
                        snappedLat = cand.lat;
                        snappedLon = cand.lon;
                        break;
                    }
                }
            } catch (Throwable ignored) {}
        }

        if (name.isEmpty()) {
            name = !addr.isEmpty() ? addr : String.format(Locale.US, "หมุดที่เลือก (%.5f, %.5f)", snappedLat, snappedLon);
        }
        float[] distBuf = new float[1];
        Location.distanceBetween(carLat, carLon, snappedLat, snappedLon, distBuf);
        return new PlaceDetails(
                name, cat, addr, rating, reviews, hours, phone,
                snappedLat, snappedLon, distBuf[0], isPoiPin,
                plusCode, photos.toArray(new String[0]));
    }

    private PlaceDetails fetchNominatimReversePlace(
            double pinLat, double pinLon, double carLat, double carLon) throws Exception {
        String url = String.format(Locale.US,
                "https://nominatim.openstreetmap.org/reverse?lat=%.6f&lon=%.6f&format=json&accept-language=th,en&zoom=17",
                pinLat, pinLon);
        String body = httpGetText(url, false);
        if (body == null || body.isEmpty()) return null;
        JSONObject o = new JSONObject(body);
        String disp = o.optString("display_name", "").trim();
        String name = o.optString("name", "").trim();
        JSONObject addrObj = o.optJSONObject("address");
        if (name.isEmpty() && addrObj != null) {
            name = firstNonEmpty(
                    addrObj.optString("road", ""),
                    addrObj.optString("suburb", ""),
                    addrObj.optString("city_district", ""),
                    addrObj.optString("town", ""),
                    addrObj.optString("city", ""));
        }
        if (name.isEmpty() && !disp.isEmpty()) {
            int comma = disp.indexOf(',');
            name = (comma > 0) ? disp.substring(0, comma).trim() : disp;
        }
        if (name.isEmpty()) return null;
        float[] distBuf = new float[1];
        Location.distanceBetween(carLat, carLon, pinLat, pinLon, distBuf);
        return new PlaceDetails(name, "", disp, 0f, 0, "", "", pinLat, pinLon, distBuf[0], false);
    }

    private static JSONArray parseGmapJsonArray(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        String s = raw.trim();
        if (s.startsWith(")]}'")) {
            s = s.substring(4).trim();
        }
        if (!s.startsWith("[")) return null;
        try {
            return new JSONArray(s);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static SearchResult parseGmapPlaceArray(JSONArray p, double nearLat, double nearLon, float[] distBuf) {
        if (p == null || p.length() < 12) return null;
        JSONArray coords = (p.length() > 9) ? p.optJSONArray(9) : null;
        if (coords == null || coords.length() < 4) return null;
        double lat = coords.optDouble(2, Double.NaN);
        double lon = coords.optDouble(3, Double.NaN);
        if (Double.isNaN(lat) || Double.isNaN(lon)) return null;

        String name = p.optString(11, "").trim();
        if (name.isEmpty()) return null;

        String addr = "";
        if (p.length() > 39) addr = p.optString(39, "").trim();
        if (addr.isEmpty() && p.length() > 18) addr = p.optString(18, "").trim();
        if (addr.isEmpty() && p.length() > 2) {
            JSONArray addrLines = p.optJSONArray(2);
            if (addrLines != null) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < addrLines.length(); i++) {
                    appendSep(sb, addrLines.optString(i, ""));
                }
                addr = sb.toString();
            }
        }
        // Strip redundant duplicate place name prefix from Google's p[18] full address
        if (addr.startsWith(name + " ")) {
            addr = addr.substring(name.length()).trim();
        }

        String cat = "";
        JSONArray cats = (p.length() > 13) ? p.optJSONArray(13) : null;
        if (cats != null && cats.length() > 0) {
            cat = cats.optString(0, "").trim();
        }

        float rating = 0f;
        int reviews = 0;
        JSONArray ratArr = (p.length() > 4) ? p.optJSONArray(4) : null;
        if (ratArr != null) {
            double rVal = (ratArr.length() > 7) ? ratArr.optDouble(7, 0.0) : 0.0;
            if (!Double.isNaN(rVal) && rVal > 0.0 && rVal <= 5.0) {
                rating = (float) rVal;
            }
            if (ratArr.length() > 8) {
                reviews = Math.max(0, ratArr.optInt(8, 0));
            }
        }

        String phone = "";
        if (p.length() > 178) {
            JSONArray phWrap = p.optJSONArray(178);
            if (phWrap != null && phWrap.length() > 0) {
                JSONArray ph0 = phWrap.optJSONArray(0);
                if (ph0 != null && ph0.length() > 0) {
                    phone = ph0.optString(0, "").trim();
                }
            }
        }

        String hours = "";
        if (p.length() > 34) {
            JSONArray hWrap = p.optJSONArray(34);
            if (hWrap != null && hWrap.length() > 4) {
                JSONArray h4 = hWrap.optJSONArray(4);
                if (h4 != null) {
                    for (int i = 0; i < h4.length(); i++) {
                        String cand = h4.optString(i, "").trim();
                        if (!cand.isEmpty()) {
                            hours = cand;
                            break;
                        }
                    }
                }
            }
        }
        if (hours.isEmpty() && p.length() > 203) {
            hours = findOpenStatusText(p.optJSONArray(203));
        }

        String plusCode = "";
        if (p.length() > 183) {
            JSONArray pcWrap = p.optJSONArray(183);
            if (pcWrap != null && pcWrap.length() > 2) {
                JSONArray pc2 = pcWrap.optJSONArray(2);
                if (pc2 != null && pc2.length() > 1) {
                    JSONArray pc1 = pc2.optJSONArray(1);
                    if (pc1 != null && pc1.length() > 0) {
                        plusCode = pc1.optString(0, "").trim();
                    }
                }
            }
        }

        ArrayList<String> photoList = new ArrayList<>();
        extractPhotoUrlsFromPlaceArray(p, photoList);

        Location.distanceBetween(nearLat, nearLon, lat, lon, distBuf);
        return new SearchResult(
                name, addr, cat, rating, reviews, phone, hours,
                lat, lon, distBuf[0], false, plusCode, photoList.toArray(new String[0]));
    }

    private static void extractPhotoUrlsFromPlaceArray(JSONArray p, List<String> out) {
        if (p == null || out == null) return;
        // 1. Real Google Street View HD thumbnail (rev[2][37][0][i][6][0])
        if (p.length() > 37) {
            JSONArray p37 = p.optJSONArray(37);
            if (p37 != null && p37.length() > 0) {
                JSONArray items = p37.optJSONArray(0);
                if (items != null) {
                    for (int i = 0; i < items.length() && out.size() < 4; i++) {
                        JSONArray entry = items.optJSONArray(i);
                        JSONArray uArr = (entry != null && entry.length() > 6) ? entry.optJSONArray(6) : null;
                        String u = (uArr != null && uArr.length() > 0) ? uArr.optString(0, "").trim() : "";
                        u = upgradeGooglePhotoSize(u);
                        if (!u.isEmpty() && !out.contains(u)) out.add(u);
                    }
                }
            }
        }
        // 2. Real Google Maps storefront photos (p[204][0][i][1][2][0][0])
        if (p.length() > 204) {
            JSONArray p204 = p.optJSONArray(204);
            if (p204 != null && p204.length() > 0) {
                JSONArray grp = p204.optJSONArray(0);
                if (grp != null) {
                    for (int i = 0; i < grp.length() && out.size() < 4; i++) {
                        JSONArray item = grp.optJSONArray(i);
                        JSONArray a1 = (item != null && item.length() > 1) ? item.optJSONArray(1) : null;
                        JSONArray a2 = (a1 != null && a1.length() > 2) ? a1.optJSONArray(2) : null;
                        JSONArray a0 = (a2 != null && a2.length() > 0) ? a2.optJSONArray(0) : null;
                        String u = (a0 != null && a0.length() > 0) ? a0.optString(0, "").trim() : "";
                        u = upgradeGooglePhotoSize(u);
                        if (!u.isEmpty() && !out.contains(u)) out.add(u);
                    }
                }
            }
        }
    }

    private static String upgradeGooglePhotoSize(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        if (raw.contains("AAAAAAAAAAI") || raw.contains("/a-/") || raw.contains("/a/")) return "";
        String u = raw.startsWith("//") ? ("https:" + raw) : raw;
        if (u.contains("streetviewpixels-pa.googleapis.com")) {
            u = u.replaceAll("w=\\d+", "w=440").replaceAll("h=\\d+", "h=220");
            return u;
        }
        if (u.contains("googleusercontent.com")) {
            if (!u.contains("=w") && !u.contains("=s")) {
                u = u + "=w440-h240-k-no";
            }
            return u;
        }
        return "";
    }

    private static String findOpenStatusText(JSONArray arr) {
        if (arr == null) return "";
        for (int i = 0; i < arr.length(); i++) {
            Object el = arr.opt(i);
            if (el instanceof String) {
                String s = ((String) el).trim();
                if (s.startsWith("เปิด") || s.startsWith("ปิด") || s.startsWith("Open") || s.startsWith("Closed")) {
                    return s;
                }
            } else if (el instanceof JSONArray) {
                String found = findOpenStatusText((JSONArray) el);
                if (!found.isEmpty()) return found;
            }
        }
        return "";
    }

    private void fetchArcGisResults(
            String query, double nearLat, double nearLon, List<SearchResult> out) throws Exception {
        String enc = URLEncoder.encode(query, "UTF-8");
        String url = String.format(Locale.US,
                "https://geocode.arcgis.com/arcgis/rest/services/World/GeocodeServer/findAddressCandidates"
                        + "?SingleLine=%s&location=%.6f,%.6f&langCode=th&maxLocations=6&outFields=PlaceName,Place_addr,Type,Phone&f=json",
                enc, nearLon, nearLat);
        String body = httpGetText(url, false);
        if (body == null || body.isEmpty()) return;
        JSONObject root = new JSONObject(body);
        JSONArray cands = root.optJSONArray("candidates");
        if (cands == null) return;
        float[] buf = new float[1];
        for (int i = 0; i < cands.length(); i++) {
            JSONObject c = cands.optJSONObject(i);
            if (c == null) continue;
            JSONObject loc = c.optJSONObject("location");
            if (loc == null) continue;
            double lat = loc.optDouble("y", Double.NaN);
            double lon = loc.optDouble("x", Double.NaN);
            if (Double.isNaN(lat) || Double.isNaN(lon)) continue;
            JSONObject attrs = c.optJSONObject("attributes");
            String name = (attrs != null) ? attrs.optString("PlaceName", "").trim() : "";
            if (name.isEmpty()) name = c.optString("address", "").trim();
            if (name.isEmpty()) continue;
            String addr = (attrs != null) ? attrs.optString("Place_addr", "").trim() : "";
            if (addr.isEmpty()) addr = c.optString("address", "").trim();
            String type = (attrs != null) ? attrs.optString("Type", "").trim() : "";
            String phone = (attrs != null) ? attrs.optString("Phone", "").trim() : "";
            if (isDuplicateNear(out, lat, lon)) continue;
            Location.distanceBetween(nearLat, nearLon, lat, lon, buf);
            out.add(new SearchResult(name, addr, type, 0f, 0, phone, "", lat, lon, buf[0], false));
        }
    }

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

        ActiveRoute primary = parseSingleOsrmRoute(routes.optJSONObject(0), destName, destLat, destLon);
        if (primary == null) return null;

        // Parse up to 2 real Alternate Routes (e.g. "ช้ากว่า 1 นาที" / "เร็วกว่า 2 นาที")
        ArrayList<AltRoute> alts = new ArrayList<>();
        for (int rIdx = 1; rIdx < routes.length() && alts.size() < 2; rIdx++) {
            ActiveRoute altBuilt = parseSingleOsrmRoute(routes.optJSONObject(rIdx), destName, destLat, destLon);
            if (altBuilt == null) continue;
            double[] lblPt = findBestAltLabelPoint(
                    altBuilt.polyLats, altBuilt.polyLons, primary.polyLats, primary.polyLons);
            String deltaTxt = formatAltDeltaTh(altBuilt.totalDurationSec - primary.totalDurationSec);
            alts.add(new AltRoute(
                    altBuilt.polyLats, altBuilt.polyLons, altBuilt.steps,
                    altBuilt.totalDistanceMeters, altBuilt.totalDurationSec,
                    deltaTxt, lblPt[0], lblPt[1]));
        }
        primary.altRoutes = alts;
        return primary;
    }

    private static ActiveRoute parseSingleOsrmRoute(
            JSONObject rt, String destName, double destLat, double destLon) {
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
                    String ref = st.optString("ref", "").trim();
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
                    String instr = formatThaiInstruction(type, mod, road.isEmpty() ? ref : road, destName);
                    stepList.add(new RouteStep(arrow, instr, road, ref, sDist, sDur, sLat, sLon));
                }
            }
        }
        return new ActiveRoute(
                destName, destLat, destLon, lats, lons,
                stepList.toArray(new RouteStep[0]), totalDist, totalDur);
    }

    private static double[] findBestAltLabelPoint(
            double[] altLats, double[] altLons, double[] priLats, double[] priLons) {
        if (altLats == null || altLats.length == 0) return new double[]{0.0, 0.0};
        int n = altLats.length;
        int bestIdx = n / 2;
        double bestSep2 = -1.0;
        int start = Math.max(1, n / 6);
        int end = Math.min(n - 2, (n * 5) / 6);
        int strideAlt = Math.max(1, (end - start) / 28);
        int stridePri = Math.max(1, priLats.length / 40);
        for (int i = start; i <= end; i += strideAlt) {
            double la = altLats[i];
            double lo = altLons[i];
            double minD2 = Double.MAX_VALUE;
            for (int k = 0; k < priLats.length; k += stridePri) {
                double dLa = la - priLats[k];
                double dLo = lo - priLons[k];
                double d2 = dLa * dLa + dLo * dLo;
                if (d2 < minD2) minD2 = d2;
            }
            if (minD2 > bestSep2) {
                bestSep2 = minD2;
                bestIdx = i;
            }
        }
        return new double[]{altLats[bestIdx], altLons[bestIdx]};
    }

    private static String formatAltDeltaTh(double deltaSec) {
        int mins = (int) Math.round(deltaSec / 60.0);
        if (mins == 0) return "เวลาใกล้เคียงกัน";
        if (mins > 0) return "ช้ากว่า " + mins + " นาที";
        return "เร็วกว่า " + Math.abs(mins) + " นาที";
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
        if (Double.isNaN(lat) || Double.isNaN(lon)) return false;
        float[] buf = new float[1];
        for (int i = 0; i < list.size(); i++) {
            SearchResult r = list.get(i);
            if (r.isQuerySuggestion || Double.isNaN(r.lat) || Double.isNaN(r.lon)) continue;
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
        return httpGetText(urlStr, false);
    }

    private String httpGetText(String urlStr, boolean useGoogleBrowserHeaders) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", useGoogleBrowserHeaders ? GMAP_WEB_UA : USER_AGENT);
            conn.setRequestProperty("Accept", "*/*");
            conn.setRequestProperty("Accept-Language", "th-TH,th;q=0.9,en;q=0.8");
            if (conn.getResponseCode() != 200) return null;
            in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int read;
            while ((read = in.read(buf)) != -1) {
                bos.write(buf, 0, read);
                if (bos.size() > 768 * 1024) break;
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
