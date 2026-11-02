# Remote view and input review — 2026-11-01

Scope: installed BC8B41 1.0.11 on RK3399 / Android 7.1.2, local Android source
(main plus the uncommitted inactivity-dialog fix), and local CMS frontend source.
This review introduces no additional implementation changes or deployment.
Live browser testing was performed in the preceding control test on the user's
BC8B41 page. Broader cases below are code review or automated geometry checks,
not claims of physical certification on every Android release or Fire TV.

## Findings in priority order

### P1 — text is interpreted by the root shell

InputAction.kt:25 inserts raw message text inside double quotes in an `input text`
command. ShellExecutor.kt writes that command to su stdin. Double quotes do not
prevent shell substitutions, and embedded quotes/newlines can change the command.
This is both a security issue and a correctness issue for ordinary punctuation.
No exploit command was sent to a device. Java writeBytes also discards high bytes,
so this path cannot promise Unicode input. Fix literal encoding/argument handling,
length limits, and define supported Unicode behavior before exposing arbitrary text.

### P1 — wrong physical coordinate space (device-confirmed)

DeviceInfoCollector.kt:34 uses getMetrics (app-usable area). Actual display and
capture are 1920x1080, while CMS receives 1920x1008. RemoteViewTab uses that reported
size through deviceSizeFor. A browser click at Keep Playing's centre published
x=997,y=709 in BOTH high and low mode. UIAutomator measured the button at
[885,725][1110,799], so the input lands above it (centre approx y=762).
The vertical error increases towards the bottom: about 6.67% of screen height.
Correct full-display telemetry, and attach authoritative input dimensions,
orientation/display identity and a frame/session ID to frames. Do not infer full
input size from a low-resolution JPEG. Reject stale-frame coordinate epochs.

### P1 — input execution can hang and has no reliable fallback on failure

MqttMessageManager.execute launches an independent IO coroutine per command,
RootUtil.requestRoot waits indefinitely, and ShellExecutor waits indefinitely
without checking the actual command's exit status. A successful root probe followed
by a rejected input command never falls back to accessibility. Capture's 5-second
process timeout does not cover input. Rapid commands can overlap or arrive out of
order and accumulate blocked work. Use bounded, ordered input execution, timeouts,
actual success checks, cleanup/cancellation and explicit failure results.

### P1 — streaming lacks an expiring viewer session

The device has a global remoteViewRequested boolean, with no session owner or
expiry. Closing a healthy viewer normally sends stop, but a browser crash/network
loss can lose that message and leave capture running. Sessions are reference-counted
only within a single browser JavaScript instance; another tab/user can stop the
first viewer's stream or change its resolution. The frontend's quiet-frame retry
can then restart it. Use authenticated per-viewer leases, expiry on the player,
shared-viewer accounting and an explicit quality arbitration rule.

### P1 — revoked MediaProjection can leave a false active state

MediaProjectionApi.MediaProjectionStopCallback releases capture resources but does
not tell MqttClientService to clear mediaProjectionApi/remoteViewJob/request state.
startRemoveView returns early while that object and collector still exist. An OS
revocation can therefore leave subsequent start requests unable to recover. This
is code evidence, not reproduced on BC8B41's root capture. Propagate stop/error to
the service and request fresh consent only for an active authorized viewer.

### P1/P2 — command authentication, replay and feedback need an explicit contract

Current MQTT handling ignores sender=android but does not authenticate other sender
values in the APK. Connect options in the inspected code do not carry per-device
credentials. Broker ACL configuration is outside this audit and must be verified;
no cross-organisation access was tested or claimed. Browser input correctly uses
retain=false, but the player does not reject retained/duplicate/expired input by
command ID. There is no per-command success/failure acknowledgement. Define device
ACLs and session authorization, command IDs, TTL, replay rejection and acknowledgements.
The frontend currently queues publishes when its client is not initialized, with
no input expiry; an old click must not execute on a different screen after reconnect.

### P2 — screenshots compete with control and diagnostic messages

Frames publish on the same MQTT connection without application-level in-flight
limiting, adaptive rate, or acknowledgement-driven latest-frame replacement.
The offline/recovery test produced Paho 32202 (too many publishes in progress),
then recovered and delivered saved diagnostic events. Prefer at most one pending
frame, drop obsolete frames, pause capture/encoding offline, prioritize controls and
logs, and measure throughput on slow links. Incoming image JSON, including base64,
is also logged before self-echo filtering in MqttClientHelper.messageArrived;
remove that payload dump to reduce CPU/log churn and screenshot exposure.

### P2 — stale image and rotation-transition input

The frontend transforms clicks using the final quarter-turn angle while the image
has a 300ms CSS transform transition. Input during that transition can use geometry
which differs from what is visible. Disable input until rotation settles, or use
the actual rendered transform. Without a known resolution the code assumes
1920x1080; show view-only mode until authoritative input dimensions exist.
A frame can remain visible while stale/online; input should be gated by frame age,
connection/session state and a stable geometry epoch.

### P2 — gesture/text semantics differ by platform

Only tap and swipe are transmitted. A long stationary press becomes a tap; swipe
duration is not sent, and accessibility uses 300ms. There is no pinch/multitouch,
mouse-wheel or explicit right-click contract. Multiple browser pointers share one
start position. The Android accessibility tap/swipe path explicitly skips SDK <24;
Android 5/6 non-root devices cannot provide coordinate gestures through this path.
Accessibility text replaces the entire focused field, whereas root input types
at the cursor. Empty text does not clear the field. Missing focus/permissions are
not reported to CMS. InputAction also accepts invalid/negative/nonfinite coordinates
without validating display bounds before constructing an input command.

### P2 — interactivity requires dedicated validation

BC8B41 has no saved interactivity payload. Single configured character keys route
in-process; longer strings suppress key triggers for a fixed 5 seconds. Slow or
long root typing could outlive suppression. Touch triggers run on ACTION_DOWN,
so a swipe beginning inside a touch-trigger region can activate it before the
swipe completes. Validate against an explicitly assigned test campaign, including
restrictions, cooldown, overlap, dialog focus and exactly-once activation.

### Confirmed existing dialog bug, local fix pending

Installed 1.0.11 permanently hides/cancels its auto-dismiss timer after interaction.
The local fix/exit-dialog-inactivity change resets a monotonic 20-second timeout
on key/touch dispatch and cleans callbacks on dismiss. That fix has built and
passed existing unit tests, but is not installed or device-validated yet.

## Case matrix

| Case | Evidence/result | Required acceptance |
|---|---|---|
| Back opens exit dialog | Passed live BC8B41 | Retest after idle fix |
| Back from Android search | Returned to Settings live | Verify dialogs + keyboard variants |
| Home | Launcher foreground live | Confirm intended system navigation permissions |
| Rotate preview | Preview rotates, device unchanged | Label as preview rotation; block transition input |
| Keep Playing via remote tap | Failed high and low: y offset | Match physical button/corners within 1 pixel |
| Plain text with spaces | Passed into focused Android search | Preserve punctuation/Unicode safely |
| Quotes, shell syntax, newline | Unsafe by source review | Literal-only input; never shell interpretation |
| Empty text / selection / Unicode | Inconsistent or unsupported | Define insert/replace/clear + encoding contract |
| High/low images | Working live/prior device tests | Keep identical physical input mapping |
| Landscape/portrait/4K geometry | Automated math passed | Physical portrait/4K device tests still needed |
| 0/90/180/270 preview geometry | Automated stable-angle math passed | Test during transition and rapid rotation |
| Letterboxing/outside image | Existing unit tests pass | Never turn blank-space clicks into device taps |
| Zoom/resized viewer | Size-based math passed | Actual browser zoom/touch/mobile tests needed |
| OS rotation while streaming | Partial orientation support in code | Update capture + input dimensions atomically |
| Tap vs swipe | Implemented; shares wrong size | Live direction/end-point/duration tests required |
| Long press / pinch / multi-pointer | Not fully implemented | Explicit support or disable unsupported input |
| Root capture failure | Timeout/fallback previously tested on other RK | Repeat on release candidate |
| Root input failure/hang | Unbounded by source | Timeout and fallback under failure injection |
| Non-root Android 5/6 | Gestures skipped by current code | Advertise view-only/limited-control capability |
| Non-root Android 7+ / Fire TV | Requires accessibility/capture permission | Actual authorized Fire TV validation needed |
| Projection consent denied/revoked | Recovery gap by source | Return error and support safe retry |
| Static content | Frame dedup plus frontend restart retry | Separate heartbeat from image changes |
| Browser crash/disconnect | No device lease expiry | Stop capture automatically after bounded TTL |
| Two tabs/users | Only per-JS-instance sharing | One viewer leaving must not stop another |
| Stale/duplicate input after reconnect | No IDs/TTL guard | Reject replay and expired commands |
| Slow/offline MQTT | Congestion seen, recovered | Bounded latest-frame queue and control priority |
| Triggered campaigns | Not configured on BC8B41 | Test key/touch/run-now/restrictions/cooldowns |
| All-day resource use | Not established | Soak capture, reconnect and session churn |

## Checks run

- Seven focused frontend test files: 46 tests passed using Node 24.8.0. The initial
  default-node invocation could not start Vitest; rerun with the supported runtime passed.
- Additional 1,500 generated geometry cases: five device sizes (including portrait
  and 4K), three viewer sizes, four rotations, 25 positions. Correct dimensions
  round-trip within one physical pixel. This is math validation, not browser/device
  end-to-end proof. Missing/stale dimensions remain a real defect.
- Prior live control test: Back, Home, preview rotation, focused plain text,
  high/low centre click, MQTT command receipt and physical target bounds.
- Prior Android branch build: 59 existing tests passed. These do not cover every
  remote-control failure above.

## Recommended work order

1. Literal-safe text, bounded input execution and authenticated command/expiry contract.
2. Correct full-display coordinates, frame metadata, and stale/rotation input guards.
3. Viewer leases, multi-viewer ownership, projection stop recovery and frame backpressure.
4. Consistent text/gesture semantics, interactivity test fixtures and result feedback.
5. Deploy a new version to BC8B41, verify the full matrix, then validate authorized
   Fire TV/non-root and representative Android 5+ devices and perform a resource soak.

Do not mark remote control enterprise-ready from the current smoke tests alone.
