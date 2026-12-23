package wtf.mazy.peel.browser

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import androidx.core.app.ServiceCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

class DownloadService : Service() {

    private class ActiveDownload(
        val notification: DownloadNotification,
        val fileName: String,
        val webAppName: String?,
        val cancelPending: PendingIntent,
        val contentLength: Long,
    ) {
        var job: Job? = null

        @Volatile
        var bytesCopied = 0L

        fun progress() =
            notification.buildProgress(fileName, webAppName, bytesCopied, contentLength, cancelPending)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val downloads = mutableMapOf<Int, ActiveDownload>()
    private var currentForegroundId: Int? = null
    private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (intent?.action) {
            ACTION_DOWNLOAD -> handleDownload(intent)
            ACTION_CANCEL -> handleCancel(intent)
        }
        return START_NOT_STICKY
    }

    // Android 15 limits how long downloads may run a day and crashes a service that stays on.
    override fun onTimeout(startId: Int, fgsType: Int) {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        currentForegroundId = null
        downloads.values.forEach {
            it.job?.cancel()
            it.notification.dismiss()
            DownloadNotification(this).showError(it.fileName, it.webAppName)
        }
        downloads.clear()
        stopSelf()
    }

    // By start id, so a download that is already on its way in keeps the service.
    private fun stopIfIdle() {
        if (downloads.isEmpty()) stopSelf(lastStartId)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun handleDownload(intent: Intent) {
        val requestId = intent.getIntExtra(EXTRA_REQUEST_ID, -1)
        val fileName = intent.getStringExtra(EXTRA_FILE_NAME) ?: "download"
        val mimeType = resolveMime(fileName, intent.getStringExtra(EXTRA_MIME_TYPE))
        val contentLength = intent.getLongExtra(EXTRA_CONTENT_LENGTH, -1L)
        val webAppName = intent.getStringExtra(EXTRA_WEBAPP_NAME)

        val notification = DownloadNotification(this)
        val cancelPending = buildCancelPendingIntent(notification.id)
        val body = pendingStreams.remove(requestId)
        val progress = notification.buildProgress(fileName, webAppName, 0, contentLength, cancelPending)
        val inFront = currentForegroundId?.let { id -> downloads[id]?.let { id to it } }
        try {
            // Android cancels the notification that leaves the front, at some later moment. The
            // download there stays until it ends, and every start still answers with a foreground call.
            if (inFront == null) {
                startForegroundWith(notification.id, progress)
            } else {
                startForegroundWith(inFront.first, inFront.second.progress())
                notification.updateProgress(fileName, webAppName, 0, contentLength, cancelPending)
            }
        } catch (e: IllegalStateException) {
            Log.w(TAG, "could not start download", e)
            runCatching { body?.close() }
            notification.showError(fileName, webAppName)
            stopIfIdle()
            return
        }
        if (body == null) {
            releaseForeground(notification.id)
            notification.dismiss()
            stopIfIdle()
            return
        }

        val download =
            ActiveDownload(notification, fileName, webAppName, cancelPending, contentLength)
        downloads[notification.id] = download

        var lastNotifyTime = 0L
        val onProgress = { bytesCopied: Long ->
            download.bytesCopied = bytesCopied
            val now = SystemClock.elapsedRealtime()
            if (now - lastNotifyTime >= 1000) {
                lastNotifyTime = now
                // On the main thread, where a download ends, so progress never covers its outcome.
                scope.launch {
                    if (downloads[notification.id] === download) notification.updateProgress(
                        fileName, webAppName, bytesCopied, contentLength, cancelPending,
                    )
                }
            }
        }

        // Undispatched, so that even one cancelled right away gets to close its stream.
        download.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val uri = withContext(Dispatchers.IO) {
                    saveToDownloads(body, fileName, mimeType, onProgress)
                }
                withContext(NonCancellable) {
                    downloads.remove(notification.id)
                    // Android posts and cancels the notification in front at some later moment, which
                    // would cover an outcome shown under the same id.
                    val outcome = if (currentForegroundId == notification.id) {
                        DownloadNotification(this@DownloadService)
                    } else {
                        notification
                    }
                    if (uri != null) {
                        outcome.showSuccess(fileName, webAppName, uri, mimeType)
                        broadcastComplete(fileName, uri.toString(), mimeType, outcome.id)
                    } else {
                        outcome.showError(fileName, webAppName)
                    }
                    releaseForeground(notification.id)
                }
            } catch (_: CancellationException) {
                notification.dismiss()
            } finally {
                runCatching { body.close() }
                downloads.remove(notification.id)
                stopIfIdle()
            }
        }
    }

    private fun handleCancel(intent: Intent) {
        val id = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
        downloads.remove(id)?.let {
            it.job?.cancel()
        }
        releaseForeground(id)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(id)
        stopIfIdle()
    }

    private fun startForegroundWith(id: Int, notification: android.app.Notification) {
        ServiceCompat.startForeground(
            this, id, notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else 0,
        )
        currentForegroundId = id
    }

    private fun releaseForeground(id: Int) {
        if (currentForegroundId != id) return
        val next = downloads.entries.firstOrNull()
        if (next != null) {
            startForegroundWith(next.key, next.value.progress())
        } else {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            currentForegroundId = null
        }
    }

    private fun broadcastComplete(
        fileName: String, uriString: String, mimeType: String?, notificationId: Int,
    ) {
        sendBroadcast(
            Intent(ACTION_DOWNLOAD_COMPLETE).apply {
                setPackage(packageName)
                putExtra(EXTRA_FILE_NAME, fileName)
                putExtra(EXTRA_URI, uriString)
                putExtra(EXTRA_MIME_TYPE, mimeType)
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
            }
        )
    }

    private fun buildCancelPendingIntent(notificationId: Int): PendingIntent {
        val intent = Intent(this, DownloadService::class.java).apply {
            action = ACTION_CANCEL
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }
        return PendingIntent.getService(
            this, notificationId, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private suspend fun saveToDownloads(
        input: InputStream, fileName: String, mimeType: String,
        onProgress: (Long) -> Unit,
    ): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveToMediaStore(input, fileName, mimeType, onProgress)
        } else {
            saveToLegacy(input, fileName, onProgress)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun saveToMediaStore(
        input: InputStream, fileName: String, mimeType: String,
        onProgress: (Long) -> Unit,
    ): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = contentResolver
        val uri = runCatching { resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) }
            .getOrNull() ?: return null
        return try {
            val out = resolver.openOutputStream(uri) ?: run {
                resolver.delete(uri, null, null)
                return null
            }
            out.use { o -> input.use { it.copyToCancellable(o, onProgress) } }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            if (e is CancellationException) throw e
            null
        }
    }

    private suspend fun saveToLegacy(
        input: InputStream, fileName: String,
        onProgress: (Long) -> Unit,
    ): Uri? {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val target = runCatching { createUniqueFile(dir, fileName) }.getOrNull() ?: return null
        return try {
            target.outputStream().use { out -> input.use { it.copyToCancellable(out, onProgress) } }
            FileProvider.getUriForFile(this, "$packageName.fileprovider", target)
        } catch (e: Exception) {
            target.delete()
            if (e is CancellationException) throw e
            null
        }
    }

    private suspend fun InputStream.copyToCancellable(
        out: OutputStream, onProgress: (Long) -> Unit,
    ) {
        val buffer = ByteArray(256 * 1024)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = withContext(Dispatchers.IO) {
                read(buffer)
            }
            if (n < 0) break
            withContext(Dispatchers.IO) {
                out.write(buffer, 0, n)
            }
            total += n
            onProgress(total)
        }
    }

    private fun resolveMime(fileName: String, mimeType: String?): String {
        return mimeType
            ?: MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(
                    fileName.substringAfterLast('.', "").lowercase()
                )
            ?: "application/octet-stream"
    }

    // Created right here, so two downloads at once cannot settle on the same name.
    private fun createUniqueFile(dir: File, name: String): File {
        dir.mkdirs()
        var candidate = File(dir, name)
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (!candidate.createNewFile()) {
            candidate = File(dir, "$base($i)$ext")
            i++
        }
        return candidate
    }

    companion object {
        private const val TAG = "DownloadService"

        const val ACTION_DOWNLOAD = "wtf.mazy.peel.DOWNLOAD"
        const val ACTION_CANCEL = "wtf.mazy.peel.CANCEL_DOWNLOAD"
        const val ACTION_DOWNLOAD_COMPLETE = "wtf.mazy.peel.DOWNLOAD_COMPLETE"

        const val EXTRA_REQUEST_ID = "request_id"
        const val EXTRA_FILE_NAME = "file_name"
        const val EXTRA_MIME_TYPE = "mime_type"
        const val EXTRA_CONTENT_LENGTH = "content_length"
        const val EXTRA_WEBAPP_NAME = "webapp_name"
        const val EXTRA_NOTIFICATION_ID = "notification_id"
        const val EXTRA_URI = "uri"

        private val pendingStreams = java.util.concurrent.ConcurrentHashMap<Int, InputStream>()
        private val nextRequestId = AtomicInteger()

        fun start(
            context: Context, fileName: String, mimeType: String?,
            contentLength: Long, webAppName: String, body: InputStream,
        ): Boolean {
            val requestId = nextRequestId.getAndIncrement()
            pendingStreams[requestId] = body
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_DOWNLOAD
                putExtra(EXTRA_REQUEST_ID, requestId)
                putExtra(EXTRA_FILE_NAME, fileName)
                putExtra(EXTRA_MIME_TYPE, mimeType)
                putExtra(EXTRA_CONTENT_LENGTH, contentLength)
                putExtra(EXTRA_WEBAPP_NAME, webAppName)
            }
            return try {
                context.startForegroundService(intent)
                true
            } catch (e: IllegalStateException) {
                Log.w(TAG, "could not start download", e)
                pendingStreams.remove(requestId)
                runCatching { body.close() }
                false
            }
        }
    }
}
