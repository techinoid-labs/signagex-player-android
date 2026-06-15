# SignageX Player Android — Engineering Tickets

> **Project**: SignageX Player Android (`com.signagex.ai`)
> **Date**: June 10, 2026
> **Total Tickets**: 31 (SGX-001 → SGX-031)
> **Sources**: Static codebase review + Live logcat investigation
> **Estimated Total Effort**: ~8–10 dev-days

---

## Overview

| Sprint | Tickets | Focus | Est. Effort |
|--------|---------|-------|-------------|
| **Sprint 1** | SGX-001 → SGX-005, SGX-026 | Security & critical bugs | ~2 days |
| **Sprint 2** | SGX-006 → SGX-012, SGX-027, SGX-028 | Stability, memory leaks, broken features | ~2 days |
| **Sprint 3** | SGX-013 → SGX-019, SGX-029 | Reliability, thread safety, data accuracy | ~1.5 days |
| **Sprint 4** | SGX-020 → SGX-025, SGX-030, SGX-031 | Code quality, cleanup, testing | ~2 days |

---

# Sprint 1 — Critical / Immediate

---

### SGX-001: Remove TLS Certificate Validation Bypass

| Field | Value |
|-------|-------|
| **Severity** | 🔴 Critical |
| **Type** | Security |
| **Effort** | S (1–2 hrs) |
| **Source** | Codebase Review |
| **File** | `Repository.kt` (lines 25–45) |

**Description**

The `Repository` object uses a custom `X509TrustManager` that accepts all certificates — `checkServerTrusted()` is a no-op. This disables TLS validation entirely, making all API traffic vulnerable to man-in-the-middle attacks. Any network attacker can intercept API traffic, inject malicious playlists, steal device data, and push arbitrary content to screens.

**Acceptance Criteria**
- [ ] Remove the custom `TrustManager` and use the system default
- [ ] If certificate pinning is desired, implement via OkHttp `CertificatePinner`
- [ ] Verify the app connects to `stage.signagexai.com` with valid TLS
- [ ] Test on device to confirm API calls succeed

---

### SGX-002: Switch MQTT Broker to Encrypted WebSocket (wss://)

| Field | Value |
|-------|-------|
| **Severity** | 🔴 Critical |
| **Type** | Security |
| **Effort** | S (1–2 hrs) |
| **Source** | Codebase Review |
| **File** | `MqttClientHelper.kt` (line 328) |

**Description**

The MQTT broker URL uses `ws://` (unencrypted WebSocket). All MQTT messages — device info, screenshots, playlist commands — are transmitted in plaintext over the network.

**Acceptance Criteria**
- [ ] Change `BROKER_URL` from `ws://104.248.149.55:8083/mqtt` to `wss://` endpoint
- [ ] Configure proper TLS on the MQTT broker if not already done
- [ ] Verify MQTT connection, subscription, and publishing work over `wss://`
- [ ] Confirm screenshot streaming and command reception work end-to-end

---

### SGX-003: Move Keystore Credentials Out of Version Control

| Field | Value |
|-------|-------|
| **Severity** | 🔴 Critical |
| **Type** | Security |
| **Effort** | S (1 hr) |
| **Source** | Codebase Review |
| **File** | `app/build.gradle.kts` (lines 24–29) |

**Description**

Signing keystore password, alias, and key password are hardcoded in `build.gradle.kts` and committed to git. Anyone with repository access can sign APKs as the official app.

**Acceptance Criteria**
- [ ] Move `storePassword`, `keyAlias`, `keyPassword` to `local.properties` (gitignored)
- [ ] Update `build.gradle.kts` to read credentials via `project.properties` or env vars
- [ ] Add `local.properties` to `.gitignore` if not already present
- [ ] Document the required properties in a README or setup guide
- [ ] Consider rotating the keystore if the repo has been shared externally

---

### SGX-004: Fix BootReceiver `android:permission="TODO"`

| Field | Value |
|-------|-------|
| **Severity** | 🔴 Critical |
| **Type** | Bug |
| **Effort** | XS (30 min) |
| **Source** | Codebase Review |
| **File** | `AndroidManifest.xml` (lines 86–93) |

**Description**

The `BootReceiver` has `android:permission="TODO"`, a placeholder that was never replaced. This may prevent the boot receiver from working correctly on some devices, meaning the app won't auto-start after reboot.

**Acceptance Criteria**
- [ ] Remove `android:permission="TODO"` or replace with a valid permission
- [ ] Verify app auto-starts after device reboot on a physical device
- [ ] Test on Android 8+ where implicit broadcast restrictions apply

---

### SGX-005: Fix Hardcoded GPS Coordinates in Player Information

| Field | Value |
|-------|-------|
| **Severity** | 🔴 Critical |
| **Type** | Bug |
| **Effort** | M (2–4 hrs) |
| **Source** | Codebase Review |
| **File** | `PlayerInformation.kt` (lines 101–139) |

**Description**

The `collectPlayerInformation()` method calls `getLocation()` asynchronously but uses the results synchronously. The latitude/longitude are always hardcoded to `31.5204, 74.3587` (Lahore). The async callback results are discarded.

**Acceptance Criteria**
- [ ] Refactor `collectPlayerInformation()` to be a suspend function or use a blocking approach
- [ ] Use actual device coordinates instead of hardcoded values
- [ ] Handle case where location is unavailable (fallback to `null`)
- [ ] Verify location data is accurate on a physical device

---

### SGX-026: Fix Race Condition — Periodic Timers Start With Empty MQTT Topic

| Field | Value |
|-------|-------|
| **Severity** | 🔴 Critical |
| **Type** | Bug — Race Condition |
| **Effort** | M (2–3 hrs) |
| **Source** | Logcat Investigation |
| **File** | `MqttClientService.kt` (lines 131–155, 252–258, 388–406) |

**Description**

`onStartCommand()` reads the player code from SharedPreferences and starts two periodic timers (log sending and resource usage reporting) immediately. However, `onCreate()` calls `createSession()` asynchronously — the API response that provides the player code hasn't returned yet. Both timers run forever with an empty string `""` as the topic, causing every MQTT publish to fail with `IllegalArgumentException: Invalid topic length`.

**Evidence from Logcat**
```
I/MqttClientService: Resources send successfully to         ← empty topic
E/MqttClientHelper: Failed to publish message to topic:     ← empty topic
E/MqttClientHelper: java.lang.IllegalArgumentException: Invalid topic length
```
Repeats **twice every 5 minutes** (~576 error log lines/day).

**Root Cause Chain**

1. `onCreate()` calls `createSession()` → async coroutine POSTs to `/player/connection`
2. `onStartCommand()` runs immediately after → reads `PREF_DEVICE_CODE` = `""` (default)
3. `topic!!` doesn't crash because `""` ≠ null
4. Both timers start with empty topic, never re-read the topic after it's saved

**Acceptance Criteria**
- [ ] Guard `onStartCommand()` — do NOT start timers if topic is null or empty
- [ ] Move timer startup to `subscribeToPlayerCodeTopic()` after player code is saved
- [ ] Cancel existing timers before starting new ones (prevents duplicates)
- [ ] Verify resource usage and log data appears on the backend after fix
- [ ] Verify no `Invalid topic length` errors in logcat over 30 minutes

---

# Sprint 2 — High Priority

---

### SGX-006: Consolidate API Base URLs (Remove Dead ngrok)

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Type** | Bug / Tech Debt |
| **Effort** | S (1–2 hrs) |
| **Source** | Codebase Review |
| **Files** | `AppModule.kt` (line 25), `Repository.kt` (line 19) |

**Description**

Two different base URLs exist: `AppModule` uses a dead ngrok tunnel URL, while `Repository` uses the staging URL. The Hilt-provided `ApiService` is broken and unused. `MqttClientService` uses `Repository.apiService` directly, bypassing Hilt DI.

**Acceptance Criteria**
- [ ] Remove the ngrok URL from `AppModule`
- [ ] Use a single source of truth for the API base URL (e.g. `BuildConfig`)
- [ ] Refactor `MqttClientService` to use Hilt-injected `ApiService`
- [ ] Support debug/staging/production URL switching via build flavors

---

### SGX-007: Fix Memory Leaks in PlayerViewModel

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Type** | Bug |
| **Effort** | M (3–4 hrs) |
| **Source** | Codebase Review |
| **File** | `PlayerViewModel.kt` |

**Description**

Multiple resource leaks:
1. `setDuration()` creates new `CoroutineScope(Dispatchers.IO)` instances instead of using `viewModelScope`
2. `registerReceiver()` registers two broadcast receivers that are never unregistered in `onCleared()`
3. Multiple `Handler.postDelayed()` callbacks (lines 610, 653, 687) are never cleaned up

**Acceptance Criteria**
- [ ] Replace `CoroutineScope(Dispatchers.IO)` with `viewModelScope` in `setDuration()`
- [ ] Unregister `appReceiver` and `networkReceiver` in `onCleared()`
- [ ] Track and cancel all `Handler.postDelayed()` callbacks in `onCleared()`
- [ ] Verify no leaked receivers via `adb shell dumpsys activity broadcasts`

---

### SGX-008: Make `_uiManager` LiveData Private

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Type** | Code Quality |
| **Effort** | XS (15 min) |
| **Source** | Codebase Review |
| **File** | `PlayerViewModel.kt` (line 71) |

**Description**

`_uiManager` is `val _uiManager = MutableLiveData<UIManager>()` — public and mutable. Views could directly modify the ViewModel state, breaking unidirectional data flow.

**Acceptance Criteria**
- [ ] Change `val _uiManager` to `private val _uiManager`
- [ ] Ensure all external access goes through `uiObserver()` returning `LiveData<UIManager>`
- [ ] Fix any compilation errors in files that reference `_uiManager` directly

---

### SGX-009: Fix `isSubscribed()` — Always Returns True

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Type** | Bug |
| **Effort** | S (1 hr) |
| **Source** | Codebase Review |
| **File** | `MqttClientHelper.kt` (lines 247–249) |

**Description**

```kotlin
fun isSubscribed(topic: String): Boolean {
    return topic.contains(topic) // A string always contains itself → always true
}
```

**Acceptance Criteria**
- [ ] Maintain a `Set<String>` of actively subscribed topics
- [ ] Update the set in `subscribe()` and `unsubscribe()` callbacks
- [ ] Return actual subscription state from `isSubscribed()`

---

### SGX-010: Replace Deprecated `getRunningServices()`

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Type** | Bug |
| **Effort** | S (1–2 hrs) |
| **Source** | Codebase Review |
| **File** | `MqttClientService.kt` (lines 105–111) |

**Description**

`ActivityManager.getRunningServices()` is deprecated since API 26 and returns incomplete results. `MqttClientService.isRunning()` may return `false` when the service is running, causing duplicate service starts.

**Acceptance Criteria**
- [ ] Use a static `AtomicBoolean` flag set in `onCreate()`/`onDestroy()`
- [ ] Or use `ServiceConnection` with `bindService()` to check state
- [ ] Verify service is not started multiple times

---

### SGX-011: Fix Incomplete Audio Unmute Logic

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Type** | Bug |
| **Effort** | XS (30 min) |
| **Source** | Codebase Review |
| **File** | `PlayerSettings.kt` (lines 368–391) |

**Description**

The `handleAudioSettings(mute=false)` branch computes `maxVolume` but never calls `setStreamVolume()`. Audio is never restored when unmuting.

**Acceptance Criteria**
- [ ] Call `audioManager.setStreamVolume()` in the unmute branch
- [ ] Restore volume to previously saved level or sensible default (50%)
- [ ] Test mute/unmute cycle works correctly on device

---

### SGX-012: Fix `applyScreenPowerMode()` — Silent No-Op

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Type** | Bug |
| **Effort** | S (1 hr) |
| **Source** | Codebase Review |
| **File** | `PlayerSettings.kt` (lines 483–516) |

**Description**

`PlayerSettings.init()` stores `applicationContext`, but `applyScreenPowerMode()` casts `context as? Activity`, which always returns `null` for `applicationContext`. The keep-screen-on feature silently never works.

**Acceptance Criteria**
- [ ] Pass the `Activity` reference directly when calling `applyScreenPowerMode()`
- [ ] Or apply `FLAG_KEEP_SCREEN_ON` in `PlayerActivity` instead
- [ ] Verify screen stays on when setting is enabled

---

### SGX-027: Prevent Duplicate Periodic Timer Creation on Service Re-Start

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Type** | Bug — Resource Leak |
| **Effort** | S (1 hr) |
| **Source** | Logcat Investigation |
| **File** | `MqttClientService.kt` (lines 151–155, 368–374, 388–406) |

**Description**

`onStartCommand()` creates new coroutine timers every time it is called without cancelling old ones. Since `startForegroundService()` can be called multiple times, duplicate timers accumulate.

**Evidence from Logcat**
```
13:49:39.966 D/MqttClientService: Resource usage sent to MQTT successfully  ← FIRST
13:49:39.982 D/MqttClientHelper: Mqtt stats: ...                           ← SECOND (13ms later)
13:49:39.988 D/MqttClientService: Resource usage sent to MQTT successfully  ← SECOND
```
Two complete collection-and-publish cycles within 30ms confirms duplicate timers.

**Acceptance Criteria**
- [ ] Track the resource usage job in a class variable (like `logSendingJob`)
- [ ] Cancel existing jobs before starting new ones
- [ ] Add `if (job?.isActive == true) return` guard
- [ ] Verify only one resource/log message published per cycle

---

### SGX-028: Handle SELinux Denial for Thermal Zone Temperature Reading

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Type** | Bug — Compatibility |
| **Effort** | S (30 min) |
| **Source** | Logcat Investigation |
| **File** | `ResourceUsageCollector.kt` (lines 325–335) |

**Description**

`getDeviceTemperature()` reads `/sys/class/thermal/thermal_zone0/temp` directly, triggering SELinux AVC denials. Works only because this device is in `permissive` mode. Would silently fail on enforcing devices.

**Evidence from Logcat**
```
avc: denied { read } for name="temp" ... scontext=u:r:untrusted_app ... permissive=1
avc: denied { open } for path="/sys/devices/virtual/thermal/thermal_zone0/temp"
avc: denied { getattr } for path="/sys/devices/virtual/thermal/thermal_zone0/temp"
```
~36 denial lines/hour.

**Acceptance Criteria**
- [ ] Use `HardwarePropertiesManager` (API 24+) or shell `cat` via `su` for rooted devices
- [ ] Keep sysfs fallback in try/catch, add one-time-skip flag on failure
- [ ] Report temperature as `null`/`-1` when unavailable (not `0.0f`)
- [ ] Verify no SELinux denials in logcat after fix

---

# Sprint 3 — Medium Priority

---

### SGX-013: Replace Hardcoded Interactivity Duration

| Field | Value |
|-------|-------|
| **Severity** | 🟡 Medium |
| **Type** | Bug |
| **Effort** | S (1 hr) |
| **Source** | Codebase Review |
| **File** | `PlayerViewModel.kt` (line 684) |

**Description**

`playNextFromQueue()` uses a hardcoded `10000L` milliseconds for interactivity duration instead of reading from the interactivity data.

**Acceptance Criteria**
- [ ] Read duration from the interactivity media item settings
- [ ] Fall back to 10 seconds if no duration is provided
- [ ] Log the actual duration being used

---

### SGX-014: Add Thread Safety to CampaignCycler

| Field | Value |
|-------|-------|
| **Severity** | 🟡 Medium |
| **Type** | Bug |
| **Effort** | M (2–3 hrs) |
| **Source** | Codebase Review |
| **File** | `CampaignCycler.kt` |

**Description**

`mCampaigns` is a `MutableList` accessed from multiple threads (MQTT, main, IO) with no synchronization, risking `ConcurrentModificationException`.

**Acceptance Criteria**
- [ ] Use `Collections.synchronizedList()` or `CopyOnWriteArrayList`
- [ ] Add synchronization for `campaignPtr`
- [ ] Test rapid playlist updates don't cause crashes

---

### SGX-015: Fix Recursive `startForegroundService()` Call

| Field | Value |
|-------|-------|
| **Severity** | 🟡 Medium |
| **Type** | Code Quality |
| **Effort** | XS (15 min) |
| **Source** | Codebase Review |
| **File** | `MqttClientService.kt` (line 199) |

**Description**

In `startForegroundService()`, the method calls `startForegroundService(Intent(this, MqttClientService::class.java))`, starting itself again unnecessarily.

**Acceptance Criteria**
- [ ] Remove the self-starting call
- [ ] Keep only notification channel creation and `startForeground()`
- [ ] Verify foreground notification still appears correctly

---

### SGX-016: Fix Null Safety — Force Unwrap on Topic

| Field | Value |
|-------|-------|
| **Severity** | 🟡 Medium |
| **Type** | Bug |
| **Effort** | XS (30 min) |
| **Source** | Codebase Review |
| **File** | `MqttClientService.kt` (lines 152–154) |

**Description**

`mPref.getString(PREF_DEVICE_CODE)` returns `""` on first launch, but is force-unwrapped with `!!`. While this doesn't crash (empty ≠ null), it feeds an empty topic into all downstream functions.

> **Note**: This is closely related to SGX-026 (race condition). Fixing SGX-026 also resolves this ticket.

**Acceptance Criteria**
- [ ] Add null/empty check before using the topic
- [ ] Skip log/resource sending if topic is not available
- [ ] Log a warning when topic is missing

---

### SGX-017: Extract Magic Number 625×625 Resolution

| Field | Value |
|-------|-------|
| **Severity** | 🟡 Medium |
| **Type** | Code Quality |
| **Effort** | XS (30 min) |
| **Source** | Codebase Review |
| **File** | `PlayerActivity.kt` (line 147) |

**Description**

The `625x625` resolution check gates a different rendering path (composition vs zone fragments) with no documentation.

**Acceptance Criteria**
- [ ] Extract to named constants (e.g. `COMPOSITION_RESOLUTION`)
- [ ] Add comment explaining the rendering mode switch
- [ ] Consider making this a campaign property instead of magic number

---

### SGX-018: Remove Deprecated `jcenter()` Repository

| Field | Value |
|-------|-------|
| **Severity** | 🟡 Medium |
| **Type** | Tech Debt |
| **Effort** | S (1–2 hrs) |
| **Source** | Codebase Review |
| **File** | `settings.gradle.kts` (line 13) |

**Description**

JCenter is deprecated and read-only. Dependencies may become unavailable.

**Acceptance Criteria**
- [ ] Remove `jcenter()` from repositories
- [ ] Verify all dependencies resolve from `google()`, `mavenCentral()`, or `jitpack.io`
- [ ] Build succeeds after removal

---

### SGX-019: Upgrade Java Source/Target from 1.8

| Field | Value |
|-------|-------|
| **Severity** | 🟡 Medium |
| **Type** | Tech Debt |
| **Effort** | S (1–2 hrs) |
| **Source** | Codebase Review |
| **File** | `app/build.gradle.kts` (lines 69–75) |

**Description**

Using `sourceCompatibility = JavaVersion.VERSION_1_8` with JDK 21 produces deprecation warnings. Java 8 target support will be removed in future JDK versions.

**Acceptance Criteria**
- [ ] Upgrade to `VERSION_11` or `VERSION_17`
- [ ] Update `jvmTarget` to match
- [ ] Verify build passes without deprecation warnings

---

### SGX-029: Fix CPU Stats Parsing Off-By-One Error in `/proc/stat`

| Field | Value |
|-------|-------|
| **Severity** | 🟡 Medium |
| **Type** | Bug — Data Accuracy |
| **Effort** | XS (15 min) |
| **Source** | Logcat Investigation |
| **File** | `ResourceUsageCollector.kt` (line 520) |

**Description**

`getCpuStats()` splits `/proc/stat` by single space `" "`, but the kernel uses **double spaces** after `cpu`. This shifts all parsed values by one index.

**Evidence from Logcat**
```
Raw CPU Stat Line: cpu  4302170 66811 1799585 ...
User Time: 0, Nice Time: 4302170, System Time: 66811, Idle Time: 1799585
```
User Time should be `4302170` but is reported as `0`. CPU usage is reported as 98% when it's not.

**Root Cause**

`line.split(" ")` produces `["cpu", "", "4302170", ...]` — `parts[1]` = `""` → `toLongOrNull()` = null → 0.

**Acceptance Criteria**
- [ ] Change `line.split(" ")` to `line.trim().split("\\s+".toRegex())`
- [ ] Verify `User Time` matches first numeric value in `/proc/stat`
- [ ] Verify CPU percentages are realistic

---

# Sprint 4 — Low Priority / Backlog

---

### SGX-020: Remove Duplicate `isFireTVDevice()` Implementation

| Field | Value |
|-------|-------|
| **Severity** | 🔵 Low |
| **Type** | Code Quality |
| **Effort** | XS (15 min) |
| **Source** | Codebase Review |
| **Files** | `LandingActivity.kt` (lines 66–69), `Utils.kt` (lines 56–58) |

**Description**

Same function defined in both files. The `LandingActivity` version should be removed.

**Acceptance Criteria**
- [ ] Remove `isFireTVDevice()` from `LandingActivity`
- [ ] Update call to use `Utils.isFireTVDevice(this)`

---

### SGX-021: Fix Filename Typo — `BootRecevier.kt`

| Field | Value |
|-------|-------|
| **Severity** | 🔵 Low |
| **Type** | Code Quality |
| **Effort** | XS (15 min) |
| **Source** | Codebase Review |
| **File** | `BootRecevier.kt` |

**Description**

Filename is `BootRecevier.kt` — should be `BootReceiver.kt`.

**Acceptance Criteria**
- [ ] Rename file to `BootReceiver.kt`
- [ ] Verify build succeeds

---

### SGX-022: Remove Unused Hilt `ApiService` Provider

| Field | Value |
|-------|-------|
| **Severity** | 🔵 Low |
| **Type** | Tech Debt |
| **Effort** | S (1 hr) |
| **Source** | Codebase Review |
| **File** | `AppModule.kt` (lines 27–34) |

**Description**

Hilt-provided `ApiService` from `AppModule.getApiService()` uses dead ngrok URL and appears unused. `MqttClientService` calls `Repository.apiService` directly.

**Acceptance Criteria**
- [ ] Decide: use Hilt DI or `Repository` singleton for API calls
- [ ] Remove the unused path
- [ ] Ensure no duplicate API configurations

---

### SGX-023: Fix Inconsistent Package Import for InteractivityHandler

| Field | Value |
|-------|-------|
| **Severity** | 🔵 Low |
| **Type** | Code Quality |
| **Effort** | XS (15 min) |
| **Source** | Codebase Review |
| **File** | `PlayerActivity.kt` (line 28) |

**Description**

Import is `com.signagex.ai.interactivity.InteractivityHandler` but class resides at `com.signagex.ai.data.interactivity.InteractivityHandler`.

**Acceptance Criteria**
- [ ] Verify correct package path and fix import
- [ ] Or move class to match if intentional

---

### SGX-024: Remove Commented-Out Code

| Field | Value |
|-------|-------|
| **Severity** | 🔵 Low |
| **Type** | Code Quality |
| **Effort** | S (1 hr) |
| **Source** | Codebase Review |
| **Files** | Multiple files |

**Description**

Various files have commented-out code:
- `PlayerSettings.kt` (lines 164–170)
- `Repository.kt` (lines 18, 20)
- `AndroidManifest.xml` (lines 136–144)
- `MqttClientHelper.kt` (lines 325–327)

**Acceptance Criteria**
- [ ] Remove all commented-out code blocks
- [ ] Rely on git history for old code
- [ ] Build succeeds after cleanup

---

### SGX-025: Add Unit Tests

| Field | Value |
|-------|-------|
| **Severity** | 🔵 Low |
| **Type** | Testing |
| **Effort** | L (1–2 days) |
| **Source** | Codebase Review |
| **Files** | New test files |

**Description**

The project has zero unit tests. Critical business logic has no test coverage.

**Acceptance Criteria**
- [ ] Unit tests for `RestrictionEngine` (date/time evaluation)
- [ ] Unit tests for `CampaignScheduler` (validity monitoring)
- [ ] Unit tests for `CampaignCycler` (playlist parsing, cycling)
- [ ] Unit tests for `DownloadManagerHelper` (status tracking)
- [ ] ≥60% coverage on business logic classes
- [ ] Tests run via `./gradlew test`

---

### SGX-030: MQTT Keepalive Ping Interval Review

| Field | Value |
|-------|-------|
| **Severity** | 🔵 Low |
| **Type** | Optimization |
| **Effort** | XS (15 min) |
| **Source** | Logcat Investigation |
| **File** | `MqttClientHelper.kt` |

**Description**

MQTT keepalive is 60 seconds (Paho default), creating an exact alarm every minute. For plugged-in signage players this is fine; for battery-powered devices (Fire TV Stick) it's aggressive.

**Acceptance Criteria**
- [ ] Consider increasing keepalive to 120–180s for battery devices
- [ ] Or accept 60s and suppress verbose ping logging

---

### SGX-031: Evaluate Screenshot Delivery Over MQTT vs Object Storage

| Field | Value |
|-------|-------|
| **Severity** | 🔵 Low |
| **Type** | Architecture Review |
| **Effort** | L (1–2 days, refactor) |
| **Source** | Logcat Investigation |
| **Files** | `MqttClientService.kt`, `MqttClientHelper.kt`, `ScreenCaptureManager.kt` |

**Description**

Screenshots for remote view are encoded as base64 JPEG and sent inline in MQTT payloads (~100KB+ per message). MQTT is designed for small control messages, not large binary data.

**Acceptance Criteria**
- [ ] Evaluate uploading screenshots to S3/object storage, sending URL via MQTT
- [ ] If keeping base64, add quality/resolution reduction
- [ ] Add throttling to prevent >N screenshots/second
- [ ] Document the design decision

---

# Full Ticket Index

| Ticket | Title | Severity | Sprint | Effort | Source |
|--------|-------|----------|--------|--------|--------|
| SGX-001 | TLS Certificate Validation Bypass | 🔴 Critical | 1 | S | Code Review |
| SGX-002 | Unencrypted MQTT WebSocket | 🔴 Critical | 1 | S | Code Review |
| SGX-003 | Hardcoded Keystore Credentials | 🔴 Critical | 1 | S | Code Review |
| SGX-004 | BootReceiver `permission="TODO"` | 🔴 Critical | 1 | XS | Code Review |
| SGX-005 | Hardcoded GPS Coordinates | 🔴 Critical | 1 | M | Code Review |
| SGX-026 | Race Condition — Empty MQTT Topic | 🔴 Critical | 1 | M | Logcat |
| SGX-006 | Dead ngrok URL / Dual Base URLs | 🟠 High | 2 | S | Code Review |
| SGX-007 | Memory Leaks in PlayerViewModel | 🟠 High | 2 | M | Code Review |
| SGX-008 | Public MutableLiveData | 🟠 High | 2 | XS | Code Review |
| SGX-009 | `isSubscribed()` Always True | 🟠 High | 2 | S | Code Review |
| SGX-010 | Deprecated `getRunningServices()` | 🟠 High | 2 | S | Code Review |
| SGX-011 | Audio Unmute Does Nothing | 🟠 High | 2 | XS | Code Review |
| SGX-012 | Screen Power Mode Silent No-Op | 🟠 High | 2 | S | Code Review |
| SGX-027 | Duplicate Periodic Timers | 🟠 High | 2 | S | Logcat |
| SGX-028 | SELinux Denial on Temperature | 🟠 High | 2 | S | Logcat |
| SGX-013 | Hardcoded Interactivity Duration | 🟡 Medium | 3 | S | Code Review |
| SGX-014 | Thread Safety in CampaignCycler | 🟡 Medium | 3 | M | Code Review |
| SGX-015 | Recursive startForegroundService | 🟡 Medium | 3 | XS | Code Review |
| SGX-016 | Force Unwrap `topic!!` | 🟡 Medium | 3 | XS | Code Review |
| SGX-017 | Magic Number 625×625 | 🟡 Medium | 3 | XS | Code Review |
| SGX-018 | Deprecated `jcenter()` | 🟡 Medium | 3 | S | Code Review |
| SGX-019 | Java 8 Source/Target | 🟡 Medium | 3 | S | Code Review |
| SGX-029 | CPU Stats Off-By-One | 🟡 Medium | 3 | XS | Logcat |
| SGX-020 | Duplicate `isFireTVDevice()` | 🔵 Low | 4 | XS | Code Review |
| SGX-021 | Filename Typo `BootRecevier` | 🔵 Low | 4 | XS | Code Review |
| SGX-022 | Unused Hilt ApiService | 🔵 Low | 4 | S | Code Review |
| SGX-023 | Wrong Package Import | 🔵 Low | 4 | XS | Code Review |
| SGX-024 | Commented-Out Dead Code | 🔵 Low | 4 | S | Code Review |
| SGX-025 | Zero Unit Tests | 🔵 Low | 4 | L | Code Review |
| SGX-030 | MQTT Ping Interval Review | 🔵 Low | 4 | XS | Logcat |
| SGX-031 | Screenshot via MQTT Review | 🔵 Low | 4 | L | Logcat |
