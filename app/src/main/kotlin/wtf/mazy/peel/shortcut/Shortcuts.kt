package wtf.mazy.peel.shortcut

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.scale
import androidx.core.net.toUri
import wtf.mazy.peel.R
import wtf.mazy.peel.model.IconOwner
import wtf.mazy.peel.model.WebApp
import wtf.mazy.peel.model.WebAppGroup
import wtf.mazy.peel.util.ActivityRoutes
import wtf.mazy.peel.util.App
import wtf.mazy.peel.util.Const
import wtf.mazy.peel.util.LetterIconGenerator
import wtf.mazy.peel.util.identifyWebApp
import wtf.mazy.peel.util.toast
import kotlin.math.min

object Shortcuts {
    private const val ADAPTIVE_ICON_SIZE = 108
    const val LOGO_SIZE = 48
    private const val ADAPTIVE_SAFE_ZONE = 72

    fun updatePinnedShortcut(owner: IconOwner, context: Context) {
        val scManager = context.getSystemService(ShortcutManager::class.java)
        if (scManager.pinnedShortcuts.none { it.id == owner.uuid }) return

        val saved = ShortcutIconPrefs(context, owner.uuid).load()
        val logoSizeDp = saved?.logoSizeDp ?: LOGO_SIZE
        val fillBackground = saved?.fillBackground ?: false
        val adaptiveIcon = saved?.adaptiveIcon ?: false

        val intent = buildIntent(owner, context)
        val icon = resolveIcon(owner, logoSizeDp, fillBackground, adaptiveIcon)
        val title = resolveTitle("", owner)

        update(context, buildShortcutInfo(context, owner.uuid, title, icon, intent))
    }

    /** The adaptive icon as the launcher will crop it. */
    fun previewAdaptive(owner: IconOwner, logoSizeDp: Int, fillBackground: Boolean): Bitmap {
        val full = buildAdaptiveBitmap(owner, logoSizeDp, fillBackground)
        val cropped = cropToSafeZone(full)
        if (full !== cropped) full.recycle()
        return cropped
    }

    /** An empty [name] uses the owner's title. */
    fun pin(
        owner: IconOwner,
        activity: Activity,
        name: String,
        logoSizeDp: Int,
        fillBackground: Boolean,
        adaptiveIcon: Boolean,
    ) {
        val title = resolveTitle(name, owner)
        val prefs = ShortcutIconPrefs(activity, owner.uuid)
        val savedPrefs = prefs.load()
        val sizeToSave = if (adaptiveIcon) logoSizeDp else (savedPrefs?.logoSizeDp ?: LOGO_SIZE)
        val fillToSave = if (adaptiveIcon) fillBackground else (savedPrefs?.fillBackground ?: false)
        prefs.save(sizeToSave, fillToSave, adaptiveIcon)

        val intent = buildIntent(owner, activity)
        val icon = resolveIcon(owner, logoSizeDp, fillBackground, adaptiveIcon)
        val info = buildShortcutInfo(activity, owner.uuid, title, icon, intent)

        val scManager = activity.getSystemService(ShortcutManager::class.java)
        val alreadyPinned = scManager.pinnedShortcuts.any { it.id == owner.uuid }
        if (alreadyPinned) {
            update(activity, info)
            activity.toast(R.string.shortcut_already_exists)
        } else {
            ShortcutManagerCompat.requestPinShortcut(activity, info, null)
            ShortcutManagerCompat.updateShortcuts(activity, listOf(info))
        }
    }

    // Its owner may have been gone for a while, such as until a backup was restored, and an update
    // alone leaves a disabled shortcut disabled.
    private fun update(context: Context, info: ShortcutInfoCompat) {
        ShortcutManagerCompat.enableShortcuts(context, listOf(info))
        ShortcutManagerCompat.updateShortcuts(context, listOf(info))
    }

    private fun resolveTitle(name: String, owner: IconOwner): String =
        name.ifEmpty { owner.title.ifEmpty { App.appContext.getString(R.string.untitled_shortcut) } }

    private fun resolveIcon(
        owner: IconOwner,
        logoSizeDp: Int = LOGO_SIZE,
        fillBackground: Boolean = false,
        adaptiveIcon: Boolean = false,
    ): IconCompat {
        val raw = owner.loadIcon()
        return if (adaptiveIcon || raw == null) {
            IconCompat.createWithAdaptiveBitmap(
                buildAdaptiveBitmap(owner, logoSizeDp, fillBackground)
            )
        } else {
            IconCompat.createWithBitmap(raw)
        }
    }

    private fun buildAdaptiveBitmap(
        owner: IconOwner,
        logoSizeDp: Int,
        fillBackground: Boolean,
    ): Bitmap {
        val bitmap = owner.loadIcon()
        return if (bitmap != null) {
            resizeBitmapForAdaptiveIcon(bitmap, logoSizeDp, fillBackground)
        } else {
            LetterIconGenerator.generateForAdaptiveIcon(owner.title, owner.letterIconSeed)
        }
    }

    private fun cropToSafeZone(bitmap: Bitmap): Bitmap {
        val inset =
            bitmap.width * (ADAPTIVE_ICON_SIZE - ADAPTIVE_SAFE_ZONE) / 2 / ADAPTIVE_ICON_SIZE
        val size = bitmap.width - inset * 2
        if (size <= 0 || inset <= 0) return bitmap
        return Bitmap.createBitmap(bitmap, inset, inset, size, size)
    }

    private fun resizeBitmapForAdaptiveIcon(
        bitmap: Bitmap,
        logoSizeDp: Int = LOGO_SIZE,
        fillBackground: Boolean = false,
    ): Bitmap {
        val density = App.appContext.resources.displayMetrics.density
        val iconSizePx = (ADAPTIVE_ICON_SIZE * density).toInt()
        val logoSizePx = (logoSizeDp * density).toInt()

        val trimmed =
            if (fillBackground) IconBackgroundExtender.trimTransparentEdges(bitmap) else null
        val source = trimmed ?: bitmap
        val hadPadding = trimmed != null && trimmed !== bitmap

        val scale = min(logoSizePx.toFloat() / source.width, logoSizePx.toFloat() / source.height)
        val scaledWidth = (source.width * scale).toInt().coerceAtLeast(1)
        val scaledHeight = (source.height * scale).toInt().coerceAtLeast(1)

        val scaledBitmap = source.scale(scaledWidth, scaledHeight)

        val finalBitmap = createBitmap(iconSizePx, iconSizePx)
        val canvas = Canvas(finalBitmap)

        val left = (iconSizePx - scaledWidth) / 2
        val top = (iconSizePx - scaledHeight) / 2

        if (fillBackground) {
            canvas.drawColor(IconBackgroundExtender.sampleBackgroundColor(source))
            if (!hadPadding) {
                IconBackgroundExtender.drawEdgeStretch(
                    canvas, scaledBitmap, left, top, scaledWidth, scaledHeight, iconSizePx,
                )
            }
        } else {
            canvas.drawColor(Color.WHITE)
        }

        val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(scaledBitmap, left.toFloat(), top.toFloat(), drawPaint)

        if (scaledBitmap != source) scaledBitmap.recycle()
        if (trimmed != null && trimmed !== bitmap) trimmed.recycle()

        return finalBitmap
    }

    private fun buildIntent(owner: IconOwner, context: Context): Intent {
        return when (owner) {
            is WebApp -> Intent().apply {
                setClassName(context, Const.WEBAPP_SHORTCUT_ALIAS)
                identifyWebApp(owner.uuid)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }

            else -> Intent(context, ActivityRoutes.trampoline).apply {
                if (owner is WebAppGroup) putExtra(Const.INTENT_GROUP_UUID, owner.uuid)
                data = "peel://${owner.uuid}".toUri()
                action = Intent.ACTION_VIEW
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }
    }

    private fun buildShortcutInfo(
        context: Context,
        id: String,
        title: String,
        icon: IconCompat,
        intent: Intent,
    ): ShortcutInfoCompat =
        ShortcutInfoCompat.Builder(context, id)
            .setIcon(icon)
            .setShortLabel(title)
            .setLongLabel(title)
            .setIntent(intent)
            .build()
}
