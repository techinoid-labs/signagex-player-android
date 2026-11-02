package com.signagex.ai.ui.fragments.nocontent

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.signagex.ai.R
import com.signagex.ai.data.settings.BrandingLogo
import com.signagex.ai.data.settings.PlayerConfig

class NoContentFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        // Inflate the layout for this fragment
        return inflater.inflate(R.layout.fragment_no_content, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val message = arguments?.getString(ARG_MESSAGE)
        Log.d(TAG, "no-content fragment : $message")

        BrandingLogo.apply(view.findViewById(R.id.imageView2))
        // Settings → "Hide helpful messages": the logo alone, no "No Scheduled Content" text.
        val hide = PlayerConfig.hideHelpfulMessages
        listOf(R.id.textView, R.id.textView2).forEach {
            view.findViewById<View>(it).visibility = if (hide) View.GONE else View.VISIBLE
        }

    }

    companion object {
        private const val ARG_MESSAGE = "message"
        private const val TAG = "NoContentFragment"

        fun newInstance(message: String): NoContentFragment {
            val fragment = NoContentFragment()
            val args = Bundle()
            args.putString(ARG_MESSAGE, message)
            fragment.arguments = args
            return fragment
        }
    }
}
