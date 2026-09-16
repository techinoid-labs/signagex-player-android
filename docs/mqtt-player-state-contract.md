# Player → CMS MQTT contract: player state fields (SGX-050)

Covers the fields the CMS player detail screen currently renders as `—`:
**Content change at**, **Content sync at**, **Created at**, **Groups**, **Location**.

**Status: key names are a proposal and need backend confirmation.** They live in one file,
[`PlayerStateKeys.kt`](../app/src/main/java/com/signagex/ai/data/state/PlayerStateKeys.kt), so a
rename is a single-file change on the player side. If the CMS expects different names, the
player will publish correctly and the columns will still read `—`.

---

## What the player now reports

Three of the five fields are player-observable and are implemented.

| CMS column | Wire key | Type |
|---|---|---|
| Content change at | `content_change_at` | ISO-8601 UTC, or `null` |
| Content sync at | `content_synced_at` | ISO-8601 UTC, or `null` |
| — (context for the above) | `content_sync_status` | `"complete"` \| `"partial"` \| `null` |
| — (context for the above) | `content_synced_files` / `content_total_files` | int |
| Location | `latitude` / `longitude` | number, or `null` |

### Transport

Published to the player's own topic (the player code), QoS 1, `retained = true` — matching what
every other player→CMS message already does.

| Action | When | Contents |
|---|---|---|
| `player_details` | once per MQTT subscribe | full device snapshot, now including the fields above |
| `player_state` | immediately on any change | only the state fields — a small message |

Both carry the fields, deliberately. `player_details` alone would mean nothing reaches the CMS
between reconnects; `player_state` alone would mean nothing arrives until something changes. The
values are persisted on the device, so they survive reboots and are re-sent on every reconnect —
device-side persistence, not the retained flag, is what makes them durable.

> **Pre-existing issue, not introduced here:** every action (`player_details`, `player_state`,
> `resource_usage`, `content_proof_of_play`, `image`) is published to the *same* topic with
> `retained = true`, so each overwrites the previous retained message. The broker therefore
> retains one arbitrary message type per player and the flag buys nothing. Worth a separate
> conversation about per-action subtopics.

### Location

Two flat numbers, under the keys the CMS already reads:

```json
"latitude": 24.8607,
"longitude": 67.0011
```

There is no `location` object and no extra location keys — deliberately kept minimal.

These are not new keys: they have been in `player_details` all along, but they were **always
`null`**, on every device and every build, because the collector rejected the Service context it
was called from. So there is nothing to add on your side for location — the existing mapping
starts working once this build is deployed.

`null` still means "this player cannot locate itself"; the keys are always present so that stays
distinguishable from an older build that never reported them.

> **One consequence to be aware of.** Most of our hardware — the RK3399 boxes, Fire TV sticks —
> has no GNSS receiver, so a large share of the fleet's coordinates come from an IP-based
> estimate: city-level, typically tens of kilometres out. On the wire that is indistinguishable
> from a GPS fix. If the CMS ever needs to tell them apart, say so and we will add a single flat
> `location_source` string (`gps` / `network` / `passive` / `ip`) — the player already tracks it
> internally.

### Timestamp format

All new timestamps are ISO-8601 UTC with millisecond precision: `2026-08-27T11:19:46.123Z`.

The existing `last_seen` key was **not** changed, in case the backend already parses it. It is
worth knowing what it actually contains: the player does `put("last_seen", Date(...))`, and
`org.json` has no `Date` support, so it ships `Date.toString()` — a locale- and
timezone-dependent string such as `Thu Aug 27 16:19:46 GMT+05:00 2026`. The same instant is now
also sent as `last_seen_at` in the correct format. **Please migrate to `last_seen_at`**; once the
backend no longer reads `last_seen`, the player can drop it.

---

## Semantics worth agreeing on

**`content_change_at` is hash-based, not push-based.** The CMS re-pushes the same playlist on
several unrelated events. The player therefore hashes the content-bearing part of the payload and
only stamps the timestamp when it actually differs — otherwise the field would mean "last push
received at", which the CMS already knows.

This has one requirement on the backend: **any per-push server timestamp must be excluded from the
hash.** The player currently strips `timestamp`, `sent_at`, `server_time`, `published_at`,
`request_id` and `message_id`. If a new volatile field is added to the payload, tell us — otherwise
every re-push will register as a content change.

**`content_synced_at` covers partial syncs.** It is stamped whenever a download pass ends,
including when some files permanently failed or the 5-minute timeout fired. A player holding 8 of
10 files is genuinely more current than one that never synced, so the timestamp is recorded — and
`content_sync_status` / the file counts travel with it so the CMS can show the difference rather
than a reassuring date. Suggested UI: show the date, and flag it when `content_sync_status` is
`"partial"`.

---

## Two fields the player cannot report — needs a backend decision

### Created at

This is the creation time of the player's row in the CMS database. The player has no way to be
authoritative about it, and it should not be: a factory-reset device would happily report a
"created at" newer than its own CMS record. **An empty value here is a CMS/backend issue.**

If the intent is actually "when did this device first come online", the player can report
`first_provisioned_at` — the first successful pairing, stored locally. That is a different field
and would need CMS support. Say the word and we will add it.

### Groups

Group membership is assigned in the CMS. The player has no concept of groups at all — nothing in
the `setup_player` payload carries them, and `PlayerModel` has no such field.

The player could echo groups back, but only after the CMS starts sending them, and the CMS is
already the source of truth. That round trip would add a failure mode without adding information.
**An empty value here is also a CMS/backend issue.**

---

## Privacy note on the IP fallback

The RK3399 boxes have no GNSS receiver and no Play Services, so on-device providers return
nothing. To make **Location** usable on that hardware the player falls back to an IP-based
estimate, which means the device's public IP is disclosed to a third-party service
(`https://ipwho.is/`) that reads it from the request source address.

Mitigations in the implementation: the request carries no body, no query parameters and no device
identifier; the result is cached for 24 hours, so a player does roughly one lookup a day; and the
whole path is switched off by setting `IpGeolocationResolver.ENABLED = false`.

For fixed installations whose address is already known, assigning the location in the CMS is both
more accurate and more private than any device-side lookup. Consider making the IP fallback
opt-in per organisation.

### How the location runtime permission is obtained

`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` are declared in the manifest, but on API 23+ a
declared permission is not a granted one — and before SGX-050 nothing in the app ever requested
them. The old collector had a `requestPermissions()` call, but it was unreachable: it ran only
when the context was an Activity, while the sole caller is a Service.

Asking is not simply a matter of showing the dialog. A signage player usually has no touchscreen,
so an unanswerable dialog would sit on top of the playlist indefinitely — the same trap
`PlayerActivity` already avoids for the screen-capture consent. `LocationPermissionHelper` therefore
works through the options in order of least disruption:

| Order | Path | Applies to |
|---|---|---|
| 1 | already granted, or API < 23 (install-time grant) | nothing to do |
| 2 | `pm grant` over root | rooted boxes — silent, permanent, no input needed |
| 3 | the system dialog, **once per install** | only devices with a touchscreen, never Fire TV |
| 4 | give up; fall back to the IP-based estimate | everything else |

When the grant does arrive, the player publishes `player_state` immediately rather than waiting
for the next reconnect, so the CMS picks the location up straight away.

**Provisioned fleets should not depend on any of that.** ADB is deterministic, and
`app/installation/provision-firetv.sh` now does it as step 4:

```bash
adb shell pm grant com.signagex.ai android.permission.ACCESS_FINE_LOCATION
```

Non-Fire-TV boxes provisioned by other means need the same line. Without it the player skips the
on-device providers entirely and reports the IP-based estimate instead.

---

## Files

| Concern | File |
|---|---|
| Wire key constants | `app/src/main/java/com/signagex/ai/data/state/PlayerStateKeys.kt` |
| Persistence, hashing, change events | `app/src/main/java/com/signagex/ai/data/state/PlayerStateStore.kt` |
| Location resolution | `app/src/main/java/com/signagex/ai/info/LocationInfoCollector.kt` |
| IP fallback | `app/src/main/java/com/signagex/ai/info/IpGeolocationResolver.kt` |
| Payload assembly | `app/src/main/java/com/signagex/ai/PlayerInformation.kt` |
| Publishing | `app/src/main/java/com/signagex/ai/data/service/MqttClientService.kt` |
| Timestamp formatting | `app/src/main/java/com/signagex/ai/utils/TimeFormats.kt` |
