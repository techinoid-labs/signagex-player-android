# Persistent connection and boot diagnostics

Events use the existing `player_logs` MQTT action on the player topic, QoS 1,
non-retained. `incident_type` and `name` distinguish `app_start`, `device_boot`,
`mqtt_connect_failed`, `mqtt_disconnected`, and `mqtt_connected`. Severity is
INFO or WARNING; these are not crash/ANR reports. Backend consumers should deduplicate
by `event_id`. Broker acknowledgement is not confirmation that CMS rendered the event.

Every event includes its original UTC timestamp, player code, app version, process
session, and network snapshot. Diagnostic details include device uptime, boot ID
when readable, an estimated boot timestamp, MQTT reason code and exception classes.
No MQTT payloads, credentials, IP address, or Wi-Fi name are copied into this history.
BOOT_COMPLETED is direct boot evidence; app_start alone is only a process restart.
Reboot cause remains unknown; neither event proves a power cut or a crash.

Reconnection includes an interval since the first recorded failure, when available.
Same-boot intervals use monotonic time; across boots or without a readable boot ID,
wall-clock estimates are labelled. Clock adjustments and dropped events can limit
accuracy. A hard power loss cannot produce a disconnect callback. Logging does not
repair connectivity or change playback/reconnection behavior.

## Resource limits

- Disk: latest 100 history records plus 50 unacknowledged records; 8 KiB maximum
  serialized UTF-8 size each (1,200 KiB payload, plus filesystem metadata and small
  temporary/state files). Oldest records are evicted, including unsent records if
  an extended outage fills the queue. Interrupted temporary writes are cleaned up.
- Disk writes: at most 30 accepted events per minute; repeated connect failures at
  most once per minute. Counts of suppressed/dropped work accompany later events.
- RAM: one background worker, at most 16 queued tasks; it stops its idle thread
  after 30 seconds. A full queue drops diagnostic work rather than blocking playback.
- Delivery: at most 5 records per existing log cycle (currently 10–30 seconds at call sites), one queued flush at
  a time. Missing broker callbacks retry after 60 seconds using the same event ID.
- Ordinary volatile log queue: 200 newest messages, maximum 2,048 characters per
  message and 128 per name/action. Batch-drain debug dumps were removed.
- Crash/ANR storage remains separate (32 reports), so connection chatter cannot
  evict crash evidence. No continuous logcat capture or additional polling loop.

History survives an ordinary app update/restart/reboot, not uninstall/data clear.
Bounds deliberately sacrifice complete forensic history during log storms. This
implementation has local automated validation; deployment and real-device outage,
reboot, recovery and resource measurements must be verified before release.
