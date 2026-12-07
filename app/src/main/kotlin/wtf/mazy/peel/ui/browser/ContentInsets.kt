package wtf.mazy.peel.ui.browser

object ContentInsets {
    fun coversStatusBar(pageAsks: Boolean, allowed: Boolean, hasToolbar: Boolean): Boolean =
        pageAsks && allowed && !hasToolbar

    fun browserTop(pageCoversStatusBar: Boolean, fullscreen: Boolean, top: Int): Int =
        if (pageCoversStatusBar && !fullscreen) 0 else top
}
