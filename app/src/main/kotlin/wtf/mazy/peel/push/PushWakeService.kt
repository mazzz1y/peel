package wtf.mazy.peel.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import wtf.mazy.peel.R
import wtf.mazy.peel.gecko.GeckoRuntimeProvider

// Android freezes a closed Peel seconds after the delivery app lets go, and with the screen off the CPU
// sleeps even under a foreground service, pausing the site's push handler.
class PushWakeService : Service() {

    private var lastStartId = 0

    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            .apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        starting = false
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), foregroundType())
        wakeLock.acquire(WAKE_LOCK_MS)
        running = this
        if (pending.isEmpty) stop()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        timedOut = true
        GeckoRuntimeProvider.closeForPush()
        stop()
    }

    override fun onDestroy() {
        if (running === this) running = null
        timedOut = false
        wakeLock.release()
        super.onDestroy()
    }

    // A start queued after this one keeps the service: stopSelf(id) ignores older ids.
    private fun stop() {
        if (running === this) running = null
        wakeLock.release()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }

    private fun notification() =
        NotificationCompat.Builder(this, ensureChannel(this))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.push_wake_title))
            .setSilent(true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()

    companion object {
        private const val TAG = "PushWakeService"
        private const val CHANNEL_ID = "push_wake"
        private const val NOTIFICATION_ID = 800_001
        private const val WAKE_LOCK_TAG = "Peel:PushWake"
        // Gecko's idle_timeout plus idle_extended_timeout for a pending waitUntil; then it stops the worker.
        private const val GRACE_MS = 60_000L
        private const val WAKE_LOCK_MS = GRACE_MS + 5_000L
        private const val UNRESOLVED = ""

        private val pending = PendingPushes()
        private val handler = Handler(Looper.getMainLooper())
        private var running: PushWakeService? = null
        private var timedOut = false
        private var starting = false
        private var generation = 0
        private val expire = Runnable {
            generation++
            pending.clear()
            GeckoRuntimeProvider.closeForPush()
            running?.stop()
        }

        fun hold(context: Context): Int {
            pending.add(UNRESOLVED)
            handler.removeCallbacks(expire)
            handler.postDelayed(expire, GRACE_MS)
            running?.wakeLock?.acquire(WAKE_LOCK_MS)
            // A start queued against a live instance could reach it after its timeout, which crashes Peel.
            if (timedOut || starting || running != null) return generation
            try {
                ContextCompat.startForegroundService(context, Intent(context, PushWakeService::class.java))
                starting = true
            } catch (e: IllegalStateException) {
                Log.w(TAG, "not allowed to stay awake", e)
            }
            return generation
        }

        fun resolve(hold: Int, scope: String?) {
            // A hold from before the deadline was already cleared; resolving it would take a newer one's place.
            if (hold == generation && pending.release(UNRESOLVED)) {
                scope?.let { pending.add(PushBridge.scopeSite(it)) }
            }
            stopIfDone()
        }

        fun release(origin: String) {
            pending.release(PushBridge.scopeSite(origin))
            stopIfDone()
        }

        private fun stopIfDone() {
            if (!pending.isEmpty) return
            handler.removeCallbacks(expire)
            GeckoRuntimeProvider.closeForPush()
            running?.stop()
        }

        private fun foregroundType(): Int =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
            } else 0

        private fun ensureChannel(context: Context): String {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.push_wake_channel),
                        NotificationManager.IMPORTANCE_MIN,
                    ).apply { setShowBadge(false) }
                )
            }
            return CHANNEL_ID
        }
    }
}
