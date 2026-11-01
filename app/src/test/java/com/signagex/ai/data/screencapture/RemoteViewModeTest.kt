package com.signagex.ai.data.screencapture

import com.signagex.ai.data.mqtt.InputAction
import org.junit.Assert.*
import org.junit.Test

class RemoteViewModeTest {
    @Test fun `CMS commands map to supported actions`() {
        assertEquals(InputAction.HIGH_RES, InputAction.fromString("high_res"))
        assertEquals(InputAction.LOW_RES, InputAction.fromString("low_res"))
    }
    @Test fun `full HD gets distinct high and low frame sizes`() {
        assertEquals(1920 to 1080, RemoteViewMode.HIGH.dimensions(1920, 1080))
        assertEquals(640 to 360, RemoteViewMode.LOW.dimensions(1920, 1080))
        assertTrue(RemoteViewMode.HIGH.jpegQuality > RemoteViewMode.LOW.jpegQuality)
    }
    @Test fun `portrait keeps proportions and 4K is bounded`() {
        assertEquals(360 to 640, RemoteViewMode.LOW.dimensions(1080, 1920))
        assertEquals(1920 to 1080, RemoteViewMode.HIGH.dimensions(3840, 2160))
    }
    @Test fun `small images are not upscaled`() {
        assertEquals(320 to 180, RemoteViewMode.LOW.dimensions(320, 180))
        assertEquals(320 to 180, RemoteViewMode.HIGH.dimensions(320, 180))
    }
}
