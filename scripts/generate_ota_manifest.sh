#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
REPO_SLUG="${OTA_REPO_SLUG:-aos2458/launcher-driver-os}"
RELEASE_TAG="${OTA_RELEASE_TAG:-v1.3.H15}"
LAUNCHER_APK="${1:-$ROOT_DIR/DriveOS-Launcher-CarStereo-v1.3-android7.1+.apk}"
STANDARD_APK="${2:-$ROOT_DIR/DriveOS-Launcher-Standard-v1.3-android7.1+.apk}"
BRIDGE_APK="${3:-$ROOT_DIR/DriveOS-Phone-Bridge-v1.3-android7.1+.apk}"
OUT_JSON="${4:-$ROOT_DIR/ota.json}"

LAUNCHER_CHANGELOG="${OTA_LAUNCHER_CHANGELOG:-v1.3.H15 (Car Stereo Edition): อัปเกรด Media Player รองรับทุกแอพที่เล่นเพลงหรือวิดีโอเบื้องหลังได้ทั้งหมด (YouTube, ReVanced, SmartTube, NewPipe, Chrome/Brave/Firefox, VLC, MX Player, Netflix, Disney+, Bilibili, Twitch, TikTok, Facebook, LINE, Spotify, Apple Music, YouTube Music, JOOX, Poweramp, IPTV/Radio และแอพ OEM) — รวม MediaSession จากทั้งระบบและ Notification Token + ตรวจจับ Notification เล่นเพลง/วิดีโอแบบ Custom/Non-MediaStyle พร้อมกดปุ่ม Play/Pause/Prev/Next ผ่าน PendingIntent จริง + ติดตามเสียง/วิดีโอเบื้องหลังแบบเรียลไทม์ด้วย AudioPlaybackCallback (API 26+) + รองรับ Rewind/Fast-Forward/กรอ ±10 วิ สำหรับวิดีโอเดี่ยว + แก้ BT Audio แย่งกด Play เวลา Pause แอพอื่น + โหลดปก/Thumbnail วิดีโอปลอดภัยไม่กิน RAM + แตะหน้าปกเปิดกลับหน้าวิดีโอ/แท็บที่กำลังเล่นทันที (รองรับ Android 14-16)}"
STANDARD_CHANGELOG="${OTA_STANDARD_CHANGELOG:-v1.3.H15 (Standard Android Edition): อัปเกรด Media Player รองรับทุกแอพที่เล่นเพลงหรือวิดีโอเบื้องหลังได้ทั้งหมด (YouTube, ReVanced, SmartTube, NewPipe, Chrome/Brave/Firefox, VLC, MX Player, Netflix, Disney+, Bilibili, Twitch, TikTok, Facebook, LINE, Spotify, Apple Music, YouTube Music, JOOX, Poweramp, IPTV/Radio) — รวม MediaSession จากทั้งระบบและ Notification Token + ตรวจจับ Notification เล่นเพลง/วิดีโอแบบ Custom/Non-MediaStyle พร้อมปุ่มควบคุม PendingIntent + ติดตามเสียง/วิดีโอเบื้องหลังด้วย AudioPlaybackCallback (API 26+) + รองรับ Rewind/Fast-Forward/กรอ ±10 วิ สำหรับวิดีโอเดี่ยว + โหลดปก/Thumbnail วิดีโอปลอดภัย (HTTP/Content/File + ไอคอนแอพสำรอง) + แตะหน้าปกเปิดกลับหน้าวิดีโอ/แท็บที่กำลังเล่นทันที}"
BRIDGE_CHANGELOG="${OTA_BRIDGE_CHANGELOG:-รองรับอัปเดต OTA ผ่าน GitHub ในตัวแอพ (ตรวจ SHA-256 + อัปเดตทับได้ทันที)}"

ANDROID_SDK="${ANDROID_HOME:-/opt/android-sdk}"
AAPT2="$ANDROID_SDK/build-tools/35.0.0/aapt2"

for f in "$LAUNCHER_APK" "$STANDARD_APK" "$BRIDGE_APK"; do
    if [[ ! -f "$f" ]]; then
        echo "ERROR: APK not found: $f"
        exit 1
    fi
done
if [[ ! -x "$AAPT2" ]]; then
    echo "ERROR: aapt2 not found at $AAPT2"
    exit 1
fi

python3 - "$AAPT2" "$REPO_SLUG" "$RELEASE_TAG" "$LAUNCHER_APK" "$STANDARD_APK" "$BRIDGE_APK" "$OUT_JSON" "$LAUNCHER_CHANGELOG" "$STANDARD_CHANGELOG" "$BRIDGE_CHANGELOG" <<'PY'
import datetime
import hashlib
import json
import os
import re
import subprocess
import sys
import urllib.parse

(
    aapt2,
    repo_slug,
    release_tag,
    launcher_apk,
    standard_apk,
    bridge_apk,
    out_json,
    launcher_log,
    standard_log,
    bridge_log,
) = sys.argv[1:11]


def inspect_apk(apk_path: str, changelog: str) -> dict:
    badging = subprocess.check_output([aapt2, "dump", "badging", apk_path], text=True, stderr=subprocess.STDOUT)
    m_code = re.search(r"versionCode='(\d+)'", badging)
    m_name = re.search(r"versionName='([^']+)'", badging)
    m_sdk = re.search(r"sdkVersion:'(\d+)'", badging)
    if not m_code or not m_name:
        raise RuntimeError(f"Failed to parse version metadata from {apk_path}")

    version_code = int(m_code.group(1))
    version_name = m_name.group(1)
    min_sdk = int(m_sdk.group(1)) if m_sdk else 25

    h = hashlib.sha256()
    with open(apk_path, "rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    sha256_hex = h.hexdigest().lower()
    size_bytes = os.path.getsize(apk_path)
    apk_name = os.path.basename(apk_path)
    encoded_name = urllib.parse.quote(apk_name, safe="-._~")
    apk_url = f"https://github.com/{repo_slug}/releases/download/{release_tag}/{encoded_name}"

    return {
        "versionCode": version_code,
        "versionName": version_name,
        "minSdk": min_sdk,
        "apkName": apk_name,
        "apkUrl": apk_url,
        "sha256": sha256_hex,
        "sizeBytes": size_bytes,
        "changelog": changelog,
    }


manifest = {
    "schema": 1,
    "channel": "unified",
    "releaseTag": release_tag,
    "publishedAt": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    "launcher": inspect_apk(launcher_apk, launcher_log),
    "standard": inspect_apk(standard_apk, standard_log),
    "phone_bridge": inspect_apk(bridge_apk, bridge_log),
}

with open(out_json, "w", encoding="utf-8", newline="\n") as f:
    json.dump(manifest, f, ensure_ascii=False, indent=2)
    f.write("\n")

print(f"Generated unified 3-app OTA manifest: {out_json}")
print(json.dumps(manifest, ensure_ascii=False, indent=2))
PY
