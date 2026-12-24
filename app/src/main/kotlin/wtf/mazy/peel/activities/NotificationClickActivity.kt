package wtf.mazy.peel.activities

import android.os.Bundle
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.mozilla.geckoview.WebNotification
import wtf.mazy.peel.gecko.GeckoRuntimeProvider
import wtf.mazy.peel.model.DataManager
import wtf.mazy.peel.push.NotificationClickCoordinator
import wtf.mazy.peel.push.NotificationClickLaunch
import wtf.mazy.peel.push.PushBridge
import wtf.mazy.peel.push.WebNotificationBridge
import wtf.mazy.peel.ui.common.DataRoutingScreen
import wtf.mazy.peel.ui.common.PeelActivity
import wtf.mazy.peel.util.BrowserLauncher

class NotificationClickActivity : PeelActivity(), DataRoutingScreen {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tag = intent.getStringExtra(NotificationClickLaunch.EXTRA_TAG)
        val webAppUuid = intent.getStringExtra(NotificationClickLaunch.EXTRA_WEBAPP_UUID)
        val origin = intent.getStringExtra(NotificationClickLaunch.EXTRA_ORIGIN)
        val sandbox = NotificationClickLaunch.sandbox(intent)
        GeckoRuntimeProvider.initAsync(this, warmUp = false)
        val fallback = IntentCompat.getParcelableExtra(
            intent, NotificationClickLaunch.EXTRA_NOTIFICATION, WebNotification::class.java,
        )
        lifecycleScope.launch {
            DataManager.awaitReady()
            // Without a sandbox there is no proxy to wait for.
            val contextId = sandbox?.contextId
            val click = contextId == null ||
                    PushBridge.prepareWorkerIn(this@NotificationClickActivity, contextId)
            val webApp = webAppUuid?.let {
                DataManager.ensureWebAppLoaded(it)
                DataManager.webApp(it)
            }?.takeIf { app ->
                // Moved to another sandbox since, it no longer has the session that notified.
                sandbox == null || DataManager.effectiveSandbox(app).holds(sandbox.contextId)
            }
            // Only for a click that is made: another site's service worker could take it for its own.
            val pending = if (click) NotificationClickCoordinator.record(webApp?.uuid, sandbox) else null
            tag?.let {
                WebNotificationBridge.onNotificationOpened(
                    this@NotificationClickActivity,
                    it,
                    click,
                    fallback
                )
            }
            when {
                webApp != null -> BrowserLauncher.launch(webApp, this@NotificationClickActivity)
                origin != null &&
                        (pending == null || !NotificationClickCoordinator.serviceWorkerWillNavigate(pending)) ->
                    startActivity(
                        NotificationClickLaunch.listIntent(this@NotificationClickActivity, origin, sandbox)
                    )
            }
            finish()
        }
    }
}
