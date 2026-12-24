package wtf.mazy.peel.gecko

import android.content.Context
import android.os.LocaleList
import android.util.Log
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.ExperimentalGeckoViewApi
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import wtf.mazy.peel.BuildConfig
import wtf.mazy.peel.R
import wtf.mazy.peel.model.DataManager
import wtf.mazy.peel.model.EffectiveSettings
import wtf.mazy.peel.model.UrlRule
import wtf.mazy.peel.model.WebAppSettings
import wtf.mazy.peel.util.App
import wtf.mazy.peel.util.webContentDensityOverride
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object GeckoRuntimeProvider {

    const val THEME_COLOR_APP = "themeColor"
    const val PAGE_BRIDGE_APP = "pageBridge"

    private val installMutex = Mutex()

    /** Installed by the application class, as is [extensionUi]. */
    lateinit var hooks: GeckoRuntimeHooks

    /** UI-side hooks installed by the application class; the runtime layer never imports `ui/`. */
    @Volatile
    var extensionUi: ExtensionUiHooks? = null

    @Volatile
    private var runtime: GeckoRuntime? = null

    private val builtInExtensions = ConcurrentHashMap<String, WebExtension>()

    private val initStarted = AtomicBoolean(false)

    private val extensionStateListeners = CopyOnWriteArraySet<ExtensionStateListener>()

    fun addExtensionStateListener(listener: ExtensionStateListener) {
        extensionStateListeners.add(listener)
    }

    fun removeExtensionStateListener(listener: ExtensionStateListener) {
        extensionStateListeners.remove(listener)
    }

    fun runtimeOrNull(): GeckoRuntime? = runtime

    private var sessionOpened = false

    fun open(session: GeckoSession, context: Context): GeckoRuntime =
        getRuntime(context).also {
            session.open(it)
            sessionOpened = true
        }

    // Gecko starts extensions only after the first window of the process starts up; until then a
    // request an extension blocks waits. The window has started up by its first page stop.
    fun startWindowIfNone(context: Context) {
        if (sessionOpened) return
        val session = GeckoSession()
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStop(s: GeckoSession, success: Boolean) {
                session.close()
            }
        }
        open(session, context)
        session.loadUri("about:blank")
    }

    fun getRuntime(context: Context): GeckoRuntime {
        return runtime ?: synchronized(this) {
            runtime ?: createRuntime(context.applicationContext).also { rt ->
                runtime = rt
                setupPromptDelegate(rt)
                setupAddonManagerDelegate(rt, context.applicationContext)
                hooks.onRuntimeCreated(rt, context.applicationContext)
                SandboxManager.flushPendingClears(context.applicationContext, rt)
            }
        }
    }

    private fun notifyExtensionStateChanged(event: ExtensionStateEvent) {
        extensionUi?.onExtensionStateChanged(event)
        extensionStateListeners.forEach { it.onExtensionStateChanged(event) }
    }

    // Installing one of Peel's own extensions happens around a window's first load, which a reload
    // would replace with the blank page before it.
    private fun setupAddonManagerDelegate(rt: GeckoRuntime, context: Context) {
        rt.webExtensionController.setAddonManagerDelegate(
            object : WebExtensionController.AddonManagerDelegate {
                override fun onInstalled(extension: WebExtension) {
                    if (extension.id in BUILT_IN_IDS) return
                    App.appScope.launch(Dispatchers.Main.immediate) {
                        extensionUi?.onExtensionInstalled(context, extension)
                    }
                    notifyExtensionStateChanged(ExtensionStateEvent.ADDED)
                }

                override fun onUninstalled(extension: WebExtension) {
                    if (extension.id in BUILT_IN_IDS) return
                    extensionUi?.onExtensionUninstalled(context, extension)
                    notifyExtensionStateChanged(ExtensionStateEvent.REMOVED)
                }

                override fun onDisabled(extension: WebExtension) {
                    if (extension.id in BUILT_IN_IDS) return
                    notifyExtensionStateChanged(ExtensionStateEvent.TOGGLED)
                }

                override fun onEnabled(extension: WebExtension) {
                    if (extension.id in BUILT_IN_IDS) return
                    notifyExtensionStateChanged(ExtensionStateEvent.TOGGLED)
                }
            },
        )
    }

    fun initAsync(context: Context, warmUp: Boolean = true) {
        if (!initStarted.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        App.appScope.launch {
            try {
                DataManager.awaitReady()
                withContext(Dispatchers.Main) {
                    getRuntime(appContext)
                    if (warmUp) startWindowIfNone(appContext)
                }
            } catch (_: Exception) {
                initStarted.set(false)
            }
        }
    }

    suspend fun installExtension(context: Context, uri: String): WebExtension =
        installMutex.withLock {
            DataManager.awaitReady()
            getRuntime(context).webExtensionController.install(uri).await()
        }

    suspend fun uninstallExtension(context: Context, ext: WebExtension) {
        getRuntime(context).webExtensionController.uninstall(ext).awaitVoid()
    }

    suspend fun updateExtension(context: Context, ext: WebExtension): WebExtension? {
        return getRuntime(context).webExtensionController.update(ext).awaitNullable()
    }

    suspend fun setExtensionEnabled(
        context: Context,
        ext: WebExtension,
        enabled: Boolean,
    ): WebExtension {
        val controller = getRuntime(context).webExtensionController
        val source = WebExtensionController.EnableSource.USER
        return if (enabled) controller.enable(ext, source).await()
        else controller.disable(ext, source).await()
    }

    suspend fun updateAllExtensions(context: Context) = withContext(Dispatchers.Main) {
        for (ext in listUserExtensions(context)) {
            val result = try {
                updateExtension(context, ext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "could not update ${ext.id}", e)
                null
            }
            if (result != null) extensionUi?.onExtensionInstalled(context, result)
        }
    }

    suspend fun listUserExtensions(context: Context): List<WebExtension> {
        // A screen restored after the process was stopped can be the first to start the engine.
        DataManager.awaitReady()
        val extensions = getRuntime(context).webExtensionController.list().await()
            .filter { it.id !in BUILT_IN_IDS }
        extensionUi?.onUserExtensionsListed(extensions)
        return extensions
    }

    /** Null when the engine could not say, which is not the same as having no extensions. */
    suspend fun listUserExtensionsOrNull(context: Context): List<WebExtension>? = try {
        listUserExtensions(context)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "could not list extensions", e)
        null
    }

    private fun allowResponse() = WebExtension.PermissionPromptResponse(true, true, false)

    private fun denyResponse() = WebExtension.PermissionPromptResponse(false, false, false)

    private fun setupPromptDelegate(rt: GeckoRuntime) {
        rt.webExtensionController.promptDelegate = object : WebExtensionController.PromptDelegate {
            suspend fun showPrompt(
                ext: WebExtension,
                permissions: Array<String>,
                origins: Array<String>,
                @StringRes titleRes: Int,
                @StringRes summaryRes: Int,
                @StringRes positiveRes: Int,
                showEvenIfEmpty: Boolean,
            ): Boolean = extensionUi?.confirmPermissions(
                ext, permissions, origins, titleRes, summaryRes, positiveRes, showEvenIfEmpty,
            ) == true

            override fun onInstallPromptRequest(
                extension: WebExtension,
                permissions: Array<String>,
                origins: Array<String>,
                dataCollectionPermissions: Array<String>,
            ): GeckoResult<WebExtension.PermissionPromptResponse> {
                val result = GeckoResult<WebExtension.PermissionPromptResponse>()
                App.appScope.launch(Dispatchers.Main.immediate) {
                    val allowed = runCatching {
                        showPrompt(
                            extension, permissions, origins,
                            titleRes = R.string.install_extension_confirm_title,
                            summaryRes = R.string.install_extension_permission_summary,
                            positiveRes = R.string.install,
                            showEvenIfEmpty = true,
                        )
                    }.getOrDefault(false)
                    result.complete(if (allowed) allowResponse() else denyResponse())
                }
                return result
            }

            // Peel asks for no optional permissions; without an answer the extension waits forever.
            override fun onOptionalPrompt(
                extension: WebExtension,
                permissions: Array<String>,
                origins: Array<String>,
                dataCollectionPermissions: Array<String>,
            ): GeckoResult<AllowOrDeny> = GeckoResult.fromValue(AllowOrDeny.DENY)

            override fun onUpdatePrompt(
                extension: WebExtension,
                newPermissions: Array<String>,
                newOrigins: Array<String>,
                newDataCollectionPermissions: Array<String>,
            ): GeckoResult<AllowOrDeny> {
                // Peel never grants data collection, and an update cannot be taken without it.
                if (newDataCollectionPermissions.isNotEmpty()) {
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                val result = GeckoResult<AllowOrDeny>()
                App.appScope.launch(Dispatchers.Main.immediate) {
                    val allowed = runCatching {
                        showPrompt(
                            extension, newPermissions, newOrigins,
                            titleRes = R.string.update_extension_confirm_title,
                            summaryRes = R.string.update_extension_permission_summary,
                            positiveRes = R.string.extension_update,
                            showEvenIfEmpty = false,
                        )
                    }.getOrDefault(false)
                    result.complete(if (allowed) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
                }
                return result
            }
        }
    }

    suspend fun ensureThemeColorExtension(context: Context): WebExtension? =
        ensureBuiltIn(context, THEME_COLOR_URI, THEME_COLOR_ID)

    suspend fun ensurePageBridgeExtension(context: Context): WebExtension? =
        ensureBuiltIn(context, PAGE_BRIDGE_URI, PAGE_BRIDGE_ID)

    suspend fun ensureProxyRouterExtension(context: Context): WebExtension? =
        ensureBuiltIn(context, PROXY_ROUTER_URI, PROXY_ROUTER_ID)

    suspend fun ensureCertStoreExtension(context: Context): WebExtension? =
        ensureBuiltIn(context, CERT_STORE_URI, CERT_STORE_ID)

    private suspend fun ensureBuiltIn(context: Context, uri: String, id: String): WebExtension? {
        builtInExtensions[id]?.let { return it }
        return try {
            getRuntime(context).webExtensionController.ensureBuiltIn(uri, id).await()
                .also { builtInExtensions[id] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not install $id", e)
            null
        }
    }

    private fun createRuntime(context: Context): GeckoRuntime {
        val defaults = DataManager.globalEffectiveSettings
        val lna = defaults.blockLocalNetwork
        val antiTracking = when (defaults.trackerProtection) {
            WebAppSettings.TRACKER_PROTECTION_STRICT -> ContentBlocking.AntiTracking.STRICT
            WebAppSettings.TRACKER_PROTECTION_DEFAULT -> ContentBlocking.AntiTracking.DEFAULT
            else -> ContentBlocking.AntiTracking.NONE
        }
        val colorScheme = when (defaults.colorScheme) {
            WebAppSettings.COLOR_SCHEME_LIGHT -> GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
            WebAppSettings.COLOR_SCHEME_DARK -> GeckoRuntimeSettings.COLOR_SCHEME_DARK
            else -> GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM
        }
        val builder = GeckoRuntimeSettings.Builder()
            .javaScriptEnabled(true)
            .consoleOutput(BuildConfig.DEBUG)
            .aboutConfigEnabled(BuildConfig.DEBUG)
            .extensionsWebAPIEnabled(true)
            .globalPrivacyControlEnabled(defaults.globalPrivacyControl)
            .enterpriseRootsEnabled(defaults.useSystemCerts)
            .setLnaEnabled(lna)
            .setLnaBlocking(lna)
            .contentBlocking(
                ContentBlocking.Settings.Builder()
                    .antiTracking(antiTracking)
                    .safeBrowsing(ContentBlocking.SafeBrowsing.DEFAULT)
                    .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
                    .build()
            )
        val resolvedLocales = if (defaults.useCustomLocale) {
            parseLocales(defaults.customLocale) ?: systemLocalesAsArray()
        } else {
            systemLocalesAsArray()
        }
        builder.locales(resolvedLocales)
        context.webContentDensityOverride(defaults.webContentZoom)
            ?.let { builder.displayDensityOverride(it) }
        builder.configFilePath(writeGeckoConfig(context, defaults))
        val rt = GeckoRuntime.create(context, builder.build())
        rt.settings.setFingerprintingProtection(defaults.fingerprintingProtection)
        applySensorAllowList(defaults)
        rt.settings.preferredColorScheme = colorScheme
        rt.warmUp()
        return rt
    }

    private fun pref(key: String, value: Any) = "  $key: $value"

    private fun parseLocales(raw: String): Array<String>? {
        val list = raw.split(',').mapNotNull { it.trim().takeIf(String::isNotEmpty) }
        return list.takeIf { it.isNotEmpty() }?.toTypedArray()
    }

    private fun systemLocalesAsArray(): Array<String> {
        val list = LocaleList.getDefault()
        if (list.isEmpty) return arrayOf(Locale.getDefault().toLanguageTag())
        return Array(list.size()) { i -> list[i].toLanguageTag() }
    }

    private fun writeGeckoConfig(
        context: Context,
        defaults: EffectiveSettings,
    ): String {
        val prefs = buildList {
            // A lookup made ahead of a tap never asks for the proxy, so it would go around a sandbox's.
            add(pref("network.dns.disablePrefetch", true))
            if (defaults.blockWebRtcIpLeak) {
                add(pref("media.peerconnection.ice.default_address_only", true))
                add(pref("media.peerconnection.ice.no_host", true))
            }
            if (defaults.disableWebRtc) {
                add(pref("media.peerconnection.enabled", false))
            }
            if (defaults.disableQuic) {
                add(pref("network.http.http3.enable", false))
            }
            if (defaults.disableEch) {
                add(pref("network.dns.echconfig.enabled", false))
                add(pref("network.dns.http3_echconfig.enabled", false))
            }
            if (defaults.blockMotionSensors) {
                add(pref("privacy.fingerprintingProtection.overrides", yamlQuote(BLOCK_SENSORS)))
                add(pref("privacy.baselineFingerprintingProtection.overrides", yamlQuote(BLOCK_SENSORS)))
            }
            defaults.customGeckoPrefs.forEach { (rawKey, rawValue) ->
                val key = rawKey.trim()
                val value = rawValue.trim()
                if (key.isEmpty() || value.isEmpty()) return@forEach
                if (!PREF_KEY_REGEX.matches(key)) return@forEach
                add(pref(key, formatPrefValue(value)))
            }
        }
        val file = File(context.filesDir, GECKO_CONFIG_FILE)
        file.writeText("prefs:\n" + prefs.joinToString("\n") + "\n")
        return file.absolutePath
    }

    private val PREF_KEY_REGEX = Regex("^[A-Za-z0-9._-]+$")

    // Config-file prefs reach Gecko through an env var that drops quote escaping, so JSON
    // values must be set at runtime. The default branch keeps them out of prefs.js.
    @OptIn(ExperimentalGeckoViewApi::class)
    private fun applySensorAllowList(defaults: EffectiveSettings) {
        if (!defaults.blockMotionSensors || defaults.sensorAllowedDomains.isEmpty()) return
        val json = sensorAllowListJson(defaults.sensorAllowedDomains)
        listOf(
            "privacy.fingerprintingProtection.granularOverrides",
            "privacy.baselineFingerprintingProtection.granularOverrides",
        ).forEach {
            GeckoPreferenceController.setGeckoPref(it, json, GeckoPreferenceController.PREF_BRANCH_DEFAULT)
        }
    }

    private fun sensorAllowListJson(allowedDomains: List<String>): String =
        buildJsonArray {
            allowedDomains
                .mapNotNull { (UrlRule.parse(it) as? UrlRule.Domain)?.value }
                .flatMap(::siteKeyCandidates)
                .distinct()
                .forEach { domain ->
                    add(buildJsonObject {
                        put("firstPartyDomain", domain)
                        put("overrides", ALLOW_SENSORS)
                    })
                }
        }.toString()

    // Gecko keys overrides by the page's base domain, found with a public-suffix list Peel
    // lacks; every suffix of the entry is written so whichever one Gecko computes is present.
    private fun siteKeyCandidates(host: String): List<String> {
        val labels = host.split('.')
        return (0..labels.size - 2)
            .map { labels.drop(it).joinToString(".") }
            .filter(GRANULAR_DOMAIN_REGEX::matches)
    }

    private const val BLOCK_SENSORS = "+DeviceSensors"
    private const val ALLOW_SENSORS = "-DeviceSensors"

    private val GRANULAR_DOMAIN_REGEX = Regex("^((?!-)[A-Za-z0-9-]{1,63}(?<!-)\\.)+[A-Za-z]{2,6}$")

    private fun formatPrefValue(raw: String): Any {
        if (raw.length >= 2 && raw.startsWith('"') && raw.endsWith('"')) {
            return yamlQuote(raw.substring(1, raw.length - 1))
        }
        if (raw.equals("true", ignoreCase = true)) return true
        if (raw.equals("false", ignoreCase = true)) return false
        raw.toLongOrNull()?.let { return it }
        raw.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { return it }
        return yamlQuote(raw)
    }

    private fun yamlQuote(raw: String): String {
        val escaped = raw
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
        return "\"$escaped\""
    }

    suspend fun <T> GeckoResult<T>.awaitNullable(): T? = suspendCancellableCoroutine { cont ->
        accept(
            { value -> cont.resume(value) },
            { throwable -> cont.resumeWithException(throwable ?: IllegalStateException("GeckoResult failed")) },
        )
    }

    suspend fun <T> GeckoResult<T>.await(): T =
        awaitNullable() ?: throw NullPointerException("GeckoResult resolved to null")

    suspend fun GeckoResult<Void>.awaitVoid() {
        awaitNullable()
    }

    private val BUILT_IN_IDS =
        setOf(THEME_COLOR_ID, PAGE_BRIDGE_ID, PROXY_ROUTER_ID, CERT_STORE_ID)

    private const val GECKO_CONFIG_FILE = "geckoview-config.yaml"
    private const val TAG = "PeelGecko"
    private const val THEME_COLOR_URI = "resource://android/assets/extensions/theme-color/"
    private const val THEME_COLOR_ID = "theme-color@peel.mazy.wtf"
    private const val PAGE_BRIDGE_URI = "resource://android/assets/extensions/page-bridge/"
    private const val PAGE_BRIDGE_ID = "peel@mazy.wtf"
    private const val PROXY_ROUTER_URI = "resource://android/assets/extensions/proxy-router/"
    private const val PROXY_ROUTER_ID = "proxy-router@peel.mazy.wtf"
    private const val CERT_STORE_URI = "resource://android/assets/extensions/cert-store/"
    private const val CERT_STORE_ID = "cert-store@peel.mazy.wtf"
}
