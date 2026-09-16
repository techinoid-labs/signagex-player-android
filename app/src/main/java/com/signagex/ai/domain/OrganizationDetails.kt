package com.signagex.ai.domain

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.util.Locale

/**
 * The organisation block the CMS sends with the player response, flattened into
 * label/value rows that a screen can render as-is.
 *
 * The CMS owns the shape of that block, so nothing here is hard-coded to one schema: the
 * organisation object is read key by key out of the stored device-details JSON
 * (SharedPrefsHelper.PREF_DEVICE_DETAILS — written both by the `player/connection`
 * response and by the raw MQTT `setup_player` payload). Keys that are plainly internal
 * (ids, timestamps, credentials) are dropped, the known ones are ordered first, and
 * anything else the CMS adds later still shows up without a code change.
 */
data class OrganizationDetails(
    /** Organisation name, when the payload carried one. */
    val name: String?,
    /** Absolute URL of the organisation logo, when the payload carried one. */
    val logoUrl: String?,
    /** Everything else worth showing, already labelled and ordered. */
    val rows: List<Row>,
) {
    data class Row(val label: String, val value: String)

    val isEmpty: Boolean get() = name.isNullOrBlank() && rows.isEmpty()

    companion object {
        private const val TAG = "OrganizationDetails"

        val EMPTY = OrganizationDetails(name = null, logoUrl = null, rows = emptyList())

        /** Keys the organisation block may arrive under. */
        private val ORG_KEYS = listOf(
            "organization", "organisation", "org",
            "organization_details", "organisation_details",
        )

        private val NAME_KEYS = listOf(
            "name", "organization_name", "organisation_name", "org_name",
            "company", "company_name", "display_name", "title",
        )

        private val LOGO_KEYS = listOf(
            "logo", "logo_url", "logo_path", "image", "image_url", "icon", "icon_url", "avatar",
        )

        /** Rendered in this order when present; unknown keys follow, in payload order. */
        private val PREFERRED_ORDER = listOf(
            "email", "contact_email", "phone", "phone_number", "contact_number", "contact",
            "website", "url", "domain", "address", "street", "city", "state", "country",
            "postal_code", "zip", "timezone", "time_zone", "plan", "subscription",
        )

        /** Prefixes marking a top-level field as belonging to the organisation. */
        private val ROOT_PREFIXES = listOf("organization_", "organisation_", "org_")

        /** Never shown: internal plumbing, or secrets that must not reach a public screen. */
        private val HIDDEN_KEYS = listOf(
            "id", "_id", "uuid", "slug", "created_at", "updated_at", "deleted_at",
            "created", "updated", "status", "is_active", "active",
        )

        private val HIDDEN_KEY_MARKERS = listOf(
            "token", "secret", "password", "api_key", "apikey", "credential", "signature",
        )

        /**
         * Parses [deviceDetailsJson] — the raw string stored under PREF_DEVICE_DETAILS.
         *
         * Never throws: a malformed or organisation-less payload yields [EMPTY], because the
         * only caller is an exit dialog that must still open on a player that has not paired
         * yet.
         */
        fun from(deviceDetailsJson: String?): OrganizationDetails {
            if (deviceDetailsJson.isNullOrBlank()) return EMPTY

            val root = try {
                Gson().fromJson(deviceDetailsJson, JsonObject::class.java)
            } catch (e: Exception) {
                Log.w(TAG, "device details are not a JSON object — no organisation to show", e)
                null
            } ?: return EMPTY

            val org = ORG_KEYS.asSequence()
                .mapNotNull { key -> root.get(key)?.takeIf { it.isJsonObject }?.asJsonObject }
                .firstOrNull()
                ?: flattenedFromRoot(root)
                ?: return EMPTY

            val name = NAME_KEYS.firstNotNullOfOrNull { org.stringOrNull(it) }
            val logoUrl = LOGO_KEYS.firstNotNullOfOrNull { org.stringOrNull(it) }
                ?.takeIf { it.startsWith("http", ignoreCase = true) }

            val consumed = buildSet {
                name?.let { addAll(NAME_KEYS) }
                addAll(LOGO_KEYS)
            }

            val rows = org.entrySet()
                .asSequence()
                .filterNot { (key, _) -> key.lowercase(Locale.US) in consumed }
                .filterNot { (key, _) -> isHidden(key) }
                .flatMap { (key, value) -> flatten(key, value) }
                .toList()
                .sortedBy { row ->
                    val index = PREFERRED_ORDER.indexOf(row.first)
                    if (index >= 0) index else PREFERRED_ORDER.size
                }
                .map { (_, row) -> row }

            return OrganizationDetails(name = name, logoUrl = logoUrl, rows = rows)
        }

        /**
         * Falls back to organisation fields sitting at the top level of the response
         * (`organization_name`, `organisation_email`, …) instead of inside a nested block.
         *
         * The prefix is stripped so the rest of this file sees the same keys either way —
         * `organization_name` becomes `name`, which is what [NAME_KEYS] looks for. Returns
         * null when the response has no such field, so the caller can report EMPTY.
         */
        private fun flattenedFromRoot(root: JsonObject): JsonObject? {
            val flattened = JsonObject()
            root.entrySet().forEach { (key, value) ->
                val normalized = key.lowercase(Locale.US)
                val prefix = ROOT_PREFIXES.firstOrNull { normalized.startsWith(it) } ?: return@forEach
                val stripped = normalized.removePrefix(prefix).takeIf { it.isNotEmpty() }
                    ?: return@forEach
                flattened.add(stripped, value)
            }
            return flattened.takeIf { it.size() > 0 }
        }

        /**
         * Turns one organisation entry into zero or more rows.
         *
         * Nested objects (a separate `address` block, say) are flattened one level deep so
         * their fields are readable instead of printed as JSON; arrays and anything deeper
         * are skipped rather than dumped raw onto the screen.
         */
        private fun flatten(
            key: String,
            value: JsonElement,
            depth: Int = 0,
        ): Sequence<Pair<String, Row>> = when {
            value.isJsonPrimitive -> {
                val text = value.asString.trim()
                if (text.isEmpty() || text == "null") emptySequence()
                else sequenceOf(key.lowercase(Locale.US) to Row(label(key), text))
            }

            value.isJsonObject && depth == 0 -> value.asJsonObject.entrySet()
                .asSequence()
                .filterNot { (nestedKey, _) -> isHidden(nestedKey) }
                .flatMap { (nestedKey, nested) -> flatten(nestedKey, nested, depth = 1) }

            else -> emptySequence()
        }

        private fun isHidden(key: String): Boolean {
            val normalized = key.lowercase(Locale.US)
            return normalized in HIDDEN_KEYS ||
                    normalized.endsWith("_id") ||
                    HIDDEN_KEY_MARKERS.any { normalized.contains(it) }
        }

        /** `contact_number` → `Contact Number`. */
        private fun label(key: String): String = key
            .replace('_', ' ')
            .replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), " ")
            .trim()
            .split(' ')
            .filter { it.isNotEmpty() }
            .joinToString(" ") { word ->
                word.replaceFirstChar { it.titlecase(Locale.US) }
            }

        private fun JsonObject.stringOrNull(key: String): String? =
            get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() }
    }
}
