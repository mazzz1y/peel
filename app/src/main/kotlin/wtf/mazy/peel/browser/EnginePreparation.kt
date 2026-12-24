package wtf.mazy.peel.browser

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import wtf.mazy.peel.gecko.GeckoRuntimeProvider
import wtf.mazy.peel.model.DataManager

/**
 * Brings proxy routes and trusted certificates into the engine before a session's first load.
 * False when [contextId] goes through a proxy that is not in place, so loading would bypass it.
 */
suspend fun prepareEngine(context: Context, contextId: String?): Boolean {
    // A settings screen restored on its own has no window yet, and the router starts with the first.
    withContext(Dispatchers.Main) {
        DataManager.awaitReady()
        GeckoRuntimeProvider.startWindowIfNone(context)
    }
    ProxyRouterBridge.ensure(context)
    if (!ProxyRouterBridge.awaitRoutesReady(contextId)) return false
    CertStoreBridge.ensure(context)
    CertStoreBridge.awaitCertsReady()
    return true
}
