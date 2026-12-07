package wtf.mazy.peel.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class PageEdgeColorTest {

    private data class Case(val name: String, val candidates: List<Int>, val expected: Int)

    @Test
    fun colourUnderTheStatusBarComesFromThePageOnly() {
        val white = 0xFFFFFFFF.toInt()
        val dark = 0xFF121212.toInt()
        val red = 0xFFCC0000.toInt()
        val halfRed = 0x80CC0000.toInt()
        listOf(
            Case("page paints nothing: white canvas", emptyList(), white),
            Case("opaque header", listOf(red), red),
            Case("translucent header is skipped", listOf(halfRed, dark), dark),
            Case("only translucent: white canvas", listOf(halfRed), white),
        ).forEach {
            assertEquals(it.name, it.expected, PageEdgeColor.underStatusBar(it.candidates))
        }
    }
}
