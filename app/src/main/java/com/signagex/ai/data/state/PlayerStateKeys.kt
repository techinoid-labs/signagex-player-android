package com.signagex.ai.data.state

/**
 * SGX-050: The MQTT wire contract for player-reported state fields.
 *
 * These names are what the CMS reads to fill the "Content change at", "Content sync at"
 * and "Location" columns on the player detail screen. They are collected here — and NOT
 * inlined at the call sites — because they are a **proposal awaiting backend confirmation**:
 * if the CMS expects different names, only this file changes.
 *
 * Deliberately NOT reported by the player (see docs/mqtt-player-state-contract.md):
 *   - "Created at" — the CMS database row creation time. The player cannot be authoritative
 *     about it, so an empty value there is a backend concern, not a player one.
 *   - "Groups"     — group membership is assigned in the CMS; the player has no notion of
 *     groups at all (nothing in the setup_player payload carries them).
 */
object PlayerStateKeys {

    /** Lightweight state-only message, published whenever a tracked field changes. */
    const val ACTION_PLAYER_STATE = "player_state"

    /** Full snapshot published on every MQTT (re)connect. */
    const val ACTION_PLAYER_DETAILS = "player_details"

    // ── Content lifecycle ────────────────────────────────────────────────────────────
    /** ISO-8601 UTC. When the *effective* playlist last changed (payload-hash based). */
    const val CONTENT_CHANGE_AT = "content_change_at"

    /** ISO-8601 UTC. When media files for the current playlist last finished downloading. */
    const val CONTENT_SYNCED_AT = "content_synced_at"

    /** How the sync ended: [SYNC_STATUS_COMPLETE] or [SYNC_STATUS_PARTIAL]. */
    const val CONTENT_SYNC_STATUS = "content_sync_status"
    const val CONTENT_SYNCED_FILES = "content_synced_files"
    const val CONTENT_TOTAL_FILES = "content_total_files"

    const val SYNC_STATUS_COMPLETE = "complete"
    const val SYNC_STATUS_PARTIAL = "partial"

    // ── Location ─────────────────────────────────────────────────────────────────────
    /**
     * Location goes out as two flat numbers under the keys the CMS already reads. There is
     * no `location` object: those keys existed all along, they were simply always null
     * because the collector rejected the Service context it was called from.
     *
     * The consequence to be aware of: a GPS fix and a city-level IP estimate are
     * indistinguishable on the wire. If the CMS ever needs to tell them apart, a single flat
     * `location_source` string is all it takes — [com.signagex.ai.data.model.LocationFix]
     * already tracks it internally.
     */
    const val LATITUDE = "latitude"
    const val LONGITUDE = "longitude"

    // ── Timestamps ───────────────────────────────────────────────────────────────────
    /** ISO-8601 UTC counterpart of the legacy, unparseable `last_seen` key. */
    const val LAST_SEEN_AT = "last_seen_at"
}
