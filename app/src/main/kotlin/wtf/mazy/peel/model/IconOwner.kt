package wtf.mazy.peel.model

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import wtf.mazy.peel.util.App
import wtf.mazy.peel.util.LetterIconGenerator

interface IconOwner {
    val uuid: String
    val title: String
    val stableId: Long
        get() = StableIdRegistry.idFor(uuid)
    val letterIconSeed: String
        get() = title

    val iconFile: File
        get() = IconCache.sourceFile(uuid)

    val hasCustomIcon: Boolean
        get() = iconFile.exists()

    val iconStamp: Long
        get() = if (iconFile.exists()) iconFile.lastModified() else 0L

    fun loadIcon(): Bitmap? = IconCache.getOriginal(this)

    fun resolveIcon(sizePx: Int = defaultIconSizePx()): Bitmap = IconCache.resolve(this, sizePx)

    suspend fun saveIcon(bitmap: Bitmap) = IconCache.save(uuid, bitmap)

    fun deleteIcon() {
        try {
            if (iconFile.exists()) iconFile.delete()
        } catch (_: Exception) {
        }
        IconCache.evict(this)
    }

    fun copyIconFrom(source: IconOwner) {
        if (!source.hasCustomIcon) return
        try {
            iconFile.parentFile?.mkdirs()
            source.iconFile.copyTo(iconFile, overwrite = true)
        } catch (_: Exception) {
        }
        IconCache.evict(this)
    }

    companion object {
        fun defaultIconSizePx(): Int =
            (48 * App.appContext.resources.displayMetrics.density).toInt()
    }
}

object IconCache {
    /** Larger icons are scaled down: a photo at full size would not fit in a backup. */
    const val MAX_SOURCE_PX = 1024

    private val cacheDir by lazy { File(App.appContext.cacheDir, "icons").also { it.mkdirs() } }

    fun sourceFile(uuid: String): File = File(App.appContext.filesDir, "icons/$uuid.png")

    suspend fun save(uuid: String, bitmap: Bitmap) = withContext(Dispatchers.IO) {
        try {
            val icon = scaleToFit(bitmap, MAX_SOURCE_PX)
            val file = sourceFile(uuid)
            file.parentFile?.mkdirs()
            val partial = File.createTempFile(uuid, null, file.parentFile)
            try {
                val written = FileOutputStream(partial).use {
                    icon.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                if (written) partial.renameTo(file)
            } finally {
                partial.delete()
            }
        } catch (_: Exception) {
        }
        evict(uuid)
    }

    fun resolve(owner: IconOwner, sizePx: Int): Bitmap {
        val dir = File(cacheDir, owner.uuid)
        if (owner.hasCustomIcon) {
            readCache(dir, "$sizePx")?.let {
                return it
            }
            val original = decodeSource(owner.iconFile) ?: return fallback(owner, dir, sizePx)
            val bitmap = scaleToFit(original, sizePx)
            writeCache(dir, "$sizePx", bitmap)
            if (bitmap !== original) original.recycle()
            return bitmap
        }
        return fallback(owner, dir, sizePx)
    }

    fun getOriginal(owner: IconOwner): Bitmap? {
        if (!owner.hasCustomIcon) return null
        return decodeSource(owner.iconFile)
    }

    fun evict(owner: IconOwner) {
        evict(owner.uuid)
    }

    fun evict(uuid: String) {
        File(cacheDir, uuid).deleteRecursively()
    }

    private fun fallback(owner: IconOwner, dir: File, sizePx: Int): Bitmap {
        val key = "fallback-$sizePx-${owner.title.hashCode()}"
        readCache(dir, key)?.let {
            return it
        }
        dir.listFiles()?.filter { it.name.startsWith("fallback-") }?.forEach { it.delete() }
        val bitmap = LetterIconGenerator.generate(owner.title, owner.letterIconSeed, sizePx)
        writeCache(dir, key, bitmap)
        return bitmap
    }

    private fun decodeSource(file: File): Bitmap? =
        try {
            BitmapFactory.decodeFile(file.absolutePath)
        } catch (_: Exception) {
            null
        }

    fun scaleToFit(bitmap: Bitmap, sizePx: Int): Bitmap {
        val max = maxOf(bitmap.width, bitmap.height)
        if (max <= sizePx) return bitmap
        val scale = sizePx.toFloat() / max
        return bitmap.scale(
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
        )
    }

    private fun readCache(dir: File, name: String): Bitmap? {
        val file = File(dir, name)
        if (!file.exists()) return null
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val mapped = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
                val width = mapped.short.toInt() and 0xFFFF
                val height = mapped.short.toInt() and 0xFFFF
                if (raf.length() != 4L + width * height * 4L) return null
                val bitmap = createBitmap(width, height)
                bitmap.copyPixelsFromBuffer(mapped)
                bitmap
            }
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    private fun writeCache(dir: File, name: String, bitmap: Bitmap) {
        try {
            dir.mkdirs()
            val size = 4L + bitmap.byteCount
            RandomAccessFile(File(dir, name), "rw").use { raf ->
                raf.setLength(size)
                val mapped = raf.channel.map(FileChannel.MapMode.READ_WRITE, 0, size)
                mapped.putShort(bitmap.width.toShort())
                mapped.putShort(bitmap.height.toShort())
                bitmap.copyPixelsToBuffer(mapped)
            }
        } catch (_: Exception) {
        }
    }
}
