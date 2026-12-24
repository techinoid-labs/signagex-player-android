package com.signagex.ai.ui.fragments.zone

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.Fragment
import androidx.core.view.doOnLayout
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.signagex.ai.FragmentFactory
import com.signagex.ai.FragmentFactory.MEDIA_TYPE_CAMPAIGN
import com.signagex.ai.FragmentFactory.NESTED_CAMPAIGN
import com.signagex.ai.R
import com.signagex.ai.adslot.playback.AdSlotPlayDecision
import com.signagex.ai.adslot.playback.AdSlotPlaybackCoordinator
import com.signagex.ai.adslot.playback.AdSlotSkipReason
import com.signagex.ai.adslot.playback.ResolvedAdPlay
import com.signagex.ai.adslot.pop.ProofOfPlayRepository
import com.signagex.ai.data.pop.ContentPlayReport
import com.signagex.ai.data.pop.ContentPlayTracker
import com.signagex.ai.data.pop.ContentProofOfPlayPublisher
import com.signagex.ai.data.pop.PlayRules
import com.signagex.ai.data.nowplaying.NowPlayingReporter
import com.signagex.ai.data.restriction.RestrictionEngine
import com.signagex.ai.domain.model.campaign.CampaignZone
import com.signagex.ai.domain.model.campaign.Resolution
import com.signagex.ai.domain.model.common.MediaItem
import com.signagex.ai.playlist.IPlaylistController
import com.signagex.ai.playlist.MediaPlaylist
import com.signagex.ai.playlist.ZoneManager.nestedFrameLayout
import com.signagex.ai.ui.fragments.BaseFragment
import com.signagex.ai.data.webapp.SignageJsBridge
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import com.signagex.ai.utils.LogLevel
import com.signagex.ai.playlist.PausedItems

@AndroidEntryPoint
class ZoneFragment : Fragment(), IPlaylistController {

    @Inject
    lateinit var adSlotCoordinator: AdSlotPlaybackCoordinator

    @Inject
    lateinit var proofOfPlayRepository: ProofOfPlayRepository

    @Inject
    lateinit var contentProofOfPlayPublisher: ContentProofOfPlayPublisher

    @Inject
    lateinit var restrictionEngine: RestrictionEngine

    @Inject
    lateinit var nowPlayingReporter: NowPlayingReporter

    @Inject
    lateinit var logManager: com.signagex.ai.utils.LogQueueManager

    /** The layout's first top-level zone: the one whose items `now_playing` reports. */
    private var isMainZone = false

    private lateinit var mainFrameLayout: FrameLayout
    private lateinit var mMediaPlaylist: MediaPlaylist

    private var durationJob: Job? = null
    private var contentPopHeartbeatJob: Job? = null

    /** A web app's pending `stopThisItem`; dropped as soon as the zone moves on by itself. */
    private var stopRequestJob: Job? = null
    private lateinit var mParentCampaign: CampaignZone
    private var layoutCampaignId: String? = null

    /** Why this layout is on screen (scheduled, interactivity, on_demand…); goes into PoP. */
    private var playbackReason: String = ContentPlayReport.REASON_SCHEDULED
    private var pendingAdPlay: ResolvedAdPlay? = null
    private var pendingContentTracker: ContentPlayTracker? = null
    private var mCampaignResolution: Resolution = Resolution(1280, 720)

    /**
     * The zone boxes of the campaign item on screen. A campaign in a playlist draws them on
     * top of [mainFrameLayout]'s own content, so they are taken down when the zone moves on.
     */
    private val nestedContainers = mutableListOf<View>()
    private var nestedLoadJob: Job? = null

    /** The campaign item those boxes belong to, so a campaign that plays again is not rebuilt. */
    private var shownCampaignItemId: String? = null

    /** Bumped whenever the item changes: a nested layout still waiting for a layout pass is dropped. */
    private var nestedGeneration = 0

    /** P16: whether the zone has an item that is not paused, and how many take turns. */
    private var zoneHasPlaying = true
    private var playingCount = 0

    /**
     * How long this zone's layout stays on screen, and when (elapsedRealtime) that runs out.
     * Null: until something replaces it. Tells the end of a turn from a cut for proof of play.
     */
    private var turnSeconds: Int? = null
    private var turnEndsAtMs: Long? = null

    /** The same for the zones of the campaign item on screen (see [handleNestedZones]). */
    private var nestedTurnSeconds: Int? = null
    private var nestedTurnEndsAtMs: Long? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?,
    ): View? {
        val view = inflater.inflate(R.layout.fragment_zone, container, false)
        mainFrameLayout = view.findViewById(R.id.mainFrameLayout)

        mMediaPlaylist = MediaPlaylist()

        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        layoutCampaignId = requireArguments().getString(ARG_CAMPAIGN_ID)
        isMainZone = requireArguments().getBoolean(ARG_MAIN_ZONE, false)
        playbackReason = requireArguments().getString(ARG_PLAYBACK_REASON)
            ?: ContentPlayReport.REASON_SCHEDULED
        turnSeconds = requireArguments().getInt(ARG_TURN_SECONDS, -1).takeIf { it > 0 }
        turnEndsAtMs = requireArguments().getLong(ARG_TURN_ENDS_AT, -1L).takeIf { it > 0 }
        mCampaignResolution =
            requireArguments().getSerializable(ARG_CAMPAIGN_RESOLUTION) as? Resolution
                ?: Resolution(1280, 720)
        val campaignZone = requireArguments()[ARG_MESSAGE] as CampaignZone?

        campaignZone?.let { handeZone(it) }
    }

    override fun onStop() {
        super.onStop()
        // The layout is being rebuilt (republish, schedule change) or the app left the
        // foreground: the ad on screen is going away before its timer ends. It was seen, so
        // report it. Before, it was silently dropped, which is why plays that clearly
        // appeared on screen had no proof of play.
        finalizeAdPlayOnExit()
        // The same for content: it leaves the screen now. Cut short, it is reported as partial
        // (or not at all under the minimum) instead of being counted later with the hidden time.
        finalizeContentPlay(teardownEnding())
        durationJob?.cancel()
        contentPopHeartbeatJob?.cancel()
        stopRequestJob?.cancel()
        removeAllFragments(childFragmentManager)
    }

    override fun onDestroyView() {
        durationJob?.cancel()
        durationJob = null
        contentPopHeartbeatJob?.cancel()
        contentPopHeartbeatJob = null
        stopRequestJob?.cancel()
        stopRequestJob = null
        nestedLoadJob = null
        nestedContainers.clear()
        shownCampaignItemId = null
        finalizeAdPlayOnExit()
        // Report whatever was in-flight rather than silently discarding it: at the end of the
        // layout's time (the screen loop moved on) it had its turn; before that it was cut.
        finalizeContentPlay(teardownEnding())
        super.onDestroyView()
    }

    /**
     * Reports the ad on screen when the zone goes away before the ad's timer ran out: as
     * completed when (nearly) all of it was shown, as a partial play otherwise. Under a
     * second on screen is not a play.
     */
    private fun finalizeAdPlayOnExit() {
        val play = pendingAdPlay ?: return
        pendingAdPlay = null
        val shownMs = System.currentTimeMillis() - play.startedAtMs
        val fullMs = play.durationSeconds.coerceAtLeast(1) * 1000L
        when {
            shownMs >= fullMs * 9 / 10 -> proofOfPlayRepository.recordCompletedPlay(play)
            shownMs >= MIN_AD_SHOWN_MS -> proofOfPlayRepository.recordPartialPlay(play, shownMs)
            else -> Log.d(TAG, "ad ${play.slot.slot_timeline_id} left after ${shownMs}ms — not a play")
        }
    }

    private fun handeZone(campaignZone: CampaignZone) {

        if (campaignZone.mediaItems.isEmpty()) {
            Log.w(TAG, "empty media items")
            return
        }
        this.mParentCampaign = campaignZone
        mMediaPlaylist.initMediaPlaylist(campaignZone.mediaItems)
        zoneHasPlaying = PausedItems.anyPlaying(campaignZone.mediaItems)
        playingCount = PausedItems.playingCount(campaignZone.mediaItems)

        Log.d(TAG, "zoneFragment handle zone ${mMediaPlaylist.getMediaItemSize()}")

        playNextMedia(campaignZone)
    }

    private fun playNextMedia(parentCampaign: CampaignZone) {
        Log.d(TAG, "playNextMedia function ${parentCampaign.id}")
        stopRequestJob?.cancel()
        stopRequestJob = null

        val playlistSize = mMediaPlaylist.getMediaItemSize()
        if (playlistSize == 0) {
            Log.w(TAG, "empty playlist, nothing to play")
            return
        }
        // Items that take turns (paused ones do not): decides whether an item is timed.
        val turns = playingCount

        var skippedCount = 0
        // An ad that is only waiting for its spacing must be looked at again soon: in a zone
        // with nothing else to play, the 30 s retry would stretch "one every 30 s" to 40 s.
        var waitingOnFrequency = false
        while (skippedCount < playlistSize) {
            val mediaItem = mMediaPlaylist.getNextMedia()
            val isCampaignItem =
                mediaItem.mediaType == NESTED_CAMPAIGN || mediaItem.mediaType == MEDIA_TYPE_CAMPAIGN

            // P16: an item paused in the playlist editor does not play.
            if (PausedItems.skip(mediaItem, zoneHasPlaying)) {
                Log.i(TAG, "media ${mediaItem.id} in zone ${parentCampaign.id} is paused — trying next item")
                skippedCount++
                continue
            }

            // SGX-056: honour the item's own schedule (dates, times, device tags...). Checked
            // before anything is taken off screen, so skipping an item costs nothing.
            if (!isMediaScheduled(mediaItem)) {
                Log.i(
                    TAG,
                    "media ${mediaItem.id} in zone ${parentCampaign.id} is outside its " +
                        "schedule — trying next item",
                )
                skippedCount++
                continue
            }

            // The campaign on screen comes round again (everything else is skipped right now):
            // it keeps running rather than restarting every few seconds.
            if (isCampaignItem && mediaItem.id == shownCampaignItemId && nestedContainers.isNotEmpty()) {
                // Its zones keep playing into this new turn: move their end with it.
                setNestedTurn(mediaItem, turns)
                childFragmentManager.fragments.filterIsInstance<ZoneFragment>()
                    .forEach { it.extendTurn(nestedTurnSeconds, nestedTurnEndsAtMs) }
                reportNowPlaying(mediaItem, itemSeconds(mediaItem).takeIf { turns > 1 })
                setDuration(if (turns > 1) itemSeconds(mediaItem) else Int.MAX_VALUE, parentCampaign)
                return
            }

            clearZone()

            if (isCampaignItem) {
                val zones = mediaItem.zones.orEmpty()
                if (zones.isEmpty()) {
                    Log.w(TAG, "campaign item ${mediaItem.id} in zone ${parentCampaign.id} has no zones — trying next item")
                    skippedCount++
                    continue
                }
                setNestedTurn(mediaItem, turns)
                handleNestedZones(zones, parentCampaign, mediaItem.canvas)
                shownCampaignItemId = mediaItem.id
                // Timed like any other item. It had no timer, so a playlist that reached a
                // campaign stayed on it for good and the items after it never played.
                reportNowPlaying(mediaItem, itemSeconds(mediaItem).takeIf { turns > 1 })
                setDuration(if (turns > 1) itemSeconds(mediaItem) else Int.MAX_VALUE, parentCampaign)
                return
            }

            val zoneName = "Zone ${parentCampaign.id}"
            when (
                val decision = adSlotCoordinator.prepare(
                    media = mediaItem,
                    zoneId = parentCampaign.id,
                    layoutCampaignId = layoutCampaignId,
                    zoneName = zoneName,
                )
            ) {
                is AdSlotPlayDecision.Skipped -> {
                    // SGX-054: log WHY. A skipped slot leaves the zone blank, so the reason
                    // is the whole story when someone asks why half the screen is black.
                    Log.w(
                        TAG,
                        "ad slot skipped (${mediaItem.id}) in zone ${parentCampaign.id}: " +
                            "${decision.reason} — trying next item",
                    )
                    if (decision.reason == AdSlotSkipReason.FREQUENCY) waitingOnFrequency = true
                    skippedCount++
                }

                is AdSlotPlayDecision.Allowed -> {
                    val play = decision.play
                    pendingAdPlay = play
                    pendingContentTracker = null // ad-slot — no content PoP
                    if (!loadFragment(play.resolvedMedia)) {
                        // Nothing was displayed, so this is a failed play, not a completed
                        // one — and the zone must move on rather than hold a blank frame.
                        proofOfPlayRepository.recordFailedPlay(play, errorMessage = "no_renderer")
                        pendingAdPlay = null
                        skippedCount++
                        continue
                    }
                    // Always timed, even when the ad is the zone's only item: each run is one
                    // play that is reported and counted, and the next run checks the ad's
                    // schedule and frequency again. An untimed ad stayed on screen forever
                    // and never produced a proof of play.
                    reportNowPlaying(play.resolvedMedia, play.durationSeconds.takeIf { turns > 1 })
                    setDuration(play.durationSeconds.coerceAtLeast(1), parentCampaign)
                    return
                }

                is AdSlotPlayDecision.NotAdSlot -> {
                    // Start tracking this content play for proof-of-play. An item alone in its
                    // zone is on screen for its layout's whole time: one play per showing of it
                    // in that time, or 300 s slices when the time has no end (PlayRules).
                    val single = if (turns == 1) PlayRules.singleItemTiming(itemSeconds(mediaItem), turnSeconds) else null
                    val expectedSeconds = if (single != null) single.expectedSeconds else itemSeconds(mediaItem)
                    pendingContentTracker = newContentTracker(mediaItem, parentCampaign, expectedSeconds)
                    if (!loadFragment(mediaItem)) {
                        // It should have played and could not: a failed play (contract v3 §4.1).
                        pendingContentTracker?.let {
                            contentProofOfPlayPublisher.reportFailedPlay(it, "no_renderer: ${mediaItem.mediaType}")
                        }
                        pendingContentTracker = null
                        skippedCount++
                        continue
                    }
                    reportNowPlaying(mediaItem, itemSeconds(mediaItem).takeIf { turns > 1 })
                    if (turns == 1) {
                        // Single-item playlist never re-enters this loop, so there's no
                        // natural point to finalize the play. Close one per showing (or per
                        // 300 s slice when always on); the end of the layout's time closes the
                        // last one (see teardownEnding).
                        setDuration(Int.MAX_VALUE, parentCampaign)
                        single?.sliceSeconds?.let { startContentPopHeartbeat(it * 1000L) }
                    } else {
                        setDuration(itemSeconds(mediaItem), parentCampaign)
                    }
                    return
                }
            }
        }

        // SGX-056: nothing in this zone is playable right now — an empty ad slot, or every
        // item outside its schedule. Without a retry the zone stays blank until the campaign
        // itself changes, so a window that opens in five minutes would never be noticed.
        Log.w(TAG, "all media skipped or unavailable in zone ${parentCampaign.id} — retrying later")
        // Nothing may play: whatever was on screen goes (its window closed, its tag was removed).
        clearZone()
        durationJob?.cancel()
        val retryMs = if (waitingOnFrequency) FREQUENCY_RETRY_MS else EMPTY_ZONE_RETRY_MS
        durationJob = viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            delay(retryMs)
            withContext(Dispatchers.Main) { playNextMedia(parentCampaign) }
        }
    }

    /**
     * `now_playing`: the main zone tells the CMS which of its items is on screen. [durationS]
     * is null when the item stays until the layout itself changes (single-item zone).
     */
    private fun reportNowPlaying(mediaItem: MediaItem, durationS: Int?) {
        if (!isMainZone) return
        nowPlayingReporter.itemShown(layoutCampaignId, mMediaPlaylist.currentIndex(), mediaItem, durationS)
    }

    /**
     * Starts PoP tracking for [mediaItem] in [zone]. The campaign id is left out for
     * interactivity / on-demand content: there it is the interactivity's id, not a campaign's.
     */
    private fun newContentTracker(mediaItem: MediaItem, zone: CampaignZone, expectedSeconds: Int?): ContentPlayTracker {
        val scheduled = playbackReason == ContentPlayReport.REASON_SCHEDULED
        return ContentPlayTracker(
            mediaItem = mediaItem,
            playbackReason = playbackReason,
            campaignId = if (scheduled) layoutCampaignId?.takeIf { it.isNotBlank() } else null,
            zoneId = zone.id,
            // The payload zones carry no name; same label the ad-slot PoP uses.
            zoneName = "Zone ${zone.id}",
            expectedSeconds = expectedSeconds,
        )
    }

    /**
     * A media item with no `schedule` block is unrestricted — the CMS only sends one when the
     * user actually set something, so an absent schedule must not be read as "never play".
     */
    private fun isMediaScheduled(mediaItem: MediaItem): Boolean {
        val schedule = mediaItem.schedule ?: return true
        return restrictionEngine.isMediaScheduled(schedule.always_play, schedule.restrictions)
    }

    private fun setDuration(duration: Int, parentCampaign: CampaignZone) {
        durationJob?.cancel()

        // Int.MAX_VALUE means "play forever" (single-item playlist).
        // No timer needed — just keep the current content displayed.
        if (duration == Int.MAX_VALUE) return

        durationJob = viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            delay(duration * 1000L)
            Log.d(TAG, "display next frame !!!!")
            withContext(Dispatchers.Main) {
                pendingAdPlay?.let { proofOfPlayRepository.recordCompletedPlay(it) }
                pendingAdPlay = null
                // The item's turn is over: it played in full.
                finalizeContentPlay(PlayRules.Ending.NATURAL)
                playNextMedia(parentCampaign = parentCampaign)
            }
        }
    }

    /**
     * SGX: Single-item playlists never re-enter [playNextMedia], so [finalizeContentPlay]
     * would otherwise never run for them. Decision D1 (contract v3 §7.3): every 300 s on
     * screen is one completed play; the slice still running when the item goes is reported as
     * partial when the zone is cleared or destroyed. The displayed fragment is not touched.
     */
    private fun startContentPopHeartbeat(periodMs: Long = CONTENT_POP_HEARTBEAT_MS) {
        contentPopHeartbeatJob?.cancel()
        contentPopHeartbeatJob = viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            while (true) {
                delay(periodMs)
                withContext(Dispatchers.Main) {
                    val previous = pendingContentTracker ?: return@withContext
                    finalizeContentPlay(PlayRules.Ending.NATURAL)
                    pendingContentTracker = previous.nextSlice()
                }
            }
        }
    }

    /**
     * @return true when a fragment was actually put on screen. False means this media item
     *         cannot be rendered — the caller must skip it instead of leaving the zone blank.
     *         Silently ignoring the null here is what turned an unsupported media type into an
     *         unexplained black zone (SGX-051).
     */
    private fun loadFragment(mediaItem: MediaItem): Boolean {
        val fragment = FragmentFactory.create(mediaItem)
        if (fragment == null) {
            Log.w(
                TAG,
                "no renderer for '${mediaItem.mediaType}' in zone " +
                    "${mParentCampaign.id} — skipping ${mediaItem.mediaUrl}",
            )
            // P19: say so in the CMS events, once per item, instead of skipping silently.
            if (reportedNoRenderer.add("${mediaItem.id}|${mediaItem.mediaType}")) {
                logManager.addLog(
                    "player_logs",
                    "Skipped an item this player cannot show (type ${(mediaItem.mediaType as String?)?.takeIf { it.isNotBlank() } ?: "unknown"}): " +
                        "the next item plays instead.",
                    LogLevel.WARNING,
                    "",
                )
            }
            return false
        }

        displayFragment(fragment)
        Log.d(TAG, "media path ${mediaItem.mediaUrl}")
        return true
    }

    private fun displayFragment(fragment: BaseFragment) {
        fragment.addPlaylistController(this)
        childFragmentManager.beginTransaction().replace(R.id.mainFrameLayout, fragment).commit()
    }

    /**
     * SGX-041: Stagger nested zone creation to prevent simultaneous MediaCodec allocation.
     *
     * Key design choices:
     * 1. Single sequential coroutine (not parallel launches) — delays don't collapse
     * 2. 2-second gap between zone loads — gives system time to GC and stabilize
     * 3. Memory check before video zones — skip video if < 200MB available
     * 4. Non-video zones (images/webviews) load first — lighter on memory
     *
     * SGX-055: the layout maths runs on [mainFrameLayout]'s MEASURED size, so it has to wait
     * for the first layout pass. Nested zones used to be positioned from the screen resolution
     * and the root campaign resolution, which is only correct one level deep — see
     * [com.signagex.ai.playlist.ZoneManager.nestedFrameLayout].
     */
    private fun handleNestedZones(
        nestedZones: List<CampaignZone>,
        parentCampaign: CampaignZone,
        nestedCanvas: Resolution? = null,
    ) {
        if (nestedZones.isEmpty()) {
            Log.w(TAG, "nested zones empty found !!")
            return
        }

        val generation = nestedGeneration
        mainFrameLayout.doOnLayout {
            if (!isAdded || activity == null) return@doOnLayout
            // The zone moved on before its first layout pass: this campaign is no longer shown.
            if (generation != nestedGeneration) return@doOnLayout
            layoutNestedZones(nestedZones, parentCampaign, nestedCanvas)
        }
    }

    /** How the item on screen ended if the zone goes now: see [PlayRules.endingAtTeardown]. */
    private fun teardownEnding(): PlayRules.Ending =
        PlayRules.endingAtTeardown(SystemClock.elapsedRealtime(), turnEndsAtMs)

    /**
     * The campaign item's zones get the item's turn: its own length when the zone takes turns,
     * otherwise this zone's layout time.
     */
    private fun setNestedTurn(mediaItem: MediaItem, turns: Int) {
        if (turns > 1) {
            val seconds = itemSeconds(mediaItem)
            nestedTurnSeconds = seconds
            nestedTurnEndsAtMs = SystemClock.elapsedRealtime() + seconds * 1000L
        } else {
            nestedTurnSeconds = turnSeconds
            nestedTurnEndsAtMs = turnEndsAtMs
        }
    }

    /** A nested zone that keeps playing into its campaign item's next turn. */
    fun extendTurn(seconds: Int?, endsAtMs: Long?) {
        turnSeconds = seconds
        turnEndsAtMs = endsAtMs
    }

    /** Takes the current item off screen and reports its proof of play. */
    private fun clearZone() {
        removeAllFragments(childFragmentManager)
        clearNestedZones()
        contentPopHeartbeatJob?.cancel()
        // Normally the item's own timer already reported it; anything still open was cut short.
        finalizeContentPlay(teardownEnding())
        pendingAdPlay = null
    }

    /**
     * Takes the campaign item's zone boxes and their players off screen. Without this the
     * boxes of a campaign item stayed on top of the zone after it moved on, covering whatever
     * came next.
     */
    private fun clearNestedZones() {
        nestedGeneration++
        nestedLoadJob?.cancel()
        nestedLoadJob = null
        shownCampaignItemId = null
        if (nestedContainers.isEmpty()) return
        val boxes = nestedContainers.toList()
        nestedContainers.clear()
        val ids = boxes.map { it.id }.toSet()
        val fm = childFragmentManager
        try {
            // A nested zone queued but not yet added would otherwise arrive after its box is
            // gone ("No view found for id"). Running the queue first puts it in the list below.
            fm.executePendingTransactions()
            val nested = fm.fragments.filter { it.id in ids }
            if (nested.isNotEmpty()) {
                val tx = fm.beginTransaction()
                nested.forEach { tx.remove(it) }
                // Now, so each nested zone reports its proof of play and stops its players
                // before its box goes.
                tx.commitNowAllowingStateLoss()
            }
            boxes.forEach { mainFrameLayout.removeView(it) }
        } catch (e: IllegalStateException) {
            // Called while the fragment manager is busy: remove once it is done.
            Log.w(TAG, "nested zones removed after the current transaction: ${e.message}")
            mainFrameLayout.post {
                if (view == null) return@post
                val left = fm.fragments.filter { it.id in ids }
                if (left.isNotEmpty()) {
                    val tx = fm.beginTransaction()
                    left.forEach { tx.remove(it) }
                    tx.commitNowAllowingStateLoss()
                }
                boxes.forEach { mainFrameLayout.removeView(it) }
            }
        }
    }

    /** How long an item stays. An item sent without a duration arrives as 0: that is the default, not "skip at once". */
    private fun itemSeconds(mediaItem: MediaItem): Int =
        mediaItem.settings?.duration?.takeIf { it > 0 } ?: DEFAULT_ITEM_SECONDS

    private fun layoutNestedZones(
        nestedZones: List<CampaignZone>,
        parentCampaign: CampaignZone,
        nestedCanvas: Resolution?,
    ) {
        // The nested layout's own canvas when the backend sends it, so a layout whose zones do
        // not reach its edges (or a portrait one) keeps its shape; otherwise the furthest zone
        // edge, as before.
        val canvas = com.signagex.ai.playlist.ZoneCanvas.resolve(nestedCanvas, null, nestedZones)
        val nestedCampaignWidth = canvas.width
        val nestedCampaignHeight = canvas.height

        // The container this nested campaign has to fill. At the root this is the zone box
        // PlayerActivity built from the campaign resolution; deeper down it is the box the
        // enclosing nested campaign built — either way it is already in screen pixels, which
        // is exactly what the scaling needs and what the old screen-resolution maths got wrong
        // from depth 2 onwards.
        val containerWidth = mainFrameLayout.width
        val containerHeight = mainFrameLayout.height
        if (containerWidth <= 0 || containerHeight <= 0) {
            Log.e(
                TAG,
                "nested zones of zone ${parentCampaign.id} have no container size " +
                    "(${containerWidth}x${containerHeight}) — nothing can be positioned",
            )
            return
        }

        Log.i(
            TAG, "handleNestedZones: zone ${parentCampaign.id}, ${nestedZones.size} zones, " +
                    "nested canvas=${nestedCampaignWidth}x${nestedCampaignHeight}, " +
                    "container=${containerWidth}x${containerHeight}"
        )

        // Sort: non-video first, video last
        val sortedZones = nestedZones.sortedBy { zone -> if (zone.needsVideoDecoder()) 1 else 0 }

        // Create all FrameLayouts immediately (zero memory cost)
        val zoneLayouts = sortedZones.map { zone ->
            val zoneLayout = nestedFrameLayout(
                zone, requireContext(),
                containerWidth, containerHeight,
                nestedCampaignWidth, nestedCampaignHeight,
            )
            mainFrameLayout.addView(zoneLayout)
            nestedContainers.add(zoneLayout)
            // A rotation (or any resize of this zone) re-places the nested zones in it.
            com.signagex.ai.playlist.ZoneManager.followContainerSize(zoneLayout, mainFrameLayout) { w, h ->
                com.signagex.ai.playlist.ZoneManager.placeNestedZone(
                    zoneLayout, zone, w, h, nestedCampaignWidth, nestedCampaignHeight,
                )
            }
            Pair(zone, zoneLayout.id)
        }

        // SGX-041: Load zones SEQUENTIALLY in a single coroutine — delays cannot collapse
        nestedLoadJob?.cancel()
        nestedLoadJob = viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Main) {
            var previousZoneUsedDecoder = false
            for ((index, pair) in zoneLayouts.withIndex()) {
                val (zone, layoutId) = pair

                if (!isAdded || activity == null) {
                    Log.w(TAG, "Fragment detached during staggered load — aborting")
                    return@launch
                }

                val isVideoZone = zone.needsVideoDecoder()

                // SGX-055: the gap only exists to keep two MediaCodec allocations apart, so
                // only pay it around a video zone. Charging every zone 2s meant a 3-level
                // campaign of plain images finished drawing ~6s late, which on screen reads
                // as a broken layout rather than a slow one.
                if (index > 0 && (isVideoZone || previousZoneUsedDecoder)) {
                    delay(VIDEO_ZONE_STAGGER_MS)
                }
                previousZoneUsedDecoder = isVideoZone

                if (!isAdded || activity == null) return@launch

                // SGX-042: Memory gate for video zones — skip if memory too low
                if (isVideoZone && isMemoryLow()) {
                    Log.w(
                        TAG,
                        "SKIPPING video zone ${zone.id} — memory too low for MediaCodec allocation"
                    )
                    continue
                }

                loadNestedZoneFragment(zone, layoutId)
                val mediaType = zone.mediaItems.firstOrNull()?.mediaType ?: "empty"
                Log.d(
                    TAG,
                    "Loaded nested zone ${zone.id} (${index + 1}/${zoneLayouts.size}) type=$mediaType"
                )
            }
            Log.i(TAG, "All ${zoneLayouts.size} nested zones loaded")
        }
    }

    /** True when any media in this zone needs a video decoder (MediaCodec) to render. */
    private fun CampaignZone.needsVideoDecoder(): Boolean = mediaItems.any { item ->
        item.mediaType?.startsWith("video") == true
    }

    /**
     * Loads a nested [ZoneFragment] into a container that lives within this fragment's view
     * hierarchy. Uses [childFragmentManager] because the container FrameLayouts were added to
     * [mainFrameLayout] — the activity's supportFragmentManager cannot see them.
     */
    private fun loadNestedZoneFragment(zone: CampaignZone, containerId: Int) {
        val fragment = ZoneFragment.newInstance(
            zone, layoutCampaignId.orEmpty(), mCampaignResolution, playbackReason,
            turnSeconds = nestedTurnSeconds,
            turnEndsAtMs = nestedTurnEndsAtMs,
        )
        childFragmentManager.beginTransaction()
            .replace(containerId, fragment)
            .commitAllowingStateLoss()
    }

    /**
     * SGX-042: Check if device memory is too low to safely allocate a video decoder.
     * Returns true if available memory < 200MB.
     */
    private fun isMemoryLow(): Boolean {
        val ctx = context ?: return true
        val am =
            ctx.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val memInfo = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val availMB = memInfo.availMem / (1024 * 1024)
        val isLow = availMB < 200
        if (isLow) {
            Log.w(TAG, "Memory low: ${availMB}MB available (threshold: 200MB)")
        }
        return isLow
    }

    private fun removeAllFragments(fragmentManager: FragmentManager) {
        val fragment = fragmentManager.findFragmentById(R.id.mainFrameLayout)
        val fragmentTransaction = fragmentManager.beginTransaction()

        if (fragment != null) fragmentTransaction.remove(fragment)
        fragmentTransaction.commitAllowingStateLoss()
    }

    companion object {
        private const val ARG_MESSAGE = "message"
        private const val ARG_CAMPAIGN_ID = "campaign_id"
        private const val ARG_CAMPAIGN_RESOLUTION = "campaign_resolution"
        private const val ARG_PLAYBACK_REASON = "playback_reason"
        private const val ARG_MAIN_ZONE = "main_zone"
        private const val ARG_TURN_SECONDS = "turn_seconds"
        private const val ARG_TURN_ENDS_AT = "turn_ends_at"
        /** Decision D1: an item alone in its zone is one completed play per 5 minutes. */
        private const val CONTENT_POP_HEARTBEAT_MS = PlayRules.ALWAYS_ON_SLICE_SECONDS * 1000L

        /** An item's length when the CMS sent none. */
        private const val DEFAULT_ITEM_SECONDS = 10

        /** SGX-041: gap between two MediaCodec allocations, so they never land together. */
        private const val VIDEO_ZONE_STAGGER_MS = 2_000L

        /** SGX-056: how often a zone with nothing playable re-checks. Matches the campaign scheduler's tick. */
        private const val EMPTY_ZONE_RETRY_MS = 30_000L

        /** Items already reported as unplayable (P19): one CMS line each per process. */
        private val reportedNoRenderer: MutableSet<String> =
            java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

        /** How soon a zone whose only ad is waiting for its spacing looks again. */
        private const val FREQUENCY_RETRY_MS = 5_000L

        /** An ad on screen for less than this when its zone goes away is not reported. */
        private const val MIN_AD_SHOWN_MS = 1_000L
        const val TAG = "ZoneFragment"

        fun newInstance(
            campaignZone: CampaignZone,
            campaignId: String,
            campaignResolution: Resolution? = null,
            playbackReason: String = ContentPlayReport.REASON_SCHEDULED,
            mainZone: Boolean = false,
            turnSeconds: Int? = null,
            turnEndsAtMs: Long? = null,
        ): ZoneFragment {
            val fragment = ZoneFragment()
            val args = Bundle()
            args.putSerializable(ARG_MESSAGE, campaignZone)
            args.putString(ARG_CAMPAIGN_ID, campaignId)
            campaignResolution?.let { args.putSerializable(ARG_CAMPAIGN_RESOLUTION, it) }
            args.putString(ARG_PLAYBACK_REASON, playbackReason)
            args.putBoolean(ARG_MAIN_ZONE, mainZone)
            turnSeconds?.let { args.putInt(ARG_TURN_SECONDS, it) }
            turnEndsAtMs?.let { args.putLong(ARG_TURN_ENDS_AT, it) }
            fragment.arguments = args
            return fragment
        }
    }

    override fun nextMedia() {
        mediaFailed("playback_error", null)
    }

    /**
     * The item on screen could not be shown (missing or broken file, decoder error). Reported
     * as a failed play with the reason; the zone moves on at the item's normal end.
     */
    override fun mediaFailed(errorMessage: String, media: MediaItem?) {
        // A late report from an item that already left the screen must not fail the next one.
        val current = pendingContentTracker?.mediaItem ?: pendingAdPlay?.resolvedMedia
        if (media != null && current != null && media !== current && media.id != current.id) {
            Log.d(TAG, "media failure for ${media.id} ignored: ${current.id} is on screen now")
            return
        }
        Log.d(TAG, "media failed in zone: $errorMessage")
        pendingAdPlay?.let { play ->
            proofOfPlayRepository.recordFailedPlay(play, errorMessage = "playback_interrupted")
            pendingAdPlay = null
        }
        contentPopHeartbeatJob?.cancel()
        pendingContentTracker?.let { tracker ->
            contentProofOfPlayPublisher.reportFailedPlay(tracker, errorMessage)
            pendingContentTracker = null
        }
    }

    /**
     * `signage.stopThisItem()` from the web app on screen in this zone.
     *
     * The normal duration timer keeps running, so whichever comes first ends the item: this
     * request [delayMs] from now, or the item's own end (which cancels the request in
     * [playNextMedia]). The web app stays on screen until the next item replaces it, so there
     * is no blank frame in between.
     */
    override fun stopCurrentItem(delayMs: Long, stopParentCampaign: Boolean, partialPlayback: Boolean) {
        if (view == null || !::mParentCampaign.isInitialized) return
        val parentCampaign = mParentCampaign
        stopRequestJob?.cancel()
        stopRequestJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(delayMs)
            Log.i(
                TAG,
                "web app ended its item in zone ${parentCampaign.id} " +
                    "(campaign=$stopParentCampaign, partial=$partialPlayback)",
            )
            if (stopParentCampaign) {
                // The whole layout is about to be rebuilt; PoP is finalised when this zone
                // is destroyed, so only the status needs setting here.
                if (partialPlayback) pendingContentTracker?.partial = true
                requestCampaignStop()
                return@launch
            }
            durationJob?.cancel()
            contentPopHeartbeatJob?.cancel()
            if (partialPlayback) pendingContentTracker?.partial = true
            pendingAdPlay?.let { proofOfPlayRepository.recordCompletedPlay(it) }
            pendingAdPlay = null
            // The web app decided its item is done: completed, unless it asked for partial.
            finalizeContentPlay(if (partialPlayback) PlayRules.Ending.CUT else PlayRules.Ending.NATURAL)
            playNextMedia(parentCampaign)
        }
    }

    /** `signage.stopCurrentCampaign()`: always reported as a partial play. */
    override fun stopCurrentCampaign() {
        pendingContentTracker?.partial = true
        requestCampaignStop()
    }

    private fun requestCampaignStop() {
        val ctx = context ?: return
        LocalBroadcastManager.getInstance(ctx)
            .sendBroadcast(android.content.Intent(SignageJsBridge.ACTION_STOP_CAMPAIGN))
    }

    /**
     * Reports the current content play (if any) and forgets it. [ending] says whether the item
     * had its full time ([PlayRules.Ending.NATURAL]) or was taken off early
     * ([PlayRules.Ending.CUT]); [PlayRules] decides completed, partial or nothing.
     */
    private fun finalizeContentPlay(ending: PlayRules.Ending) {
        pendingContentTracker?.let { tracker ->
            pendingContentTracker = null
            contentProofOfPlayPublisher.reportEnded(tracker, ending)
            Log.d(TAG, "record media proof-of-play ${tracker.mediaItem.item_id} ($ending)")
        }
    }
}
