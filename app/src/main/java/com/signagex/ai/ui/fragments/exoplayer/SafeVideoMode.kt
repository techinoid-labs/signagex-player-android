package com.signagex.ai.ui.fragments.exoplayer

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import com.signagex.ai.data.settings.PlayerConfig

/**
 * Settings → "Safe mode for video playback".
 *
 * Box vendors ship hardware decoders that flicker, freeze or paint green frames on some
 * encodes. In safe mode the software decoders are tried first (hardware stays as the
 * fallback for codecs only hardware can decode), and decoder fallback stays on in every mode.
 */
@OptIn(UnstableApi::class)
object SafeVideoMode {

    private val preferSoftware = MediaCodecSelector { mimeType, secure, tunneling ->
        MediaCodecUtil.getDecoderInfos(mimeType, secure, tunneling)
            .sortedBy { if (it.softwareOnly) 0 else 1 }
    }

    fun apply(factory: DefaultRenderersFactory): DefaultRenderersFactory {
        factory.setEnableDecoderFallback(true)
        if (PlayerConfig.safeVideoMode) factory.setMediaCodecSelector(preferSoftware)
        return factory
    }
}
