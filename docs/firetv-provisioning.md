# Dedicated Fire TV provisioning

Validated on Amazon AFTMA08C15, Fire OS 8 / Android 11, SignageX 1.0.5,
192.168.1.122:5555 on 2026-10-30. This is per-device provisioning, not an
APK change or a guarantee for all Fire TV firmware versions.

## Boot launch

The boot receiver starts MQTT and then LandingActivity. On this device, Fire OS
blocked the activity launch while allowing the background service to run.
Grant the app's declared display-over-other-apps permission on a dedicated,
administrator-authorized signage device:

```sh
adb -s 192.168.1.122:5555 shell appops set com.signagex.ai SYSTEM_ALERT_WINDOW allow
adb -s 192.168.1.122:5555 shell appops write-settings
```

This permission also permits overlays. Save before reboot: an immediate reboot
without `write-settings` lost the first test grant. After saving, a real reboot
produced `Background activity start for com.signagex.ai allowed because
SYSTEM_ALERT_WINDOW permission is granted` and opened PlayerActivity without
an ADB activity launch or remote input.

## Idle display

Record existing settings before changing them. On the tested device the originals
were screensaver_enabled=1, sleep_timeout=1200000, screen_off_timeout=300000.

```sh
adb -s 192.168.1.122:5555 shell settings put secure screensaver_enabled 0
adb -s 192.168.1.122:5555 shell settings put secure sleep_timeout 0
adb -s 192.168.1.122:5555 shell settings put system screen_off_timeout 2147483647
```

These settings survived reboot. The APK additionally holds KEEP_SCREEN_ON while
the player is visible. They do not lock out Home, deliberate exit, power-off,
force-stop, or settings changes, and do not configure the connected TV's own
sleep timer. Factory resets or reinstallations may require provisioning again.

## Verification

Reboot, allow boot broadcasts to finish, and do not manually launch the app.
Confirm PlayerActivity is resumed, the saved content renders, MQTT reconnects,
and content synchronization is acknowledged. Check `dumpsys power` for Awake,
display ON, screensaver disabled, and the retained timeout values. Observe
without remote input beyond the previous screensaver interval and inspect
crash/ANR records. This is a short smoke test, not an all-day stability guarantee.

Reference: https://developer.android.com/guide/components/activities/background-starts
