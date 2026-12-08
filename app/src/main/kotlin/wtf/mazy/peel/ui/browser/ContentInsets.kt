package wtf.mazy.peel.ui.browser

object ContentInsets {
    fun fillsScreen(pageAsks: Boolean, allowed: Boolean): Boolean = pageAsks && allowed

    fun fillsBottom(fillsScreen: Boolean, panelShown: Boolean): Boolean =
        fillsScreen && !panelShown

    fun browserTop(pageFills: Boolean, fullscreen: Boolean, top: Int): Int =
        if (pageFills && !fullscreen) 0 else top

    /** A cover page reaches a side cutout; a navigation bar on that side keeps its place, as at the bottom. */
    fun browserSide(pageFills: Boolean, fullscreen: Boolean, side: Int, navigationSide: Int): Int =
        if (pageFills && !fullscreen) navigationSide else side

    /** Room a docked control spanning the page's width keeps clear of a cutout the page reaches under. */
    fun sideClearance(side: Int, pageSide: Int): Int = (side - pageSide).coerceAtLeast(0)

    fun browserBottom(pageFillsBottom: Boolean, fullscreen: Boolean, systemBottom: Int, ime: Int, panel: Int): Int =
        if (pageFillsBottom && !fullscreen) ime else systemBottom + panel

    /** The part of a bottom inset (keyboard, gesture zone) that reaches into the controls layer. */
    fun overLayer(bottom: Int, layerBottom: Int): Int = (bottom - layerBottom).coerceAtLeast(0)

    /** How far the loader rises so a shown navigation bar or keyboard the page reaches under doesn't hide it. */
    fun loaderLift(systemBottom: Int, browserBottom: Int): Int =
        (systemBottom - browserBottom).coerceAtLeast(0)
}
