package wtf.mazy.peel.util

import android.graphics.Color
import android.graphics.ColorSpace

/**
 * Colours as `<input type="color">` holds them: `#rrggbb`, or `color(display-p3 r g b)` when the
 * page asks for that colour space. Always opaque.
 */
object HtmlColor {

    private val HEX = Regex("#[0-9a-fA-F]{6}")
    private val DISPLAY_P3 = Regex("""color\(display-p3 (\S+) (\S+) (\S+)\)""")
    private const val OPAQUE = 0xFF shl 24
    private const val RGB = 0xFFFFFF

    fun parse(value: String?): Int? {
        val text = value?.trim() ?: return null
        if (HEX.matches(text)) return text.drop(1).toInt(16) or OPAQUE
        val (r, g, b) = DISPLAY_P3.matchEntire(text)?.destructured?.toList()
            ?.map { it.toFloatOrNull()?.coerceIn(0f, 1f) ?: return null } ?: return null
        return Color.valueOf(r, g, b, 1f, ColorSpace.get(ColorSpace.Named.DISPLAY_P3)).toArgb()
    }

    fun format(color: Int): String = "#" + (color and RGB).toString(16).padStart(6, '0')
}
