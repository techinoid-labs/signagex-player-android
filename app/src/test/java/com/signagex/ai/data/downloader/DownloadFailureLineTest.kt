package com.signagex.ai.data.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** C5: the failed-download line names the file and says what happens next. */
class DownloadFailureLineTest {

    @Test
    fun `the readable name is the last URL segment, decoded, without uuid prefixes`() {
        assertEquals(
            "Summer menu.mp4",
            DownloadFailureLine.readableName(
                "https://cdn.example.com/media/3f2b1c4d-1111-2222-3333-444455556666-Summer%20menu.mp4?X-Amz-Signature=abc",
            ),
        )
        assertEquals(
            "a+b.png",
            DownloadFailureLine.readableName(
                "https://cdn.example.com/3f2b1c4d-1111-2222-3333-444455556666_0a1b2c3d-1111-2222-3333-444455556666-a+b.png",
            ),
        )
        assertEquals("logo.png", DownloadFailureLine.readableName("https://cdn.example.com/logo.png"))
        assertNull(DownloadFailureLine.readableName("https://cdn.example.com/3f2b1c4d-1111-2222-3333-444455556666"))
    }

    @Test
    fun `the campaign line names the file and what happens next`() {
        assertEquals(
            "A file could not be downloaded: \"logo.png\". The screen cannot play it meanwhile and " +
                "tries the download again at the next update.",
            DownloadFailureLine.campaign("https://cdn.example.com/logo.png"),
        )
        assertEquals(
            "A file could not be downloaded: a media file. The screen cannot play it meanwhile and " +
                "tries the download again at the next update.",
            DownloadFailureLine.campaign("https://cdn.example.com/3f2b1c4d-1111-2222-3333-444455556666"),
        )
    }
}
