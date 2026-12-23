package wtf.mazy.peel.ui.dialog

import android.app.Activity
import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.core.content.pm.ShortcutManagerCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import wtf.mazy.peel.R
import wtf.mazy.peel.model.IconOwner
import wtf.mazy.peel.shortcut.ShortcutIconPrefs
import wtf.mazy.peel.shortcut.Shortcuts

object ShortcutDialog {

    fun show(
        owner: IconOwner,
        activity: Activity,
    ) {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(activity)) return
        val hasCustomIcon = owner.loadIcon() != null
        val saved = ShortcutIconPrefs(activity, owner.uuid).load()
        var preview: ImageView? = null
        var slider: Slider? = null
        var fillSwitch: MaterialSwitch?
        var fillRow: View? = null
        var circleOutline: View? = null
        var lastPreviewBitmap: Bitmap? = null
        var fillBackground = saved?.fillBackground ?: false
        var adaptiveIcon = saved?.adaptiveIcon ?: false
        val initialLogoSize = saved?.logoSizeDp ?: Shortcuts.LOGO_SIZE

        fun renderPreview(logoSizeDp: Int) {
            val raw = owner.loadIcon()
            val display = if (adaptiveIcon || raw == null) {
                Shortcuts.previewAdaptive(owner, logoSizeDp, fillBackground)
            } else {
                raw
            }
            preview?.setImageBitmap(display)
            lastPreviewBitmap?.takeIf { it !== display && !it.isRecycled }?.recycle()
            lastPreviewBitmap = display
        }

        fun currentLogoSize(): Int =
            if (hasCustomIcon) slider?.value?.toInt() ?: Shortcuts.LOGO_SIZE else Shortcuts.LOGO_SIZE

        fun applyAdaptiveVisibility() {
            val showCustomization = adaptiveIcon && hasCustomIcon
            slider?.visibility = if (showCustomization) View.VISIBLE else View.GONE
            fillRow?.visibility = if (showCustomization) View.VISIBLE else View.GONE
            circleOutline?.visibility = if (adaptiveIcon) View.VISIBLE else View.GONE
        }

        activity.showInputDialogRaw(
            InputDialogConfig(
                titleRes = R.string.create_shortcut,
                hintRes = R.string.name,
                prefill = owner.title,
                positiveRes = R.string.create,
                initialSelection = InitialSelection.CURSOR_AT_END,
                extraContent = { container ->
                    val extras = LayoutInflater.from(container.context)
                        .inflate(R.layout.dialog_shortcut_extras, container, false)
                            as ViewGroup
                    preview = extras.findViewById(R.id.preview)
                    slider = extras.findViewById(R.id.slider)
                    fillSwitch = extras.findViewById(R.id.switchFillBackground)
                    fillRow = extras.findViewById(R.id.fillBackgroundRow)
                    circleOutline = extras.findViewById(R.id.previewCircleOutline)
                    val adaptiveSwitch =
                        extras.findViewById<MaterialSwitch>(R.id.switchAdaptiveIcon)
                    val adaptiveRow = extras.findViewById<View>(R.id.adaptiveIconRow)
                    val previewContainer =
                        extras.findViewById<View>(R.id.previewContainer)

                    if (hasCustomIcon) {
                        slider?.let {
                            val clamped = initialLogoSize.toFloat()
                                .coerceIn(it.valueFrom, it.valueTo)
                            it.value = clamped
                            it.addOnChangeListener { _, value, _ ->
                                renderPreview(value.toInt())
                            }
                        }
                        fillSwitch?.isChecked = fillBackground
                        fillSwitch?.setOnCheckedChangeListener { _, isChecked ->
                            fillBackground = isChecked
                            renderPreview(currentLogoSize())
                        }
                        adaptiveSwitch.isChecked = adaptiveIcon
                        adaptiveSwitch.setOnCheckedChangeListener { _, isChecked ->
                            adaptiveIcon = isChecked
                            if (isChecked) {
                                fillBackground = false
                                fillSwitch?.isChecked = false
                                slider?.let {
                                    it.value = Shortcuts.LOGO_SIZE.toFloat()
                                        .coerceIn(it.valueFrom, it.valueTo)
                                }
                            }
                            applyAdaptiveVisibility()
                            renderPreview(currentLogoSize())
                        }
                        applyAdaptiveVisibility()
                    } else {
                        slider?.visibility = View.GONE
                        fillRow?.visibility = View.GONE
                        adaptiveRow.visibility = View.GONE
                    }
                    renderPreview(currentLogoSize())
                    extras.removeView(previewContainer)
                    container.addView(previewContainer, 0)
                    container.addView(extras)
                },
            ),
        ) { nameInput, _ ->
            Shortcuts.pin(
                owner = owner,
                activity = activity,
                name = nameInput.text.toString().trim(),
                logoSizeDp = currentLogoSize(),
                fillBackground = fillBackground,
                adaptiveIcon = adaptiveIcon,
            )
        }
    }
}
