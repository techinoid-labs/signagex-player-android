package com.signagex.ai.data.screencapture

import kotlin.math.roundToInt

enum class RemoteViewMode(val maxEdge: Int, val jpegQuality: Int) {
    LOW(640, 45), HIGH(1920, 80);

    fun dimensions(width: Int, height: Int): Pair<Int, Int> {
        require(width > 0 && height > 0)
        val scale = minOf(1.0, maxEdge.toDouble() / maxOf(width, height))
        return maxOf(1, (width * scale).roundToInt()) to maxOf(1, (height * scale).roundToInt())
    }
}
