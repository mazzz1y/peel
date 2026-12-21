package wtf.mazy.peel.ui.browser

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.util.Rational
import android.view.View
import wtf.mazy.peel.media.VideoSize

internal class VideoPipController(
    private val activity: Activity,
    private val allowed: () -> Boolean,
    private val fullscreen: () -> Boolean,
    private val videoView: () -> View?,
) {
    private val supported =
        activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    private var playing = false
    private var video: VideoSize? = null

    private val eligibleVideo: VideoSize?
        get() = pipVideo(supported && allowed(), fullscreen(), playing, video)

    // The hint must follow the video's place, which moves when fullscreen rotates the screen.
    val onLayout = View.OnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
        if (l != oldL || t != oldT || r != oldR || b != oldB) update()
    }

    fun onPlaying(value: Boolean) {
        playing = value
        update()
    }

    fun onFullscreenVideo(size: VideoSize?) {
        video = size
        update()
    }

    fun reset() {
        playing = false
        video = null
        update()
    }

    fun update() {
        if (!supported || activity.isFinishing || activity.isDestroyed) return
        if (activity.isInPictureInPictureMode) {
            if (!keepsPip(allowed(), fullscreen())) activity.moveTaskToBack(false)
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val params = params(eligibleVideo)
        guarded { activity.setPictureInPictureParams(params) }
    }

    fun onUserLeaveHint() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S || activity.isInPictureInPictureMode) return
        val video = eligibleVideo ?: return
        val params = params(video)
        guarded { activity.enterPictureInPictureMode(params) }
    }

    // Some devices narrow the allowed ratio below Android's 2.39:1, and entering can race the lifecycle.
    private inline fun guarded(call: () -> Unit) {
        try {
            call()
        } catch (_: IllegalArgumentException) {
        } catch (_: IllegalStateException) {
        }
    }

    private fun params(video: VideoSize?): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
        if (video != null) {
            val ratio = video.pipRatio()
            builder.setAspectRatio(Rational(ratio.width, ratio.height))
            builder.setSourceRectHint(sourceRect(video))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(video != null)
            builder.setSeamlessResizeEnabled(false)
        }
        return builder.build()
    }

    private fun sourceRect(video: VideoSize): Rect? {
        val bounds = Rect()
        if (videoView()?.getGlobalVisibleRect(bounds) != true) return null
        val shown = video.letterboxIn(VideoSize(bounds.width(), bounds.height()))
        val left = bounds.left + (bounds.width() - shown.width) / 2
        val top = bounds.top + (bounds.height() - shown.height) / 2
        return Rect(left, top, left + shown.width, top + shown.height)
    }
}
