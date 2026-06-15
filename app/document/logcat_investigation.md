# SignageX Player — Logcat Investigation Report

> **Device**: Rockchip rk3399, Android 7.1.2 (API 25), Player Code: `bc8b41`
> **Log window**: ~45 minutes (13:34 → 14:19 CDT, June 10 2026)
> **Total log lines**: 784
> **Process PID**: 18461

---

## Issue #1 — 🔴 Empty MQTT Topic (Every 5 Minutes, Twice)

### Symptoms
```
E/MqttClientHelper: Failed to publish message to topic: 
E/MqttClientHelper: java.lang.IllegalArgumentException: Invalid topic length, should be in range[1, 65535]!
```
Repeats **twice every 5 minutes** — once for resource usage, once for logs. That's **~24 errors/hour** with full stack traces.

### Root Cause — Race Condition Between `onCreate()` and `onStartCommand()`

```mermaid
sequenceDiagram
    participant Android
    participant onCreate
    participant onStartCommand
    participant createSession API

    Android->>onCreate: Service starts
    onCreate->>createSession API: POST /player/connection (async)
    Note right of createSession API: API call is async<br/>Takes 1-3 seconds
    Android->>onStartCommand: Called IMMEDIATELY after onCreate
    onStartCommand->>onStartCommand: topic = mPref.getString("device.details.code")
    Note right of onStartCommand: topic = "" (empty!)<br/>createSession hasn't returned yet
    onStartCommand->>onStartCommand: startLogSendingTimerCoroutine("", 10)
    onStartCommand->>onStartCommand: startSendingResourceUsagePeriodically("")
    Note right of onStartCommand: Both timers now run forever<br/>with empty topic ""
    createSession API-->>onCreate: Response: player_code = "bc8b41"
    onCreate->>onCreate: mPref.putString("device.details.code", "bc8b41")
    Note right of onCreate: Too late! Timers already started with ""
```

The exact flow in code:

1. [onCreate():131-140](file:///Users/arsalanbaig/sites/Techinoid/Products/SignageX/signagex-player-android/app/src/main/java/com/signagex/ai/data/service/MqttClientService.kt#L131-L140) — calls `createSession()` which fires an **async** coroutine to POST to `/player/connection`
2. [onStartCommand():151-155](file:///Users/arsalanbaig/sites/Techinoid/Products/SignageX/signagex-player-android/app/src/main/java/com/signagex/ai/data/service/MqttClientService.kt#L151-L155) — runs **immediately** after `onCreate()`, reads `PREF_DEVICE_CODE` from SharedPrefs
3. [SharedPrefsHelper.getString():22-24](file:///Users/arsalanbaig/sites/Techinoid/Products/SignageX/signagex-player-android/app/src/main/java/com/signagex/ai/data/repository/SharedPrefsHelper.kt#L22-L24) — returns `""` (empty string) as default, **not null**
4. [Line 154](file:///Users/arsalanbaig/sites/Techinoid/Products/SignageX/signagex-player-android/app/src/main/java/com/signagex/ai/data/service/MqttClientService.kt#L154): `topic!!` doesn't crash because `""` is not null
5. Both periodic timers (`startLogSendingTimerCoroutine` and `startSendingResourceUsagePeriodically`) start with topic `""`
6. Later, `createSession()` completes and saves `bc8b41` to prefs — but the timers already captured the empty string

### Confirmation from SharedPrefs
```xml
<string name="device.details.code">bc8b41</string>
```
The player code IS saved, but the timers were started BEFORE it was saved.

### Impact
- **~576 error log lines/day** (stack traces x2 every 5 min x 24 hrs)
- Resource usage and logs are **never published** to MQTT (telemetry is blind)
- Wastes CPU cycles collecting data that gets thrown away

---

## Issue #2 — 🟠 Duplicate Resource Usage Collection

### Symptoms
```
13:49:39.959 D/CPU Info: Idle Percent: 1, Used Percent: 98
13:49:39.963 D/MqttClientHelper: Mqtt stats: success_requests=41...
13:49:39.966 D/MqttClientService: Resource usage sent to MQTT successfully   ← FIRST
13:49:39.968 E/MqttClientHelper: Failed to publish...                        ← FIRST fails

13:49:39.982 D/MqttClientHelper: Mqtt stats: success_requests=41...          ← SECOND (13ms later!)
13:49:39.988 D/MqttClientService: Resource usage sent to MQTT successfully   ← SECOND
13:49:39.988 E/MqttClientHelper: Failed to publish...                        ← SECOND fails
```

### Root Cause
Resource usage is collected and published **twice** every 5 minutes. This happens because:

1. [onStartCommand()](file:///Users/arsalanbaig/sites/Techinoid/Products/SignageX/signagex-player-android/app/src/main/java/com/signagex/ai/data/service/MqttClientService.kt#L151-L155) calls **both**:
   - `startLogSendingTimerCoroutine(topic, 10)` — sends logs every 10ms (!) 
   - `startSendingResourceUsagePeriodically(topic)` — sends resource usage every 5 min
2. `onStartCommand()` is called **every time** the service is started. Since [PlayerViewModel.startService()](file:///Users/arsalanbaig/sites/Techinoid/Products/SignageX/signagex-player-android/app/src/main/java/com/signagex/ai/ui/player/PlayerViewModel.kt#L248-L257) can call `startForegroundService()` multiple times, **new timers are created without cancelling old ones**

### Impact
- Double CPU/memory usage for data collection (CPU stats use `Thread.sleep(1000)` to sample — that's 2 wasted seconds)
- Double the error log spam

---

## Issue #3 — 🟠 SELinux AVC Denials on Temperature Reading

### Symptoms
```
I/DefaultDispatch: type=1400 audit(0.0:10784): avc: denied { read } for name="temp" dev="sysfs" ino=8434
    scontext=u:r:untrusted_app:s0:c512,c768 tcontext=u:object_r:sysfs:s0 tclass=file permissive=1
```
Three denials every 5 minutes (`read`, `open`, `getattr` on `/sys/devices/virtual/thermal/thermal_zone0/temp`).

### Root Cause
[ResourceUsageCollector.getDeviceTemperature()](file:///Users/arsalanbaig/sites/Techinoid/Products/SignageX/signagex-player-android/app/src/main/java/com/signagex/ai/ResourceUsageCollector.kt#L325-L335) reads `/sys/class/thermal/thermal_zone0/temp` directly. On enforcing SELinux, this would be **blocked entirely**. It works here only because `permissive=1`.

### Impact
- SELinux audit log pollution (~36 denials/hour)
- Would break on devices with enforcing SELinux
- Temperature reading succeeds only because device is in permissive mode

---

## Issue #4 — 🟡 CPU Stats Parsing Bug (Off-By-One)

### Symptoms
```
D/CPU Stats: Raw CPU Stat Line: cpu  4302170 66811 1799585 16819092 6708 0 14087 0 0 0
D/CPU Stats: User Time: 0, Nice Time: 4302170, System Time: 66811, Idle Time: 1799585
```

Notice: `User Time: 0` but the raw line shows `cpu  4302170` — the first value (4302170) is being read as "Nice Time", not "User Time".

### Root Cause
[getCpuStats()](file:///Users/arsalanbaig/sites/Techinoid/Products/SignageX/signagex-player-android/app/src/main/java/com/signagex/ai/ResourceUsageCollector.kt#L510-L561) splits the line by `" "` (single space), but `/proc/stat` uses **double spaces** after `cpu`:

```
cpu  4302170 66811 ...
    ^^ two spaces
```

The split produces: `["cpu", "", "4302170", "66811", ...]`

So `parts[1]` = `""` (empty), `parts[2]` = `"4302170"`, etc. The code reads `parts[1]` as userTime → gets 0 (via `toLongOrNull()`), and everything shifts by one index.

### Impact
- CPU usage percentages are **wrong** — reported as 98% used when actual is lower
- All CPU telemetry data sent to the backend is inaccurate

---

## Issue #5 — 🟡 MQTT Ping Overhead (Every 60 Seconds)

### Symptoms
```
D/AlarmPingSender: Sending Ping at:1781117082887
D/AlarmPingSender: Schedule next alarm at 1781117142891
D/AlarmPingSender: Alarm scheule using setExactAndAllowWhileIdle, next: 60000
D/AlarmPingSender: Success. Release lock(MqttService.client.paho24831022785168)
```

### Analysis
MQTT keepalive is set to **60 seconds** (the Paho default). This is appropriate for a signage player that needs to be responsive. Not a bug, but noting that:
- Each ping creates an exact alarm → wakes the CPU
- On battery-powered devices this would be aggressive
- For a plugged-in signage player, this is fine

---

## Issue #6 — 🟡 Huge Base64 Image in MQTT Message

### Symptoms
```
I/MqttClientService: onMessageReceived: topic = bc8b41, message = {"action":"image","img_url":"/9j/4AAQSkZJRgABA...
```
The message contains a **full JPEG image encoded as base64** inline in the MQTT payload (~100KB+). 

### Analysis
This is the screenshot response from the remote view feature. The base64 image is sent as an MQTT message rather than uploaded to object storage. While functional, this:
- Puts significant load on the MQTT broker
- Can cause message delivery delays for other commands
- MQTT was designed for small control messages, not large binary payloads

---

## Summary

| # | Issue | Severity | Frequency | Fix Effort |
|---|-------|----------|-----------|------------|
| 1 | Empty MQTT topic (race condition) | 🔴 Critical | 24 errors/hr | M (2-3 hrs) |
| 2 | Duplicate resource collection | 🟠 High | Every 5 min | S (1 hr) |
| 3 | SELinux denials on temperature | 🟠 High | 36 denials/hr | S (30 min) |
| 4 | CPU stats parsing off-by-one | 🟡 Medium | Every 5 min | XS (15 min) |
| 5 | MQTT ping every 60s | 🟡 Info | Every 60s | N/A |
| 6 | Large base64 in MQTT messages | 🟡 Info | On demand | L (refactor) |

---

## Recommended Fix for Issue #1 (Critical)

The fix needs to address the root cause — timers must not start until the player code is available:

```diff
 // MqttClientService.kt

 override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
     val topic = mPref.getString(PREF_DEVICE_CODE)
     Log.d(TAG, "Topic is : $topic")
-    startLogSendingTimerCoroutine(topic!!, 10)
-    startSendingResourceUsagePeriodically(topic)
+    if (!topic.isNullOrEmpty()) {
+        startLogSendingTimerCoroutine(topic, 10)
+        startSendingResourceUsagePeriodically(topic)
+    } else {
+        Log.w(TAG, "Device code not yet available, skipping periodic tasks")
+    }
```

And in `subscribeToPlayerCodeTopic()`, start the timers after the player code is saved:

```diff
 private fun subscribeToPlayerCodeTopic(topic: String) {
     mPref.putString(PREF_DEVICE_CODE, topic)
     mqttClientHelper.subscribe(topic, onSuccess = {
         publishPlayerInformation(topic)
+        // Start periodic tasks now that we have a valid topic
+        startLogSendingTimerCoroutine(topic, 10)
+        startSendingResourceUsagePeriodically(topic)
     }, onFailed = {
         Log.d(TAG, "Failed to subscribe to topic: $topic")
     })
 }
```
