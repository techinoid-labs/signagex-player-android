# Managed Android update pilot

Use one trusted site host with Python 3, ADB, aapt, apksigner, Java and curl. Restrict ADB to the host. The player must already authorize it and allow reading SignageX preferences through root. Verify playback and existing permissions before enrollment.

In the API container run `node scripts/enroll-android-ota.cjs PLAYER_CODE ORGANISATION_UUID`. Redirect the token to a private file on the host with umask 077. Each token authorizes one player.

Run under a dedicated service account and configure the site service manager to restart it after reboot:

    python3 installer.py --serial DEVICE_ADB_SERIAL --code PLAYER_CODE --token /private/player.token --state /private/player-state

Use a persistent state directory per device. A manager selects **Update to 1.0.13** in Players after a fresh preflight. An unclaimed job expires after two minutes. The installer verifies both APKs, uses in-place replacement and journals the result. For interrupted installs, check the installed version, pairing, campaign and foreground app before manually resolving the incident. Revoke ADB authorization and disable the enrollment token when retiring a host.
