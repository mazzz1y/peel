package wtf.mazy.peel.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebNotification
import org.mozilla.geckoview.WebNotificationDelegate
import wtf.mazy.peel.R
import wtf.mazy.peel.model.DataManager
import wtf.mazy.peel.model.WebApp
import wtf.mazy.peel.shortcut.ConversationShortcuts
import wtf.mazy.peel.util.App
import wtf.mazy.peel.util.AppPrefs

object WebNotificationBridge {

    private val activeNotifications =
        object : LinkedHashMap<String, WebNotification>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, WebNotification>,
            ): Boolean = size > MAX_ACTIVE_NOTIFICATIONS
        }

    // Not bounded like the posted ones: losing an entry here would drop a notification unshown.
    private val postingNotifications = mutableMapOf<String, WebNotification>()

    fun attach(runtime: GeckoRuntime, context: Context) {
        val appContext = context.applicationContext
        runtime.webNotificationDelegate = object : WebNotificationDelegate {
            override fun onShowNotification(notification: WebNotification) {
                App.appScope.launch(Dispatchers.Main.immediate) {
                    try {
                        DataManager.awaitReady()
                        show(appContext, notification)
                    } finally {
                        PushWakeService.release(notification.origin)
                    }
                }
            }

            override fun onCloseNotification(notification: WebNotification) {
                NotificationManagerCompat.from(appContext)
                    .cancel(notification.tag, NOTIFICATION_ID)
                postingNotifications.remove(notification.tag)
                activeNotifications.remove(notification.tag)
            }
        }
    }

    /** [click] false only closes it, for a site whose service worker must not start now. */
    fun onNotificationOpened(
        context: Context,
        tag: String,
        click: Boolean,
        fallback: WebNotification?,
    ) {
        val notification = activeNotifications.remove(tag) ?: fallback
        notification?.let {
            if (click) it.click()
            it.dismiss()
        }
        NotificationManagerCompat.from(context).cancel(tag, NOTIFICATION_ID)
    }

    fun onNotificationDismissed(tag: String, fallback: WebNotification?) {
        (activeNotifications.remove(tag) ?: fallback)?.dismiss()
    }

    fun removeChannel(context: Context, channelKey: String) {
        val manager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.deleteNotificationChannel(channelKey)
    }

    private suspend fun show(context: Context, notification: WebNotification) {
        val manager = NotificationManagerCompat.from(context)
        val host = PushBridge.scopeHost(notification.origin)
        if (host == null || !canPost(context, manager, notification)) {
            // The site's showNotification() settles only once Gecko hears the outcome.
            notification.dismiss()
            return
        }

        val contextId = PushBridge.scopeContextId(notification.origin)
        val originUrl = PushBridge.scopeOrigin(notification.origin)
        val target = NotificationTarget.forSandbox(contextId, originUrl)
        val channelKey = contextId ?: "site-$host"
        val channelName = sandboxTitle(contextId, target) ?: host

        ensureChannel(context, channelKey, channelName)
        postingNotifications[notification.tag] = notification

        val largeIcon = target?.let { withContext(Dispatchers.IO) { it.resolveIcon() } }
        // Closed by its site, or replaced by a newer one under the same tag.
        if (!postingNotifications.remove(notification.tag, notification)) return
        activeNotifications[notification.tag] = notification
        val builder = NotificationCompat.Builder(context, channelKey)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(notification.title?.takeUnless { it.isBlank() } ?: channelName)
            .setContentText(notification.text)
            .setAutoCancel(true)
            .setSilent(notification.silent)
            .setContentIntent(
                clickIntent(context, notification.tag, target?.uuid, originUrl, contextId, notification)
            )
            .setDeleteIntent(dismissIntent(context, notification.tag, notification))
            .setLargeIcon(largeIcon)
        val conversation =
            if (target != null && largeIcon != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { asConversation(context, builder, target, largeIcon, notification) }
                    .onFailure { Log.w(TAG, "could not show as a conversation", it) }
                    .getOrNull()
            } else null
        if (conversation == null) builder.setSubText(host)

        try {
            manager.notify(notification.tag, NOTIFICATION_ID, builder.build())
        } catch (_: SecurityException) {
            activeNotifications.remove(notification.tag)
            notification.dismiss()
            return
        } finally {
            conversation?.let { runCatching { ConversationShortcuts.hide(context, it) } }
        }
        notification.show()
    }

    // Android draws the web app's icon in front only for a conversation, which needs a
    // long-lived shortcut. Null when there is nothing to say, which stays a plain notification.
    private fun asConversation(
        context: Context,
        builder: NotificationCompat.Builder,
        webApp: WebApp,
        icon: Bitmap,
        notification: WebNotification,
    ): ShortcutInfoCompat? {
        val message = listOf(notification.title, notification.text)
            .filterNot { it.isNullOrBlank() }
            .distinct()
            .joinToString("\n")
            .ifEmpty { return null }
        val person = ConversationShortcuts.person(webApp, icon)
        val shortcut = ConversationShortcuts.publish(context, webApp, person)
        builder
            .setStyle(
                NotificationCompat.MessagingStyle(person)
                    .addMessage(message, System.currentTimeMillis(), person)
            )
            .setShortcutInfo(shortcut)
        return shortcut
    }

    // On API 33+ areNotificationsEnabled() is exactly the POST_NOTIFICATIONS grant.
    private fun canPost(
        context: Context,
        manager: NotificationManagerCompat,
        notification: WebNotification,
    ): Boolean =
        !notification.privateBrowsing &&
            AppPrefs.isPushEnabled(context) &&
            manager.areNotificationsEnabled()

    private fun sandboxTitle(contextId: String?, target: WebApp?): String? {
        if (contextId == null) return null
        if (target?.uuid == contextId) return target.title
        return DataManager.group(contextId)?.title
            ?: DataManager.webApp(contextId)?.title
            ?: target?.title
    }

    private fun clickIntent(
        context: Context,
        tag: String,
        webAppUuid: String?,
        origin: String,
        contextId: String?,
        notification: WebNotification,
    ): PendingIntent {
        return PendingIntent.getActivity(
            context,
            tag.hashCode(),
            NotificationClickLaunch.intent(
                context, tag, webAppUuid, origin, NotificationClickLaunch.Sandbox(contextId), notification,
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun dismissIntent(
        context: Context,
        tag: String,
        notification: WebNotification,
    ): PendingIntent {
        val intent = Intent(context, PushNotificationClickReceiver::class.java)
            .setData("peel-notification://dismiss/$tag".toUri())
            .putExtra(PushNotificationClickReceiver.EXTRA_TAG, tag)
            .putExtra(PushNotificationClickReceiver.EXTRA_NOTIFICATION, notification)
        return PendingIntent.getBroadcast(
            context,
            tag.hashCode() xor DISMISS_REQUEST_SALT,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureChannel(context: Context, id: String, name: String) {
        val manager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val existing = manager.getNotificationChannel(id)
        if (existing != null && existing.name == name) return
        manager.createNotificationChannel(
            NotificationChannel(id, name, NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private const val TAG = "WebNotificationBridge"
    private const val NOTIFICATION_ID = 800_000
    private const val DISMISS_REQUEST_SALT = 0x5A5A5A
    private const val MAX_ACTIVE_NOTIFICATIONS = 64
}
