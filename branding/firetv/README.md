# SignageX TV artwork

The banner uses the existing SignageX vector wordmark, white on solid black. Square
phone/tablet icons remain symbol-only. The artwork contains no embedded fonts.

- `signagex-tv-banner.svg`: editable 1280 × 720 vector master.
- `signagex-firetv-1280x720.png`: opaque RGB Amazon Appstore artwork.
- `app/src/main/res/drawable-*/tv_banner.png`: density variants, including the
  Android TV 320 × 180 xhdpi banner.
- The application and landing activity declare `android:banner`. The existing
  launcher entry also supports `LEANBACK_LAUNCHER`; leanback and touchscreen
  hardware features are optional to retain phone/tablet compatibility.

Requirements checked 2026-10-29:
- Amazon: 1280 × 720 PNG without transparency; main logo/title inside the
  882 × 448 content-safe area; no baked-in borders or rounded corners.
  https://developer.amazon.com/docs/app-submission/appstore-details.html
- Android TV: banner with readable app name, 320 × 180 xhdpi resource, launcher
  category, optional leanback and touchscreen declarations for a shared APK.
  https://developer.android.com/training/tv/get-started/create

The Amazon Appstore image is a separate distribution asset. Packaging a banner
in a sideloaded APK does not guarantee that every Fire TV launcher uses it or
invalidates its existing artwork cache. Validate on the target Fire OS version.
Do not clear SignageX storage or uninstall to refresh a launcher tile.

## Physical-device validation

Built and installed production 1.0.4 (versionCode 4), with the existing signing
certificate, on 192.168.1.122 (Amazon AFTMA08C15, Fire OS 8.1.8.5 / Android 11).
Release assembly and compatibility lint passed (0 errors, 2 warnings). APK
inspection confirms the application/activity banner and TV launcher category.

The Amazon launcher still displayed its previous square wordmark tile after the
in-place update, a reboot, and temporarily disabling/re-enabling the package.
The app's original enabled state was restored. No app storage was cleared and
no uninstall was performed. Do not describe this device's launcher artwork as
fixed yet; the packaged banner and Amazon store artwork are prepared, but the
launcher continues to use stale/separate artwork.

## Follow-up: sideloaded tile limitation confirmed

After the user uninstalled SignageX, reinstalling the same 1.0.4 APK refreshed
the stale artwork to the current white symbol. The backend recognised player
`b3e261` again; the user confirmed the campaign had intentionally been cleared.
Grey side padding remained.

A separate temporary APK (`com.signagex.iconprobe`) was then installed with
the 1280 × 720 artwork as BOTH application/activity `android:icon` and
`android:banner`, and both launcher categories. On this Fire OS 8.1.8.5 device,
the launcher still compressed the rectangular image into a square with grey
side padding. This rules out merely missing banner metadata or stale artwork
as the cause of the remaining layout issue. The probe was removed afterward.

Do not ship a rectangular primary icon as a workaround: the observed result
distorts the logo. Keep the normal square symbol and the standards-compliant
banner. The supported Amazon full-width artwork path is the Fire TV image
asset in the Amazon Appstore listing. Store submission/distribution has NOT
been performed or authorised by this test.

## Amazon private testing — 2026-10-29

- Candidate 1.0.5 (versionCode 5) explicitly marks location, GPS, network location,
  and Wi-Fi hardware optional. The previous APK's permission-implied location
  requirement excluded Fire TV from the Amazon device picker.
- Production release build, 18 unit tests, and compatibility lint passed (0 errors,
  2 ObsoleteSdkInt warnings). APK retains the existing signing certificate and minSdk 21.
- Uploaded 1.0.5 to the existing LAT draft, named `SignageX 1.0.5 Fire TV private test`.
  Amazon now enables AFTMA08C15 (Fire TV Stick 4K Plus); selected only that device
  for this private test. No public submission or LAT submission performed.
- LAT contains the 1280x720 Fire TV banner and 512x512 white-symbol store icon.
- Following explicit user consent, the SignageX Fire TV Private QA tester group
  was saved and assigned. Content rating is complete; export compliance remains
  unchecked. Support case 22881353331 asks Amazon about the telemetry restriction.
- Content rating must accurately reflect location/device telemetry and CMS-provided
  content. Amazon warns that LAT submissions collecting personal information are
  not accepted; do not mark collection absent merely to bypass this requirement.

## API 36 candidate — 2026-10-29

- Version 1.0.6 (versionCode 6), compile/target SDK 36; minSdk remains 21.
- Build tools: Android Gradle Plugin 8.9.2 and Gradle 8.11.1.
- Production assembly and 18 unit tests pass; compatibility lint has zero errors
  and three ObsoleteSdkInt warnings. Existing signing identity verified.
- APK SHA-256: `9021dfcf94878d5314bad2a0d0254720edc7eef3489418026aafe2e36063c267`.
- No device runtime test performed for 1.0.6; these checks do not certify every
  Android 5+ release. Fire TV remains on 1.0.5.
- Amazon LAT accepted 1.0.6, retained the single Fire TV device selection and
  tester group, and removed the minimum-target-API warning. DRM remains No.
  Draft renamed `SignageX AI 1.0.6 Fire TV private test`; not submitted or published.
