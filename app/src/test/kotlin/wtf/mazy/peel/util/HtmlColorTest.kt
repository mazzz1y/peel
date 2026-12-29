package wtf.mazy.peel.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HtmlColorTest {

    @Test
    fun readsWhatItWrites() {
        listOf("#000000", "#ffffff", "#00000a", "#12ab9f").forEach {
            assertEquals(it, HtmlColor.format(HtmlColor.parse(it)!!))
        }
    }

    @Test
    fun writesLowerCaseWithoutTransparency() {
        assertEquals("#ff8800", HtmlColor.format(HtmlColor.parse("#FF8800")!!))
        assertEquals("#ff8800", HtmlColor.format(0x00FF8800))
    }

    @Test
    fun refusesOtherNotations() {
        listOf(null, "", "red", "#fff", "#12345", "#1234567", "#11223344", "#gg0000", "color(srgb 1 0 0)", "color(display-p3 1 0)", "color(display-p3 a b c)").forEach {
            assertNull(it, HtmlColor.parse(it))
        }
    }
}
