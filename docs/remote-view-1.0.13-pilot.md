# Remote view 1.0.13 pilot — 2026-11-01

Branch: feat/remote-view-sessions in frontend, backend and Android. Device: BC8B41 / 192.168.1.208:5555, RK3399 Android 7.1.2. Production-signed APK 1.0.13 (versionCode 13), minSdk21/targetSdk36, installed with `adb install -r`. Signing identity retained. Private pre/post preference backups are outside the repository; paired code and saved playlist match exactly.

## Changes

Android adds signed Resume Player, root-supported Restart Player and Reboot Device, explicit confirmation checks, foreground/process/boot metadata for recovery verification, and resets network-rate baselines between streams. Recovery uses fixed commands, never user-provided shell text, and never clears app data.

The live update exposed an existing WebView teardown crash: unqualified `handler` inside WebView.apply resolved to the detached View handler. The fragment now owns a distinctly named pageHandler, ignores obsolete page callbacks, and detaches its WebViewClient before releasing the view. This fix was rebuilt and installed before the successful restart/reboot tests below.

Matching frontend/backend changes add automatic quality with hysteresis, zoom/pan, per-browser payload totals, permanent searchable PostgreSQL session history, signed device receipts and explicit per-command confirmation. Production deployment remains separate; the test used a loopback-only harness and isolated PostgreSQL DB with real MQTT to BC8B41.

## Verified

- Startup, dual-pane transit playback and MQTT connection after the final APK update.
- Home then Resume Player; actual app process restart; actual whole-device reboot. Fresh frames confirmed foreground playback, changed process identity after restart, and changed boot identity after reboot.
- Two browsers observing one stream, single-controller ownership, explicit request/approval handover.
- Auto quality raised low to high after stability, then reduced high to low. Manual Low/High still available. Low upload samples around 6–13 KB/s; high around 74–84 KB/s, content dependent.
- 125% zoom taps on Keep Playing at 0° and 90° correctly dismissed the dialog. Pan moved preview scrollTop to 126.5 without sending a swipe. Fit reset zoom, pan and rotation.
- Remote Send Text produced exactly `SGX 1.0.13 ; literal` in the Settings search field, verified from Android UI hierarchy. Resume returned to SignageX.
- Searchable history returned actual reboot/command events and signed execution/scheduling results. Different browser totals were recorded separately. No typed text is stored in history.
- Closing all viewers stopped capture on lease expiry; active capture checkpoint removed. Pairing and playlist unchanged after update, app restart and reboot.
- After the final fixed build and reboot, no fatal exception appeared in the inspected crash buffer and no SignageX ANR event appeared in the event buffer. This is a short pilot, not an all-day soak. Post-session PSS sample: 183580 KiB (about 179 MiB).

## Build checks

- Android production release build, 63 unit tests and compatibility lint passed; 0 lint errors, 5 existing ObsoleteSdkInt warnings.
- Frontend production build and 30 focused tests passed.
- Backend production build and 26 focused tests passed, including actual PostgreSQL concurrency, history tenant isolation/expiry and forged-receipt rejection.
- Broad backend suite: 2089 passed, 42 pre-existing failures, 5 skipped. Those failures remain a production release gate. Previous frontend baseline route-access failures are documented in the 1.0.12 pilot.

No production frontend/backend or Amazon release was deployed. Apply both remote-view migrations and configure the signing secret before a controlled production rollout. Android 5 support is retained by minSdk21 and API lint; runtime certification on Android 5, non-root devices and Fire TV still requires those devices.

APK SHA-256: `40c46de7fc3f7c3a3904492fe058c03aa83f1397875d83c88a58609c1cdc8804`.
