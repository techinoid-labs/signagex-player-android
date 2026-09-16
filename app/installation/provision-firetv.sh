#!/usr/bin/env bash
# One-time provisioning for a Fire TV device (Fire OS 6/7/8) so SignageX remote view and
# remote control work — after this the device needs NO further ADB access, ever, on any
# network, including across APK updates.
#
# WHY Fire TV needs this at all:
#   * No root, so the `su` + `screencap` path in ScreenCaptureManager can never work —
#     capture must go through MediaProjection.
#   * No touchscreen, so nobody can tap "Start now" on SystemUI's screen-capture consent
#     dialog. Granting the PROJECT_MEDIA app-op makes SystemUI skip the dialog entirely.
#   * Fire OS Settings > Accessibility lists only Amazon's own services, and
#     android.settings.ACCESSIBILITY_DETAILS_SETTINGS resolves to a CTS stub — so a
#     third-party accessibility service (needed for remote click/swipe/back/home) can only
#     be enabled by writing Settings.Secure.
#
# WHAT SURVIVES WHAT (measured on AFTSS / Fire OS 7.7.1.5):
#   grant WRITE_SECURE_SETTINGS     reboot: yes  pm install -r: yes  force-stop: yes
#   appops PROJECT_MEDIA allow      reboot: yes  pm install -r: yes  force-stop: yes
#   enabled_accessibility_services  reboot: yes  pm install -r: yes  force-stop: NO (wiped)
#
# That last cell is why step 1 matters most: any force-stop (crash, maintenance, some install
# flows) wipes the accessibility entry, and with WRITE_SECURE_SETTINGS granted App.onCreate()
# puts it back on the next start — no laptop on the customer's LAN, ever.
#
# Usage:
#   ./app/installation/provision-firetv.sh 192.168.100.21:5555 [path/to.apk]
# On the stick first: Settings > My Fire TV > Developer Options > ADB debugging = ON,
# then read the IP from Settings > My Fire TV > About > Network.

set -euo pipefail

PKG="com.signagex.ai"
SERVICE="$PKG/$PKG.data.service.GestureDispatchService"
DEVICE="${1:-}"
APK="${2:-app/build/outputs/apk/production/release/signagex-ai-production-1.0.1.apk}"

if [ -z "$DEVICE" ]; then
    echo "usage: $0 <ip:5555> [apk]" >&2
    exit 1
fi

echo "==> connecting to $DEVICE"
adb connect "$DEVICE" >/dev/null
adb -s "$DEVICE" wait-for-device
echo "    $(adb -s "$DEVICE" shell getprop ro.product.model | tr -d '\r') / $(adb -s "$DEVICE" shell getprop ro.build.version.name | tr -d '\r')"

if [ -f "$APK" ]; then
    echo "==> installing $APK"
    # push + `pm install` is more reliable than `adb install` over Wi-Fi ADB
    adb -s "$DEVICE" push "$APK" /data/local/tmp/sgx.apk >/dev/null
    adb -s "$DEVICE" shell "pm install -r -d /data/local/tmp/sgx.apk"
    adb -s "$DEVICE" shell "rm -f /data/local/tmp/sgx.apk"
else
    echo "==> no APK at $APK — skipping install (provisioning still applies)"
fi

# 1. THE important one: lets the app switch its own accessibility service back on after
#    every update. It is a `development` permission, so pm grant is allowed to hand it out.
echo "==> granting WRITE_SECURE_SETTINGS (permanent, survives updates)"
adb -s "$DEVICE" shell "pm grant $PKG android.permission.WRITE_SECURE_SETTINGS"

# 2. Optional but recommended: makes the very first remote view silent instead of relying on
#    the accessibility service to click the consent dialog.
echo "==> granting PROJECT_MEDIA app-op (silent screen-capture consent)"
adb -s "$DEVICE" shell "cmd appops set $PKG PROJECT_MEDIA allow"

# 3. Immediate effect — the app would also do this itself on next start thanks to step 1.
echo "==> enabling GestureDispatchService (remote click / swipe / back / home)"
adb -s "$DEVICE" shell "settings put secure enabled_accessibility_services $SERVICE"
adb -s "$DEVICE" shell "settings put secure accessibility_enabled 1"

# 4. SGX-050: lets the player report its position, which the CMS shows as "Location".
#    A runtime permission cannot be self-granted without root, and Fire TV has neither root
#    nor an input device to answer the permission dialog — so ADB is the only way in. Without
#    it the player still reports a location, but only the city-level IP estimate.
#    FINE implies COARSE, so one grant is enough.
echo "==> granting ACCESS_FINE_LOCATION (player location reporting)"
adb -s "$DEVICE" shell "pm grant $PKG android.permission.ACCESS_FINE_LOCATION"

echo "==> launching player"
adb -s "$DEVICE" shell "am start -n $PKG/.ui.activity.LandingActivity" >/dev/null

echo "==> verifying"
adb -s "$DEVICE" shell "dumpsys package $PKG | grep 'WRITE_SECURE_SETTINGS: granted'"
adb -s "$DEVICE" shell "cmd appops get $PKG PROJECT_MEDIA"
adb -s "$DEVICE" shell "dumpsys package $PKG | grep 'ACCESS_FINE_LOCATION: granted'" \
    || echo "WARNING: ACCESS_FINE_LOCATION not granted — location falls back to IP estimate"
adb -s "$DEVICE" shell "sleep 6; dumpsys accessibility | grep -o 'capabilities=[0-9]*' || echo 'WARNING: accessibility service not bound'"
echo "done — capabilities must be present (43 on Fire OS 7); that bit set means gestures work."
