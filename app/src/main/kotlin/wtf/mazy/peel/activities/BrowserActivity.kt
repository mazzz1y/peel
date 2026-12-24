package wtf.mazy.peel.activities

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.StorageController
import wtf.mazy.peel.R
import wtf.mazy.peel.browser.BaseSessionHost
import wtf.mazy.peel.browser.DownloadService
import wtf.mazy.peel.browser.HistorySnapshot
import wtf.mazy.peel.browser.PeelContentDelegate
import wtf.mazy.peel.browser.PeelNavigationDelegate
import wtf.mazy.peel.browser.PeelPermissionDelegate
import wtf.mazy.peel.browser.PeelPromptDelegate
import wtf.mazy.peel.browser.PeelTranslationDelegate
import wtf.mazy.peel.browser.StartLoad
import wtf.mazy.peel.browser.StartupAuthReturnTracker
import wtf.mazy.peel.browser.prepareEngine
import wtf.mazy.peel.gecko.ContentPermissionStore
import wtf.mazy.peel.gecko.GeckoRuntimeProvider
import wtf.mazy.peel.gecko.SessionHostRegistry
import wtf.mazy.peel.media.MediaPlaybackManager
import wtf.mazy.peel.model.DataManager
import wtf.mazy.peel.model.EffectiveSandbox
import wtf.mazy.peel.model.EffectiveSettings
import wtf.mazy.peel.model.WebApp
import wtf.mazy.peel.ui.browser.AppLockController
import wtf.mazy.peel.ui.browser.AutoReloadController
import wtf.mazy.peel.ui.browser.VideoPipController
import wtf.mazy.peel.ui.extensions.ExtensionActionController
import wtf.mazy.peel.util.BrowserLauncher
import wtf.mazy.peel.util.Const
import wtf.mazy.peel.util.isAutomotiveHost
import wtf.mazy.peel.util.isSameCanonicalHost
import wtf.mazy.peel.util.isSingleWindowHost
import wtf.mazy.peel.util.toast
import wtf.mazy.peel.util.webAppUuid

class BrowserActivity : BaseSessionHost() {
    override var webAppUuid: String? = null
        private set(value) {
            field?.takeIf { it != value }?.let(DataManager::removeTransientWebApp)
            field = value
        }

    override val ownerWebAppUuid: String?
        get() = webAppUuid

    override val activeTranslateTarget: String?
        get() = translationDelegate?.lastTranslationState
            ?.requestedTranslationPair?.toLanguage

    private var historyPurged = false
    override var canGoBack: Boolean = false
        set(value) {
            if (historyPurged && value) return
            field = value
            updateBackCallbackEnabled()
        }

    @Volatile
    var currentUrl = ""

    init {
        currentlyReloading = true
    }

    private var launchedFromMenu = false

    private val mainHandler = Handler(Looper.getMainLooper())

    private var backgroundKeepActive = false
    private val keepSessionActiveTick = object : Runnable {
        override fun run() {
            val session = geckoSession ?: return
            // GeckoView calls GeckoSession.setActive(false) when the Surface is destroyed on
            // backgrounding (private Display callback we can't override). Re-assert it so the
            // docshell stays active and Gecko doesn't throttle background rAF/timers — which is
            // what lets a web player's autoplay-next countdown keep running. setActive is a cheap,
            // surface-independent event dispatch, so re-asserting is safe and idempotent.
            session.setActive(true)
            mainHandler.postDelayed(this, KEEP_ACTIVE_INTERVAL_MS)
        }
    }

    // A removed web app's window closes after the removal is stored; until it is gone, the
    // engine can still call in, so the last value it saw stands in.
    private var lastWebApp: WebApp? = null

    private val webApp: WebApp
        get() {
            val uuid = webAppUuid!!
            val current = DataManager.webApp(uuid) ?: lastWebApp?.takeIf { it.uuid == uuid }
            return current!!.also { lastWebApp = it }
        }

    private lateinit var permissionDelegate: PeelPermissionDelegate
    private lateinit var promptDelegate: PeelPromptDelegate

    private val downloadCompleteReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val uriString = intent.getStringExtra(DownloadService.EXTRA_URI) ?: return
            val mimeType = intent.getStringExtra(DownloadService.EXTRA_MIME_TYPE)
            val notificationId = intent.getIntExtra(DownloadService.EXTRA_NOTIFICATION_ID, -1)
            showDownloadSnackbar(uriString.toUri(), mimeType, notificationId)
        }
    }

    private var pageLoadHandled = false
    private var pendingSessionRecovery = false
    private var isShown = false
    private var crashRecoveryCount = 0
    private var lastCrashAt = 0L
    private var mediaPlaybackManager: MediaPlaybackManager? = null
    private var sessionSetupJob: Job? = null
    private val startLoad = StartLoad()
    private lateinit var startupAuthReturnTracker: StartupAuthReturnTracker
    private var isStartupAuthTrackingActive = true

    private var cachedSettings: EffectiveSettings? = null
    private var isStartupComplete = false
    private var lastTranslatorEnabled: Boolean? = null

    private val appLock by lazy {
        AppLockController(
            activity = this,
            ownerUuid = { webAppUuid },
            isProtected = { cachedSettings?.biometricProtection == true },
            content = { browserContent },
            onSuccess = {
                if (pendingSessionRecovery) {
                    recoverSession()
                } else if (!pageLoadHandled) {
                    launchSessionExtensionsAndLoad(
                        effectiveSettings,
                        sharedUrlFromIntent() ?: webApp.baseUrl
                    )
                } else {
                    restoreSystemBarColors()
                }
            },
            onFailure = { finish() },
        )
    }

    private val videoPip by lazy {
        VideoPipController(
            activity = this,
            allowed = { isStartupComplete && !isSingleWindowHost() && effectiveSettings.backgroundMediaPlayback },
            fullscreen = { isWebFullscreen },
            videoView = { geckoView },
        )
    }

    private val autoReloadController = AutoReloadController(
        mainHandler = mainHandler,
        onReload = {
            currentlyReloading = true
            reloadCurrentPage(byUser = false)
        },
    )

    override val showToolbar: Boolean = false
    override val isBrowserHost: Boolean = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sanitizeExternalIntent(intent)
        launchedFromMenu = intent.getBooleanExtra(Const.INTENT_LAUNCHED_FROM_MENU, false)
        webAppUuid = intent.webAppUuid()
        ensureDataReady(webAppUuid, forceReload = false) {
            continueStartupAfterDataReady()
        }
    }

    private fun continueStartupAfterDataReady() {
        if (isFinishing || isDestroyed) return
        if (webAppUuid == null || DataManager.webApp(webAppUuid!!) == null) {
            toast(R.string.webapp_not_found, long = true)
            finishAndRemoveTask()
            return
        }

        loadTranslationSupport()
        cachedSettings = DataManager.effectiveSettings(webApp)
        applyTaskSnapshotProtection()
        setupGeckoView()

        val promptOutcome = appLock.showPromptIfNeeded { systemBarController.resetToTheme() }
        if (promptOutcome == AppLockController.PromptOutcome.UNAVAILABLE) return
        if (promptOutcome == AppLockController.PromptOutcome.NOT_NEEDED) {
            launchSessionExtensionsAndLoad(
                effectiveSettings,
                sharedUrlFromIntent() ?: webApp.baseUrl
            )
        }

        setupBackNavigation()
        isStartupComplete = true
    }

    override fun onStart() {
        super.onStart()
        isShown = true
        appLock.onStart()
        if (!isStartupComplete) return
        stopBackgroundKeepActive()
        if (pendingSessionRecovery) {
            // The lock can have been turned on or off while the window was away.
            reloadEffectiveSettings()
            if (!appLock.isLocked) recoverSession()
        }
        reattachSessionToView()
        if (effectiveSettings.backgroundMediaPlayback) return
        geckoSession?.let { session ->
            session.setActive(true)
            GeckoRuntimeProvider.getRuntime(this)
                .webExtensionController.setTabActive(session, true)
        }
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(
            this, downloadCompleteReceiver,
            IntentFilter(DownloadService.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        val uuid = webAppUuid ?: return
        ExtensionActionController.setActive(extensionActions)
        if (ExtensionActionController.extensionsChanged) {
            ExtensionActionController.extensionsChanged = false
            geckoSession?.let { extensionActions.attach(it) }
        }
        ensureDataReady(uuid, forceReload = true) {
            applyResumedState()
        }
    }

    private fun applyResumedState() {
        if (!isStartupComplete) return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val uuid = webAppUuid ?: return
        if (DataManager.webApp(uuid) == null) {
            finishAndRemoveTask()
            return
        }
        cachedSettings = DataManager.effectiveSettings(webApp)
        videoPip.update()
        val enabled = effectiveSettings.translatorEnabled
        if (enabled != lastTranslatorEnabled) {
            lastTranslatorEnabled = enabled
            if (browserControls != null) rebuildBrowserControls()
        }
        applyVisualSettings(effectiveSettings)

        showBrowserControls()

        val promptOutcome = appLock.showPromptIfNeeded { systemBarController.resetToTheme() }
        if (promptOutcome == AppLockController.PromptOutcome.UNAVAILABLE) return
        if (pendingSessionRecovery && promptOutcome == AppLockController.PromptOutcome.NOT_NEEDED) recoverSession()

        startAutoReload()
    }

    // Not before the first load: its timer would load the page past a proxy that is not ready.
    private fun startAutoReload() {
        if (!startLoad.issued || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        autoReloadController.start(effectiveSettings)
    }

    override fun loadURL(url: String) {
        if (!startLoad.offer(StartLoad.Request(url))) super.loadURL(url)
    }

    override fun loadFresh(url: String) {
        if (!startLoad.offer(StartLoad.Request(url, fresh = true))) super.loadFresh(url)
    }

    override fun onPause() {
        super.onPause()
        try {
            unregisterReceiver(downloadCompleteReceiver)
        } catch (_: Exception) {
        }
        if (!isStartupComplete) return
        hideBrowserControls()
        autoReloadController.stop()
    }

    override fun onShareLongPress(): () -> Unit = ::offerPageInLinkSheet

    override fun onOpenAppList(): (() -> Unit)? =
        if (isSingleWindowHost()) ({ openAppList() }) else null

    override fun onStop() {
        super.onStop()
        isShown = false
        if (isTaskSnapshotProtected) systemBarController.resetToTheme()
        appLock.onStop()
        if (!isStartupComplete) return

        val settings = effectiveSettings
        if (!settings.backgroundMediaPlayback) {
            geckoSession?.setActive(false)
            geckoSession?.let { session ->
                GeckoRuntimeProvider.getRuntime(this)
                    .webExtensionController.setTabActive(session, false)
            }
            geckoView?.releaseSession()
        } else {
            startBackgroundKeepActive()
        }

        permissionDelegate.clearPagePermissions()
    }

    private fun startBackgroundKeepActive() {
        if (backgroundKeepActive) return
        backgroundKeepActive = true
        mainHandler.postDelayed(keepSessionActiveTick, KEEP_ACTIVE_INTERVAL_MS)
    }

    private fun stopBackgroundKeepActive() {
        if (!backgroundKeepActive) return
        backgroundKeepActive = false
        mainHandler.removeCallbacks(keepSessionActiveTick)
    }

    override fun onDestroy() {
        SessionHostRegistry.unregister(this)
        stopBackgroundKeepActive()
        val resolvedWebApp = webAppUuid?.let { DataManager.webApp(it) }
        if (isFinishing && resolvedWebApp != null &&
            DataManager.effectiveSettings(resolvedWebApp).clearCache &&
            !SessionHostRegistry.hasLiveBrowsers
        ) {
            GeckoRuntimeProvider.runtimeOrNull()
                ?.storageController
                ?.clearData(StorageController.ClearFlags.ALL_CACHES)
        }
        closeFindInPage()
        mediaPlaybackManager?.release()
        mediaPlaybackManager = null
        closeGeckoSession()
        geckoView = null
        if (isFinishing) ContentPermissionStore.requestSweep(applicationContext)
        super.onDestroy()
        // A restart after a crash loop comes back to the same one.
        if (isFinishing) webAppUuid?.let { DataManager.removeTransientWebApp(it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        sanitizeExternalIntent(intent)
        setIntent(intent)
        launchedFromMenu = intent.getBooleanExtra(Const.INTENT_LAUNCHED_FROM_MENU, false)
        updateBackCallbackEnabled()

        val newUuid = intent.webAppUuid() ?: return

        if (newUuid == webAppUuid) {
            sharedUrlFromIntent()?.let(::loadURL)
            return
        }

        ensureDataReady(newUuid, forceReload = true) {
            applyLoadedWebAppIntent(newUuid)
        }
    }

    private fun ensureDataReady(uuid: String?, forceReload: Boolean, action: () -> Unit) {
        if (uuid == null) {
            action(); return
        }
        lifecycleScope.launch {
            DataManager.ensureWebAppLoaded(uuid, forceReload = forceReload)
            if (!isFinishing && !isDestroyed) action()
        }
    }

    private fun applyLoadedWebAppIntent(newUuid: String) {
        if (isFinishing || isDestroyed) return
        // A newer intent for another web app came in while this one was looked up.
        if (intent.webAppUuid() != newUuid) return
        if (DataManager.webApp(newUuid) == null) return
        webAppUuid = newUuid
        cachedSettings = DataManager.effectiveSettings(webApp)
        appLock.ownerChanged()
        systemBarController.resetForSwap()

        val settings = effectiveSettings
        configureSession(settings)
        applyVisualSettings(settings)
        applyTaskSnapshotProtection()

        launchSessionExtensionsAndLoad(settings, sharedUrlFromIntent() ?: webApp.baseUrl)
    }

    override val webAppName: String
        get() = webApp.title

    override val persistableWebAppUuid: String?
        get() = webAppUuid?.takeUnless { DataManager.isTransientWebApp(it) }

    override fun reloadEffectiveSettings() {
        val uuid = webAppUuid ?: return
        if (DataManager.webApp(uuid) == null) return
        cachedSettings = DataManager.effectiveSettings(webApp)
        videoPip.update()
    }

    override fun onWebFullscreenEnter() {
        super.onWebFullscreenEnter()
        videoPip.update()
    }

    override fun onWebFullscreenExit() {
        super.onWebFullscreenExit()
        videoPip.onFullscreenVideo(null)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        videoPip.onUserLeaveHint()
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        setVideoPip(inPip)
        if (!inPip) videoPip.update()
    }

    override val effectiveSettings: EffectiveSettings
        get() = cachedSettings ?: DataManager.effectiveSettings(webApp)

    override val baseUrl: String
        get() = webApp.baseUrl

    override val sessionContextId: String?
        get() = DataManager.effectiveSandbox(webApp).contextId
    override val sessionPrivateMode: Boolean
        get() = DataManager.effectiveSandbox(webApp) is EffectiveSandbox.Private

    private fun showDownloadSnackbar(uri: Uri, mimeType: String?, notificationId: Int) {
        val root = findViewById<View>(android.R.id.content)
        Snackbar.make(root, getString(R.string.download_complete), Snackbar.LENGTH_LONG)
            .setAction(getString(R.string.open)) {
                if (notificationId != -1) {
                    (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(
                        notificationId
                    )
                }
                try {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mimeType ?: "application/octet-stream")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                } catch (_: ActivityNotFoundException) {
                    toast(R.string.no_app_found, long = true)
                }
            }
            .show()
    }

    override fun updateSystemBarColors(top: Int, bottom: Int) {
        if (appLock.isPromptActive) return
        super.updateSystemBarColors(top, bottom)
    }

    override fun navigateHome() = loadURL(webApp.baseUrl)

    override fun onLocationChanged(url: String) {
        historyPurged = false
        currentUrl = url
        translationDelegate?.onLocationChanged(url)
        handleStartupAuthHistoryReset(url)
    }

    override fun onPageStarted() {
        pageLoadHandled = false
        permissionDelegate.clearPagePermissions()
        promptDelegate.clearAutoAuth()
        navigationDelegate.resetDialogState()
    }

    override fun onPageFullyLoaded() {
        super.onPageFullyLoaded()
        closeStartupAuthTrackingIfInitialBaseLoaded()
        if (pageLoadHandled || appLock.isPromptActive) return
        pageLoadHandled = true
    }

    override fun onProcessKilled() {
        Log.w(TAG, "content process killed; recovering session")
        // Out of sight, a kill says more about the phone's memory than about the page.
        if (isShown && isCrashLoop()) showCrashRestartDialog() else recoverSession()
    }

    override fun onContentCrashed() {
        Log.w(TAG, "content process crashed; recovering session")
        if (isCrashLoop()) showCrashRestartDialog() else recoverSession()
    }

    // Counted by time, not until the next paint: a page can paint and crash right after, every time.
    private fun isCrashLoop(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastCrashAt > CRASH_LOOP_WINDOW_MS) crashRecoveryCount = 0
        lastCrashAt = now
        crashRecoveryCount += 1
        if (crashRecoveryCount <= CRASH_LOOP_MAX) return false
        Log.w(TAG, "crash loop detected; not recovering")
        return true
    }

    private fun showCrashRestartDialog() {
        if (isFinishing || isDestroyed) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.crash_restart_title)
            .setMessage(R.string.crash_restart_message)
            .setCancelable(false)
            .setPositiveButton(R.string.restart) { _, _ ->
                crashRecoveryCount = 0
                recreate()
            }
            .setNegativeButton(R.string.exit) { _, _ ->
                finish()
            }
            .show()
    }

    private fun recoverSession() {
        if (isFinishing || isDestroyed) return
        if (appLock.isPromptActive) {
            deferRecovery()
            return
        }
        // Android kills background pages for memory; reloading there would only invite the next kill.
        if (!isShown && !effectiveSettings.backgroundMediaPlayback) {
            deferRecovery()
            return
        }
        val requested = startLoad.issue()
        val restore = lastSessionState?.takeIf { HistorySnapshot.from(it)?.hasCommittedPage == true }
        val url = lastLoadedUrl.ifBlank { sharedUrlFromIntent() ?: webApp.baseUrl }
        configureSession(effectiveSettings)
        requested?.let(startLoad::offer)
        launchSessionExtensionsAndLoad(effectiveSettings, url, restore)
    }

    // The dead session takes no loads, so a link opened meanwhile waits for the new one.
    private fun deferRecovery() {
        if (pendingSessionRecovery) return
        pendingSessionRecovery = true
        sessionSetupJob?.cancel()
        if (startLoad.issued) startLoad.reset()
        autoReloadController.stop()
    }

    // AAOS shells (notification shade, HVAC panel) can steal focus and re-show system bars
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !isAutomotiveHost() || !isStartupComplete) return
        if (isFullscreen) systemBarController.hide()
    }

    private fun setupGeckoView() {
        val settings = effectiveSettings
        bindViews()
        attachSystemBars()
        geckoView?.addOnLayoutChangeListener(videoPip.onLayout)

        downloadHandler = createDownloadHandler()
        navigationDelegate = PeelNavigationDelegate(this)
        permissionDelegate = PeelPermissionDelegate(this)
        promptDelegate = PeelPromptDelegate(this)

        configureSession(settings)
        applyVisualSettings(settings)
    }

    private fun configureSession(settings: EffectiveSettings) {
        sessionSetupJob?.cancel()
        pendingSessionRecovery = false
        startLoad.reset()
        translationDelegate?.cancelActive()
        closeFindInPage()
        (geckoSession?.contentDelegate as? PeelContentDelegate)?.abandonFullscreen()
        mediaPlaybackManager?.release()
        mediaPlaybackManager = null
        closeGeckoSession()
        videoPip.reset()
        forgetViewportFit()

        currentUrl = ""
        lastLoadedUrl = ""
        lastSessionState = null
        canGoBack = false
        canGoForward = false
        currentlyReloading = true
        pageLoadHandled = false
        filePathCallback = null
        pendingCaptureFile = null
        navigationDelegate.resetDialogState()
        navigationDelegate.cancelPendingPrompts()
        navigationDelegate.onSessionReset()
        navigationDelegate.browsingExternally = false
        permissionDelegate.clearSessionPermissions()
        ContentPermissionStore.requestSweep(this)
        promptDelegate.clearAutoAuth()
        autoReloadController.stop()
        pullToRefreshController.stopRefreshing()
        startupAuthReturnTracker = StartupAuthReturnTracker(webApp.baseUrl)
        isStartupAuthTrackingActive = true
        historyPurged = false

        val session = createSession(settings)
        geckoSession = session

        bindDelegates(
            session,
            PeelContentDelegate(
                host = this,
                onDownload = { response -> downloadHandler.onExternalResponse(response) },
            ),
            permissionDelegate = permissionDelegate,
            promptDelegate = promptDelegate,
        )
        translationDelegate = PeelTranslationDelegate(this).also {
            session.translationsSessionDelegate = it
        }

        val runtime = GeckoRuntimeProvider.open(session, this)
        session.setActive(true)
        runtime.webExtensionController.setTabActive(session, true)
        geckoView?.setSession(session)
        geckoView?.coverUntilFirstPaint(themeBackgroundColor)
        extensionActions.attach(session)
    }

    private fun launchSessionExtensionsAndLoad(
        settings: EffectiveSettings,
        url: String,
        restore: GeckoSession.SessionState? = null,
    ) {
        sessionSetupJob?.cancel()
        sessionSetupJob = lifecycleScope.launch {
            if (!prepareEngine(applicationContext, sessionContextId)) {
                showConnectionError(getString(R.string.proxy_not_ready), url) {
                    launchSessionExtensionsAndLoad(settings, url, restore)
                }
                return@launch
            }
            geckoSession?.let { attachPageBridge(it) }
            setupMediaPlayback(settings)
            val offered = startLoad.issue()
            when {
                offered != null -> if (offered.fresh) loadFresh(offered.url) else loadURL(offered.url)
                restore != null -> geckoSession?.restoreState(restore)
                else -> loadURL(url)
            }
            startAutoReload()
            setupThemeColorExtensionIfEnabled()
        }
    }

    private fun setupMediaPlayback(settings: EffectiveSettings) {
        mediaPlaybackManager?.release()
        val session = geckoSession ?: return
        val manager = MediaPlaybackManager(
            context = this,
            backgroundPlayback = settings.backgroundMediaPlayback,
            onOrientationRequest = ::applyWebOrientation,
            onPlayingChanged = videoPip::onPlaying,
            onFullscreenVideo = videoPip::onFullscreenVideo,
        )
        val contentIntent = BrowserLauncher.buildPendingIntent(webApp, this)
        manager.attach(session, webApp.title, webApp.resolveIcon(), webApp.uuid, contentIntent)
        mediaPlaybackManager = manager
    }

    private fun applyVisualSettings(settings: EffectiveSettings) {
        applyWindowFlags(settings)
        pullToRefreshController.update(settings)
        applyPageFill()
        if (settings.showFullscreen || isWebFullscreen) systemBarController.hide() else systemBarController.show(false)
    }

    private fun bindViews() {
        browserRoot?.setBackgroundColor(themeBackgroundColor)
        browserContent?.setBackgroundColor(themeBackgroundColor)
    }

    private fun resetHistoryAfterAuthReturn() {
        val session = geckoSession ?: return
        session.purgeHistory()
        historyPurged = true
        canGoBack = false
        canGoForward = false
    }

    private fun handleStartupAuthHistoryReset(url: String) {
        if (!isStartupAuthTrackingActive) return
        startupAuthReturnTracker.onLocationChange(url)
        if (startupAuthReturnTracker.consumeShouldResetHistory()) {
            resetHistoryAfterAuthReturn()
            isStartupAuthTrackingActive = false
        }
    }

    private fun closeStartupAuthTrackingIfInitialBaseLoaded() {
        if (!isStartupAuthTrackingActive) return
        if (isSameCanonicalHost(webApp.baseUrl, currentUrl)) {
            isStartupAuthTrackingActive = false
        }
    }

    override fun findPeelAppMatches(url: String): List<WebApp> {
        if (isSameCanonicalHost(webApp.baseUrl, url)) return emptyList()
        return super.findPeelAppMatches(url)
    }

    private fun openAppList() {
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        )
    }

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (exitFullscreenIfActive()) return
            goBackOrElse {
                if (launchedFromMenu) returnToAppList() else performDefaultBack()
            }
        }
    }

    private fun returnToAppList() {
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        )
        finishAndRemoveTask()
    }

    private fun performDefaultBack() {
        backCallback.isEnabled = false
        onBackPressedDispatcher.onBackPressed()
        updateBackCallbackEnabled()
    }

    private fun setupBackNavigation() {
        updateBackCallbackEnabled()
        onBackPressedDispatcher.addCallback(this, backCallback)
    }

    override fun updateBackCallbackEnabled() {
        backCallback.isEnabled = canGoBack || launchedFromMenu || isWebFullscreen
    }

    private fun sharedUrlFromIntent(): String? =
        intent.getStringExtra(Const.INTENT_TARGET_URL)

    // The shortcut alias (WebAppShortcutAlias) is exported, so any app can launch it. Trust only
    // the target webApp UUID from such intents and drop extras that would otherwise redirect the
    // webApp's session to an arbitrary URL or alter back-navigation.
    private fun sanitizeExternalIntent(intent: Intent) {
        val isAliasEntry = intent.component?.className == Const.WEBAPP_SHORTCUT_ALIAS
        if (!isAliasEntry) return
        intent.removeExtra(Const.INTENT_TARGET_URL)
        intent.removeExtra(Const.INTENT_LAUNCHED_FROM_MENU)
    }

    private val isTaskSnapshotProtected: Boolean
        get() = isStartupComplete &&
                (effectiveSettings.biometricProtection ||
                        effectiveSettings.disableScreenshots)

    private fun applyTaskSnapshotProtection() {
        appLock.applyRecentsProtection()

        val protectsRecents =
            effectiveSettings.biometricProtection || effectiveSettings.disableScreenshots
        if (protectsRecents && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setTaskDescription(
                ActivityManager.TaskDescription.Builder()
                    .setLabel(webApp.title)
                    .setBackgroundColor(themeBackgroundColor)
                    .setStatusBarColor(themeBackgroundColor)
                    .setNavigationBarColor(themeBackgroundColor)
                    .build()
            )
            return
        }

        @Suppress("DEPRECATION")
        setTaskDescription(ActivityManager.TaskDescription(webApp.title, webApp.resolveIcon()))
    }

    companion object {
        private const val TAG = "BrowserActivity"
        private const val CRASH_LOOP_MAX = 3
        private const val CRASH_LOOP_WINDOW_MS = 60_000L
        private const val KEEP_ACTIVE_INTERVAL_MS = 1_000L
    }
}
