package com.signagex.ai.ui.fragments.exoplayer

import androidx.media3.common.PlaybackException
import com.signagex.ai.utils.LogLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExoPlayerHelperTest {
    private val rendererMessage =
        "MediaCodecVideoRenderer error, index=0, format=Format(1, null, video/mp4, video/avc, " +
            "avc1.4D401F, 862991, und, [1280, 720, 25.0, ColorInfo(...)], [-1, -1]), format_supported=YES"

    @Test
    fun `the renderer error from the field reads plainly and is a warning, not an error`() {
        val r = ExoPlayerHelper.read(PlaybackException.ERROR_CODE_DECODING_FAILED, rendererMessage, false, null)
        assertEquals("the screen's video decoder stopped while playing it.", r.what)
        assertEquals(LogLevel.WARNING, r.level)
        assertTrue(r.decoderStopped)
        // Same as before: retried shortly, not skipped at once.
        assertFalse(r.skipNow)
    }

    @Test
    fun `details are short and drop the format dump`() {
        assertEquals(
            "Details: ERROR_CODE_DECODING_FAILED (MediaCodecVideoRenderer error, index=0).",
            ExoPlayerHelper.details("ERROR_CODE_DECODING_FAILED", rendererMessage),
        )
    }

    @Test
    fun `skip decisions are unchanged`() {
        val read = { code: Int, msg: String, init: Boolean, codec: Boolean? -> ExoPlayerHelper.read(code, msg, init, codec).skipNow }
        assertTrue(read(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, "", true, null))
        assertFalse(read(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, "", false, true))
        assertTrue(read(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, "", false, false))
        assertFalse(read(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, "", false, null))
        assertTrue(read(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, "", false, null))
        assertTrue(read(PlaybackException.ERROR_CODE_UNSPECIFIED, "x", false, false))
        assertFalse(read(PlaybackException.ERROR_CODE_UNSPECIFIED, "x", false, true))
        assertTrue(read(PlaybackException.ERROR_CODE_UNSPECIFIED, "format_supported=NO_EXCEEDS_CAPABILITIES", false, null))
        assertFalse(read(PlaybackException.ERROR_CODE_UNSPECIFIED, "something else", false, null))
    }

    @Test
    fun `a video too big for the screen says how to fix it`() {
        val r = ExoPlayerHelper.read(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, "", true, null)
        assertTrue(r.next.contains("1080p H.264"))
        assertEquals(LogLevel.ERROR, r.level)
    }
}
