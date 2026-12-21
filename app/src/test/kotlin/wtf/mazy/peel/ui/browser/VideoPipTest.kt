package wtf.mazy.peel.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Test
import wtf.mazy.peel.media.VideoSize

class VideoPipTest {

    private val hd = VideoSize(1920, 1080)
    private val tall = VideoSize(1080, 1920)

    private data class Enter(
        val name: String,
        val allowed: Boolean = true,
        val fullscreen: Boolean = true,
        val playing: Boolean = true,
        val video: VideoSize?,
        val expected: VideoSize?,
    )

    @Test
    fun onlyAPlayingFullscreenVideoOfAnAllowedAppEnters() {
        listOf(
            Enter("playing fullscreen video", video = hd, expected = hd),
            Enter("not allowed", allowed = false, video = hd, expected = null),
            Enter("video in the page", fullscreen = false, video = hd, expected = null),
            Enter("paused", playing = false, video = hd, expected = null),
            Enter("size not known yet", video = null, expected = null),
        ).forEach {
            assertEquals(it.name, it.expected, pipVideo(it.allowed, it.fullscreen, it.playing, it.video))
        }
    }

    @Test
    fun anOpenWindowStaysWhileItShowsTheFullscreenVideoOfAnAllowedApp() {
        listOf(
            Triple("paused in the window", true to true, true),
            Triple("page left fullscreen", true to false, false),
            Triple("no longer allowed", false to true, false),
        ).forEach { (name, input, expected) ->
            assertEquals(name, expected, keepsPip(input.first, input.second))
        }
    }

    @Test
    fun ratioStaysWithinAndroidsLimits() {
        listOf(
            Triple("16:9", hd, hd),
            Triple("9:16", tall, tall),
            Triple("exactly 2.39:1", VideoSize(239, 100), VideoSize(239, 100)),
            Triple("exactly 1:2.39", VideoSize(100, 239), VideoSize(100, 239)),
            Triple("wider than 2.39:1", VideoSize(3000, 1000), VideoSize(239, 100)),
            Triple("taller than 1:2.39", VideoSize(1000, 3000), VideoSize(100, 239)),
            Triple("8K stays exact", VideoSize(7680, 4320), VideoSize(7680, 4320)),
        ).forEach { (name, input, expected) ->
            assertEquals(name, expected, input.pipRatio())
        }
    }

    @Test
    fun fullscreenVideoIsLetterboxedInItsView() {
        val portraitPhone = VideoSize(1080, 2424)
        val landscapePhone = VideoSize(2424, 1080)
        listOf(
            Triple("16:9 in portrait: full width", hd to portraitPhone, VideoSize(1080, 607)),
            Triple("16:9 in landscape: full height", hd to landscapePhone, VideoSize(1920, 1080)),
            Triple("9:16 in landscape: full height", tall to landscapePhone, VideoSize(607, 1080)),
            Triple("same shape: whole view", portraitPhone to portraitPhone, portraitPhone),
        ).forEach { (name, input, expected) ->
            assertEquals(name, expected, input.first.letterboxIn(input.second))
        }
    }

    @Test
    fun sizeNeedsBothSides() {
        listOf(
            Triple("both", 1920L to 1080L, hd),
            Triple("zero width", 0L to 1080L, null),
            Triple("zero height", 1920L to 0L, null),
            Triple("negative", -1920L to 1080L, null),
        ).forEach { (name, input, expected) ->
            assertEquals(name, expected, VideoSize.of(input.first, input.second))
        }
    }
}
