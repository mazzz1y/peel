package wtf.mazy.peel.ui.browser

import wtf.mazy.peel.media.VideoSize

// Android rejects a picture-in-picture ratio beyond 2.39:1 either way.
private val WIDEST = VideoSize(239, 100)
private val TALLEST = VideoSize(100, 239)

internal fun VideoSize.pipRatio(): VideoSize = when {
    isWiderThan(WIDEST) -> WIDEST
    TALLEST.isWiderThan(this) -> TALLEST
    else -> this
}

internal fun VideoSize.letterboxIn(view: VideoSize): VideoSize =
    if (isWiderThan(view)) {
        VideoSize(view.width, (view.width.toLong() * height / width).toInt())
    } else {
        VideoSize((view.height.toLong() * width / height).toInt(), view.height)
    }

/** Entering needs a playing video; a window already open stays while the video is only paused. */
internal fun pipVideo(allowed: Boolean, fullscreen: Boolean, playing: Boolean, video: VideoSize?): VideoSize? =
    video.takeIf { allowed && fullscreen && playing }

internal fun keepsPip(allowed: Boolean, fullscreen: Boolean): Boolean = allowed && fullscreen
