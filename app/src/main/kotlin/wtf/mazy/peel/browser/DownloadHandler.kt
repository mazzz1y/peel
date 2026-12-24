package wtf.mazy.peel.browser

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.WebRequest
import org.mozilla.geckoview.WebResponse
import wtf.mazy.peel.R
import wtf.mazy.peel.util.deleteEntriesOlderThan
import wtf.mazy.peel.util.downloadFileName
import wtf.mazy.peel.util.toast
import wtf.mazy.peel.util.withBoldSpan
import wtf.mazy.peel.util.withMonoSpan
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.UUID

class DownloadHandler(
    private val activity: AppCompatActivity,
    private val getRuntime: () -> GeckoRuntime,
    private val scope: CoroutineScope,
    private val webAppName: () -> String,
    private val requestPermissions: (Array<String>, (Boolean) -> Unit) -> Unit,
    private val getPageBridge: () -> PageBridge?,
    private val requiresBridgeAuth: () -> Boolean,
    private val getPageUrl: () -> String?,
) {
    private data class DownloadPrompt(val fileName: String, val onResult: (Boolean) -> Unit)

    private val waitingPrompts = ArrayDeque<DownloadPrompt>()
    private var released = false
    private val awaitingStorage = mutableSetOf<InputStream>()
    private var promptDialog: AlertDialog? = null

    fun onExternalResponse(response: WebResponse) {
        val contentType = extractMimeType(response.headers)
        val contentLength = extractContentLength(response.headers)
        val fileName =
            resolveFileName(response.uri, response.headers["Content-Disposition"], contentType)
        promptAndSave(fileName, contentType, contentLength, response.body)
    }

    fun downloadUrl(url: String) {
        if (url.startsWith("data:")) {
            val parsed = parseDataUri(url) ?: run { showError(); return }
            val fileName = resolveFileName(url, null, parsed.mime)
            promptAndSave(
                fileName,
                parsed.mime,
                parsed.bytes.size.toLong(),
                ByteArrayInputStream(parsed.bytes)
            )
            return
        }
        fetchUrl(url, onError = { showError() }) { result ->
            val fileName =
                resolveFileName(result.uri, result.contentDisposition, result.contentType)
            promptAndSave(fileName, result.contentType, result.contentLength, result.body)
        }
    }

    fun shareImage(url: String) {
        if (url.startsWith("data:")) {
            val parsed = parseDataUri(url) ?: return
            val fileName = resolveFileName(url, null, parsed.mime)
            writeAndShare(ByteArrayInputStream(parsed.bytes), fileName, parsed.mime ?: "image/*")
            return
        }
        fetchUrl(url, onError = { showError() }) { result ->
            val fileName =
                resolveFileName(result.uri, result.contentDisposition, result.contentType)
            val body = result.body ?: return@fetchUrl
            val mime = result.contentType
                ?: extensionToMime(fileName.substringAfterLast('.', ""))
                ?: "image/*"
            writeAndShare(body, fileName, mime)
        }
    }

    private data class FetchedResource(
        val uri: String,
        val contentType: String?,
        val contentDisposition: String?,
        val contentLength: Long,
        val body: InputStream?,
    )

    private fun fetchUrl(
        url: String,
        onError: (() -> Unit)? = null,
        onResponse: (FetchedResource) -> Unit,
    ) {
        if (requiresBridgeAuth()) {
            val bridge = getPageBridge()
            if (bridge == null) {
                onError?.let { activity.runOnUiThread { it() } }
                return
            }
            scope.launch {
                val result = bridge.fetchBinary(url)
                if (result != null) {
                    onResponse(
                        FetchedResource(
                            uri = url,
                            contentType = result.contentType?.substringBefore(";")?.trim(),
                            contentDisposition = result.contentDisposition,
                            contentLength = result.bytes.size.toLong(),
                            body = ByteArrayInputStream(result.bytes),
                        )
                    )
                } else {
                    onError?.let { activity.runOnUiThread { it() } }
                }
            }
            return
        }
        fetchViaExecutor(url, onError, onResponse)
    }

    private fun fetchViaExecutor(
        url: String,
        onError: (() -> Unit)?,
        onResponse: (FetchedResource) -> Unit,
    ) {
        val executor = GeckoWebExecutor(getRuntime())
        val request = WebRequest.Builder(url)
            .apply { getPageUrl()?.takeIf { it.isNotBlank() }?.let { referrer(it) } }
            .build()
        val fetched = try {
            executor.fetch(request)
        } catch (_: IllegalArgumentException) {
            // A page can give an image any address, and the engine throws for one it cannot fetch.
            onError?.let { activity.runOnUiThread { it() } }
            return
        }
        fetched.accept({ response ->
            val resp = response ?: run {
                onError?.let { activity.runOnUiThread { it() } }
                return@accept
            }
            activity.runOnUiThread {
                onResponse(
                    FetchedResource(
                        uri = resp.uri,
                        contentType = extractMimeType(resp.headers),
                        contentDisposition = resp.headers["Content-Disposition"],
                        contentLength = extractContentLength(resp.headers),
                        body = resp.body,
                    )
                )
            }
        }, { _ ->
            onError?.let { activity.runOnUiThread { it() } }
        })
    }

    private fun promptAndSave(
        fileName: String, mimeType: String?, contentLength: Long, body: InputStream?,
    ) {
        if (body == null) {
            showError(); return
        }
        showDownloadPrompt(fileName) { allowed ->
            if (!allowed) {
                body.close()
                return@showDownloadPrompt
            }
            awaitingStorage += body
            withStorageAccess { granted ->
                if (!awaitingStorage.remove(body)) return@withStorageAccess
                if (granted) {
                    val started = DownloadService.start(
                        activity, fileName, mimeType, contentLength, webAppName(), body,
                    )
                    if (!started) showError()
                } else {
                    body.close()
                    showError()
                }
            }
        }
    }

    // Before Android 10 a download is written straight into the public Downloads folder.
    private fun withStorageAccess(onResult: (Boolean) -> Unit) {
        val permission = Manifest.permission.WRITE_EXTERNAL_STORAGE
        val granted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ||
                ContextCompat.checkSelfPermission(activity, permission) ==
                PackageManager.PERMISSION_GRANTED
        if (granted) onResult(true) else requestPermissions(arrayOf(permission), onResult)
    }

    private fun writeAndShare(body: InputStream, fileName: String, mime: String) {
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val shares = File(activity.cacheDir, "shared_files").apply { mkdirs() }
                    shares.deleteEntriesOlderThan()
                    // An app this was shared with keeps access to the path, so it is never reused.
                    val shareDir = File(shares, UUID.randomUUID().toString()).apply { mkdirs() }
                    val f = File(shareDir, fileName)
                    f.outputStream().use { out -> body.use { it.copyTo(out) } }
                    f
                }
                launchShareIntent(file, mime, fileName)
            } catch (_: Exception) {
                showError()
            }
        }
    }

    private fun launchShareIntent(file: File, mime: String, fileName: String) {
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(activity.contentResolver, fileName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(Intent.createChooser(intent, null))
    }

    /** The window is gone, so nobody will answer for the downloads still waiting. */
    fun release() {
        released = true
        val waiting = waitingPrompts.toList()
        waitingPrompts.clear()
        waiting.forEach { it.onResult(false) }
        promptDialog?.dismiss()
        awaitingStorage.forEach { it.close() }
        awaitingStorage.clear()
    }

    private fun showDownloadPrompt(fileName: String, onResult: (Boolean) -> Unit) {
        // A slow server can answer after the window is gone.
        if (activity.isFinishing || activity.isDestroyed) return onResult(false)
        waitingPrompts.addLast(DownloadPrompt(fileName, onResult))
        if (promptDialog == null) showNextDownloadPrompt()
    }

    // One page action can start several downloads; each is asked about in turn.
    private fun showNextDownloadPrompt() {
        val (fileName, onResult) = waitingPrompts.removeFirstOrNull() ?: return
        var allowed = false
        val message = activity.getString(R.string.permission_prompt_download, fileName)
            .withMonoSpan(fileName)
            .withBoldSpan(fileName)
        promptDialog = MaterialAlertDialogBuilder(activity)
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton(R.string.permission_prompt_allow) { _, _ -> allowed = true }
            .setNegativeButton(R.string.permission_prompt_deny, null)
            .setOnDismissListener {
                promptDialog = null
                onResult(allowed && !released)
                showNextDownloadPrompt()
            }
            .show()
    }

    private fun showError() {
        activity.toast(R.string.download_failed, long = true)
    }

    private fun resolveFileName(
        url: String, contentDisposition: String?, mimeType: String?,
    ): String {
        val name = downloadFileName(null, contentDisposition, mimeType)
            ?: when {
                url.startsWith("blob:") || url.startsWith("data:") -> "download"
                else -> downloadFileName(url, null, mimeType) ?: "download"
            }
        if ('.' in name || mimeType == null) return name
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
        return if (ext != null) "$name.$ext" else name
    }

    private fun extractMimeType(headers: Map<String, String>): String? =
        headers["Content-Type"]?.substringBefore(";")?.trim()

    private fun extractContentLength(headers: Map<String, String>): Long =
        headers["Content-Length"]?.toLongOrNull() ?: -1L

    private fun extensionToMime(ext: String): String? =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)

    private data class DataUriPayload(val mime: String?, val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as DataUriPayload

            if (mime != other.mime) return false
            if (!bytes.contentEquals(other.bytes)) return false

            return true
        }

        override fun hashCode(): Int {
            var result = mime.hashCode()
            result = 31 * result + bytes.contentHashCode()
            return result
        }
    }

    private fun parseDataUri(uri: String): DataUriPayload? {
        val header = uri.substringBefore(",")
        val data = uri.substringAfter(",", "")
        if (data.isEmpty()) return null
        val mime = header.removePrefix("data:").removeSuffix(";base64").takeIf { it.isNotBlank() }
        val bytes = runCatching {
            if (header.endsWith(";base64")) {
                Base64.decode(data, Base64.DEFAULT)
            } else {
                java.net.URLDecoder.decode(data, "UTF-8").toByteArray()
            }
        }.getOrNull() ?: return null
        return DataUriPayload(mime, bytes)
    }
}
