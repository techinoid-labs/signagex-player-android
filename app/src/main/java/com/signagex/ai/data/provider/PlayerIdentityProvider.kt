package com.signagex.ai.data.provider

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.util.Log
import com.google.gson.Gson
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_CODE
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_DETAILS
import com.signagex.ai.domain.PlayerModel

/**
 * Read-only identity of this player for the MPM Launcher, which uses it as its
 * MQTT device key (`sgx-<player_code>`) so MPMedia RDMC can manage the device.
 *
 *   content://com.signagex.ai.identity/player
 *   columns: player_code, player_name, device_key, paired
 *
 * Exported without a custom permission on purpose: the launcher is installed
 * before this app on fleet devices, and Android does not grant a later-defined
 * permission to an already-installed app. Access is instead limited to the
 * allow-listed caller packages below — getCallingPackage() is resolved by the
 * system from the caller's uid, so it cannot be spoofed. The player code is
 * not a secret (it is shown on screen while pairing), but nothing else here is
 * exposed and every other operation is refused.
 */
class PlayerIdentityProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        if (MATCHER.match(uri) != MATCH_PLAYER) return null
        val caller = callingPackage
        if (caller !in ALLOWED_CALLERS) {
            Log.w(TAG, "Refused identity query from $caller")
            return null
        }

        val ctx = context ?: return null
        val prefs = SharedPrefsHelper(ctx)
        val code = prefs.getString(PREF_DEVICE_CODE).orEmpty()
        val details = prefs.getString(PREF_DEVICE_DETAILS).orEmpty()
        val name = playerName(details)

        return MatrixCursor(COLUMNS, 1).apply {
            if (code.isNotBlank()) {
                addRow(arrayOf<Any?>(code, name, DEVICE_KEY_PREFIX + code, if (details.isNotBlank()) 1 else 0))
            }
        }
    }

    private fun playerName(details: String): String =
        if (details.isBlank()) "" else try {
            Gson().fromJson(details, PlayerModel::class.java)?.player_name.orEmpty()
        } catch (e: Exception) {
            ""
        }

    override fun getType(uri: Uri): String? =
        if (MATCHER.match(uri) == MATCH_PLAYER) "vnd.android.cursor.item/vnd.$AUTHORITY.player" else null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private const val TAG = "PlayerIdentityProvider"

        const val AUTHORITY = "com.signagex.ai.identity"
        const val COLUMN_PLAYER_CODE = "player_code"
        const val COLUMN_PLAYER_NAME = "player_name"
        const val COLUMN_DEVICE_KEY = "device_key"
        const val COLUMN_PAIRED = "paired"

        /** Must match the SignageX backend's DEVICE_KEY_PREFIX and RDMC's stored key. */
        const val DEVICE_KEY_PREFIX = "sgx-"

        /** MPM Launcher (all build types share this applicationId). */
        private val ALLOWED_CALLERS = setOf("com.mpm.launcher")

        private val COLUMNS = arrayOf(COLUMN_PLAYER_CODE, COLUMN_PLAYER_NAME, COLUMN_DEVICE_KEY, COLUMN_PAIRED)
        private const val MATCH_PLAYER = 1
        private val MATCHER = UriMatcher(UriMatcher.NO_MATCH).apply {
            addURI(AUTHORITY, "player", MATCH_PLAYER)
        }
    }
}
