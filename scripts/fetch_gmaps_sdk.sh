#!/usr/bin/env bash
set -euo pipefail

# Deterministic Official Google Maps Android SDK (play-services-maps 18.2.0) fetcher
# Downloads all 31 official Maven artifacts (zero Kotlin, zero native .so, ~2.4MB bytecode)
# from https://dl.google.com/dl/android/maven2 and compiles AAR resources via aapt2.

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
CACHE_DIR="${GMAPS_SDK_CACHE:-$ROOT_DIR/android-app/.gmaps-sdk-cache}"
ANDROID_SDK="${ANDROID_HOME:-/opt/android-sdk}"
BUILD_TOOLS="$ANDROID_SDK/build-tools/35.0.0"
AAPT2="$BUILD_TOOLS/aapt2"
REPO_BASE="https://dl.google.com/dl/android/maven2"

RAW_DIR="$CACHE_DIR/raw"
JAR_DIR="$CACHE_DIR/jars"
RES_DIR="$CACHE_DIR/res"
ZIP_DIR="$CACHE_DIR/res_zips"
STAMP_FILE="$CACHE_DIR/.ready-18.2.0"

if [[ -f "$STAMP_FILE" && -d "$JAR_DIR" && -d "$ZIP_DIR" ]]; then
    echo "==> Using cached Google Maps SDK 18.2.0 artifacts from $CACHE_DIR"
    exit 0
fi

rm -rf "$RAW_DIR" "$JAR_DIR" "$RES_DIR" "$ZIP_DIR"
mkdir -p "$RAW_DIR" "$JAR_DIR" "$RES_DIR" "$ZIP_DIR"

# Exact pinned transitive closure of com.google.android.gms:play-services-maps:18.2.0
ARTIFACTS=(
    "com.google.android.gms:play-services-maps:18.2.0:aar"
    "com.google.android.gms:play-services-base:18.0.1:aar"
    "com.google.android.gms:play-services-basement:18.0.0:aar"
    "com.google.android.gms:play-services-tasks:18.0.1:aar"
    "androidx.fragment:fragment:1.0.0:aar"
    "androidx.core:core:1.0.0:aar"
    "androidx.legacy:legacy-support-core-ui:1.0.0:aar"
    "androidx.legacy:legacy-support-core-utils:1.0.0:aar"
    "androidx.annotation:annotation:1.0.0:jar"
    "androidx.loader:loader:1.0.0:aar"
    "androidx.lifecycle:lifecycle-viewmodel:2.0.0:aar"
    "androidx.collection:collection:1.0.0:jar"
    "androidx.lifecycle:lifecycle-runtime:2.0.0:aar"
    "androidx.versionedparcelable:versionedparcelable:1.0.0:aar"
    "androidx.customview:customview:1.0.0:aar"
    "androidx.viewpager:viewpager:1.0.0:aar"
    "androidx.coordinatorlayout:coordinatorlayout:1.0.0:aar"
    "androidx.drawerlayout:drawerlayout:1.0.0:aar"
    "androidx.slidingpanelayout:slidingpanelayout:1.0.0:aar"
    "androidx.interpolator:interpolator:1.0.0:aar"
    "androidx.swiperefreshlayout:swiperefreshlayout:1.0.0:aar"
    "androidx.asynclayoutinflater:asynclayoutinflater:1.0.0:aar"
    "androidx.cursoradapter:cursoradapter:1.0.0:aar"
    "androidx.documentfile:documentfile:1.0.0:aar"
    "androidx.localbroadcastmanager:localbroadcastmanager:1.0.0:aar"
    "androidx.print:print:1.0.0:aar"
    "androidx.lifecycle:lifecycle-livedata:2.0.0:aar"
    "androidx.lifecycle:lifecycle-common:2.0.0:jar"
    "androidx.arch.core:core-common:2.0.0:jar"
    "androidx.arch.core:core-runtime:2.0.0:aar"
    "androidx.lifecycle:lifecycle-livedata-core:2.0.0:aar"
)

echo "==> Downloading ${#ARTIFACTS[@]} official Google Maps SDK artifacts..."
for entry in "${ARTIFACTS[@]}"; do
    IFS=':' read -r group artifact version ext <<< "$entry"
    gpath="${group//./\/}"
    fname="${artifact}-${version}.${ext}"
    url="${REPO_BASE}/${gpath}/${artifact}/${version}/${fname}"
    dest="${RAW_DIR}/${fname}"
    curl -fsSL --retry 3 --connect-timeout 15 "$url" -o "$dest"

    if [[ "$ext" == "jar" ]]; then
        cp "$dest" "${JAR_DIR}/${artifact}-${version}.jar"
    else
        work="${RES_DIR}/${artifact}"
        mkdir -p "$work"
        unzip -q -o "$dest" -d "$work"
        if [[ -f "$work/classes.jar" ]]; then
            cp "$work/classes.jar" "${JAR_DIR}/${artifact}-${version}.jar"
        fi
        # Compile AAR resources if non-empty (avoid find | grep -q SIGPIPE under pipefail!)
        if [[ -d "$work/res" && -n "$(find "$work/res" -type f -print -quit)" ]]; then
            echo "==> Compiling resources for ${artifact}:${version}..."
            "$AAPT2" compile --dir "$work/res" -o "${ZIP_DIR}/${artifact}.zip"
        fi
    fi
done

touch "$STAMP_FILE"
echo "==> Google Maps SDK 18.2.0 ready: $(ls -1 "$JAR_DIR" | wc -l) jars, $(ls -1 "$ZIP_DIR" | wc -l) resource archives"
