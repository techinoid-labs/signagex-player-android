package com.signagex.ai.ui.fragments.offhours

import android.os.Bundle
import android.text.format.DateFormat
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.load
import com.signagex.ai.R
import com.signagex.ai.data.settings.BrandingLogo
import com.signagex.ai.data.settings.OffHoursMedia
import com.signagex.ai.data.settings.WorkingHours
import com.signagex.ai.domain.OffHoursContent
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * What the screen shows outside its working schedule: black (also used for display-off), the
 * closed message with the custom logo and the next opening time, or one looping item.
 */
class OffHoursFragment : Fragment() {

    private var player: ExoPlayer? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_off_hours, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val args = requireArguments()
        val mode = WorkingHours.Mode.from(args.getString(ARG_MODE))
        Log.i(TAG, "off-hours screen: $mode")

        when (mode) {
            WorkingHours.Mode.MESSAGE -> showMessage(
                view,
                args.getString(ARG_MESSAGE).orEmpty(),
                args.getLong(ARG_OPENS_AT, 0L).takeIf { it > 0 },
            )
            WorkingHours.Mode.CONTENT -> showContent(
                view,
                OffHoursContent(
                    id = args.getString(ARG_CONTENT_ID),
                    kind = args.getString(ARG_CONTENT_KIND),
                    url = args.getString(ARG_CONTENT_URL),
                ),
            )
            // Black: nothing to inflate beyond the root's background.
            else -> Unit
        }
    }

    private fun showMessage(view: View, message: String, opensAt: Long?) {
        view.findViewById<View>(R.id.offHoursMessageGroup).visibility = View.VISIBLE
        BrandingLogo.apply(view.findViewById(R.id.offHoursLogo))
        view.findViewById<TextView>(R.id.offHoursMessage).text = message
        val opens = view.findViewById<TextView>(R.id.offHoursOpensAt)
        if (opensAt == null) opens.visibility = View.GONE else opens.text = describeOpening(opensAt)
    }

    /** "Opens today at 09:00", "Opens tomorrow at 09:00" or "Opens Monday at 09:00". */
    private fun describeOpening(at: Long): String {
        val time = DateFormat.getTimeFormat(requireContext()).format(at)
        val target = Calendar.getInstance().apply { timeInMillis = at }
        fun midnight(c: Calendar) = (c.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 12) // noon: immune to DST hour shifts
            set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val days = Math.round((midnight(target) - midnight(Calendar.getInstance())) / 86_400_000.0).toInt()
        return when (days) {
            0 -> getString(R.string.off_hours_opens_today, time)
            1 -> getString(R.string.off_hours_opens_tomorrow, time)
            else -> getString(R.string.off_hours_opens_on, DateFormat.format("EEEE", target).toString(), time)
        }
    }

    @OptIn(UnstableApi::class)
    private fun showContent(view: View, content: OffHoursContent) {
        viewLifecycleOwner.lifecycleScope.launch {
            val file = OffHoursMedia.localFile(requireContext(), content) ?: run {
                Log.w(TAG, "off-hours content unavailable — showing black")
                return@launch
            }
            if (OffHoursMedia.isVideo(content)) {
                val playerView = view.findViewById<PlayerView>(R.id.offHoursVideo)
                playerView.visibility = View.VISIBLE
                player = ExoPlayer.Builder(requireContext()).build().also { exo ->
                    playerView.player = exo
                    exo.repeatMode = Player.REPEAT_MODE_ONE
                    exo.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(file)))
                    exo.prepare()
                    exo.play()
                }
            } else {
                view.findViewById<ImageView>(R.id.offHoursImage).apply {
                    visibility = View.VISIBLE
                    load(file)
                }
            }
        }
    }

    override fun onDestroyView() {
        player?.release()
        player = null
        super.onDestroyView()
    }

    companion object {
        private const val TAG = "OffHoursFragment"
        private const val ARG_MODE = "mode"
        private const val ARG_MESSAGE = "message"
        private const val ARG_OPENS_AT = "opens_at"
        private const val ARG_CONTENT_ID = "content_id"
        private const val ARG_CONTENT_KIND = "content_kind"
        private const val ARG_CONTENT_URL = "content_url"

        fun newInstance(state: WorkingHours.State.Closed) = OffHoursFragment().apply {
            arguments = Bundle().apply {
                putString(ARG_MODE, state.mode.wire)
                putString(ARG_MESSAGE, state.message)
                putLong(ARG_OPENS_AT, state.opensAt ?: 0L)
                putString(ARG_CONTENT_ID, state.content?.id)
                putString(ARG_CONTENT_KIND, state.content?.kind)
                putString(ARG_CONTENT_URL, state.content?.url)
            }
        }
    }
}
