# SignageX Android project context

## Current priority — agreed 2026-10-29

Establish one stable Android player build before implementing the release pipeline.
The user approved the pipeline direction below, but explicitly deferred implementation
until the stable-build milestone. Do not start pipeline, website automation, branch
protection, or fleet deployment work as part of stabilizing the APK.

## Historical baseline — 2026-10-29

- Branch: `main`. All completed branch work was consolidated at `cd243bb`.
- Old feature branches were deleted. `fix/uniform-zone-scaling` was deleted as
  superseded WITHOUT merging its code. Preserve the measured-container fullscreen
  fix; do not restore uniform-fit scaling that adds borders.
- Candidate: production 1.0.3, versionCode 3, minSdk 21 (Android 5.0).
- Installed on `192.168.1.208:5555`, Rockchip RK3399, Android 7.1.2.
- Production API: `https://api.signagex.ai/v1/`; MQTT: `wss://api.signagex.ai/mqtt`.
- Production build and 18 unit tests passed. Compatibility lint: 0 errors,
  2 warnings. Startup and MQTT were smoke-tested on Android 5.0.2 and 17;
  physical Android 7.1.2 playback, update, and MQTT sync were checked.
- These checks are NOT certification of every Android version/device or extended
  stability. Version 1.0.3 remains a candidate until stability validation is complete.

## Current integration — 2026-11-01

- `main` includes 1.0.7 optional-playlist/screen-power fixes and TTS/interactivity work.
- Keep minSdk 21 (Android 5.0), production API `https://api.signagex.ai/v1/`,
  and the existing signing identity. Fire TV/API 36 integration uses compile/target 36,
  Android Gradle Plugin 8.9.2 and Gradle 8.11.1.
- RK3399 ADB52F at 192.168.87.33 received an in-place 1.0.7 update with pairing,
  Dual Pane content and MQTT preserved. That installed APK preceded integration
  of the newer TTS/interactivity changes; it is not runtime validation of merged main.
- The previous main integration passed 41 unit tests and release assembly;
  compatibility lint reported 0 errors and 4 warnings. Full lint has separate
  unresolved findings; compatibility lint is not a full-lint pass.
- Amazon remains unpublished. Committing artwork and compatibility changes does
  not authorize store publication, website deployment or additional device rollout.

## Stable-build milestone

Prioritize reproducible failures and validate startup, continuous playback and
transitions, fullscreen layouts, campaign replacement/unassignment, download
recovery, MQTT reconnect, offline recovery, reboot, and in-place updates preserving
pairing/content. Check crash/ANR records and saved-report delivery. Distinguish old
records from incidents after the installed build's update time.

Report exact devices, versions, test duration, results, and remaining gaps. Do not
claim all Android 5+ versions are fully tested. Use new feature/fix branches for
further work and PR review rather than treating `main` as an editing branch.
Any newly published APK change needs a higher versionCode and a new release version;
do not replace a published version's file. Preserve the existing signing identity.

## Agreed future release process — deferred

1. AI prepares code and evidence-based release notes on `feat/...` or `fix/...`.
2. Human PR review and automated checks precede integration into protected `main`.
3. Create `release/1.x` for stabilization and maintenance; fixes only. New development
   continues separately on `main`.
4. CI tests, builds and signs a candidate; verify version, signature and SHA-256.
   Validate on representative devices. Build once and promote the SAME tested APK.
5. Require MANUAL production approval before publishing an immutable version tag
   and signed APK. AI does not approve its own production release.
6. After approval, CI/CD updates a release manifest, builds/deploys the website,
   and verifies the public download and checksum. The manifest supplies version,
   versionCode, commit, URL, size, minimum Android version, checksum and release notes.
7. Provide a stable latest-download link plus an older APK archive. Version-specific
   links must retain their original files. Verify any reported old-version redirects;
   do not invent or relabel missing historical APKs.
8. Device rollout is a SEPARATE approval and process: pilot customer group, staged
   enterprise rollout, health monitoring and pause capability. Website deployment
   must not automatically update all customer devices.
9. Hotfixes start from the maintained release line and return to BOTH that line and
   `main`; ship a new version through the same approval process. Old releases remain
   unchanged. Android recovery may require previous working code with a higher
   versionCode and compatible data, rather than a direct downgrade.
10. Use customer configuration/feature flags and release groups, not long-lived
    customer-specific code branches. Keep signing credentials in protected CI secrets,
    with the existing key securely backed up. Verify GitHub plan support for the
    intended protection/approval controls before configuring them.

This is an agreed design, not an implemented CI/CD pipeline. Do not describe the
proposed protections, archive, or automated deployment as already configured.
