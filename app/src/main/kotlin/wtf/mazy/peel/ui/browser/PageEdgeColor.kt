package wtf.mazy.peel.ui.browser

import android.graphics.Color

object PageEdgeColor {
    // theme-color is meant for a filled bar; under a transparent one only the page's pixels count
    fun underStatusBar(topCandidates: List<Int>): Int =
        topCandidates.firstOrNull { it ushr 24 == 0xFF } ?: Color.WHITE
}
