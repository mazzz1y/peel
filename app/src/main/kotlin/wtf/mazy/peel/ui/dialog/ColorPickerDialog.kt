package wtf.mazy.peel.ui.dialog

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.widget.LinearLayout
import androidx.annotation.ColorInt
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import wtf.mazy.peel.R
import wtf.mazy.peel.databinding.DialogColorPickerBinding
import wtf.mazy.peel.util.HtmlColor
import wtf.mazy.peel.util.dismissOnDestroyOf
import kotlin.math.roundToInt

fun Activity.showColorPickerDialog(
    title: CharSequence?,
    @ColorInt initial: Int,
    suggested: List<Int>,
    onResult: (Int) -> Unit,
    onCancel: () -> Unit,
): AlertDialog {
    val binding = DialogColorPickerBinding.inflate(layoutInflater)
    val picker = ColorPicker(binding, initial, suggested)
    val dialog = MaterialAlertDialogBuilder(this)
        .setTitle(title)
        .setView(binding.root)
        .setPositiveButton(android.R.string.ok) { _, _ -> onResult(picker.color) }
        .setNegativeButton(android.R.string.cancel) { dialog, _ -> dialog.cancel() }
        .setOnCancelListener { onCancel() }
        .create()
    dialog.dismissOnDestroyOf(this)
    dialog.show()
    return dialog
}

private class ColorPicker(
    private val binding: DialogColorPickerBinding,
    @ColorInt initial: Int,
    suggested: List<Int>,
) {
    // Kept next to the parts: they do not always convert back to the very same colour.
    var color = initial
        private set

    // Hue, saturation and brightness. Grey has no hue and black no saturation, so the colour alone
    // would lose what the other sliders are set to.
    private val parts = FloatArray(3)

    private val resources = binding.root.resources
    private val previewShape = shape(resources.getDimension(R.dimen.color_preview_corner))
    private val tracks = listOf(binding.hue, binding.saturation, binding.brightness).associateWith {
        shape(it.trackHeight / 2f).apply { orientation = GradientDrawable.Orientation.LEFT_RIGHT }
    }

    init {
        binding.preview.background = previewShape
        tracks.forEach { (slider, track) ->
            slider.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
                val side = slider.trackSidePadding
                val vertical = (bottom - top - slider.trackHeight) / 2
                // Not an InsetDrawable: a view takes its insets as padding, and the slider grows.
                slider.background = LayerDrawable(arrayOf(track)).apply {
                    setLayerInset(0, side, vertical, side, vertical)
                }
            }
        }
        binding.hue.onMoved { parts[0] = it }
        binding.saturation.onMoved { parts[1] = it / PERCENT }
        binding.brightness.onMoved { parts[2] = it / PERCENT }
        suggested.forEach(::addSuggestion)
        binding.suggestions.isVisible = suggested.isNotEmpty()
        select(initial)
    }

    private fun Slider.onMoved(apply: (Float) -> Unit) = addOnChangeListener { _, value, fromUser ->
        if (!fromUser) return@addOnChangeListener
        apply(value)
        color = Color.HSVToColor(parts)
        render()
    }

    private fun select(@ColorInt selected: Int) {
        color = selected
        Color.colorToHSV(selected, parts)
        binding.hue.value = parts[0].roundToInt().toFloat()
        binding.saturation.value = (parts[1] * PERCENT).roundToInt().toFloat()
        binding.brightness.value = (parts[2] * PERCENT).roundToInt().toFloat()
        render()
    }

    private fun render() {
        previewShape.setColor(color)
        binding.preview.text = HtmlColor.format(color)
        binding.preview.setTextColor(
            if (ColorUtils.calculateLuminance(color) > LIGHT_LUMINANCE) Color.BLACK else Color.WHITE
        )
        val (hue, saturation, brightness) = parts
        tracks.getValue(binding.hue).colors = HUES
        tracks.getValue(binding.saturation).colors =
            intArrayOf(hsv(hue, 0f, brightness), hsv(hue, 1f, brightness))
        tracks.getValue(binding.brightness).colors =
            intArrayOf(Color.BLACK, hsv(hue, saturation, 1f))
    }

    private fun addSuggestion(@ColorInt suggestion: Int) {
        val size = resources.getDimensionPixelSize(R.dimen.color_suggestion_size)
        val inset = resources.getDimensionPixelSize(R.dimen.color_suggestion_inset)
        val swatch = View(binding.root.context).apply {
            background = InsetDrawable(shape(size / 2f).apply { setColor(suggestion) }, inset)
            contentDescription = HtmlColor.format(suggestion)
            setOnClickListener { select(suggestion) }
        }
        binding.suggestionRow.addView(swatch, LinearLayout.LayoutParams(size, size))
    }

    // Outlined, or white on a light dialog could not be told from the dialog.
    private fun shape(radius: Float) = GradientDrawable().apply {
        cornerRadius = radius
        setStroke(
            resources.getDimensionPixelSize(R.dimen.divider_height),
            MaterialColors.getColor(binding.root, MaterialR.attr.colorOutlineVariant),
        )
    }

    private companion object {
        const val PERCENT = 100f

        // Black and white text contrast equally with a background of this luminance.
        const val LIGHT_LUMINANCE = 0.179

        val HUES = IntArray(7) { hsv(it * 60f, 1f, 1f) }

        fun hsv(hue: Float, saturation: Float, value: Float): Int =
            Color.HSVToColor(floatArrayOf(hue, saturation, value))
    }
}
