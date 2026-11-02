package com.signagex.ai.ui.fragments.connection

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.signagex.ai.R
import com.signagex.ai.data.settings.BrandingLogo
import com.signagex.ai.ui.fragments.nocontent.NoContentFragment

class ConnectingFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        // Inflate the layout for this fragment
        return inflater.inflate(R.layout.fragment_content, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val message = arguments?.getString(ARG_MESSAGE)
        Log.d(TAG, "connection fragment : $message")
        BrandingLogo.apply(view.findViewById(R.id.imageView2))

    }

    companion object {
        private const val ARG_MESSAGE = "message"
        private const val TAG = "ConnectingFragment"

        fun newInstance(message: String): ConnectingFragment {
            val fragment = ConnectingFragment()
            val args = Bundle()
            args.putString(ARG_MESSAGE, message)
            fragment.arguments = args
            return fragment
        }
    }
}
