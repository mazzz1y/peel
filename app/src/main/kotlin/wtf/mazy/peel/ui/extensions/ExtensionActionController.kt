package wtf.mazy.peel.ui.extensions

import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension
import wtf.mazy.peel.gecko.GeckoRuntimeProvider
import wtf.mazy.peel.gecko.SandboxSession
import wtf.mazy.peel.gecko.SessionHandoff
import wtf.mazy.peel.util.ForegroundActivityTracker

class ExtensionActionController(
    private val activity: FragmentActivity,
    private val ownerUuid: () -> String? = { null },
    private val onCloseTab: () -> Unit,
    private val onExtensionsReady: ((hasExtensions: Boolean) -> Unit)? = null,
) {
    data class Entry(
        val extension: WebExtension,
        val display: WebExtension.Action,
        val clickable: WebExtension.Action,
    )

    private val overrides = mutableMapOf<String, WebExtension.Action>()
    private class Binding(val extension: WebExtension, val session: GeckoSession, val withActions: Boolean)

    private val bindings = mutableListOf<Binding>()
    private val sessionDelegate = SessionActionDelegate()
    private val sessionTabDelegate = SessionTabBoundDelegate()
    private var liveExtensions: List<WebExtension> = emptyList()
    private var currentContextId: String? = null
    private var currentPrivateMode: Boolean = false
    private var attachJob: Job? = null

    fun snapshot(): List<Entry> {
        return liveExtensions.mapNotNull { ext ->
            if (!ext.metaData.enabled) return@mapNotNull null
            val defaultAction = defaults[ext.id] ?: return@mapNotNull null
            val override = overrides[ext.id]
            val merged = override?.withDefault(defaultAction) ?: defaultAction
            if (merged.enabled == false) null else Entry(
                extension = ext,
                display = merged,
                clickable = override ?: defaultAction,
            )
        }.sortedWith(
            compareByDescending<Entry> { it.display.badgeText?.trim()?.toIntOrNull() ?: 0 }
                .thenBy { it.extension.metaData.name ?: it.extension.id },
        )
    }

    fun attach(session: GeckoSession) {
        detach()
        currentContextId = session.settings.contextId
        currentPrivateMode = session.settings.usePrivateMode
        active = this

        bindSessionDelegates(session, managedExtensions.values, withActions = true)

        attachJob = activity.lifecycleScope.launch {
            val extensions = GeckoRuntimeProvider.listUserExtensionsOrNull(activity) ?: return@launch
            liveExtensions = extensions
            hasExtensions = extensions.isNotEmpty()
            onExtensionsReady?.invoke(hasExtensions)
            defaults.keys.retainAll(extensions.mapTo(mutableSetOf()) { it.id })

            bindSessionDelegates(session, extensions, withActions = true)
        }
    }

    /**
     * Lets extensions update and close the tab of one of their own pages. Their buttons and popups
     * stay with the web app's window, so this controller does not become the active one.
     */
    fun attachTabDelegates(session: GeckoSession) {
        detach()
        bindSessionDelegates(session, managedExtensions.values, withActions = false)
        attachJob = activity.lifecycleScope.launch {
            val extensions = GeckoRuntimeProvider.listUserExtensionsOrNull(activity) ?: return@launch
            bindSessionDelegates(session, extensions, withActions = false)
        }
    }

    private fun bindSessionDelegates(
        session: GeckoSession,
        extensions: Collection<WebExtension>,
        withActions: Boolean,
    ) {
        val controller = session.webExtensionController
        val bound = bindings.mapTo(mutableSetOf()) { it.extension.id }
        for (ext in extensions) {
            if (!bound.add(ext.id)) continue
            if (withActions) controller.setActionDelegate(ext, sessionDelegate)
            controller.setTabDelegate(ext, sessionTabDelegate)
            bindings += Binding(ext, session, withActions)
        }
    }

    fun detach() {
        attachJob?.cancel()
        attachJob = null
        for (binding in bindings) {
            val controller = binding.session.webExtensionController
            if (binding.withActions) controller.setActionDelegate(binding.extension, null)
            controller.setTabDelegate(binding.extension, null)
        }
        bindings.clear()
        overrides.clear()
        liveExtensions = emptyList()
        currentContextId = null
        currentPrivateMode = false
        if (active === this) active = null
    }

    private fun mainSession(): GeckoSession? = bindings.firstOrNull()?.session

    private fun createPopupSession(extension: WebExtension): GeckoResult<GeckoSession> {
        val session = SandboxSession(buildAuxiliarySettings())
        GeckoRuntimeProvider.open(session, activity)
        val shown = showPage(session, extension.metaData.name ?: extension.id)
        if (!shown) {
            session.close()
            return GeckoResult.fromValue(null)
        }
        return GeckoResult.fromValue(session)
    }

    private fun buildAuxiliarySettings(): GeckoSessionSettings =
        GeckoSessionSettings.Builder()
            .apply { currentContextId?.let { contextId(it) } }
            .usePrivateMode(currentPrivateMode)
            .build()

    private fun showPage(session: GeckoSession, title: String): Boolean =
        launchSessionPage(activity, session, this, title)

    private inner class SessionActionDelegate : WebExtension.ActionDelegate {
        override fun onBrowserAction(
            extension: WebExtension,
            session: GeckoSession?,
            action: WebExtension.Action,
        ) {
            overrides[extension.id] = action
        }

        override fun onPageAction(
            extension: WebExtension,
            session: GeckoSession?,
            action: WebExtension.Action,
        ) {
            overrides[extension.id] = action
        }

        override fun onTogglePopup(
            extension: WebExtension,
            action: WebExtension.Action,
        ): GeckoResult<GeckoSession> = createPopupSession(extension)

        override fun onOpenPopup(
            extension: WebExtension,
            action: WebExtension.Action,
        ): GeckoResult<GeckoSession> = createPopupSession(extension)
    }

    private inner class SessionTabBoundDelegate : WebExtension.SessionTabDelegate {
        override fun onUpdateTab(
            extension: WebExtension,
            targetSession: GeckoSession,
            details: WebExtension.UpdateTabDetails,
        ): GeckoResult<AllowOrDeny> = GeckoResult.fromValue(AllowOrDeny.ALLOW)

        override fun onCloseTab(
            source: WebExtension?,
            targetSession: GeckoSession,
        ): GeckoResult<AllowOrDeny> {
            onCloseTab()
            return GeckoResult.fromValue(AllowOrDeny.ALLOW)
        }
    }

    companion object {
        @Volatile
        private var active: ExtensionActionController? = null

        @Volatile
        var hasExtensions: Boolean = false
            private set

        @Volatile
        var extensionsChanged: Boolean = false

        private val defaults = mutableMapOf<String, WebExtension.Action>()
        private val managedExtensions = mutableMapOf<String, WebExtension>()

        private val globalActionDelegate = object : WebExtension.ActionDelegate {
            override fun onBrowserAction(
                extension: WebExtension,
                session: GeckoSession?,
                action: WebExtension.Action,
            ) {
                defaults[extension.id] = action
            }

            override fun onPageAction(
                extension: WebExtension,
                session: GeckoSession?,
                action: WebExtension.Action,
            ) {
                defaults[extension.id] = action
            }

            override fun onTogglePopup(
                extension: WebExtension,
                action: WebExtension.Action,
            ): GeckoResult<GeckoSession>? = active?.createPopupSession(extension)

            override fun onOpenPopup(
                extension: WebExtension,
                action: WebExtension.Action,
            ): GeckoResult<GeckoSession>? = active?.createPopupSession(extension)
        }

        private val globalTabDelegate = object : WebExtension.TabDelegate {
            override fun onNewTab(
                source: WebExtension,
                createDetails: WebExtension.CreateTabDetails,
            ): GeckoResult<GeckoSession>? {
                createDetails.url ?: return null
                val host = active?.activity
                    ?: ForegroundActivityTracker.current as? FragmentActivity
                    ?: return null
                val owner = active
                val session = SandboxSession(buildSheetSessionSettings(owner))
                val title = source.metaData.name ?: source.id
                if (!launchSessionPage(host, session, owner, title)) {
                    session.close()
                    return null
                }
                return GeckoResult.fromValue(session)
            }

            override fun onOpenOptionsPage(source: WebExtension) {
                val host = active?.activity
                    ?: ForegroundActivityTracker.current as? FragmentActivity
                    ?: return
                host.runOnUiThread {
                    host.startActivity(
                        ExtensionPageLaunch.intentForExtension(host, source.id)
                    )
                }
            }
        }

        // The page host re-activates the main tab when it closes so extension state (badges,
        // popups) resumes targeting the web app's session.
        private fun launchSessionPage(
            host: FragmentActivity,
            session: GeckoSession,
            owner: ExtensionActionController?,
            title: String,
        ): Boolean {
            val onClose = owner?.mainSession()?.let { main ->
                val controller = GeckoRuntimeProvider.getRuntime(host).webExtensionController
                ({ controller.setTabActive(main, true) })
            }
            val key = SessionHandoff.put(session, onClose)
            val launched = runCatching {
                host.startActivity(
                    ExtensionPageLaunch.intentForSession(host, key, title, owner?.ownerUuid?.invoke())
                )
            }.isSuccess
            if (!launched) SessionHandoff.take(key)
            return launched
        }

        private fun buildSheetSessionSettings(
            owner: ExtensionActionController?,
        ): GeckoSessionSettings = GeckoSessionSettings.Builder()
            .apply { owner?.currentContextId?.let { contextId(it) } }
            .usePrivateMode(owner?.currentPrivateMode == true)
            .build()

        fun setActive(instance: ExtensionActionController) {
            active = instance
        }

        fun ensureExtensionDelegatesRegistered(extensions: List<WebExtension>) {
            applyGlobalDelegates(extensions)
        }

        private fun applyGlobalDelegates(extensions: List<WebExtension>) {
            managedExtensions.keys.retainAll(extensions.mapTo(mutableSetOf()) { it.id })
            for (ext in extensions) {
                if (ext.id in managedExtensions) continue
                ext.setActionDelegate(globalActionDelegate)
                ext.tabDelegate = globalTabDelegate
                managedExtensions[ext.id] = ext
            }
        }
    }
}
