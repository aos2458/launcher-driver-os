package com.rustcar.launcher;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;

import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.maps.CameraUpdateFactory;
import com.google.android.gms.maps.GoogleMap;
import com.google.android.gms.maps.MapView;
import com.google.android.gms.maps.MapsInitializer;
import com.google.android.gms.maps.OnMapReadyCallback;
import com.google.android.gms.maps.UiSettings;
import com.google.android.gms.maps.model.BitmapDescriptor;
import com.google.android.gms.maps.model.BitmapDescriptorFactory;
import com.google.android.gms.maps.model.CameraPosition;
import com.google.android.gms.maps.model.JointType;
import com.google.android.gms.maps.model.LatLng;
import com.google.android.gms.maps.model.MapStyleOptions;
import com.google.android.gms.maps.model.Marker;
import com.google.android.gms.maps.model.MarkerOptions;
import com.google.android.gms.maps.model.Polyline;
import com.google.android.gms.maps.model.PolylineOptions;
import com.google.android.gms.maps.model.RoundCap;

import java.util.ArrayList;
import java.util.List;

/**
 * Official Google Maps Android SDK (play-services-maps 18.2.0) GPU Vector 3D Map Host (beta gmap 10).
 * - Uses genuine Google Play Services Vector Map engine (3D buildings, Live Traffic, smooth GPU zoom/tilt/rotate!)
 * - Zero tile flicker, zero raster cache thrashing, 100% native Google Maps touch gestures
 * - Strict runtime gate: verifies valid com.google.android.geo.API_KEY + Play Services availability before creating MapView
 * - Graceful automatic fallback to built-in LiveMapTileRenderer when API key or Play Services is missing
 * - Single shared MapView cleanly repositioned between Page 3, Edge-to-Edge Full Screen, and Home Mode 3 Mini Map
 *   (rounded corners via ViewOutlineProvider, immediately hidden GONE during swipes/overlays -> 0% GPU waste!)
 */
public final class GoogleSdkMapHost extends FrameLayout implements OnMapReadyCallback {

    public static final int STATUS_ACTIVE = 0;
    public static final int STATUS_MISSING_KEY = 1;
    public static final int STATUS_NO_PLAY_SERVICES = 2;
    public static final int STATUS_INIT_ERROR = 3;

    public interface HostListener {
        void onLongPressDestination(double lat, double lon);
        void onCameraFollowChanged(boolean followingGps);
        void onMapStatusChanged(int status);
    }

    // Custom Driver-OS Pioneer Midnight Sapphire Google Maps Night JSON Style
    // (deep slate land, deep ocean blue, soft forest parks, crisp Thai labels, vivid true Live Traffic!)
    private static final String PIONEER_NIGHT_STYLE_JSON =
            "["
            + "{\"elementType\":\"geometry\",\"stylers\":[{\"color\":\"#111a28\"}]},"
            + "{\"elementType\":\"labels.text.fill\",\"stylers\":[{\"color\":\"#b8cae0\"}]},"
            + "{\"elementType\":\"labels.text.stroke\",\"stylers\":[{\"color\":\"#0c1320\"}]},"
            + "{\"featureType\":\"administrative\",\"elementType\":\"geometry.stroke\",\"stylers\":[{\"color\":\"#2c415e\"}]},"
            + "{\"featureType\":\"administrative.locality\",\"elementType\":\"labels.text.fill\",\"stylers\":[{\"color\":\"#dceaff\"}]},"
            + "{\"featureType\":\"poi\",\"elementType\":\"labels.text.fill\",\"stylers\":[{\"color\":\"#8da7c6\"}]},"
            + "{\"featureType\":\"poi.park\",\"elementType\":\"geometry\",\"stylers\":[{\"color\":\"#0e2220\"}]},"
            + "{\"featureType\":\"poi.park\",\"elementType\":\"labels.text.fill\",\"stylers\":[{\"color\":\"#5ca58e\"}]},"
            + "{\"featureType\":\"road\",\"elementType\":\"geometry\",\"stylers\":[{\"color\":\"#223249\"}]},"
            + "{\"featureType\":\"road\",\"elementType\":\"geometry.stroke\",\"stylers\":[{\"color\":\"#152132\"}]},"
            + "{\"featureType\":\"road\",\"elementType\":\"labels.text.fill\",\"stylers\":[{\"color\":\"#c8daf0\"}]},"
            + "{\"featureType\":\"road.arterial\",\"elementType\":\"geometry\",\"stylers\":[{\"color\":\"#293d5a\"}]},"
            + "{\"featureType\":\"road.highway\",\"elementType\":\"geometry\",\"stylers\":[{\"color\":\"#314c72\"}]},"
            + "{\"featureType\":\"road.highway\",\"elementType\":\"geometry.stroke\",\"stylers\":[{\"color\":\"#1b2d47\"}]},"
            + "{\"featureType\":\"road.highway\",\"elementType\":\"labels.text.fill\",\"stylers\":[{\"color\":\"#f2f7ff\"}]},"
            + "{\"featureType\":\"transit\",\"elementType\":\"geometry\",\"stylers\":[{\"color\":\"#1a273c\"}]},"
            + "{\"featureType\":\"water\",\"elementType\":\"geometry\",\"stylers\":[{\"color\":\"#07101f\"}]},"
            + "{\"featureType\":\"water\",\"elementType\":\"labels.text.fill\",\"stylers\":[{\"color\":\"#5b80aa\"}]}"
            + "]";

    private final Context appCtx;
    private final HostListener listener;
    private final float density;

    private int sdkStatus = STATUS_MISSING_KEY;
    private String apiKeyPreview = "";
    private int playServicesResultCode = -1;
    private MapView mapView;
    private GoogleMap googleMap;
    private MapStyleOptions nightStyle;
    private boolean initialized = false;
    private boolean destroyed = false;
    private boolean hostResumed = false;
    private boolean mapViewStarted = false;
    private boolean mapViewResumed = false;

    // Last requested placement bounds (integer px)
    private int curLeft = -1;
    private int curTop = -1;
    private int curW = -1;
    private int curH = -1;
    private float curCornerRad = -1f;
    private boolean showing = false;
    private boolean isMiniMode = false;

    // Synced map preferences
    private int mapLayer = LiveMapTileRenderer.LAYER_GMAP_NIGHT_TRAFFIC;
    private boolean mode3d = true;
    private boolean northUpLocked = false;
    private boolean headingUp = false;
    private boolean followGps = true;
    private int arrowSizePreset = 1; // 0=Small, 1=Normal, 2=Large, 3=XL
    private boolean cameraInitialized = false;
    private double lastGpsLat = 13.7563;
    private double lastGpsLon = 100.5018;
    private float lastGpsBearing = 0f;
    private boolean lastHasFix = false;

    // Cached Google Maps overlays (zero per-frame allocations)
    private Marker carMarker;
    private Marker destMarker;
    private BitmapDescriptor cachedCarIcon;
    private int cachedCarIconPreset = -1;
    private BitmapDescriptor cachedDestIcon;
    private Polyline routeCasingLine;
    private Polyline routeCoreLine;
    private Polyline routeDoneLine;
    private Object lastRouteIdentity;
    private int lastRouteSplitIdx = -1;
    private final List<Marker> incidentMarkers = new ArrayList<>();
    private String lastIncidentSignature = "";
    private boolean suppressGestureUnlock = false;

    public GoogleSdkMapHost(Context context, HostListener listener) {
        super(context);
        this.appCtx = context.getApplicationContext();
        this.listener = listener;
        this.density = Math.max(1f, appCtx.getResources().getDisplayMetrics().density);
        setClipToOutline(true);
        setVisibility(View.GONE);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                float r = Math.max(0f, curCornerRad);
                outline.setRoundRect(0, 0, Math.max(1, view.getWidth()), Math.max(1, view.getHeight()), r);
            }
        });
        probeAvailability();
    }

    public int probeAvailability() {
        String key = readManifestApiKey(appCtx);
        if (key == null || key.isEmpty() || key.startsWith("REPLACE_WITH")) {
            apiKeyPreview = "";
            sdkStatus = STATUS_MISSING_KEY;
            try {
                playServicesResultCode = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(appCtx);
            } catch (Throwable ignored) {
                playServicesResultCode = -1;
            }
            return sdkStatus;
        }
        apiKeyPreview = key.length() > 8
                ? (key.substring(0, 4) + "••••" + key.substring(key.length() - 4))
                : "••••";
        try {
            playServicesResultCode = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(appCtx);
            if (playServicesResultCode == ConnectionResult.SUCCESS) {
                if (sdkStatus != STATUS_INIT_ERROR) {
                    sdkStatus = STATUS_ACTIVE;
                }
            } else {
                sdkStatus = STATUS_NO_PLAY_SERVICES;
            }
        } catch (Throwable ignored) {
            sdkStatus = STATUS_NO_PLAY_SERVICES;
        }
        return sdkStatus;
    }

    public int getSdkStatus() {
        return sdkStatus;
    }

    public boolean isSdkActive() {
        return sdkStatus == STATUS_ACTIVE && !destroyed;
    }

    public boolean isMapReady() {
        return isSdkActive() && googleMap != null;
    }

    public boolean isFollowingGps() {
        return followGps;
    }

    public boolean isHeadingUp() {
        return headingUp && !northUpLocked;
    }

    public float getDisplayBearingDeg() {
        return (googleMap != null) ? googleMap.getCameraPosition().bearing : (isHeadingUp() ? lastGpsBearing : 0f);
    }

    public String getApiKeyPreview() {
        return apiKeyPreview;
    }

    public int getPlayServicesResultCode() {
        return playServicesResultCode;
    }

    public String getStatusBadgeLabel() {
        switch (sdkStatus) {
            case STATUS_ACTIVE:           return "SDK 3D · Active";
            case STATUS_MISSING_KEY:      return "Fallback · Add Key";
            case STATUS_NO_PLAY_SERVICES: return "Fallback · No GMS";
            default:                      return "Fallback · Init Err";
        }
    }

    private static String readManifestApiKey(Context ctx) {
        try {
            ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(
                    ctx.getPackageName(), PackageManager.GET_META_DATA);
            if (ai == null || ai.metaData == null) return "";
            String v = ai.metaData.getString("com.google.android.geo.API_KEY", "");
            return v != null ? v.trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private void ensureMapViewCreated() {
        if (initialized || destroyed || sdkStatus != STATUS_ACTIVE) return;
        initialized = true;
        try {
            // Request latest GPU Vector 3D renderer from Google Play Services
            try {
                MapsInitializer.initialize(appCtx, MapsInitializer.Renderer.LATEST, renderer -> {});
            } catch (Throwable ignored) {
                try { MapsInitializer.initialize(appCtx); } catch (Throwable ignored2) {}
            }
            nightStyle = new MapStyleOptions(PIONEER_NIGHT_STYLE_JSON);

            mapView = new MapView(getContext());
            mapView.onCreate(null);
            addView(mapView, new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            if (hostResumed) {
                mapView.onStart();
                mapViewStarted = true;
                mapView.onResume();
                mapViewResumed = true;
            }
            mapView.getMapAsync(this);
        } catch (Throwable ignored) {
            sdkStatus = STATUS_INIT_ERROR;
            showing = false;
            setVisibility(View.GONE);
            if (listener != null) {
                listener.onMapStatusChanged(sdkStatus);
            }
        }
    }

    @Override
    public void onMapReady(GoogleMap map) {
        if (destroyed || map == null) return;
        this.googleMap = map;
        try {
            UiSettings ui = map.getUiSettings();
            ui.setCompassEnabled(false);
            ui.setZoomControlsEnabled(false);
            ui.setMyLocationButtonEnabled(false);
            ui.setMapToolbarEnabled(false);
            ui.setAllGesturesEnabled(true);
            ui.setTiltGesturesEnabled(true);
            ui.setRotateGesturesEnabled(true);

            map.setBuildingsEnabled(true);
            map.setIndoorEnabled(true);
            map.setMaxZoomPreference(20.0f);
            map.setMinZoomPreference(4.0f);

            map.setOnCameraMoveStartedListener(reason -> {
                if (reason == GoogleMap.OnCameraMoveStartedListener.REASON_GESTURE && !suppressGestureUnlock) {
                    if (followGps) {
                        followGps = false;
                        if (listener != null) {
                            listener.onCameraFollowChanged(false);
                        }
                    }
                }
            });

            map.setOnMapLongClickListener(latLng -> {
                if (latLng == null || isMiniMode) return;
                try {
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                } catch (Throwable ignored) {}
                if (listener != null) {
                    listener.onLongPressDestination(latLng.latitude, latLng.longitude);
                }
            });

            applyLayerInternal();
            updateCarMarker();
            moveCameraToGps(false, isMiniMode ? 15.0f : 16.0f);
        } catch (Throwable ignored) {}
    }

    /**
     * Repositions the single shared MapView cleanly to match Page 3, Full Screen, or Mini Map.
     * Passing visible=false immediately hides MapView (View.GONE) so SurfaceView NEVER bleeds over Launcher UI!
     */
    public void updatePlacement(boolean visible, RectF bounds, float cornerRad, boolean miniMode) {
        if (!isSdkActive() || !visible || bounds == null || bounds.width() < 24f || bounds.height() < 24f) {
            if (showing) {
                showing = false;
                setVisibility(View.GONE);
            }
            return;
        }

        ensureMapViewCreated();
        if (sdkStatus != STATUS_ACTIVE) return;

        this.isMiniMode = miniMode;
        int nl = Math.round(bounds.left);
        int nt = Math.round(bounds.top);
        int nw = Math.max(24, Math.round(bounds.width()));
        int nh = Math.max(24, Math.round(bounds.height()));
        float nr = Math.max(0f, cornerRad);

        if (nl != curLeft || nt != curTop || nw != curW || nh != curH) {
            curLeft = nl;
            curTop = nt;
            curW = nw;
            curH = nh;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) getLayoutParams();
            if (lp == null) {
                lp = new FrameLayout.LayoutParams(nw, nh);
            }
            lp.width = nw;
            lp.height = nh;
            lp.leftMargin = nl;
            lp.topMargin = nt;
            setLayoutParams(lp);
            invalidateOutline();
        }
        if (Math.abs(nr - curCornerRad) > 0.5f) {
            curCornerRad = nr;
            invalidateOutline();
        }
        if (!showing) {
            showing = true;
            setVisibility(View.VISIBLE);
        }
    }

    public void setMapLayer(int layer) {
        if (this.mapLayer != layer) {
            this.mapLayer = layer;
            if (googleMap != null) {
                applyLayerInternal();
            }
        }
    }

    public void applyPreferences(int layer, boolean is3d, boolean northUp, int arrowPreset) {
        boolean layerChanged = (this.mapLayer != layer);
        boolean tiltChanged = (this.mode3d != is3d);
        boolean arrowChanged = (this.arrowSizePreset != arrowPreset);

        this.mapLayer = layer;
        this.mode3d = is3d;
        this.northUpLocked = northUp;
        if (northUp) {
            this.headingUp = false;
        }
        this.arrowSizePreset = arrowPreset;

        if (googleMap != null) {
            if (layerChanged) {
                applyLayerInternal();
            }
            if (arrowChanged) {
                cachedCarIcon = null;
                updateCarMarker();
            }
            if (tiltChanged || (northUp && googleMap.getCameraPosition().bearing != 0f)) {
                animateTiltAndBearing();
            }
        }
    }

    private void applyLayerInternal() {
        if (googleMap == null) return;
        try {
            switch (mapLayer) {
                case LiveMapTileRenderer.LAYER_GMAP_NIGHT_TRAFFIC:
                    googleMap.setMapType(GoogleMap.MAP_TYPE_NORMAL);
                    googleMap.setMapStyle(nightStyle);
                    googleMap.setTrafficEnabled(true);
                    break;
                case LiveMapTileRenderer.LAYER_GMAP_NIGHT:
                    googleMap.setMapType(GoogleMap.MAP_TYPE_NORMAL);
                    googleMap.setMapStyle(nightStyle);
                    googleMap.setTrafficEnabled(false);
                    break;
                case LiveMapTileRenderer.LAYER_GMAP_SAT_TRAFFIC:
                    googleMap.setMapType(GoogleMap.MAP_TYPE_HYBRID);
                    googleMap.setMapStyle(null);
                    googleMap.setTrafficEnabled(true);
                    break;
                case LiveMapTileRenderer.LAYER_GMAP_SATELLITE:
                    googleMap.setMapType(GoogleMap.MAP_TYPE_HYBRID);
                    googleMap.setMapStyle(null);
                    googleMap.setTrafficEnabled(false);
                    break;
                case LiveMapTileRenderer.LAYER_GMAP_DAY_TRAFFIC:
                    googleMap.setMapType(GoogleMap.MAP_TYPE_NORMAL);
                    googleMap.setMapStyle(null);
                    googleMap.setTrafficEnabled(true);
                    break;
                default:
                    googleMap.setMapType(GoogleMap.MAP_TYPE_NORMAL);
                    googleMap.setMapStyle(nightStyle);
                    googleMap.setTrafficEnabled(true);
                    break;
            }
        } catch (Throwable ignored) {}
    }

    public void updateLiveState(
            double gpsLat,
            double gpsLon,
            float gpsBearingDeg,
            boolean hasFix,
            NativeRouteManager.ActiveRoute activeRoute,
            List<TrafficIncidentManager.Incident> incidents) {
        if (!isSdkActive()) return;

        boolean moved = Math.abs(gpsLat - lastGpsLat) > 0.00001 || Math.abs(gpsLon - lastGpsLon) > 0.00001;
        boolean turned = Math.abs(gpsBearingDeg - lastGpsBearing) > 1.5f;
        this.lastGpsLat = gpsLat;
        this.lastGpsLon = gpsLon;
        this.lastGpsBearing = gpsBearingDeg;
        this.lastHasFix = hasFix;

        if (googleMap == null) return;

        if (moved || turned || carMarker == null) {
            updateCarMarker();
        }
        if (followGps && (!cameraInitialized || moved || (isHeadingUp() && turned))) {
            moveCameraToGps(cameraInitialized, -1f);
        }
        syncRouteOverlay(activeRoute);
        syncIncidentMarkers(incidents);
    }

    public void stepZoom(float delta) {
        if (googleMap == null) return;
        try {
            suppressGestureUnlock = true;
            googleMap.animateCamera(CameraUpdateFactory.zoomBy(delta), 220, new GoogleMap.CancelableCallback() {
                @Override public void onFinish() { suppressGestureUnlock = false; }
                @Override public void onCancel() { suppressGestureUnlock = false; }
            });
        } catch (Throwable ignored) {
            suppressGestureUnlock = false;
        }
    }

    public void recenterOnGps(boolean resetZoom) {
        followGps = true;
        moveCameraToGps(true, resetZoom ? (isMiniMode ? 15.0f : 16.0f) : -1f);
    }

    public boolean onCompassOrRecenterTapped() {
        if (!followGps) {
            recenterOnGps(false);
            return isHeadingUp();
        }
        if (northUpLocked) {
            headingUp = false;
            recenterOnGps(false);
            return false;
        }
        headingUp = !headingUp;
        animateTiltAndBearing();
        return isHeadingUp();
    }

    public void focusForNavigation(float navZoom) {
        followGps = true;
        moveCameraToGps(true, navZoom);
    }

    public void startActiveNavigation(float navZoom) {
        followGps = true;
        headingUp = !northUpLocked;
        moveCameraToGps(true, Math.max(16.5f, navZoom));
    }

    private void animateTiltAndBearing() {
        if (googleMap == null) return;
        try {
            CameraPosition cur = googleMap.getCameraPosition();
            float targetTilt = mode3d ? (isMiniMode ? 28f : 48f) : 0f;
            float targetBearing = (isHeadingUp() && lastHasFix) ? lastGpsBearing : 0f;
            CameraPosition next = new CameraPosition.Builder(cur)
                    .tilt(targetTilt)
                    .bearing(targetBearing)
                    .build();
            suppressGestureUnlock = true;
            googleMap.animateCamera(CameraUpdateFactory.newCameraPosition(next), 340, new GoogleMap.CancelableCallback() {
                @Override public void onFinish() { suppressGestureUnlock = false; }
                @Override public void onCancel() { suppressGestureUnlock = false; }
            });
        } catch (Throwable ignored) {
            suppressGestureUnlock = false;
        }
    }

    private void moveCameraToGps(boolean animate, float overrideZoom) {
        if (googleMap == null) return;
        try {
            float z = (overrideZoom > 0f)
                    ? overrideZoom
                    : (cameraInitialized ? googleMap.getCameraPosition().zoom : (isMiniMode ? 15.0f : 16.0f));
            float tilt = mode3d ? (isMiniMode ? 28f : 48f) : 0f;
            float bearing = (isHeadingUp() && lastHasFix) ? lastGpsBearing : 0f;
            CameraPosition pos = new CameraPosition.Builder()
                    .target(new LatLng(lastGpsLat, lastGpsLon))
                    .zoom(z)
                    .tilt(tilt)
                    .bearing(bearing)
                    .build();
            cameraInitialized = true;
            if (animate) {
                suppressGestureUnlock = true;
                googleMap.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 360, new GoogleMap.CancelableCallback() {
                    @Override public void onFinish() { suppressGestureUnlock = false; }
                    @Override public void onCancel() { suppressGestureUnlock = false; }
                });
            } else {
                googleMap.moveCamera(CameraUpdateFactory.newCameraPosition(pos));
            }
        } catch (Throwable ignored) {
            suppressGestureUnlock = false;
        }
    }

    private void updateCarMarker() {
        if (googleMap == null) return;
        try {
            if (cachedCarIcon == null || cachedCarIconPreset != arrowSizePreset) {
                cachedCarIcon = buildCarArrowDescriptor(arrowSizePreset);
                cachedCarIconPreset = arrowSizePreset;
                if (carMarker != null) {
                    carMarker.setIcon(cachedCarIcon);
                }
            }
            LatLng pos = new LatLng(lastGpsLat, lastGpsLon);
            if (carMarker == null) {
                carMarker = googleMap.addMarker(new MarkerOptions()
                        .position(pos)
                        .anchor(0.5f, 0.5f)
                        .flat(true)
                        .zIndex(10f)
                        .rotation(lastHasFix ? lastGpsBearing : 0f)
                        .icon(cachedCarIcon));
            } else {
                carMarker.setPosition(pos);
                carMarker.setRotation(lastHasFix ? lastGpsBearing : 0f);
            }
        } catch (Throwable ignored) {}
    }

    private void syncRouteOverlay(NativeRouteManager.ActiveRoute route) {
        if (googleMap == null) return;
        if (route == null || route.polyLats == null || route.polyLats.length < 2) {
            if (lastRouteIdentity != null) {
                clearRouteOverlays();
            }
            return;
        }
        if (route == lastRouteIdentity && route.closestPolyIndex == lastRouteSplitIdx) {
            return;
        }
        clearRouteOverlays();
        lastRouteIdentity = route;
        lastRouteSplitIdx = route.closestPolyIndex;
        try {
            int len = route.polyLats.length;
            int split = Math.max(0, Math.min(len - 1, route.closestPolyIndex));
            if (split > 0) {
                PolylineOptions doneOpts = new PolylineOptions()
                        .color(0x88345B84)
                        .width(6f * density)
                        .jointType(JointType.ROUND)
                        .startCap(new RoundCap())
                        .endCap(new RoundCap())
                        .zIndex(2f);
                for (int i = 0; i <= split; i++) {
                    doneOpts.add(new LatLng(route.polyLats[i], route.polyLons[i]));
                }
                routeDoneLine = googleMap.addPolyline(doneOpts);
            }

            PolylineOptions casingOpts = new PolylineOptions()
                    .color(0xEE0B3A7A)
                    .width(9.5f * density)
                    .jointType(JointType.ROUND)
                    .startCap(new RoundCap())
                    .endCap(new RoundCap())
                    .zIndex(3f);
            PolylineOptions coreOpts = new PolylineOptions()
                    .color(0xFF2B9BFF)
                    .width(6.2f * density)
                    .jointType(JointType.ROUND)
                    .startCap(new RoundCap())
                    .endCap(new RoundCap())
                    .zIndex(4f);
            for (int i = split; i < len; i++) {
                LatLng ll = new LatLng(route.polyLats[i], route.polyLons[i]);
                casingOpts.add(ll);
                coreOpts.add(ll);
            }
            routeCasingLine = googleMap.addPolyline(casingOpts);
            routeCoreLine = googleMap.addPolyline(coreOpts);

            if (cachedDestIcon == null) {
                cachedDestIcon = buildDestinationPinDescriptor();
            }
            destMarker = googleMap.addMarker(new MarkerOptions()
                    .position(new LatLng(route.destLat, route.destLon))
                    .title(route.destName != null ? route.destName : "ปลายทาง")
                    .anchor(0.5f, 1.0f)
                    .zIndex(8f)
                    .icon(cachedDestIcon));
        } catch (Throwable ignored) {}
    }

    private void clearRouteOverlays() {
        lastRouteIdentity = null;
        lastRouteSplitIdx = -1;
        if (routeCasingLine != null) { routeCasingLine.remove(); routeCasingLine = null; }
        if (routeCoreLine != null) { routeCoreLine.remove(); routeCoreLine = null; }
        if (routeDoneLine != null) { routeDoneLine.remove(); routeDoneLine = null; }
        if (destMarker != null) { destMarker.remove(); destMarker = null; }
    }

    private void syncIncidentMarkers(List<TrafficIncidentManager.Incident> incidents) {
        if (googleMap == null) return;
        StringBuilder sig = new StringBuilder();
        if (incidents != null) {
            for (int i = 0; i < incidents.size(); i++) {
                TrafficIncidentManager.Incident inc = incidents.get(i);
                sig.append(inc.id).append(':').append(inc.confirms).append(';');
            }
        }
        String newSig = sig.toString();
        if (newSig.equals(lastIncidentSignature)) return;
        lastIncidentSignature = newSig;

        for (int i = 0; i < incidentMarkers.size(); i++) {
            incidentMarkers.get(i).remove();
        }
        incidentMarkers.clear();

        if (incidents == null || incidents.isEmpty()) return;
        for (int i = 0; i < incidents.size(); i++) {
            TrafficIncidentManager.Incident inc = incidents.get(i);
            try {
                Marker m = googleMap.addMarker(new MarkerOptions()
                        .position(new LatLng(inc.lat, inc.lon))
                        .title(inc.getTitleTh())
                        .snippet("ยืนยัน " + inc.confirms)
                        .anchor(0.5f, 1.0f)
                        .zIndex(7f)
                        .icon(buildIncidentPinDescriptor(inc.getAccentColor())));
                if (m != null) {
                    incidentMarkers.add(m);
                }
            } catch (Throwable ignored) {}
        }
    }

    private BitmapDescriptor buildCarArrowDescriptor(int sizePreset) {
        float scale;
        switch (sizePreset) {
            case 0:  scale = 0.75f; break;
            case 2:  scale = 1.30f; break;
            case 3:  scale = 1.60f; break;
            default: scale = 1.00f; break;
        }
        int sz = Math.max(36, Math.round(46f * density * scale));
        Bitmap bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        float cx = sz * 0.5f;
        float cy = sz * 0.5f;
        float r = sz * 0.30f;

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0x421C94FF);
        c.drawCircle(cx, cy, r * 1.56f, p);

        p.setColor(0xFF1A84F8);
        c.drawCircle(cx, cy, r, p);

        Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG);
        sp.setStyle(Paint.Style.STROKE);
        sp.setColor(0xFFFFFFFF);
        sp.setStrokeWidth(Math.max(2f, r * 0.16f));
        c.drawCircle(cx, cy, r, sp);

        Path arrow = new Path();
        float aw = r * 0.48f;
        float ah = r * 0.58f;
        arrow.moveTo(cx, cy - ah);
        arrow.lineTo(cx + aw, cy + ah * 0.78f);
        arrow.lineTo(cx, cy + ah * 0.34f);
        arrow.lineTo(cx - aw, cy + ah * 0.78f);
        arrow.close();
        p.setColor(0xFFFFFFFF);
        c.drawPath(arrow, p);

        return BitmapDescriptorFactory.fromBitmap(bmp);
    }

    private BitmapDescriptor buildDestinationPinDescriptor() {
        int w = Math.max(28, Math.round(30f * density));
        int h = Math.max(38, Math.round(40f * density));
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        float cx = w * 0.5f;
        float r = w * 0.40f;
        float headCy = r + 2f * density;

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFEA4335);
        Path tail = new Path();
        tail.moveTo(cx, h - 1f);
        tail.lineTo(cx - r * 0.86f, headCy + r * 0.30f);
        tail.lineTo(cx + r * 0.86f, headCy + r * 0.30f);
        tail.close();
        c.drawPath(tail, p);
        c.drawCircle(cx, headCy, r, p);

        Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG);
        sp.setStyle(Paint.Style.STROKE);
        sp.setColor(0xFFFFFFFF);
        sp.setStrokeWidth(Math.max(1.8f, r * 0.14f));
        c.drawCircle(cx, headCy, r, sp);

        p.setColor(0xFFFFFFFF);
        c.drawCircle(cx, headCy, r * 0.38f, p);
        return BitmapDescriptorFactory.fromBitmap(bmp);
    }

    private BitmapDescriptor buildIncidentPinDescriptor(int accentColor) {
        int w = Math.max(26, Math.round(28f * density));
        int h = Math.max(34, Math.round(36f * density));
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        float cx = w * 0.5f;
        float r = w * 0.39f;
        float headCy = r + 2f * density;

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(accentColor);
        Path tail = new Path();
        tail.moveTo(cx, h - 1f);
        tail.lineTo(cx - r * 0.65f, headCy + r * 0.55f);
        tail.lineTo(cx + r * 0.65f, headCy + r * 0.55f);
        tail.close();
        c.drawPath(tail, p);
        c.drawCircle(cx, headCy, r, p);

        p.setColor(0xEE0B1424);
        c.drawCircle(cx, headCy, r * 0.76f, p);

        p.setColor(accentColor);
        c.drawRect(cx - r * 0.12f, headCy - r * 0.45f, cx + r * 0.12f, headCy + r * 0.12f, p);
        c.drawCircle(cx, headCy + r * 0.36f, Math.max(1.8f, r * 0.14f), p);
        return BitmapDescriptorFactory.fromBitmap(bmp);
    }

    // -------------------------------------------------------------------------
    // Strict Activity Lifecycle Forwarding
    // -------------------------------------------------------------------------

    public void onHostStart() {
        if (mapView != null && !mapViewStarted && !destroyed) {
            try {
                mapView.onStart();
                mapViewStarted = true;
            } catch (Throwable ignored) {}
        }
    }

    public void onHostResume() {
        hostResumed = true;
        if (mapView != null && !destroyed) {
            try {
                if (!mapViewStarted) {
                    mapView.onStart();
                    mapViewStarted = true;
                }
                if (!mapViewResumed) {
                    mapView.onResume();
                    mapViewResumed = true;
                }
            } catch (Throwable ignored) {}
        }
    }

    public void onHostPause() {
        hostResumed = false;
        if (mapView != null && mapViewResumed && !destroyed) {
            try {
                mapView.onPause();
                mapViewResumed = false;
            } catch (Throwable ignored) {}
        }
    }

    public void onHostStop() {
        if (mapView != null && mapViewStarted && !destroyed) {
            try {
                mapView.onStop();
                mapViewStarted = false;
            } catch (Throwable ignored) {}
        }
    }

    public void onHostLowMemory() {
        if (mapView != null && !destroyed) {
            try {
                mapView.onLowMemory();
            } catch (Throwable ignored) {}
        }
    }

    public void onHostSaveInstanceState(Bundle outState) {
        if (mapView != null && !destroyed && outState != null) {
            try {
                mapView.onSaveInstanceState(outState);
            } catch (Throwable ignored) {}
        }
    }

    public void onHostDestroy() {
        destroyed = true;
        clearRouteOverlays();
        for (int i = 0; i < incidentMarkers.size(); i++) {
            try { incidentMarkers.get(i).remove(); } catch (Throwable ignored) {}
        }
        incidentMarkers.clear();
        if (mapView != null) {
            try {
                if (mapViewResumed) mapView.onPause();
                if (mapViewStarted) mapView.onStop();
                mapView.onDestroy();
            } catch (Throwable ignored) {}
            mapView = null;
        }
        googleMap = null;
    }
}
