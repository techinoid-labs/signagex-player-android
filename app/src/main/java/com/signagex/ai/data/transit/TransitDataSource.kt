package com.signagex.ai.data.transit

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Listens to demoTDM's transit Content Provider and keeps the latest transit object cached.
 *
 * demoTDM republishes roughly once a second and calls notifyChange() on every write, so this
 * observes the provider rather than polling it. The payload is cached as the raw JSON string
 * exactly as demoTDM serialised it and handed straight to the WebView, deliberately unparsed:
 *
 *  - The live payload carries fields that demoTDM's own model classes do not declare (for
 *    example trip.view), so parsing into Kotlin models and re-serialising would silently drop
 *    data the web app may rely on.
 *  - The wire format mixes naming styles (API_Ver, Provider_ID, apc_count, vehicle_ID,
 *    bicycleRequest, webViewVersion). Round-tripping invites subtle key drift for no gain.
 *  - New fields added on the demoTDM side reach the web app without a player release.
 *
 * Reads happen on a dedicated background thread, never on the caller's. The WebView's JS
 * thread polls the cached [latestTransitObject] field, so a once-per-second poll from the web
 * app costs a volatile read rather than a binder round trip into another process.
 */
@Singleton
class TransitDataSource @Inject constructor(
    private val context: Context,
) {

    /** Notified on the observer thread whenever demoTDM publishes a new transit object. */
    fun interface Listener {
        fun onTransitObjectChanged(json: String?)
    }

    /** Latest transit object as raw JSON, or null if demoTDM has not published one yet. */
    @Volatile
    var latestTransitObject: String? = null
        private set

    private val listeners = CopyOnWriteArrayList<Listener>()

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var observer: ContentObserver? = null

    /**
     * Number of live subscribers. Zones can each host a WebView, so more than one surface may
     * want transit data at once; the observer is registered on the first [start] and torn down
     * only when the last one calls [stop].
     */
    private var subscribers = 0

    fun addListener(listener: Listener) {
        listeners.addIfAbsent(listener)
        // Hand over what we already have so a late subscriber need not wait for the next write.
        latestTransitObject?.let { listener.onTransitObjectChanged(it) }
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    @Synchronized
    fun start() {
        if (subscribers++ > 0) return

        // Most screens don't have demoTDM. Check once, quietly, instead of failing the
        // register and the read on every web app zone (it logged a stack trace each time).
        // Nothing is started, so stop() has nothing to tear down or log either.
        if (!isProviderInstalled()) {
            if (!loggedMissing) {
                loggedMissing = true
                Log.i(TAG, "demoTDM not installed (${TransitContract.AUTHORITY}); transit data is off")
            }
            return
        }

        val workerThread = HandlerThread("TransitObserver").apply { start() }
        val workerHandler = Handler(workerThread.looper)
        val contentObserver = object : ContentObserver(workerHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                refresh()
            }
        }

        thread = workerThread
        handler = workerHandler
        observer = contentObserver

        try {
            context.contentResolver.registerContentObserver(
                TransitContract.CONTENT_URI, true, contentObserver,
            )
            Log.i(TAG, "Observing ${TransitContract.CONTENT_URI}")
        } catch (e: Exception) {
            // demoTDM missing or the authority unresolvable: the player must keep playing.
            Log.e(TAG, "Could not observe transit provider — is demoTDM installed?", e)
        }

        // Seed the cache so the web app has data before demoTDM's next write.
        workerHandler.post { refresh() }
    }

    @Synchronized
    fun stop() {
        if (subscribers == 0) return
        if (--subscribers > 0) return
        // demoTDM absent: start() set nothing up.
        if (observer == null && thread == null) return

        observer?.let {
            runCatching { context.contentResolver.unregisterContentObserver(it) }
                .onFailure { e -> Log.w(TAG, "Failed to unregister transit observer", e) }
        }
        observer = null
        handler = null
        thread?.quitSafely()
        thread = null
        latestTransitObject = null
        Log.i(TAG, "Stopped observing transit provider")
    }

    private fun refresh() {
        val json = readTransitObject() ?: return
        if (json == latestTransitObject) return
        latestTransitObject = json
        listeners.forEach { listener ->
            runCatching { listener.onTransitObjectChanged(json) }
                .onFailure { e -> Log.w(TAG, "Transit listener threw", e) }
        }
    }

    /**
     * Reads the transit object straight out of demoTDM.
     *
     * The key travels in `selection`; projection and path-segment forms both come back empty.
     * The cursor holds one row with a single column named after the key.
     */
    private fun readTransitObject(): String? = try {
        context.contentResolver.query(
            TransitContract.CONTENT_URI,
            null,
            TransitContract.KEY_TRANSIT_OBJECT,
            null,
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) {
                null
            } else {
                val column = cursor.getColumnIndex(TransitContract.KEY_TRANSIT_OBJECT)
                cursor.getString(if (column >= 0) column else 0)
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Failed to read ${TransitContract.KEY_TRANSIT_OBJECT}", e)
        null
    }

    /** Whether demoTDM's transit Content Provider exists on this device. */
    private fun isProviderInstalled(): Boolean =
        runCatching { context.packageManager.resolveContentProvider(TransitContract.AUTHORITY, 0) != null }
            .getOrDefault(false)

    companion object {
        private const val TAG = "TransitDataSource"

        /** "Not installed" is logged once per app run, not on every zone. */
        @Volatile
        private var loggedMissing = false
    }
}
