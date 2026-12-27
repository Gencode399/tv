#!/usr/bin/env bash
# SatelliteLiveChannels (OwnTV fork) - priv-app kurulum yardimcisi
#
# KULLANIM:
#   ./scripts/install-privileged.sh app-debug.apk
#
# Gerekenler: adb, root'lu/eng.pagan cihaz veya 'adb root' yetkisi, remount olabilen /system.
# NOT: /system'e kurulum tek basina yetmez; uygulama PLATFORM imzasiyla imzalanmalidir
# (kendi AOSP anahtarinla). Kullanici imzali debug APK bu yolla kurulsa bile sistem
# izinleri verilmez - tuner erisimi icin bkz. aosp/README-AOSP.md.
set -euo pipefail

APK="${1:?Kullanim: $0 <apk-dosyasi>}"
SCRIPT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
PERM_XML="$SCRIPT_DIR/aosp/privapp-permissions-tv.xml"

command -v adb >/dev/null || { echo "adb bulunamadi"; exit 1; }
[ -f "$APK" ] || { echo "APK yok: $APK"; exit 1; }

echo "[1/5] adb root + remount..."
adb root || true
adb remount

echo "[2/5] Klasorler..."
adb shell mkdir -p /system/priv-app/OwnTVSatellite
adb shell mkdir -p /system/etc/permissions

echo "[3/5] APK gonderiliyor..."
adb push "$APK" /system/priv-app/OwnTVSatellite/OwnTVSatellite.apk

echo "[4/5] privapp-permissions gonderiliyor..."
adb push "$PERM_XML" /system/etc/permissions/privapp-permissions-tv.xml

echo "[5/5] Izinler + yeniden baslatma..."
adb shell chmod 0644 /system/priv-app/OwnTVSatellite/OwnTVSatellite.apk \
                     /system/etc/permissions/privapp-permissions-tv.xml
adb shell restorecon -R /system/priv-app/OwnTVSatellite \
                        /system/etc/permissions/privapp-permissions-tv.xml || true
echo "Cihaz yeniden baslatiliyor..."
echo "Baslatma sonrasi kontrol: adb shell dumpsys package tv.own.owntv | grep -A2 grantedPermissions"
adb reboot
