package wtf.mazy.peel.ui.controls

import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.core.view.doOnLayout
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import wtf.mazy.peel.R
import kotlin.math.abs

class BarControlsView(
    private val parent: FrameLayout,
    actions: List<ControlAction>,
) : ActionRowView(
    LayoutInflater.from(parent.context)
        .inflate(R.layout.view_bar_controls, parent, false) as ActionRowLayout,
) {

    private val marginPx =
        context.resources.getDimensionPixelSize(R.dimen.bar_controls_margin)
    private val bottomMarginPx =
        context.resources.getDimensionPixelSize(R.dimen.bar_controls_margin_bottom)
    private val scrollThresholdPx =
        context.resources.getDimensionPixelSize(R.dimen.bar_controls_scroll_threshold)
    private val edgeTriggerHeightPx =
        context.resources.getDimensionPixelSize(R.dimen.bar_controls_edge_trigger_height)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val autoHideRunnable = Runnable { animateTo(hidden = true) }
    private val parentLocation = IntArray(2)

    private var hostHidden = false
    private var shown = false
    private var tracking = false
    private var trackingStartY = 0f
    private var lastContentScrollY = 0
    private var insets = ControlsInsets()

    init {
        root.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            setMargins(marginPx, marginPx, marginPx, bottomMarginPx)
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        }
        root.background = root.background.mutate().apply { alpha = BACKGROUND_ALPHA }
        populate(actions)
        parent.addView(root)
        root.doOnLayout { it.translationY = hiddenOffset() }
    }

    override fun onInsets(insets: ControlsInsets) {
        this.insets = insets
        if (!insets.imeShown || destroyed || hostHidden || !(shown || tracking)) return
        tracking = false
        animateTo(hidden = true)
    }

    override fun remove() {
        if (destroyed) return
        destroyed = true
        tracking = false
        root.removeCallbacks(autoHideRunnable)
        root.animate().cancel()
        parent.removeView(root)
    }

    override fun setHidden(hidden: Boolean) {
        if (destroyed) return
        hostHidden = hidden
        tracking = false
        shown = false
        root.removeCallbacks(autoHideRunnable)
        root.animate().cancel()
        root.visibility = if (hidden) View.GONE else View.VISIBLE
        if (!hidden) root.translationY = hiddenOffset()
    }

    override fun onContentScrolled(scrollY: Int) {
        if (destroyed || hostHidden) return
        val delta = abs(scrollY - lastContentScrollY)
        lastContentScrollY = scrollY
        if (!shown || delta < scrollThresholdPx) return
        animateTo(hidden = true)
    }

    override fun onHostTouchEvent(event: MotionEvent): Boolean {
        if (destroyed || hostHidden) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (shown) restartAutoHide()
                tracking = !shown && isInTriggerZone(event)
                trackingStartY = event.y
            }

            MotionEvent.ACTION_MOVE -> {
                if (!tracking) {
                    if (shown && abs(event.y - trackingStartY) >= scrollThresholdPx) {
                        animateTo(hidden = true)
                    }
                    return false
                }
                val delta = event.y - trackingStartY
                if (abs(delta) <= touchSlop) return false
                if (isWrongDirection(delta)) {
                    abortDrag()
                    return false
                }
                root.removeCallbacks(autoHideRunnable)
                root.animate().cancel()
                root.translationY = (hiddenOffset() + delta).coerceIn(0f, hiddenOffset())
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!tracking) return false
                val delta = event.y - trackingStartY
                if (abs(delta) <= touchSlop || isWrongDirection(delta)) {
                    abortDrag()
                    return false
                }
                tracking = false
                animateTo(hidden = abs(delta) < commitDistance())
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> if (tracking) abortDrag()
        }
        return false
    }

    private fun animateTo(hidden: Boolean) {
        if (destroyed) return
        shown = !hidden
        root.removeCallbacks(autoHideRunnable)
        root.animate().cancel()
        root.animate()
            .translationY(if (hidden) hiddenOffset() else 0f)
            .setDuration(ANIM_DURATION_MS)
            .setInterpolator(FastOutSlowInInterpolator())
            .start()
        if (!hidden) restartAutoHide()
    }

    private fun restartAutoHide() {
        root.removeCallbacks(autoHideRunnable)
        root.postDelayed(autoHideRunnable, AUTO_HIDE_DELAY_MS)
    }

    private fun abortDrag() {
        tracking = false
        root.translationY = hiddenOffset()
    }

    private fun isWrongDirection(delta: Float): Boolean = delta > 0f

    /**
     * The bar is swiped up from the bottom edge of its parent. [root] is translated off-screen
     * while hidden, so its own bounds cannot describe the zone; anchor to the parent instead.
     * The host hands over window-space events, while the parent may sit inside system-bar
     * margins, so the point is first brought into the parent's own coordinates.
     * A swipe starting in the system's bottom gesture zone goes home, so the zone ends above it.
     */
    private fun isInTriggerZone(event: MotionEvent): Boolean {
        if (insets.imeShown || root.height == 0) return false
        parent.getLocationInWindow(parentLocation)
        val x = event.x - parentLocation[0]
        val y = event.y - parentLocation[1]
        val zoneBottom = parent.height - insets.homeGestureOverlap
        return y >= zoneBottom - edgeTriggerHeightPx &&
                y < zoneBottom &&
                x >= root.left &&
                x <= root.right
    }

    private fun hiddenOffset(): Float = (root.height + bottomMarginPx).toFloat()

    private fun commitDistance(): Float = root.height * COMMIT_FRACTION

    private companion object {
        const val ANIM_DURATION_MS = 180L
        const val AUTO_HIDE_DELAY_MS = 3_000L
        const val BACKGROUND_ALPHA = 217
        const val COMMIT_FRACTION = 0.5f
    }
}
