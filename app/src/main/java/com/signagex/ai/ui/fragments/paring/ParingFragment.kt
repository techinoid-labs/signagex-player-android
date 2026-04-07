package com.signagex.ai.ui.fragments.paring

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.signagex.ai.R

class ParingFragment : Fragment() {

    private lateinit var paringCodeView: TextView
    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View? {
        // Inflate the layout for this fragment
        val view = inflater.inflate(R.layout.paring_fragment, container, false)

        paringCodeView = view.findViewById(R.id.paring_code)
        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val message = arguments?.getString(ARG_MESSAGE)
        message?.let {
            paringCodeView.text = message.toCharArray().joinToString(" ")
        }
    }

    companion object {
        private const val ARG_MESSAGE = "message"
        const val TAG = "ParingFragment"

        fun newInstance(message: String): ParingFragment {
            val fragment = ParingFragment()
            val args = Bundle()
            args.putString(ARG_MESSAGE, message)
            fragment.arguments = args
            return fragment
        }
    }
}
