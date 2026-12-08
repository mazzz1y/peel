package wtf.mazy.peel.ui.browser

import android.view.View
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import wtf.mazy.peel.R
import wtf.mazy.peel.ui.controls.ControlsInsets
import wtf.mazy.peel.util.setMarginsIfChanged

/**
 * Lays out the web app window without a toolbar from the window insets: the page, Peel's controls
 * layer, the TV cursor layer, the loader and the system bar scrims, and hands the controls what
 * still reaches into their layer.
 */
class BrowserLayoutController(
    private val root: View,
    private val systemBars: SystemBarController,
    private val isFullscreen: () -> Boolean,
    private val panelHeight: () -> Int,
    private val onPageTopInset: (Int) -> Unit,
    private val onControlsInsets: (ControlsInsets) -> Unit,
) {
    private val page: View = root.findViewById(R.id.browserContent)
    private val loader: View = root.findViewById(R.id.progressBar)
    val statusBarScrim: View = root.findViewById(R.id.statusBarScrim)
    val navigationBarScrim: View = root.findViewById(R.id.navigationBarScrim)
    val controlsLayer: FrameLayout = root.findViewById(R.id.controlsLayer)
    val cursorLayer: FrameLayout = root.findViewById(R.id.cursorLayer)
    val panelContainer: FrameLayout = root.findViewById(R.id.panelControls)
    val dim: View = root.findViewById(R.id.pageDim)

    var controlsInsets = ControlsInsets()
        private set

    init {
        panelContainer.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) requestUpdate()
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            apply(insets)
            WindowInsetsCompat.CONSUMED
        }
    }

    /** The page fills under the bars it covers; [SystemBarController] keeps which ones. */
    fun setPageFill(fillsScreen: Boolean, fillsBottom: Boolean) {
        if (systemBars.setBarsCovered(fillsScreen, fillsBottom)) requestUpdate()
    }

    fun requestUpdate() {
        root.post(root::requestApplyInsets)
    }

    private fun apply(insets: WindowInsetsCompat) {
        val fullscreen = isFullscreen()
        val pageFillsScreen = systemBars.statusBarCovered
        val pageFillsBottom = systemBars.navigationBarCovered
        val sys = insets.getInsets(BARS)
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
        statusBarScrim.setHeightIfChanged(sys.top)
        navigationBarScrim.setHeightIfChanged(sys.bottom)
        // the cutout inset survives a system-bar hide, so it has to be dropped explicitly
        val content = if (fullscreen) insets.getInsets(WindowInsetsCompat.Type.systemBars()) else sys
        val top = ContentInsets.browserTop(pageFillsScreen, fullscreen, content.top)
        onPageTopInset(content.top - top)
        val systemBottom = maxOf(content.bottom, ime)
        val navigation = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
        val left = ContentInsets.browserSide(pageFillsScreen, fullscreen, content.left, navigation.left)
        val right = ContentInsets.browserSide(pageFillsScreen, fullscreen, content.right, navigation.right)
        val bottom = ContentInsets.browserBottom(pageFillsBottom, fullscreen, systemBottom, ime, panelHeight())
        // margins, not padding: padding would paint browserContent's own background into the inset
        page.setMarginsIfChanged(left, top, right, bottom)
        // the D-pad cursor reaches every point of the page, above Peel's controls
        cursorLayer.setMarginsIfChanged(left, top, right, bottom)
        loader.setMarginsIfChanged(bottom = ContentInsets.loaderLift(systemBottom, bottom))
        // the bars' place, not their visibility: controls keep their spot when fullscreen hides the bars
        val reserved = insets.getInsetsIgnoringVisibility(BARS)
        controlsLayer.setMarginsIfChanged(reserved.left, reserved.top, reserved.right, reserved.bottom)
        val gestures = insets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures()).bottom
        val next = ControlsInsets(
            keyboardOverlap = ContentInsets.overLayer(ime, reserved.bottom),
            imeShown = ime > 0,
            homeGestureOverlap = ContentInsets.overLayer(gestures, reserved.bottom),
            dock = Insets.of(left, 0, right, systemBottom),
            dockPadding = Insets.of(
                ContentInsets.sideClearance(content.left, left), 0,
                ContentInsets.sideClearance(content.right, right), 0,
            ),
        )
        if (next == controlsInsets) return
        controlsInsets = next
        onControlsInsets(next)
    }

    private fun View.setHeightIfChanged(height: Int) {
        if (layoutParams.height == height) return
        layoutParams.height = height
        requestLayout()
    }

    private companion object {
        val BARS = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
    }
}
