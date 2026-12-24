package wtf.mazy.peel.gecko

import android.content.Context
import org.mozilla.geckoview.GeckoRuntime

/** What the layers above the engine do as it starts and as its sandboxes are cleared. */
interface GeckoRuntimeHooks {
    fun onRuntimeCreated(runtime: GeckoRuntime, context: Context)

    /** False when requests from [contextId] would go around its proxy. */
    suspend fun prepareEngine(context: Context, contextId: String?): Boolean

    fun onSandboxCleared(context: Context, contextId: String)

    fun onAllSandboxesCleared(context: Context)
}
