package wtf.mazy.peel.gecko

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.core.view.NestedScrollingChild
import androidx.core.view.NestedScrollingChildHelper
import androidx.core.view.ViewCompat
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.PanZoomController

class NestedGeckoView(
    context: Context,
    attrs: AttributeSet?,
) : GeckoView(context, attrs), NestedScrollingChild {

    private var lastY = 0
    private val scrollOffset = IntArray(2)
    private val scrollConsumed = IntArray(2)
    private val childHelper = NestedScrollingChildHelper(this)

    @Volatile
    private var allowOverscroll = false

    // Defaults to true so the first gesture of a page is not swallowed: SwipeRefreshLayout
    // decides at ACTION_DOWN, before the asynchronous APZ result can arrive, and a gesture
    // rejected there cannot be revived by a later value.
    @Volatile
    var canOverscrollTop = true
        private set

    init {
        isNestedScrollingEnabled = true
    }

    // Gecko can leave the part a closing keyboard uncovers undrawn until the page next moves
    // (bugzilla.mozilla.org/show_bug.cgi?id=2107364). A toolbar height that comes and goes makes it
    // draw, but only once the page has taken the new size. Nothing reports that, so a second one
    // covers a slow page. Scrolling by nothing draws too, but stops a scroll the page has started.
    private val startRedraw = Runnable {
        setDynamicToolbarMaxHeight(1)
        postDelayed(endRedraw, TOOLBAR_MS)
    }

    private val endRedraw = Runnable { setDynamicToolbarMaxHeight(0) }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cancelRedraws()
        if (w != oldw || oldh == 0 || h <= oldh) return
        postDelayed(startRedraw, REDRAW_MS)
        postDelayed(startRedraw, LATE_REDRAW_MS)
    }

    override fun onDetachedFromWindow() {
        cancelRedraws()
        super.onDetachedFromWindow()
    }

    private fun cancelRedraws() {
        removeCallbacks(startRedraw)
        removeCallbacks(endRedraw)
        setDynamicToolbarMaxHeight(0)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val event = MotionEvent.obtain(ev)
        val action = event.actionMasked
        val eventY = event.y.toInt()

        when (action) {
            MotionEvent.ACTION_MOVE -> {
                val allowScroll = !shouldPinOnScreen() && allowOverscroll
                var deltaY = lastY - eventY

                if (allowScroll && dispatchNestedPreScroll(
                        0,
                        deltaY,
                        scrollConsumed,
                        scrollOffset
                    )
                ) {
                    deltaY -= scrollConsumed[1]
                    event.offsetLocation(0f, -scrollOffset[1].toFloat())
                }

                lastY = eventY - scrollOffset[1]

                if (allowScroll && dispatchNestedScroll(
                        0,
                        scrollOffset[1],
                        0,
                        deltaY,
                        scrollOffset
                    )
                ) {
                    lastY -= scrollOffset[1]
                    event.offsetLocation(0f, scrollOffset[1].toFloat())
                }
            }

            MotionEvent.ACTION_DOWN -> {
                allowOverscroll = false
                parent?.requestDisallowInterceptTouchEvent(true)
                super.onTouchEventForDetailResult(event)
                    .accept { result ->
                        if (result == null) return@accept
                        if (!canOverscrollTop) return@accept
                        val handled = result.handledResult()
                        allowOverscroll =
                            handled == PanZoomController.INPUT_RESULT_HANDLED &&
                                    (result.overscrollDirections() and PanZoomController.OVERSCROLL_FLAG_VERTICAL) != 0

                        canOverscrollTop =
                            handled != PanZoomController.INPUT_RESULT_HANDLED_CONTENT &&
                                    (result.scrollableDirections() and PanZoomController.SCROLLABLE_FLAG_TOP) == 0 &&
                                    (result.overscrollDirections() and PanZoomController.OVERSCROLL_FLAG_VERTICAL) != 0
                        if (canOverscrollTop) {
                            parent?.requestDisallowInterceptTouchEvent(false)
                        }
                        startNestedScroll(ViewCompat.SCROLL_AXIS_VERTICAL)
                    }
                lastY = eventY
                event.recycle()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                stopNestedScroll()
                parent?.requestDisallowInterceptTouchEvent(false)
                canOverscrollTop = true
            }
        }

        val handled = super.onTouchEvent(event)
        event.recycle()
        return handled
    }

    override fun setNestedScrollingEnabled(enabled: Boolean) {
        childHelper.isNestedScrollingEnabled = enabled
    }

    override fun isNestedScrollingEnabled(): Boolean = childHelper.isNestedScrollingEnabled

    override fun startNestedScroll(axes: Int): Boolean = childHelper.startNestedScroll(axes)

    override fun stopNestedScroll() = childHelper.stopNestedScroll()

    override fun hasNestedScrollingParent(): Boolean = childHelper.hasNestedScrollingParent()

    override fun dispatchNestedScroll(
        dxConsumed: Int, dyConsumed: Int,
        dxUnconsumed: Int, dyUnconsumed: Int,
        offsetInWindow: IntArray?,
    ): Boolean = childHelper.dispatchNestedScroll(
        dxConsumed, dyConsumed, dxUnconsumed, dyUnconsumed, offsetInWindow
    )

    override fun dispatchNestedPreScroll(
        dx: Int, dy: Int,
        consumed: IntArray?, offsetInWindow: IntArray?,
    ): Boolean = childHelper.dispatchNestedPreScroll(dx, dy, consumed, offsetInWindow)

    override fun dispatchNestedFling(
        velocityX: Float, velocityY: Float, consumed: Boolean,
    ): Boolean = childHelper.dispatchNestedFling(velocityX, velocityY, consumed)

    override fun dispatchNestedPreFling(
        velocityX: Float, velocityY: Float,
    ): Boolean = childHelper.dispatchNestedPreFling(velocityX, velocityY)

    private companion object {
        const val REDRAW_MS = 300L
        const val LATE_REDRAW_MS = 1_000L
        const val TOOLBAR_MS = 50L
    }
}
