# Remote view 1.0.12 pilot

Branch: feat/remote-view-sessions in Android, backend and frontend. No production backend/frontend deployment, commits, pushes or Amazon publication performed.

## Installed device
BC8B41, 192.168.1.208:5555, Rockchip RK3399 / Android 7.1.2. Signed production APK 1.0.12 (code 12), minSdk 21 / targetSdk 36, installed using an in-place replacement. Existing signing identity retained. Pairing and saved campaign are compared before/after, not reset. Original APK and private preferences backup are stored outside the repository.

## Implemented
- Shared capture stream, per-browser leases, one controller, explicit handover, expiry and offline fencing.
- Signed/encrypted commands and signed/encrypted frames, device-bound keys, bounded queues and caches, stale input rejection.
- High/low resolution, actual physical frame geometry, safe tap/swipe/long press, Back/Home, literal text entry, preview rotation guard.
- Estimated frame age, command acknowledgement RTT, shared stream byte totals/rates/drops, separate whole-app network rates, bounded persisted session summaries.
- 20-second exit-dialog inactivity dismissal. Root timeout/fallback retained. Narrow MQTT subscriptions avoid downloading the player's own screenshot stream.

## Verified so far
- Two independent browsers watched the same stream; only the controller could send commands.
- Keep Playing was clicked correctly in low and high resolution. Full-resolution frame was 1920x1080 despite stale 1920x1008 CMS dimensions.
- Remote Back and Home executed; Home reached the MPM launcher. Playback restored afterward.
- In-place APK replacement while a viewer remained open recovered without reloading the browser; frame sequence reset no longer suppresses new frames.
- Low-resolution player upload about 12–13 KB/s; after subscription correction, app download about 0.2 KB/s rather than receiving its own screenshot stream. Earlier high-resolution samples were about 75–85 KB/s. These are content-dependent samples, not guaranteed limits.
- Sample active app memory 182701 KiB PSS, compared with 208207 KiB before the update. Short samples do not establish a long-term leak-free guarantee.
- Android release build, 61 unit tests and API compatibility lint pass (0 errors, 5 existing ObsoleteSdkInt warnings).

Production CMS remote view requires the matching backend/frontend deployment and signing-key configuration. Android 5, non-root and Fire TV runtime behavior still needs device testing; compilation/lint is not a promise that every device is certified. Broader backend tests have pre-existing failures documented in the backend deployment contract.

## Final test results
- Explicit Chrome-to-in-app-browser control handover passed. Closing the passive browser left one viewer and continued capture.
- A 90-degree rotated Keep Playing click dismissed the dialog correctly; preview returned to landscape. Final high-resolution command RTT sample 933 ms; frame age varied with capture cadence and delivery (approximately 1.5–4.2 seconds in observed samples).
- Send Text replaced the Android 7 Settings search field with the exact `SGX 1.0.12 ; literal` string; no hint text was appended. PlayerActivity restored afterward.
- Final high-resolution sample: remote upload 84.8 KB/s, whole-app upload 86.6 KB/s, whole-app download 1.7 KB/s, 0 reported dropped frames. Stream totals at that sample: 4.67 MB uploaded and 102.4 KB received over 253 seconds. Shared player totals, not per-browser egress or network billing.
- Short CPU samples: app 3–4%; final active memory 189031 KiB PSS. No new SignageX fatal exception/ANR or remote-operation failure found in the inspected final-update log window. This is a short pilot, not a day-long soak.
- Saved device code and playlist match the pre-update backup exactly.
- Frontend production build passes; 989 tests pass and 2 existing route-access failures reproduce on the unchanged HEAD baseline. Backend production build passes; 2082 tests pass, 42 fail, 4 skip. The same backend failure headings reproduce on unchanged HEAD; no new failure headings were introduced.
- Android 61/61 tests pass; release APK and compatibility lint pass. Screenshot evidence is in remote-view-v2-pilot/.

The review branch in all three repositories is feat/remote-view-sessions. The matching production backend/frontend rollout is still required; the public CMS has not been changed. Do not treat this local pilot as a fleet-wide production release.

## Last-viewer shutdown
After both browser tabs closed, the player stopped capture on lease expiry. No screencap process remained and the active checkpoint was removed. Persisted final summary: reason `expired`, 8184793 uploaded payload bytes, 107125 received payload bytes, duration 292496 ms. It is marked incomplete because the browser disappeared rather than sending an acknowledged explicit final stop. Playback remained foreground. Post-session PSS sample was 208958 KiB, within the observed short-run variation; longer soak remains necessary.

Final APK SHA-256: `29d10e4c96864631102d335c3455f59a28865ddefe00c8bc9a8c21ae2e495fbc`.
The loopback pilot backend, frontend and test database were stopped after verification. Signing material and the pre-update backup remain private outside the repos for secure handoff/recovery.
