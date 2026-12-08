package com.signagex.ai.data.kiosk

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.signagex.ai.BuildConfig
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.utils.LogLevel
import com.signagex.ai.utils.LogQueueManager
import com.signagex.ai.utils.TlsCompat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Runs kiosk campaigns on this screen (see KioskModels.kt for the contract).
 *
 * Fed by MqttClientService (`{code}/kiosk` messages, [restore] on start-up); shown by the kiosk
 * surface in PlayerActivity, which reports the page's state back ([onPageState]) and carries out
 * the manager's requests (reload, end the session, go back). Same rules as the Linux player:
 * - the campaign due now on the screen's clock covers signage; none due → signage;
 * - a different campaign or version applies only between customer sessions (a 15-minute session
 *   is asked to end, then forced 60 s later);
 * - a page that fails or goes silent is reloaded, and after 3 failures set aside for signage for
 *   2 minutes;
 * - clashing campaigns can be approved on the screen (never during a session).
 *
 * All state lives on the main thread. Downloads and HTTP run on [io]; results are posted back.
 */
@Singleton
class KioskCampaignManager @Inject constructor(
    context: Context,
    private val logManager: LogQueueManager,
) {
    /** What the kiosk surface listens to. Called on the main thread. */
    interface Listener {
        /** [active] / [showing] changed: show, swap or remove the page. */
        fun onKioskChanged() {}
        fun onReloadRequested() {}
        fun onEndSessionRequested() {}
        fun onBackRequested() {}
        /** The approval prompt to show now, or null to hide it. */
        fun onApprovalChanged(approval: KioskApproval?) {}
    }

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "kiosk-io").apply { isDaemon = true } }
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val frontendBase = BuildConfig.KIOSK_FRONTEND_URL
    private val cache = KioskCache(File(appContext.filesDir, "kiosk"), frontendBase)

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .sslSocketFactory(TlsCompat.socketFactory, TlsCompat.trustManager)
            .build()
    }

    private var playerCode = ""

    /** Everything scheduled on this screen. */
    var schedule: KioskScheduleSet = KioskScheduleSet.EMPTY
        private set

    /** Versions downloaded, checked and on disk. */
    private val ready = mutableSetOf<String>()

    /** What is on screen (null: scheduled signage). */
    var active: KioskPayload? = null
        private set

    /** What should be on screen, waiting for the session to end; or nothing ([pendingClear]). */
    private var pending: KioskPayload? = null
    private var pendingClear = false
    private var waitingSince = 0L
    private var endRequestedAt: Long? = null

    var pageState = KioskPageState.NONE
        private set
    private var shownAt = 0L

    private var failures = 0
    private var fallbackUntil: Long? = null

    /** The approval on screen now (null: none, or held back by a session). */
    var approvalPrompt: KioskApproval? = null
        private set

    /** Requests answered here, hidden until the backend's next schedule drops them. */
    private val answered = mutableSetOf<String>()

    /** A campaign approved on this screen switches as soon as it is due, even mid-session. */
    private var switchNowCampaign: String? = null
    private var switchNowUntil = 0L

    private var timerStarted = false
    private var lastHandledRaw = ""
    private var downloading = false
    private var downloadAgain = false
    private var retryAt: Long? = null
    private var lastSummary = ""
    private var restored = false

    private fun now() = System.currentTimeMillis()

    /** The approved break in progress (see [KioskInterrupt]): the kiosk steps aside until it ends. */
    var currentBreak: KioskInterrupt? = null
        private set

    /** True while the kiosk should cover scheduled signage. */
    val showing: Boolean
        get() = active != null && currentBreak == null && (fallbackUntil?.let { now() > it } ?: true)

    fun addListener(listener: Listener) {
        listeners += listener
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    private fun notifyChanged() = listeners.forEach { runCatching { it.onKioskChanged() } }

    private fun log(message: String, cms: Boolean = false, level: LogLevel = LogLevel.INFO) {
        Log.i(TAG, message)
        if (cms) runCatching { logManager.addLog("player_logs", "Kiosk: $message", level, "") }
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            tick()
            main.postDelayed(this, TICK_MS)
        }
    }

    private fun startTimer() {
        if (timerStarted) return
        timerStarted = true
        main.postDelayed(tickRunnable, TICK_MS)
    }

    // ─── Start-up and messages ───────────────────────────────────────────────────────────────────

    /** On app start: run the cached schedule straight away, before MQTT reconnects. */
    fun restore() = onMain {
        if (restored || active != null) return@onMain
        restored = true
        if (playerCode.isEmpty()) playerCode = SharedPrefsHelper(appContext).getString(SharedPrefsHelper.PREF_DEVICE_CODE).orEmpty()
        io.execute {
            val saved = cache.readSchedule()
            val onDisk = saved?.versionIds?.filter { cache.hasDocument(it) }.orEmpty()
            main.post {
                if (saved == null || (saved.entries.isEmpty() && saved.approvals.isEmpty())) return@post
                if (lastHandledRaw.isNotEmpty()) return@post // a live message arrived first
                schedule = saved
                updatePrompt() // a prompt that was waiting before the restart comes back
                startTimer()
                if (saved.entries.isEmpty()) return@post
                ready += onDisk
                log("resuming cached schedule: ${saved.entries.size} campaign(s)")
                evaluate()
                updateBreak() // a break still running before the restart goes on
                // Versions that were missing (a crash mid-download) are fetched again.
                if (ready.size < saved.versionIds.size) retryAt = now()
            }
        }
    }

    /** Once paired, with the player code that names the topics. */
    fun start(code: String) = onMain {
        playerCode = code
        startTimer()
    }

    /** A message on `{playerCode}/kiosk` (any thread). */
    fun handleMessage(raw: String) = onMain {
        if (raw == lastHandledRaw) return@onMain // retained copy after a reconnect
        val message = KioskMessage.parse(raw, frontendBase)
        if (message == null) {
            log("ignored an unreadable kiosk message")
            return@onMain
        }
        lastHandledRaw = raw
        schedule = message.schedule
        lastSummary = ""
        // Answers the backend has taken out of the list are done.
        answered.retainAll(schedule.approvals.map { it.requestId }.toSet())
        if (schedule.approvals.isNotEmpty()) {
            log("${schedule.approvals.size} campaign(s) waiting for approval on this screen")
        }
        updatePrompt()
        log(
            if (message.clear) "schedule cleared: no kiosk campaigns on this screen"
            else "schedule received: ${schedule.entries.size} campaign(s)",
            cms = true,
        )
        startTimer()
        val toSave = schedule
        io.execute {
            try {
                cache.saveSchedule(toSave)
            } catch (e: Exception) {
                main.post { log("could not save the schedule: ${e.message}") }
            }
        }
        // Fetch what isn't on disk yet, then decide what shows.
        downloadMissing()
        evaluate()
        updateBreak()
    }

    // ─── Approved breaks ────────────────────────────────────────────────────────────────────────

    /**
     * Starts or ends an approved break (`data.interrupts`). One starts only between customer
     * sessions; once on, it runs to its end. The page is taken down for the break (signage plays,
     * the server sends only the approved item) and loads again after it.
     */
    private fun updateBreak() {
        val now = now()
        val next = KioskBreakPolicy.next(
            current = currentBreak,
            schedule = schedule,
            kioskActive = active != null,
            inSession = pageState == KioskPageState.SESSION && !pageHidden,
            nowMillis = now,
        )
        if (next?.id == currentBreak?.id) return
        log(if (next == null) KioskBreakPolicy.END_LINE else KioskBreakPolicy.startLine(next), cms = true)
        currentBreak = next
        pageState = KioskPageState.NONE
        shownAt = now
        notifyChanged()
        updatePrompt()
    }

    // ─── Downloads ──────────────────────────────────────────────────────────────────────────────

    /** Downloads every scheduled version that isn't on disk yet (one run at a time). */
    private fun downloadMissing() {
        if (downloading) {
            downloadAgain = true
            return
        }
        downloading = true
        val entries = schedule.entries.toList()
        val alreadyReady = ready.toSet()
        val activeVersion = active?.versionId
        val clearAll = schedule.entries.isEmpty() && active == null
        val keepApprovals = schedule.takeIf { it.approvals.isNotEmpty() }
        io.execute {
            var failed = false
            val fetched = mutableListOf<String>()
            for (entry in entries) {
                val id = entry.payload.versionId
                if (id in alreadyReady) continue
                if (cache.hasDocument(id)) {
                    fetched += id
                    continue
                }
                val body = download(entry.payload)
                if (body == null) {
                    failed = true
                    continue
                }
                try {
                    cache.saveDocument(entry.payload, body)
                    fetched += id
                    main.post { log("${entry.payload.label} downloaded (${entry.schedule.describe()})", cms = true) }
                } catch (e: Exception) {
                    failed = true
                    main.post { log("could not save ${entry.payload.label}: ${e.message}") }
                }
            }
            // Keep scheduled versions and the one on screen; drop the rest.
            val keep = entries.map { it.payload.versionId }.toMutableSet().apply { activeVersion?.let { add(it) } }
            if (clearAll) {
                cache.clear()
                // Requests waiting for approval still need to survive a restart.
                keepApprovals?.let { runCatching { cache.saveSchedule(it) } }
            } else {
                cache.prune(keep)
            }
            main.post {
                ready += fetched
                ready.retainAll(keep + schedule.versionIds + listOfNotNull(active?.versionId))
                retryAt = if (failed) now() + RETRY_MS else null
                downloading = false
                if (downloadAgain) {
                    downloadAgain = false
                    downloadMissing()
                }
                evaluate()
            }
        }
    }

    /** GET the runtime document (3 retries; 30 s timeouts; at most 10 MB). Runs on [io]. */
    private fun download(payload: KioskPayload): String? {
        val delays = longArrayOf(2_000, 5_000, 10_000)
        for (attempt in 0..delays.size) {
            try {
                http.newCall(Request.Builder().url(payload.url).get().build()).execute().use { response ->
                    if (response.code == 404) {
                        main.post { log("${payload.label} is not for this player (404)", cms = true, level = LogLevel.WARNING) }
                        return null
                    }
                    if (response.code != 200) throw java.io.IOException("HTTP ${response.code}")
                    val bytes = response.body?.byteStream()?.use { readLimited(it) }
                        ?: throw java.io.IOException("empty answer")
                    val body = String(bytes, Charsets.UTF_8)
                    val problem = validateKioskDocument(payload, body)
                    if (problem != null) {
                        main.post { log("${payload.label} rejected: $problem", cms = true, level = LogLevel.WARNING) }
                        return null
                    }
                    return body
                }
            } catch (e: Exception) {
                main.post { log("download of ${payload.label} failed (attempt ${attempt + 1}): ${e.message}") }
                if (attempt < delays.size) Thread.sleep(delays[attempt])
            }
        }
        return null
    }

    private fun readLimited(input: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > KIOSK_MAX_DOCUMENT_BYTES) throw java.io.IOException("document is over 10 MB")
        }
        return out.toByteArray()
    }

    // ─── What is on screen ──────────────────────────────────────────────────────────────────────

    /** Works out what should be on screen now and sets it as the target. */
    private fun evaluate() {
        val wall = KioskClock.wall(now(), schedule.timeZone)
        val current = active
        // Only downloaded versions can show. A campaign whose new version is still downloading
        // keeps showing the version already on screen.
        val eligible = schedule.entries.mapNotNull { entry ->
            when {
                entry.payload.versionId in ready -> entry
                current != null && entry.payload.campaignId == current.campaignId ->
                    KioskScheduleEntry(current, entry.schedule, entry.source)
                else -> null
            }
        }
        // The campaign due now is still downloading: decide once it is ready, rather than dropping
        // to signage for the length of the download.
        if (downloading && current != null) {
            val wanted = KioskScheduleResolver.activeAt(wall, schedule.entries)
            if (wanted != null && wanted.payload.versionId !in ready && wanted.payload.campaignId != current.campaignId) return
        }
        val desired = KioskScheduleResolver.activeAt(wall, eligible)
        logSummary(wall, desired, eligible)
        val target = desired?.payload

        if (target?.versionId == current?.versionId) {
            pending = null
            pendingClear = false
            return
        }
        if (current == null) {
            // Nothing on screen, so nobody is in a session: show it now.
            if (target != null) {
                log("starting ${target.label} at ${kioskWhere(target.playerUrl)}", cms = true)
                show(target)
            }
            return
        }
        if (target == null) {
            if (!pendingClear) {
                pendingClear = true
                pending = null
                waitingSince = now()
                endRequestedAt = null
                log("${current.label} is not scheduled now; signage once the session ends")
            }
        } else if (pending?.versionId != target.versionId) {
            pending = target
            pendingClear = false
            waitingSince = now()
            endRequestedAt = null
            log("${target.label} is due; switches once the session ends")
        }
    }

    private fun logSummary(wall: KioskWall, desired: KioskScheduleEntry?, entries: List<KioskScheduleEntry>) {
        val next = KioskScheduleResolver.nextChange(wall, entries)
        val nextText = next?.let { "; next change ${KioskScheduleResolver.describeChange(wall, it)}" }.orEmpty()
        val summary = if (desired == null) {
            "schedule: ${schedule.entries.size} campaign(s); nothing scheduled now; signage$nextText"
        } else {
            "schedule: ${schedule.entries.size} campaign(s); now showing ${desired.payload.label} (${desired.schedule.describe()})$nextText"
        }
        if (summary == lastSummary) return
        lastSummary = summary
        log(summary)
    }

    private fun show(payload: KioskPayload) {
        active = payload
        pending = null
        pendingClear = false
        pageState = KioskPageState.NONE
        shownAt = now()
        failures = 0
        fallbackUntil = null
        notifyChanged()
    }

    // ─── From the page ──────────────────────────────────────────────────────────────────────────

    /** The page reported its state (bridge message or title). */
    fun onPageState(state: KioskPageState) = onMain {
        if (state == KioskPageState.NONE) return@onMain
        if (state != pageState) log("page ${state.name.lowercase()}")
        pageState = state
        if (state == KioskPageState.ERROR) recover("page reported an error")
        else if (state != KioskPageState.LOADING) failures = 0
        tick()
    }

    /** The main frame failed to load (offline, DNS, HTTP error…). */
    fun onPageLoadFailed(detail: String?) = onMain {
        recover(if (detail.isNullOrBlank()) "page failed to load" else "page failed to load ($detail)")
    }

    /**
     * Whether the page is actually on screen. It is not while the screen must show something else
     * (off-hours, stopped, a play-on-top trigger above it): nobody can be in a session then, so a
     * change applies at once, and the page's health clock restarts when it comes back.
     */
    fun setPageVisible(visible: Boolean) = onMain {
        if (pageHidden == !visible) return@onMain
        pageHidden = !visible
        pageState = KioskPageState.NONE
        shownAt = now()
        updatePrompt()
    }

    private var pageHidden = false

    private fun recover(reason: String) {
        failures++
        postStatus("error", active)
        if (failures >= MAX_FAILURES) {
            log("$reason; back to scheduled signage, retrying in 2 minutes", cms = true, level = LogLevel.ERROR)
            fallbackUntil = now() + FALLBACK_MS
            failures = 0
            notifyChanged()
            return
        }
        log("$reason; reloading (${failures}x)", cms = true, level = LogLevel.WARNING)
        main.removeCallbacks(reloadRunnable)
        main.postDelayed(reloadRunnable, 5_000L * failures)
    }

    private val reloadRunnable = Runnable { listeners.forEach { runCatching { it.onReloadRequested() } } }

    /** Remote Back / the device's Back, for the kiosk page; false when no kiosk is showing. */
    fun requestBack(): Boolean {
        if (!showing) return false
        onMain { listeners.forEach { runCatching { it.onBackRequested() } } }
        return true
    }

    // ─── On-screen approval ─────────────────────────────────────────────────────────────────────

    /** Requests still waiting: not answered here, not expired. Oldest first. */
    val pendingApprovals: List<KioskApproval>
        get() = schedule.approvals.filter { it.requestId !in answered && !it.expiredAt(now()) }

    private fun updatePrompt() {
        val allowed = kioskPromptAllowed(showing && !pageHidden, pageState)
        val list = pendingApprovals
        val current = approvalPrompt
        val next = when {
            !allowed || list.isEmpty() -> null
            // Keep the one on screen while it is still pending (e.g. while sending).
            current != null && list.any { it.requestId == current.requestId } -> list.first { it.requestId == current.requestId }
            else -> list.first()
        }
        if (next?.requestId == current?.requestId) return
        if (next != null) log("approval ${next.requestId} shown: ${next.name} (${next.schedule.describe()})")
        else if (current != null && !allowed) log("approval ${current.requestId} waits for the customer session to end")
        approvalPrompt = next
        listeners.forEach { runCatching { it.onApprovalChanged(next) } }
    }

    /**
     * Sends the answer from the screen ([done] on the main thread). Nothing is applied here: the
     * backend decides and sends the schedule again. One retry; 15 s per attempt.
     */
    fun decideApproval(approval: KioskApproval, approve: Boolean, done: (KioskApprovalSend) -> Unit) = onMain {
        val word = if (approve) "approve" else "decline"
        val code = playerCode
        if (code.isEmpty()) {
            log("approval ${approval.requestId} $word not sent: the screen is not paired yet")
            done(KioskApprovalSend.FAILED)
            return@onMain
        }
        io.execute {
            var status: Int? = null
            var outcome = KioskApprovalSend.FAILED
            for (attempt in 0 until 2) {
                status = post(KioskApi.approvalUrl(BuildConfig.BASE_URL, approval.requestId, code), KioskApi.approvalBody(approve), 15)
                outcome = KioskApprovalSend.of(status)
                if (outcome != KioskApprovalSend.FAILED) break
            }
            main.post {
                when (outcome) {
                    KioskApprovalSend.SENT -> {
                        answered += approval.requestId
                        if (approve) {
                            switchNowCampaign = approval.campaignId
                            switchNowUntil = now() + SWITCH_NOW_MS
                        }
                        log("approval ${approval.requestId} $word", cms = true)
                    }
                    KioskApprovalSend.GONE -> {
                        answered += approval.requestId
                        log("approval ${approval.requestId} $word not applied: " +
                            "${if (status == 409) "already decided or expired" else "not for this screen"} (HTTP $status)", cms = true)
                    }
                    KioskApprovalSend.FAILED ->
                        log("approval ${approval.requestId} $word could not be sent; the prompt stays", cms = true, level = LogLevel.WARNING)
                }
                updatePrompt()
                done(outcome)
            }
        }
    }

    /** True once, when the campaign just approved on this screen is the one waiting. */
    private fun switchNow(now: Long): Boolean {
        val campaign = switchNowCampaign ?: return false
        if (now > switchNowUntil) {
            switchNowCampaign = null
            return false
        }
        val waiting = pending ?: return false
        if (waiting.campaignId != campaign) return false
        switchNowCampaign = null
        if (pageState == KioskPageState.SESSION) listeners.forEach { runCatching { it.onEndSessionRequested() } }
        log("${waiting.label} was approved on this screen; switching now")
        return true
    }

    // ─── The 5-second tick ──────────────────────────────────────────────────────────────────────

    private fun tick() {
        // An expired request disappears; a prompt held back by a session shows once it ends.
        updatePrompt()
        val now = now()
        retryAt?.let {
            if (now > it) {
                retryAt = null
                downloadMissing()
            }
        }
        // Window opens or closes, a clock or time-zone change: re-check.
        evaluate()
        // An approved break starts (between sessions) or ends.
        updateBreak()

        // Back from a fallback with nothing else to do: try the page again.
        val until = fallbackUntil
        if (until != null && now > until && pending == null && !pendingClear) {
            fallbackUntil = null
            pageState = KioskPageState.NONE
            shownAt = now
            notifyChanged()
            return
        }
        // Fallen back to signage because the page kept failing: nobody can be in a session, so a
        // change applies now instead of waiting behind it.
        // The same while the page is held back (off-hours, a trigger on top): nobody is using it.
        val onScreen = showing && !pageHidden
        if (!onScreen && active != null && (pending != null || pendingClear)) {
            fallbackUntil = null
            pageState = KioskPageState.NONE
            shownAt = now
        } else if (!onScreen) {
            return
        }

        // A page that never says anything is as stuck as one reporting errors.
        if (pageState == KioskPageState.NONE && now - shownAt > SILENT_MS) {
            shownAt = now
            recover("page sent no state in 60 s")
            return
        }

        if (pending == null && !pendingClear) return
        val decision = if (switchNow(now)) KioskSwapDecision.APPLY
        else KioskSwapPolicy.decide(pageState, waitingSince, now, endRequestedAt)
        when (decision) {
            KioskSwapDecision.WAIT -> return
            KioskSwapDecision.REQUEST_END -> {
                if (endRequestedAt == null) {
                    log("session running ${KioskSwapPolicy.MAX_WAIT_MS / 60_000} min; asking the page to end it")
                    endRequestedAt = now
                    listeners.forEach { runCatching { it.onEndSessionRequested() } }
                }
                return
            }
            KioskSwapDecision.APPLY -> Unit
        }
        val leaving = active
        if (leaving != null) postStatus("idle", leaving)
        if (pendingClear) {
            log("${leaving?.label ?: "kiosk"} ended; back to scheduled signage", cms = true)
            pendingClear = false
            active = null
            pending = null
            pageState = KioskPageState.NONE
            fallbackUntil = null
            if (schedule.entries.isEmpty()) {
                ready.clear()
                val keep = schedule.takeIf { it.approvals.isNotEmpty() }
                io.execute {
                    cache.clear()
                    keep?.let { runCatching { cache.saveSchedule(it) } }
                }
            }
            notifyChanged()
            return
        }
        val next = pending!!
        log("switching to ${next.label} at ${kioskWhere(next.playerUrl)}", cms = true)
        show(next)
    }

    // ─── HTTP ───────────────────────────────────────────────────────────────────────────────────

    /** Tells the CMS the page's state even when the page can't say so itself. Best effort. */
    private fun postStatus(state: String, payload: KioskPayload?) {
        val version = payload ?: return
        val code = playerCode
        if (code.isEmpty()) return
        io.execute { post(KioskApi.statusUrl(BuildConfig.BASE_URL, version.versionId, code), KioskApi.statusBody(state), 10) }
    }

    /** POSTs JSON; the HTTP status, or null with no answer. Runs on [io]. */
    private fun post(url: String, body: String, timeoutSeconds: Long): Int? = try {
        val client = http.newBuilder().callTimeout(timeoutSeconds, TimeUnit.SECONDS).build()
        client.newCall(Request.Builder().url(url).post(body.toRequestBody(JSON)).build()).execute().use { it.code }
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val TAG = "Kiosk"
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private const val TICK_MS = 5_000L
        private const val RETRY_MS = 60_000L
        private const val SILENT_MS = 60_000L
        private const val FALLBACK_MS = 2 * 60_000L
        private const val MAX_FAILURES = 3
        private const val SWITCH_NOW_MS = 2 * 60_000L
    }
}
