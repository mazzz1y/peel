package wtf.mazy.peel.util

import android.view.View
import android.view.ViewGroup

/** Sets the given margins, keeping the others, and relayouts only when one of them changes. */
fun View.setMarginsIfChanged(
    left: Int? = null,
    top: Int? = null,
    right: Int? = null,
    bottom: Int? = null,
) {
    val lp = layoutParams as ViewGroup.MarginLayoutParams
    val l = left ?: lp.leftMargin
    val t = top ?: lp.topMargin
    val r = right ?: lp.rightMargin
    val b = bottom ?: lp.bottomMargin
    if (lp.leftMargin == l && lp.topMargin == t && lp.rightMargin == r && lp.bottomMargin == b) return
    lp.setMargins(l, t, r, b)
    layoutParams = lp
}
