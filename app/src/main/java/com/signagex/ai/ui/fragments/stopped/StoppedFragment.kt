package com.signagex.ai.ui.fragments.stopped

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.signagex.ai.R
import com.signagex.ai.data.settings.BrandingLogo
import com.signagex.ai.domain.StopReason

/**
 * The screen shown when `POST player/connection` answers `action_stop_player`.
 *
 * This replaces the pairing screen for that case. The two are easy to confuse — both arrive as
 * `paired: false` — but they ask for opposite things from whoever walks up to the display: the
 * pairing screen asks them to pair, while a stop means pairing will be refused until an admin
 * fixes the licence or the account. Showing a code here is worse than showing nothing.
 */
class StoppedFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? = inflater.inflate(R.layout.fragment_stopped, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val rawReason = arguments?.getString(ARG_REASON)
        val reason = StopReason.from(rawReason)
        val playerCode = arguments?.getString(ARG_PLAYER_CODE).orEmpty()

        // Log the value off the wire, not the resolved enum: when the backend adds a reason
        // this build predates, the screen correctly falls back to the generic message and the
        // ONLY place the new value can be seen is here.
        Log.i(TAG, "player stopped — reason='$rawReason' resolved=$reason code=$playerCode")

        BrandingLogo.apply(view.findViewById(R.id.stoppedLogo))
        view.findViewById<TextView>(R.id.stoppedTitle).setText(reason.titleRes)
        view.findViewById<TextView>(R.id.stoppedMessage).setText(reason.messageRes)

        val codeView = view.findViewById<TextView>(R.id.stoppedPlayerCode)
        if (playerCode.isBlank()) {
            codeView.visibility = View.GONE
        } else {
            codeView.text = getString(R.string.stop_player_code, playerCode)
        }
    }

    companion object {
        private const val ARG_REASON = "reason"
        private const val ARG_PLAYER_CODE = "player_code"
        private const val TAG = "StoppedFragment"

        fun newInstance(reason: String?, playerCode: String?): StoppedFragment =
            StoppedFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_REASON, reason)
                    putString(ARG_PLAYER_CODE, playerCode)
                }
            }
    }
}
