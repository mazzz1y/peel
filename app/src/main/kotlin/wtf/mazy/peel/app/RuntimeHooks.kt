package wtf.mazy.peel.app

import android.content.Context
import org.mozilla.geckoview.GeckoRuntime
import wtf.mazy.peel.browser.PeelOrientationDelegate
import wtf.mazy.peel.browser.prepareEngine as prepareBrowserEngine
import wtf.mazy.peel.gecko.GeckoRuntimeHooks
import wtf.mazy.peel.push.PushBridge
import wtf.mazy.peel.push.ServiceWorkerBridge
import wtf.mazy.peel.push.WebNotificationBridge

object RuntimeHooks : GeckoRuntimeHooks {

    override fun onRuntimeCreated(runtime: GeckoRuntime, context: Context) {
        runtime.orientationController.delegate = PeelOrientationDelegate
        PushBridge.attach(runtime, context)
        WebNotificationBridge.attach(runtime, context)
        ServiceWorkerBridge.attach(runtime, context)
    }

    override suspend fun prepareEngine(context: Context, contextId: String?): Boolean =
        prepareBrowserEngine(context, contextId)

    override fun onSandboxCleared(context: Context, contextId: String) =
        PushBridge.onContextCleared(context, contextId)

    override fun onAllSandboxesCleared(context: Context) =
        PushBridge.onAllContextsCleared(context)
}
