package com.signagex.ai.ui.fragments.download

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The download manager takes only http(s) URLs. One empty URL in a payload threw there and
 * held the download screen at "0 of 1" for the whole screen, so such URLs are skipped.
 */
class DownloadUrlTest {
    @Test
    fun `only http and https URLs are handed to the download manager`() {
        assertTrue(DownloadHelper.isDownloadableUrl("https://cdn.example.com/a.png"))
        assertTrue(DownloadHelper.isDownloadableUrl("http://10.0.2.2:4569/zz-local/a.png"))
        assertFalse(DownloadHelper.isDownloadableUrl("HTTPS://CDN.EXAMPLE.COM/A.PNG"))
        assertFalse(DownloadHelper.isDownloadableUrl("  https://cdn.example.com/a.png"))

        assertFalse(DownloadHelper.isDownloadableUrl(null))
        assertFalse(DownloadHelper.isDownloadableUrl(""))
        assertFalse(DownloadHelper.isDownloadableUrl("   "))
        assertFalse(DownloadHelper.isDownloadableUrl("<svg xmlns='http://www.w3.org/2000/svg'></svg>"))
        assertFalse(DownloadHelper.isDownloadableUrl("data:image/png;base64,AAAA"))
        assertFalse(DownloadHelper.isDownloadableUrl("file:///sdcard/a.png"))
    }
}
