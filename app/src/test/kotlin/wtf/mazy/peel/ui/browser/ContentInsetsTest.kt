package wtf.mazy.peel.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class ContentInsetsTest {

    private data class Cover(
        val name: String,
        val pageAsks: Boolean,
        val allowed: Boolean,
        val expected: Boolean,
    )

    @Test
    fun pageFillsOnlyWhenItAsksAndNothingForbids() {
        listOf(
            Cover("cover page, allowed", pageAsks = true, allowed = true, expected = true),
            Cover("plain page", pageAsks = false, allowed = true, expected = false),
            Cover("setting off", pageAsks = true, allowed = false, expected = false),
        ).forEach {
            assertEquals(it.name, it.expected, ContentInsets.fillsScreen(it.pageAsks, it.allowed))
        }
    }

    @Test
    fun bottomIsFilledOnlyWithoutThePanel() {
        listOf(
            Triple("cover page, floating or bar", true to false, true),
            Triple("cover page, panel docked", true to true, false),
            Triple("plain page", false to false, false),
        ).forEach { (name, input, expected) ->
            assertEquals(name, expected, ContentInsets.fillsBottom(input.first, input.second))
        }
    }

    private data class Side(
        val name: String,
        val fills: Boolean,
        val fullscreen: Boolean,
        val side: Int,
        val navigationSide: Int,
        val expected: Int,
    )

    @Test
    fun sideMarginsReachTheCutoutButNotASideNavigationBar() {
        listOf(
            Side("plain page keeps clear of the cutout", fills = false, fullscreen = false, side = 142, navigationSide = 0, expected = 142),
            Side("cover page reaches the cutout", fills = true, fullscreen = false, side = 142, navigationSide = 0, expected = 0),
            Side("cover page keeps a side navigation bar", fills = true, fullscreen = false, side = 126, navigationSide = 126, expected = 126),
            Side("fullscreen keeps its own side inset", fills = true, fullscreen = true, side = 142, navigationSide = 0, expected = 142),
        ).forEach {
            assertEquals(it.name, it.expected, ContentInsets.browserSide(it.fills, it.fullscreen, it.side, it.navigationSide))
        }
    }

    @Test
    fun dockedControlsKeepClearOfACutoutThePageReaches() {
        listOf(
            Triple("plain page: margin already clears it", 142 to 142, 0),
            Triple("cover page reaches the cutout", 142 to 0, 142),
            Triple("cover page beside a side navigation bar", 126 to 126, 0),
            Triple("no cutout", 0 to 0, 0),
        ).forEach { (name, input, expected) ->
            assertEquals(name, expected, ContentInsets.sideClearance(input.first, input.second))
        }
    }

    @Test
    fun bottomInsetsReachIntoTheControlsOnlyAboveTheNavigationBar() {
        listOf(
            Triple("keyboard closed", 0 to 63, 0),
            Triple("keyboard open", 883 to 63, 820),
            Triple("keyboard shorter than the bar's place", 40 to 63, 0),
            Triple("gesture zone within the bar's place", 63 to 63, 0),
            Triple("gesture zone taller than the bar", 84 to 63, 21),
            Triple("3-button bar, no gesture zone", 0 to 126, 0),
        ).forEach { (name, input, expected) ->
            assertEquals(name, expected, ContentInsets.overLayer(input.first, input.second))
        }
    }

    private data class Bottom(
        val name: String,
        val fills: Boolean,
        val fullscreen: Boolean = false,
        val systemBottom: Int,
        val ime: Int = 0,
        val panel: Int = 0,
        val expected: Int,
        val lift: Int = 0,
    )

    @Test
    fun bottomMarginAndLoaderLiftFollowTheShownPage() {
        listOf(
            Bottom("plain page", fills = false, systemBottom = 63, expected = 63),
            Bottom("plain page, panel", fills = false, systemBottom = 63, panel = 150, expected = 213),
            Bottom("plain page, keyboard", fills = false, systemBottom = 900, ime = 900, expected = 900),
            Bottom("fullscreen", fills = false, fullscreen = true, systemBottom = 0, expected = 0),
            Bottom("cover page", fills = true, systemBottom = 63, expected = 0, lift = 63),
            Bottom("cover page, keyboard", fills = true, systemBottom = 900, ime = 900, expected = 900),
            Bottom("cover page in fullscreen", fills = true, fullscreen = true, systemBottom = 0, expected = 0),
        ).forEach {
            val bottom = ContentInsets.browserBottom(it.fills, it.fullscreen, it.systemBottom, it.ime, it.panel)
            assertEquals(it.name, it.expected, bottom)
            assertEquals(it.name + " lift", it.lift, ContentInsets.loaderLift(it.systemBottom, bottom))
        }
    }

    private data class Case(
        val name: String,
        val fills: Boolean,
        val fullscreen: Boolean,
        val top: Int,
        val expected: Int,
    )

    @Test
    fun topMarginFollowsTheShownPage() {
        listOf(
            Case("plain page keeps the bar's space", fills = false, fullscreen = false, top = 142, expected = 142),
            Case("cover page draws under the bar", fills = true, fullscreen = false, top = 142, expected = 0),
            Case("fullscreen keeps its own inset", fills = true, fullscreen = true, top = 0, expected = 0),
            Case("fullscreen cutout stays clear", fills = true, fullscreen = true, top = 88, expected = 88),
            Case("plain page in fullscreen", fills = false, fullscreen = true, top = 0, expected = 0),
        ).forEach {
            assertEquals(it.name, it.expected, ContentInsets.browserTop(it.fills, it.fullscreen, it.top))
        }
    }
}
