package com.signagex.ai.ui.fragments.text

import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.signagex.ai.R
import com.signagex.ai.ui.fragments.BaseFragment
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class TextFragment : BaseFragment() {

    private var textView: TextView? = null

    companion object {
        private const val TAG = "TextFragment"
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? {
        val view = inflater.inflate(R.layout.fragment_text, container, false)
        textView = view.findViewById(R.id.text_view_content)
        loadText()
        return view
    }

    private fun loadText() {
        media?.let { mediaData ->
            try {
                val settings = mediaData.settings ?: run {
                    Log.w(TAG, "Text media missing settings: ${mediaData.id}")
                    return@let
                }

                applyTextStyles(textView, settings)
                textView?.text = settings.text

            } catch (e: Exception) {
                Log.e(TAG, "Error loading text content: ${e.message}", e)
            }
        }
    }

    private fun applyTextStyles(
        textView: TextView?,
        settings: com.signagex.ai.domain.model.common.Settings,
    ) {
        textView?.apply {
            // Font size
            settings.fontFamily?.let { fontFamily ->
                try {
                    val typeface = android.graphics.Typeface.create(
                        fontFamily,
                        android.graphics.Typeface.NORMAL
                    )
                    setTypeface(typeface)
                } catch (e: Exception) {
                    Log.w(TAG, "Could not set font family: $fontFamily", e)
                }
            }

            // Text color
            settings.fontSize?.let {
                try {
                    val size = it.toFloat()
                    textSize = size
                } catch (e: Exception) {
                    Log.e(TAG, "applyTextStyles: ")
                }
            }
            settings.fill?.let { colorStr ->
                try {
                    val color = Color.parseColor(colorStr)
                    setTextColor(color)

                } catch (e: Exception) {
                    Log.w(TAG, "Could not parse color: $colorStr, using default", e)
                    setTextColor(Color.BLACK)
                }
            } ?: run {
                setTextColor(Color.BLACK)
            }

            // Make sure text is visible
            visibility = View.VISIBLE
        }
    }
}
