# Crash and suspected ANR reporting

The player publishes incidents on its existing player-code MQTT topic (for example,
`bc8b41`) using `action: player_logs`, `sender: android`, and `type: ERROR`.
Messages use QoS 1 and are **not retained**. Existing log consumers can use `log`
and `name`; structured consumers should deduplicate using `event_id`.

Additional fields:

- `schema_version`: currently 1.
- `incident_type`: `crash` or `suspected_anr`.
- `event_id`: stable UUID retained across retries.
- `date_time`: original detection time, ISO 8601 UTC, not delivery time.
- `player_code`, `app_version`, `version_code`, `android_version`, `device_model`.
- `process_id`, `session_id`, `thread_name`, and `campaign_id` when playing.
- `stack_trace` (limited to 24,000 characters), `blocked_duration_ms`.

## Capture and delivery

The Application installs an uncaught-exception handler, persists JVM crash reports
synchronously, then delegates to the previous Android handler. It does not suppress
crashes or implement automatic relaunch. The normal application restart delivers
saved reports once the MQTT service connects.

A daemon watchdog probes the main looper. After 10 seconds without a response it
saves one suspected ANR per continuous stall, with the main-thread stack. Debugger
pauses are excluded and the timer uses uptime so device sleep is not counted.
This is a watchdog observation, not confirmation of an Android system ANR.
Recovered freezes can be delivered without restarting; unrecovered freezes remain
on disk for the next process start.

Reports are written via fsync and atomic rename in the application's private
no-backup directory. The queue keeps the newest 32 reports, evicting older reports
when full. A report captured for a paired player is not sent to another player
code after re-pairing. Reports captured before pairing may use the first connected
topic. URLs and common credential patterns are redacted; full preferences and
campaign/media payloads are never attached.

The service checks the outbox on MQTT connection and every five seconds. A report
is deleted only after the QoS 1 publish callback confirms broker delivery. Failure
keeps it queued; missing callbacks allow retry after a minute. Duplicates can occur
if the process dies after broker delivery but before local deletion, so consumers
must deduplicate by event ID. Broker acknowledgement is not acknowledgement of CMS
storage or UI display.

## Limits

Native crashes, SIGKILL, power loss, and failures before handler installation cannot
reliably be recorded by this JVM handler. Severe memory exhaustion or unavailable
storage may also prevent persistence. Release application frames may be obfuscated;
retain the matching build's R8 mapping when diagnosing them.

## Validation on Android 7.1.2 RK3399

A separate temporary instrumentation APK (not a component of the production APK)
was used to throw an uncaught main-thread exception and to block the main thread
for 16 seconds. Each incident was verified on disk before restart, then observed
by an independent MQTT subscriber after restart with QoS 1 and retained=false.
The outbox was empty following acknowledgement. The temporary APK was uninstalled.
Unit tests cover persistence across store recreation, acknowledgement deletion,
failure/missing-callback retry, player identity isolation, bounded retention,
interrupted writes and publisher exceptions.

A subsequent non-instrumented test blocked the foreground main thread and injected
input, producing Android's actual "isn't responding" dialog. ActivityManager
confirmed an input-dispatch timeout. Selecting "Close app" killed the process;
the saved report survived and was sent after relaunch. The independent subscriber
observed the same event ID both during the freeze and after restart, because the
blocked main thread could not process the first acknowledgement. This validates
the requirement to deduplicate by event ID. The temporary diagnostic receiver was
removed and the normal production APK rebuilt and reinstalled afterward.
