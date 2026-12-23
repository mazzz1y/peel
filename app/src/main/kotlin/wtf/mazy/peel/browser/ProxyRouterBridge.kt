package wtf.mazy.peel.browser

import android.content.Context
import androidx.annotation.CheckResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension
import wtf.mazy.peel.gecko.GeckoRuntimeProvider
import wtf.mazy.peel.model.ContainerRoutes
import wtf.mazy.peel.model.DataManager
import wtf.mazy.peel.model.Proxy
import wtf.mazy.peel.model.ProxyRoute

object ProxyRouterBridge : ExtensionSyncBridge<Map<String, Map<String, Any?>>>(
    tag = "ProxyRouterBridge",
    nativeApp = "proxyRouter",
    ackType = "routes-ack",
) {

    private const val CONTAINER_PREFIX = "firefox-container-"
    private val DIRECT = mapOf<String, Any?>("type" to "direct")

    override suspend fun installExtension(context: Context): WebExtension? =
        GeckoRuntimeProvider.ensureProxyRouterExtension(context)

    override fun hasWork(snapshot: Map<String, Map<String, Any?>>): Boolean = snapshot.isNotEmpty()

    @CheckResult
    suspend fun awaitRoutesReady(contextId: String?): Boolean {
        // A route changed just now may still be on its way: an earlier table's ack is not this one's.
        withContext(Dispatchers.Main) { push(force = false) }
        return contextId == null || !hasProxiedRoute(contextId) || (awaitReady() && !failed)
    }

    private fun hasProxiedRoute(contextId: String): Boolean {
        val cfg = buildSnapshot()[CONTAINER_PREFIX + contextId] ?: return false
        return cfg !== DIRECT
    }

    override fun payload(seq: Long, snapshot: Map<String, Map<String, Any?>>): JSONObject {
        val routesJson = JSONObject()
        for ((storeId, cfg) in snapshot) {
            routesJson.put(storeId, configToJson(cfg))
        }
        return JSONObject()
            .put("cmd", "set-routes")
            .put("seq", seq)
            .put("routes", routesJson)
    }

    override fun buildSnapshot(): Map<String, Map<String, Any?>> {
        val state = DataManager.state.value
        val proxies = state.proxies.associateBy { it.uuid }
        return ContainerRoutes.of(state, DataManager.transientWebAppList)
            .entries
            .associate { (contextId, route) ->
                CONTAINER_PREFIX + contextId to when (route) {
                    ProxyRoute.Direct -> DIRECT
                    is ProxyRoute.Via -> proxyToMap(proxies.getValue(route.proxyUuid))
                }
            }
    }

    private fun proxyToMap(proxy: Proxy): Map<String, Any?> = buildMap {
        put("type", typeString(proxy.type))
        put("host", proxy.host)
        put("port", proxy.port)
        proxy.username?.takeIf { it.isNotEmpty() }?.let { put("username", it) }
        proxy.password?.takeIf { it.isNotEmpty() }?.let { put("password", it) }
        put("remoteDns", proxy.remoteDns)
        if (proxy.bypassList.isNotEmpty()) put("bypass", proxy.bypassList.toList())
    }

    private fun configToJson(cfg: Map<String, Any?>): JSONObject {
        val obj = JSONObject()
        for ((k, v) in cfg) {
            when (v) {
                is List<*> -> {
                    val arr = JSONArray()
                    for (item in v) if (item != null) arr.put(item)
                    obj.put(k, arr)
                }

                null -> {}
                else -> obj.put(k, v)
            }
        }
        return obj
    }

    private fun typeString(type: Int): String = when (type) {
        Proxy.TYPE_HTTP -> "http"
        Proxy.TYPE_HTTPS -> "https"
        Proxy.TYPE_SOCKS4 -> "socks4"
        Proxy.TYPE_SOCKS5 -> "socks5"
        else -> "http"
    }
}
