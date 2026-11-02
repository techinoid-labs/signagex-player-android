# 1.0.11 validation — BC8B41 — 2026-11-01

Installed signed production version 1.0.11 (code 11, minSdk 21, targetSdk 36)
over 1.0.10 with adb install -r on 192.168.1.208:5555, Rockchip RK3399,
Android 7.1.2. No uninstall or data clearing. Existing signer retained.
Pairing code bc8b41 and saved playlist SHA-256 remained unchanged before/after
installation and reboot: 97125dcf9b1ca7823ce1d6cd9a80c8e97385edf737d803341b56a350a74cfa14.
Release assembly and 59 unit tests passed; compatibility lint: 0 errors, 5 warnings.
This is not a full-lint or all-device certification.

## Persistence and recovery

Temporarily rejected the app UID's outbound TCP/443 traffic (ADB unaffected),
verified pending reports on disk, then rebooted. The temporary firewall rule was
confirmed absent afterward. No campaign assignment changes were made.

- Disconnect: 19:40:13.887 America/Chicago, event
  232a17b9-2033-460d-8a6e-ed19864d764c, reason 32109 / EOFException.
- Boot broadcast: 19:40:34.633. App automatically resumed PlayerActivity.
- Reconnected: 19:40:36.388; interval 22,501 ms, labelled wall-clock estimate.
- Independent MQTT subscription received all six diagnostic IDs once, including
  the pre-reboot disconnect with its original timestamp and ID. All were non-retained.
- Outbox drained; six events retained in local history. Connectivity directory
  allocated 36 KiB after delivery (including directory filesystem overhead).
- CMS logs contain boot, disconnect, and reconnect events. CMS returns duplicated
  rows despite one delivery per ID in our subscription; backend deduplication needs review.

## Playback and resource checks

Dual-pane campaign 20952af6-719b-4b0d-932e-cfae8d7b0b9e displayed after startup,
with the clock advancing in screenshots. Pairing/licensing remained active; saved
content sync status complete, 1/1, and CMS content_sync_error null.
No post-reboot Android crash-buffer events, am_crash/am_anr events, or pending
app incident reports were found. Initial update/startup logs had no fatal crash/ANR.

Twelve memory samples over 118 seconds after reboot: PSS 154.7–195.4 MiB, finishing
155.8 MiB. Eleven visible app rows in top: 0–5% CPU (mean 1.9%). One sample's top-50
list omitted the app; it was not counted as zero. Device MemAvailable approximately
1.11 GiB; one thermal sensor read 50.6 C. Remote-view requests from the dashboard
continued during observation, so this is not an isolated logger-overhead benchmark.
These short samples do not establish all-day leak freedom or thermal stability.

## Remaining findings

The existing CpuInfoCollector.getCpuUsage divides two almost identical readings of
thread CPU time and reports about 100%; use Android measurements above, not that
telemetry field. This pre-existing calculation was not changed in this deployment.
During forced outage and initial recovery, MQTT reported 'Too many publishes in
progress' (32202), with remote capture active. Persistent reports retried and all
were acknowledged. No recurrence was seen in the subsequent checked interval;
publish backpressure deserves separate review.

The local test subscription was stopped after validation. Release changes are tracked on feat/persistent-connectivity-history;
this validation did not merge them into main.
Amazon app remained unpublished.
