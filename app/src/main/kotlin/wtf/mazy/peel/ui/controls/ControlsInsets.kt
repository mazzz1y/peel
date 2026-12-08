package wtf.mazy.peel.ui.controls

import androidx.core.graphics.Insets

/**
 * What Peel's controls need to know about the window, in the controls layer's coordinates.
 * The layer already keeps clear of the system bars and cutout; these are what still reaches into it.
 */
data class ControlsInsets(
    val keyboardOverlap: Int = 0,
    val imeShown: Boolean = false,
    val homeGestureOverlap: Int = 0,
    /** Margins of the docked Panel's container: the page's sides and the bars or keyboard below. */
    val dock: Insets = Insets.NONE,
    /** Extra side padding that keeps the docked Panel's buttons clear of a cutout its background covers. */
    val dockPadding: Insets = Insets.NONE,
)
