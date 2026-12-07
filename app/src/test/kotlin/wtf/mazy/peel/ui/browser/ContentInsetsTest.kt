package wtf.mazy.peel.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class ContentInsetsTest {

    private data class Cover(
        val name: String,
        val pageAsks: Boolean,
        val allowed: Boolean,
        val hasToolbar: Boolean,
        val expected: Boolean,
    )

    @Test
    fun statusBarIsCoveredOnlyWhenPageAsksAndNothingForbids() {
        listOf(
            Cover("cover page, allowed", pageAsks = true, allowed = true, hasToolbar = false, expected = true),
            Cover("plain page", pageAsks = false, allowed = true, hasToolbar = false, expected = false),
            Cover("setting off", pageAsks = true, allowed = false, hasToolbar = false, expected = false),
            Cover("window with a toolbar", pageAsks = true, allowed = true, hasToolbar = true, expected = false),
        ).forEach {
            assertEquals(it.name, it.expected, ContentInsets.coversStatusBar(it.pageAsks, it.allowed, it.hasToolbar))
        }
    }

    private data class Case(
        val name: String,
        val covers: Boolean,
        val fullscreen: Boolean,
        val top: Int,
        val expected: Int,
    )

    @Test
    fun topMarginFollowsTheShownPage() {
        listOf(
            Case("plain page keeps the bar's space", covers = false, fullscreen = false, top = 142, expected = 142),
            Case("cover page draws under the bar", covers = true, fullscreen = false, top = 142, expected = 0),
            Case("fullscreen keeps its own inset", covers = true, fullscreen = true, top = 0, expected = 0),
            Case("fullscreen cutout stays clear", covers = true, fullscreen = true, top = 88, expected = 88),
            Case("plain page in fullscreen", covers = false, fullscreen = true, top = 0, expected = 0),
        ).forEach {
            assertEquals(it.name, it.expected, ContentInsets.browserTop(it.covers, it.fullscreen, it.top))
        }
    }
}
