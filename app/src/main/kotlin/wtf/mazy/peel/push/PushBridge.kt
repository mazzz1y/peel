package wtf.mazy.peel.push

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.core.net.toUri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission
import org.mozilla.geckoview.WebPushDelegate
import org.mozilla.geckoview.WebPushSubscription
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.keys.DefaultKeyManager
import wtf.mazy.peel.gecko.ContentPermissionStore
import wtf.mazy.peel.gecko.GeckoRuntimeProvider
import wtf.mazy.peel.model.DataManager
import wtf.mazy.peel.model.IconOwner
import wtf.mazy.peel.model.db.PushSubscriptionEntity
import wtf.mazy.peel.util.App
import wtf.mazy.peel.util.AppPrefs
import java.math.BigInteger
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds

object PushBridge {

    private class PendingRegistration(val contextId: String?) {
        val endpoint = CompletableDeferred<PushEndpoint?>()
    }

    private val pendingRegistrations = ConcurrentHashMap<String, PendingRegistration>()
    private val scopeLocks = ConcurrentHashMap<String, Mutex>()

    // How often each sandbox was cleared, so a registration that began before a clear is dropped.
    private val clears = ConcurrentHashMap<String, Int>()

    private fun clearsOf(contextId: String?): Int =
        (clears[contextId.orEmpty()] ?: 0) + (clears[ALL_CONTEXTS] ?: 0)

    fun attach(runtime: GeckoRuntime, context: Context) {
        val appContext = context.applicationContext
        runtime.webPushController.delegate = object : WebPushDelegate {
            override fun onSubscribe(
                scopeUrl: String,
                appServerKey: ByteArray?,
            ): GeckoResult<WebPushSubscription> =
                geckoResult { subscribe(appContext, scopeUrl, appServerKey) }

            override fun onGetSubscription(scopeUrl: String): GeckoResult<WebPushSubscription> =
                geckoResult { getSubscription(appContext, scopeUrl) }

            override fun onUnsubscribe(scopeUrl: String): GeckoResult<Void> {
                val result = GeckoResult<Void>()
                App.appScope.launch(Dispatchers.Main.immediate) {
                    try {
                        unsubscribe(appContext, scopeUrl)
                        result.complete(null)
                    } catch (e: Exception) {
                        result.completeExceptionally(e)
                    }
                }
                return result
            }
        }
    }

    private fun geckoResult(
        block: suspend () -> WebPushSubscription?,
    ): GeckoResult<WebPushSubscription> {
        val result = GeckoResult<WebPushSubscription>()
        App.appScope.launch(Dispatchers.Main.immediate) {
            result.complete(runCatching { block() }.getOrNull())
        }
        return result
    }

    private suspend fun subscribe(
        context: Context,
        scopeUrl: String,
        appServerKey: ByteArray?,
    ): WebPushSubscription? {
        DataManager.awaitReady()
        if (!AppPrefs.isPushEnabled(context)) return null
        if (isPrivateScope(scopeUrl) || isEphemeralScope(scopeUrl)) return null
        // Two requests at once would each register and leave one the site never hears of.
        val clearsBefore = clearsOf(scopeContextId(scopeUrl))
        return scopeLocks.getOrPut(scopeUrl) { Mutex() }.withLock {
            val existing = getSubscription(context, scopeUrl)
            if (clearsOf(scopeContextId(scopeUrl)) != clearsBefore) return null
            existing ?: register(context, scopeUrl, appServerKey, clearsBefore)
        }
    }

    private suspend fun register(
        context: Context,
        scopeUrl: String,
        appServerKey: ByteArray?,
        clearsBefore: Int,
    ): WebPushSubscription? {
        if (isLocalDelivery(context)) return null
        val contextId = scopeContextId(scopeUrl)
        if (clearsOf(contextId) != clearsBefore) return null

        val instance = UUID.randomUUID().toString()
        val vapid = appServerKey?.let { encodeKey(it) }
        val pending = PendingRegistration(contextId)
        pendingRegistrations[instance] = pending
        val endpoint = try {
            UnifiedPush.register(
                context,
                instance,
                messageForDistributor = distributorLabel(scopeUrl),
                vapid = vapid,
            )
            withTimeoutOrNull(REGISTER_TIMEOUT_MS.milliseconds) { pending.endpoint.await() }
        } finally {
            pendingRegistrations.remove(instance)
        }
        if (endpoint?.pubKeySet == null) {
            UnifiedPush.unregister(context, instance)
            return null
        }

        val entity = PushSubscriptionEntity(
            instance = instance,
            contextId = contextId,
            scope = scopeUrl,
            endpoint = endpoint.url,
            appServerKey = vapid,
        )
        if (!DataManager.upsertPushSubscription(entity)) {
            UnifiedPush.unregister(context, instance)
            return null
        }
        if (clearsOf(contextId) != clearsBefore) {
            removeRegistration(context, entity)
            return null
        }
        return entity.toWebPushSubscription(context)
    }

    private suspend fun getSubscription(context: Context, scopeUrl: String): WebPushSubscription? {
        DataManager.awaitReady()
        val entity = DataManager.pushSubscriptionByScope(scopeUrl) ?: return null
        val subscription = entity.toWebPushSubscription(context)
        if (subscription == null) removeRegistration(context, entity)
        return subscription
    }

    private suspend fun unsubscribe(context: Context, scopeUrl: String) {
        DataManager.awaitReady()
        val entity = DataManager.pushSubscriptionByScope(scopeUrl) ?: return
        removeRegistration(context, entity)
    }

    suspend fun resetSite(
        context: Context,
        permission: ContentPermission?,
        subscription: PushSubscriptionEntity?,
    ) {
        subscription?.let { removeRegistration(context, it) }
        val permissions = when {
            permission != null -> listOf(permission)
            subscription != null -> notificationPermissions(
                ContentPermissionStore.forOrigin(
                    context,
                    scopeOrigin(subscription.scope),
                    subscription.contextId,
                )
            )

            else -> return
        }
        ContentPermissionStore.neutralize(context, permissions)
    }

    fun onContextCleared(context: Context, contextId: String) {
        val appContext = context.applicationContext
        App.appScope.launch(Dispatchers.Main.immediate) {
            clearContext(appContext, contextId) { it.contextId == contextId }
            WebNotificationBridge.removeChannel(appContext, contextId)
        }
    }

    fun onAllContextsCleared(context: Context) {
        val appContext = context.applicationContext
        App.appScope.launch(Dispatchers.Main.immediate) { reset(appContext) }
    }

    suspend fun getNotificationPermissions(context: Context): List<ContentPermission> =
        notificationPermissions(ContentPermissionStore.all(context))
            .filter { !it.privateMode && it.value != ContentPermissionStore.UNDECIDED }

    private suspend fun clearContext(
        context: Context,
        contextId: String?,
        matches: (ContentPermission) -> Boolean,
    ) {
        clears.merge(contextId ?: ALL_CONTEXTS, 1, Int::plus)
        DataManager.awaitReady()
        pendingRegistrations.values
            .filter { contextId == null || it.contextId == contextId }
            .forEach { it.endpoint.complete(null) }
        subscriptionsForContext(contextId).forEach { removeRegistration(context, it) }
        resetMatchingPermissions(context, matches)
    }

    private suspend fun subscriptionsForContext(contextId: String?): List<PushSubscriptionEntity> =
        contextId
            ?.let { DataManager.pushSubscriptionsForContext(it) }
            ?: DataManager.pushSubscriptions()

    private suspend fun removeRegistration(context: Context, entity: PushSubscriptionEntity) {
        withContext(Dispatchers.IO) { UnifiedPush.unregister(context, entity.instance) }
        DataManager.removePushSubscription(entity.instance)
    }

    private suspend fun resetMatchingPermissions(
        context: Context,
        matches: (ContentPermission) -> Boolean,
    ) {
        ContentPermissionStore.neutralize(
            context,
            notificationPermissions(ContentPermissionStore.all(context)).filter(matches),
        )
    }

    private fun notificationPermissions(
        permissions: List<ContentPermission>,
    ): List<ContentPermission> = permissions.filter {
        it.permission == GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION
    }

    suspend fun reconcile(context: Context) {
        DataManager.awaitReady()
        val subscriptions = DataManager.pushSubscriptions()
        if (subscriptions.isEmpty()) return
        if (!AppPrefs.isPushEnabled(context)) {
            // Turning notifications off was cut short.
            reset(context)
            return
        }
        // Null already means "uninstalled": getSavedDistributor resolves against the installed
        // distributors and drops the saved one when its package is gone.
        val saved = withContext(Dispatchers.IO) { UnifiedPush.getSavedDistributor(context) }
        if (saved != null) {
            subscriptions.forEach { reRegister(context, it) }
            return
        }
        withContext(Dispatchers.IO) { UnifiedPush.removeDistributor(context) }
        subscriptions.forEach { removeRegistration(context, it) }
    }

    suspend fun switchDistributor(context: Context, distributor: String) {
        withContext(Dispatchers.IO) { UnifiedPush.saveDistributor(context, distributor) }
        DataManager.pushSubscriptions().forEach { reRegister(context, it) }
    }

    suspend fun reset(context: Context) {
        withContext(Dispatchers.IO) { UnifiedPush.removeDistributor(context) }
        clearContext(context, null) { true }
    }

    fun matchesScope(permission: ContentPermission, scopeUrl: String): Boolean =
        scopeOrigin(permission.uri) == scopeOrigin(scopeUrl) &&
                permission.contextId.orEmpty() == scopeContextId(scopeUrl).orEmpty()

    private fun reRegister(context: Context, entity: PushSubscriptionEntity) {
        UnifiedPush.register(
            context,
            entity.instance,
            messageForDistributor = distributorLabel(entity.scope),
            vapid = entity.appServerKey,
        )
    }

    fun onNewEndpoint(context: Context, endpoint: PushEndpoint, instance: String) {
        pendingRegistrations[instance]?.let {
            it.endpoint.complete(endpoint)
            return
        }
        App.appScope.launch(Dispatchers.Main.immediate) {
            DataManager.awaitReady()
            val existing = DataManager.pushSubscription(instance)
            if (existing == null) {
                UnifiedPush.unregister(context, instance)
                return@launch
            }
            if (endpoint.pubKeySet == null) return@launch
            if (existing.endpoint == endpoint.url) return@launch
            // Stored only once the site can be told: the next reconcile then brings it up again.
            if (!prepareWorker(context, existing.scope)) return@launch
            if (DataManager.pushSubscription(instance) == null) return@launch
            if (!DataManager.updatePushEndpoint(instance, endpoint.url)) return@launch
            notifySubscriptionChanged(context, existing.scope)
        }
    }

    fun onMessage(context: Context, content: ByteArray, instance: String) {
        App.appScope.launch(Dispatchers.Main.immediate) {
            // Before the lookup: the delivery app holds Peel in the foreground only briefly.
            val hold = PushWakeService.hold(context)
            var scope: String? = null
            try {
                DataManager.awaitReady()
                if (!AppPrefs.isPushEnabled(context)) return@launch
                val entity = DataManager.pushSubscription(instance) ?: return@launch
                if (!prepareWorker(context, entity.scope)) return@launch
                // Notifications can have been turned off during the wait.
                if (DataManager.pushSubscription(instance) == null || !AppPrefs.isPushEnabled(context)) return@launch
                scope = entity.scope
                GeckoRuntimeProvider.getRuntime(context)
                    .webPushController
                    .onPushEvent(entity.scope, content)
            } finally {
                PushWakeService.resolve(hold, scope)
            }
        }
    }

    private fun notifySubscriptionChanged(context: Context, scope: String) {
        GeckoRuntimeProvider.getRuntime(context).webPushController.onSubscriptionChanged(scope)
    }

    private suspend fun prepareWorker(context: Context, scope: String): Boolean =
        prepareWorkerIn(context, scopeContextId(scope))

    /**
     * To be called before anything that starts a site's service worker in [contextId]: its requests
     * need the sandbox's route. False when they would go around the proxy.
     */
    suspend fun prepareWorkerIn(context: Context, contextId: String?): Boolean =
        (withTimeoutOrNull(WORKER_READY_MS.milliseconds) {
            GeckoRuntimeProvider.hooks.prepareEngine(context, contextId)
        } == true).also { ready ->
            if (!ready) Log.w(TAG, "proxy not ready, service worker not started")
        }

    fun onUnregistered(context: Context, instance: String) {
        pendingRegistrations[instance]?.endpoint?.complete(null)
        App.appScope.launch(Dispatchers.Main.immediate) {
            DataManager.awaitReady()
            val entity = DataManager.pushSubscription(instance)
            if (!DataManager.removePushSubscription(instance)) return@launch
            // Without its proxy the site is not told, and finds out the next time it is open.
            entity?.takeIf { prepareWorker(context, it.scope) }
                ?.let { notifySubscriptionChanged(context, it.scope) }
        }
    }

    fun onRegistrationFailed(instance: String) {
        pendingRegistrations[instance]?.endpoint?.complete(null)
    }

    fun isLocalDelivery(context: Context): Boolean =
        UnifiedPush.getSavedDistributor(context) == null

    fun scopeUrlWithoutAttrs(scopeUrl: String): String = scopeUrl.substringBefore(ATTRS_SEPARATOR)

    fun scopeOrigin(scopeUrl: String): String {
        val uri = scopeUrlWithoutAttrs(scopeUrl).toUri()
        val port = uri.port.takeIf { it != -1 }?.let { ":$it" }.orEmpty()
        return "${uri.scheme}://${uri.host}$port"
    }

    fun scopeSite(scopeUrl: String): String =
        scopeOrigin(scopeUrl) + "^" + scopeContextId(scopeUrl).orEmpty()

    fun scopeHost(scopeUrl: String): String? =
        runCatching { scopeUrlWithoutAttrs(scopeUrl).toUri().host }.getOrNull()

    private fun distributorLabel(scopeUrl: String): String? {
        val owner = scopeContextId(scopeUrl)?.let(DataManager::sandboxOwner)
        return (owner as? IconOwner)?.title ?: scopeHost(scopeUrl)
    }

    fun scopeContextId(scopeUrl: String): String? {
        val suffix = scopeUrl.substringAfter(ATTRS_SEPARATOR, "")
        if (suffix.isEmpty()) return null
        val encoded = suffix.split('&')
            .firstOrNull { it.startsWith(CONTEXT_ID_ATTR) }
            ?.substringAfter('=')
            ?: return null
        return decodeGeckoContextId(encoded)
    }

    private fun isPrivateScope(scopeUrl: String): Boolean {
        val suffix = scopeUrl.substringAfter(ATTRS_SEPARATOR, "")
        return suffix.split('&').any { it.startsWith("privateBrowsingId=") && !it.endsWith("=0") }
    }

    private fun isEphemeralScope(scopeUrl: String): Boolean {
        val contextId = scopeContextId(scopeUrl) ?: return false
        return DataManager.effectiveSandbox(contextId)?.ephemeralContextId != null
    }

    private fun decodeGeckoContextId(encoded: String): String? {
        if (!encoded.startsWith(GECKO_CONTEXT_PREFIX)) return null
        if (encoded == GECKO_CONTEXT_EMPTY) return null
        return runCatching {
            String(
                BigInteger(encoded.removePrefix(GECKO_CONTEXT_PREFIX), 16).toByteArray(),
                Charsets.UTF_8
            )
        }.getOrNull()
    }

    private fun PushSubscriptionEntity.toWebPushSubscription(context: Context): WebPushSubscription? {
        val keys = DefaultKeyManager(context).getPublicKeySet(instance) ?: return null
        return WebPushSubscription(
            scope,
            endpoint,
            appServerKey?.let { decodeKey(it) },
            decodeKey(keys.pubKey),
            decodeKey(keys.auth),
        )
    }

    private fun encodeKey(raw: ByteArray): String =
        Base64.encodeToString(raw, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    private fun decodeKey(encoded: String): ByteArray =
        Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    private const val ALL_CONTEXTS = "*"
    private const val ATTRS_SEPARATOR = '^'
    private const val CONTEXT_ID_ATTR = "geckoViewUserContextId="
    private const val GECKO_CONTEXT_PREFIX = "gvctx"
    private const val GECKO_CONTEXT_EMPTY = "gvctxempty"
    private const val REGISTER_TIMEOUT_MS = 10_000L

    private const val TAG = "PushBridge"
    private const val WORKER_READY_MS = 15_000L
}
