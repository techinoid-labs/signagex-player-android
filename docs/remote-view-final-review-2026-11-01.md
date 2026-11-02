# SignageX remote view — final cross-stack review

Date: 2026-11-01 (America/Chicago). Scope: remote view, remote input, interactivity,
session ownership, safety, telemetry and recovery across frontend, backend and
Android. This is not an audit of every unrelated feature in the three repositories.
No additional implementation, deployment, device update or production broker change
was made for this review. The separate exit-dialog inactivity edit remains pending.

## Decision

The feature is useful for support, but does not yet provide the accuracy, authorization,
multi-viewer isolation or bounded-session behavior needed for enterprise remote control.
Enhance it as a coordinated protocol change, not independent button fixes. Prioritize
safe control and session management before adding attractive latency/usage indicators.

## Current architecture and evidence

Browser RemoteViewTab -> MQTTContext -> shared MQTT client -> `<playerCode>/remote`
-> Android MqttClientHelper -> MqttMessageManager -> root shell or accessibility.
Screenshots return on the same remote topic. The backend's normal wildcard subscriptions
are `+` and `+/player_status`; these do not subscribe to `<playerCode>/remote`. Its shown
handler has no remote-view session, control lease, frame receipt or usage-summary route.
Thus UI/API user ownership checks do not themselves authorize direct remote MQTT inputs.

Sources (paths relative to sibling repositories):
- Frontend: src/components/players/tabs/RemoteViewTab.tsx; src/lib/remoteView.ts;
  src/hooks/useRemoteViewSession.ts; src/context/MQTTContext.tsx; src/lib/mqtt/client.ts.
- Backend: mosquitto.conf; src/modules/mqtt/mqtt.service.ts;
  src/modules/mqtt/handlers/mqtt-player.handler.ts;
  src/modules/players/utils/player-incident.util.ts; services/player-logs.service.ts.
- Android: info/DeviceInfoCollector.kt; data/mqtt/InputAction.kt,
  MqttMessageManager.kt, MqttClientHelper.kt; data/ShellExecutor.kt;
  utils/RootUtil.kt; data/service/MqttClientService.kt;
  data/projection/MediaProjectionApi.java; data/screencapture/ScreenCaptureManager.kt;
  ui/player/ExitConfirmationDialog.kt (under app/src/main/java/com/signagex/ai).

## Release blockers and confirmed defects

| Priority | Finding | Evidence and impact | Required change |
|---|---|---|---|
| P1 | Root text injection | getText embeds user text in a double-quoted shell command; ShellExecutor sends it to su. Quoting does not protect substitutions or embedded quotes. | Literal-safe input path, strict bounds, supported Unicode semantics; never execute user text as shell syntax. |
| P1 | Control authorization is not demonstrated | Browser and APK connect without per-viewer/device credentials in inspected options; checked-in mosquitto.conf has allow_anonymous true. Live broker configuration was not read. | Verify production listeners/ACLs; per-device identity, tenant isolation, short-lived viewer authorization and revocation. Do not claim cross-tenant exploitation was tested. |
| P1 | Vertical tap offset | BC8B41 reports 1920x1008, capture is 1920x1080. Keep Playing tap sent (997,709); actual button y range 725–799. Reproduced high and low quality. | Full display/input dimensions; frame metadata and geometry epoch; reject stale coordinates. |
| P1 | Unbounded/unchecked root input | Each input starts a separate coroutine; root probe and command wait indefinitely. Actual command exit status is ignored; no fallback after a successful probe but failed command. | Bounded serial command execution, deadline, cancellation, exit checks, safe fallback and result acknowledgement. |
| P1 | No global controller or viewer expiry | Reference counts exist only inside one browser JS instance. Android has a global boolean, not expiring sessions. | Backend viewer leases plus one atomic control lease; player watchdog; cross-tab/user coordination. |
| P1 | Projection revocation recovery | OS stop callback releases projection resources but does not clear service reference/collector state. Start can return early on a dead projection. | Explicit capture state machine and stop/error callback to service; fresh permission when required. |
| P2 | Screenshot backpressure missing | Frames share MQTT with controls/logs; no latest-frame-only in-flight policy. Paho 32202 occurred during the forced outage/recovery test. | Bound frame work and in-flight data; pause offline; drop old frames and prioritize controls. |
| P2 | Stale/replayed command execution | No input ID/TTL/sequence fencing or player-side rejection of retained input. Frontend queue can defer inputs; QoS duplicates are not deduplicated by command ID. | Command IDs, expiry, session/controller epoch, bounded dedup and explicit acknowledgements. |
| P2 | Geometry not stable while rotating | CSS rotates over 300ms, input calculation immediately uses final angle; unknown resolution falls back to 1920x1080. | Disable input during transitions/unknown geometry; reference displayed frame epoch. |
| P2 | Text/gesture behavior differs | Root inserts at cursor, accessibility replaces field; writeBytes cannot preserve arbitrary Unicode. No complete long-press, wheel or multi-pointer contract. | Typed command schema and capability negotiation; implement or clearly disable unsupported gestures. |
| P2 | Old Android/non-root limits hidden | Code explicitly skips accessibility coordinate gestures below API 24; screenshot permission is separate from input permission. | Show per-device view/tap/swipe/text/navigation capabilities, not generic Android 5+ control support. |
| P2 | Screenshot payload logging | Incoming MQTT logs dump message text, including base64 images, before self-echo filtering. | Log bounded frame metadata only; never image bytes or typed secrets. |
| P2 | New diagnostics lose structured data | Backend parsePlayerIncident recognizes only crash/suspected_anr. Other event types go to an ordinary insert without event_id or diagnostic_details. | Separate connectivity-event contract; preserve IDs/details/severity; deduplicate all diagnostic event types. |
| P2 | MQTT subscriber scaling | Code relies on ENABLE_MQTT_SUBSCRIPTIONS=false on secondary instances to avoid duplicate handling. | Shared subscriptions or clear ingestion ownership plus database idempotency; test replica failover. |

The new diagnostics handling gap explains why IDs from the APK do not currently
protect connectivity rows from duplication; it does not prove the exact production
replica/topology cause of the duplicate rows observed in CMS.

Browser client sets rejectUnauthorized:false. Do not assume this disables browser
WebSocket certificate validation: browsers control their TLS validation. Remove the
misleading option and verify TLS enforcement for all actual Node/device transports.
The browser broker fallback is wss://signagexai.com/mqtt whereas the APK uses
wss://api.signagex.ai/mqtt; deployment configuration must explicitly align them.

## Recommended target design

Use existing authenticated CMS HTTP/WebSocket access for creating sessions and
requesting control. The backend checks the user's current organisation/player
permissions on create, renew, command and takeover. Browser input should go through
this authorized backend path. Use MQTT for player commands and acknowledgements with
device-scoped credentials/ACLs. Frames may use a separate scoped transport/channel;
retain screenshot-based viewing initially, and evaluate WebRTC only if smooth video
or much lower latency becomes a requirement. A broker URL or player code is not authority.

Separate command, acknowledgement, frame, and heartbeat/metrics topics so retained
quality commands cannot overwrite start/stop intent on a single retained slot.
Neither clicks, typing nor screenshots should be retained. MQTT delivery confirmation
is not proof that Android executed an action or that a new image rendered.

### Multiple browser rules

- Many authorized viewers, one controller per player; others show view-only mode.
- Backend stores expiring leases in a shared store (e.g. Redis), not process memory.
- Atomic control acquisition and increasing controller epoch fence old controllers.
- Explicit handover; privileged takeover only under an audited permission.
- First viewer starts one capture stream; last expired/closed viewer stops it.
- Suggested starting lease: heartbeat every 10 seconds, expiry after 30 seconds.
  These are proposed settings, not current behavior; tune to network conditions.
- Player enforces expiry independently if the backend/broker becomes unreachable.
- A disconnect disables input immediately. Reconnect requires a valid renewed lease;
  never replay queued clicks or typing. Backend restart must not resurrect expired leases.
- Controller selects quality within device/organisation limits; passive viewers do
  not toggle global quality. If no controller, default to low. Display actual quality.
- One player upload stream fans out at the broker/relay. Do not multiply player-upload
  totals by viewer count; viewer downloads and server egress are separate quantities.

### Command and frame contracts

Each command: protocol version, command ID, player/session ID, controller epoch,
sequence, typed action/parameters, geometry epoch/frame ID, expiry. The player verifies
allowed action, scope, expiry, sequence, coordinate bounds, supported capabilities,
rate limit and focus requirements. Return accepted/executed/failed/unsupported/expired
with a reason code. Execution means the input dispatcher completed, not semantic proof
that a website button performed its intended business action.

Each frame: stream ID, frame sequence, capture timestamp, monotonic capture time,
clock-offset uncertainty, full input width/height, encoded width/height, orientation,
display ID, geometry epoch, quality, and encoded byte count. Use a latest-frame buffer.
Coordinates should reference the displayed frame and be normalized inside its real
image rectangle; player converts against that frame's validated physical input space.
Block control when the view is stale, dimensions are unknown or orientation changes.
Support modern partial/app-only capture only with an explicit coordinate mapping;
otherwise advertise view-only and request supported full-display capture where allowed.

### Latency display

Display frame age, command acknowledgement round-trip time, and session connection
state separately. Timestamp browser receipt and image render; display capture-to-render
age only when clock-offset estimation is sufficiently reliable. Use browser monotonic
RTT for acknowledgement timing. Never label raw device/browser wall-clock subtraction
as precise network latency. Show 'estimated' or unavailable when uncertainty is high.
A command execution acknowledgement is not the same as the changed image arriving.

Suggested initial freshness thresholds: green <=2s, warning 2–5s, stale >5s and disable
coordinate input. Tune to the chosen frame cadence. Unchanging content needs a separate
capture-health heartbeat; do not continually restart capture just because identical
images were suppressed. A heartbeat may say content unchanged, not invent a newer
capture timestamp for an image that was never verified again.

### Bandwidth and session totals

Player perspective:
- upload/download current rate, rolling over about 5 seconds;
- cumulative application payload bytes in/out since stream/session start;
- duration, quality, frame rate, dropped frames and reconnect count.
Count encoded UTF-8 MQTT payload bytes, including Base64 and metadata, at a defined
boundary. Distinguish attempted, submitted and acknowledged bytes where practical;
application counts do not measure TLS/TCP headers, retransmissions or cellular billing.
Browser decoded JPEG size is not the full player wire cost. Track each viewer's received
bytes separately; multiple viewers receive the same player-upload stream.

Show remote-view-only usage separately from whole-app campaign downloads/logs. Whole-
device traffic requires a suitable platform/management measurement, not inference from
MQTT. If exact wire accounting is needed, integrate broker/transport metrics and identify
what those counters include. Persist a bounded final summary idempotently; if the player
dies before reporting its final counters, label totals incomplete/last-known.

### CPU, RAM, disk and network budgets

Keep one capture loop per player regardless of viewer count, one pending encoded frame,
a bounded ordered input queue and hard payload/rate limits. Proposed default capture
cadence 0.5–1 fps, low quality first; tune on target hardware. Reduce capture dimensions/
encoding work where the platform allows, not just JPEG output size. No raw frame archive,
no base64 logging, no per-frame database writes and no unlimited browser history of
full images. The existing frontend keeps up to 20 messages/topic: retain only the current
image plus bounded metadata for frames. Stop and release resources on last-viewer expiry,
projection revocation, unpairing, logout/revocation and service destruction.

### Interactivity

Test a dedicated campaign before claiming this works. Cases: tap inside/outside/edge/
overlapping zones; key trigger and Run Now; restrictions and schedules; debounce and
cooldown; swipe beginning inside a touch region; text entry which must not accidentally
fire character triggers; dialog focus; duplicate commands and takeover. Current touch
trigger evaluation occurs on ACTION_DOWN, and text suppression lasts a fixed 5 seconds.
BC8B41 has no saved triggers, so its earlier typing test was not a campaign-trigger test.

## Ownership by codebase

| Frontend | Backend | Android |
|---|---|---|
| Viewer/controller UI and takeover | Organisation/player authorization | Validate session/control lease |
| Frame geometry + stale-input guard | Atomic leases and controller epochs | Full display/input geometry |
| Frame age, RTT and bandwidth UI | Session/usage/audit APIs | Capture metadata and byte counters |
| Bounded current-image storage | Scoped broker credentials/ACL integration | Safe bounded input execution |
| Disable unsupported actions | Idempotent commands and summaries | Capture/projection lifecycle recovery |
| Separate preview/device rotation | Multi-replica ingestion ownership | Adaptive frame backpressure and cleanup |
| Clear errors and acknowledged state | Diagnostic metadata/dedup fix | Capabilities for root/accessibility/OS |

## Acceptance matrix before release

1. Geometry: landscape, portrait, 720p/1080p/4K, DPI/navigation bars, browser zoom,
   all four preview rotations, rotation mid-gesture, resized viewer, image edges,
   letterboxing, stale dimensions and low/high switching.
2. Inputs: tap/swipe/long-press (if supported), rapid ordered commands, cancellation,
   missing focus, cursor selection, empty text, punctuation, newline, Unicode, excessive
   length, malformed/nonfinite coordinates, unsupported buttons and root failure/hang.
3. Interactivity: all cases above using assigned test content and exactly-once execution.
4. Sessions: two tabs, two browsers, two users, handover races, stale controller, last
   viewer exit, browser crash, laptop sleep, backend restart, player reboot, broker outage.
5. Permissions/security: viewer-only role, denied control, other-tenant player, revoked
   user/device, expired token, duplicate/retained/expired command, topic ACL denial.
6. Platform: rooted RK Android 7, non-root Android 5/6 capability limits, Android 7+
   accessibility, Fire TV with authorized consent, recent Android projection revocation/
   token rules, full-display versus app-only capture. No blanket compatibility claim.
7. Telemetry: device clock skew/change, slow network, jitter/loss, static content,
   bytes reconciled at defined boundaries, two-viewer accounting, interrupted final summary.
8. Resource soak: 24h playback without viewers, active-view session, repeated connect/
   disconnect and quality changes; enforce measured RAM/CPU/thermal/network budgets.

## Evidence and limits

- Live BC8B41: Back, Home, focused plain-text input and preview rotation worked.
  Tap offset reproduced in high/low; playback restored afterward. No security exploit
  was sent, no other organisation/player was probed, and production ACLs were not read.
- 46 focused frontend tests passed; 1,500 generated geometry cases passed within one
  physical pixel when dimensions are correct. This validates math, not every browser.
- This review ran 90 backend tests across MQTT service/handler, incident parser and log
  service: all passed. They validate existing behavior, not the missing v2 contract.
- Prior Android release/dialog validation: 59 existing tests passed. No new Android
  implementation or all-platform certification is implied by this review.
- Earlier broad backend service tests have four known baseline mock failures; the 90
  focused tests here do not imply the entire backend suite is clean.

## Delivery sequence

1. Agree versioned contract, capability matrix, roles and resource limits; verify broker ACLs.
2. Close text/input-security holes; add command validation, bounded execution and expiry.
3. Fix display coordinates + frame metadata; include the inactivity-dialog fix in a new APK.
4. Implement shared viewer/control leases and projection/session cleanup across all layers.
5. Add acknowledgements, latency/usage metrics, backpressure and backend event deduplication.
6. Validate the matrix and resource soak; staged pilot before enterprise rollout.

Keep old players view-only where they cannot validate the new control protocol. Use
explicit protocol/capability negotiation instead of silently assuming v2 guarantees.
