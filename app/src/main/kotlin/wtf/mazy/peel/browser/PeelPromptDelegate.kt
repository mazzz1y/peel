package wtf.mazy.peel.browser

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import wtf.mazy.peel.R
import wtf.mazy.peel.model.DataManager
import wtf.mazy.peel.model.ProxyRoute
import wtf.mazy.peel.ui.dialog.DateTimePickerRequest
import wtf.mazy.peel.ui.dialog.DateTimePickerType
import wtf.mazy.peel.util.HtmlColor
import wtf.mazy.peel.util.deleteEntriesOlderThan
import wtf.mazy.peel.util.receivesCredentials
import wtf.mazy.peel.util.shareText
import wtf.mazy.peel.util.toast
import java.io.File

class PeelPromptDelegate(private val host: SessionHost) : GeckoSession.PromptDelegate {

    private val autoAuthAttempted = mutableSetOf<String>()
    private val proxyAuthAttempted = mutableSetOf<String>()

    fun clearAutoAuth() {
        autoAuthAttempted.clear()
        proxyAuthAttempted.clear()
    }

    // Answered once: the engine can dismiss a prompt whose dialog still has a tap on its way, and
    // it swaps in a new prompt object when the page changes a list that is open.
    private class Reply : GeckoResult<GeckoSession.PromptDelegate.PromptResponse>() {
        private var answered = false

        fun settle(
            prompt: GeckoSession.PromptDelegate.BasePrompt,
            response: () -> GeckoSession.PromptDelegate.PromptResponse,
        ) {
            if (answered || prompt.isComplete) return
            answered = true
            complete(response())
        }
    }

    private fun GeckoSession.PromptDelegate.BasePrompt.guardEngineDismiss(
        dialog: AlertDialog,
        result: Reply,
    ) {
        this.delegate = object : GeckoSession.PromptDelegate.PromptInstanceDelegate {
            override fun onPromptDismiss(closed: GeckoSession.PromptDelegate.BasePrompt) {
                dialog.dismiss()
                result.settle(closed) { closed.dismiss() }
            }
        }
    }

    override fun onAlertPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.AlertPrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = Reply()
        host.runOnUi {
            val dialog = MaterialAlertDialogBuilder(host.hostContext)
                .setTitle(prompt.title)
                .setMessage(prompt.message)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    result.settle(prompt) { prompt.dismiss() }
                }
                .setOnCancelListener { result.settle(prompt) { prompt.dismiss() } }
                .show()
            prompt.guardEngineDismiss(dialog, result)
        }
        return result
    }

    override fun onBeforeUnloadPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.BeforeUnloadPrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = Reply()
        host.runOnUi {
            val dialog = MaterialAlertDialogBuilder(host.hostContext)
                .setMessage(R.string.beforeunload_message)
                .setPositiveButton(R.string.beforeunload_leave) { _, _ ->
                    result.settle(prompt) { prompt.confirm(AllowOrDeny.ALLOW) }
                }
                .setNegativeButton(R.string.beforeunload_stay) { _, _ ->
                    result.settle(prompt) { prompt.confirm(AllowOrDeny.DENY) }
                }
                .setOnCancelListener { result.settle(prompt) { prompt.confirm(AllowOrDeny.DENY) } }
                .show()
            prompt.guardEngineDismiss(dialog, result)
        }
        return result
    }

    override fun onWebAuthnRelatedOriginPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.WebAuthnRelatedOriginPrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = Reply()
        val message =
            if (prompt.isCreate) R.string.passkey_related_origin_create
            else R.string.passkey_related_origin_use
        host.runOnUi {
            val context = host.hostContext
            val dialog = MaterialAlertDialogBuilder(context)
                .setMessage(context.getString(message, prompt.origin.orEmpty(), prompt.rpId.orEmpty()))
                .setPositiveButton(R.string.passkey_continue) { _, _ ->
                    result.settle(prompt) { prompt.confirm(AllowOrDeny.ALLOW) }
                }
                .setNegativeButton(android.R.string.cancel) { _, _ ->
                    result.settle(prompt) { prompt.confirm(AllowOrDeny.DENY) }
                }
                .setOnCancelListener { result.settle(prompt) { prompt.confirm(AllowOrDeny.DENY) } }
                .show()
            prompt.guardEngineDismiss(dialog, result)
        }
        return result
    }

    override fun onButtonPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.ButtonPrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = Reply()
        host.runOnUi {
            val dialog = MaterialAlertDialogBuilder(host.hostContext)
                .setTitle(prompt.title)
                .setMessage(prompt.message)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    result.settle(prompt) { prompt.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.POSITIVE) }
                }
                .setNegativeButton(android.R.string.cancel) { _, _ ->
                    result.settle(prompt) { prompt.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.NEGATIVE) }
                }
                .setOnCancelListener {
                    result.settle(prompt) { prompt.dismiss() }
                }
                .show()
            prompt.guardEngineDismiss(dialog, result)
        }
        return result
    }

    override fun onTextPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.TextPrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = Reply()
        host.runOnUi {
            val dialog = host.showTextPromptDialog(
                title = prompt.title,
                message = prompt.message,
                defaultValue = prompt.defaultValue,
                onResult = { value -> result.settle(prompt) { prompt.confirm(value) } },
                onCancel = { result.settle(prompt) { prompt.dismiss() } },
            )
            prompt.guardEngineDismiss(dialog, result)
        }
        return result
    }

    override fun onAuthPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.AuthPrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val settings = host.effectiveSettings
        val authUri = prompt.authOptions.uri ?: ""
        val flags = prompt.authOptions.flags
        val isProxyAuth =
            (flags and GeckoSession.PromptDelegate.AuthPrompt.AuthOptions.Flags.PROXY) != 0
        val isPreviousFailed =
            (flags and GeckoSession.PromptDelegate.AuthPrompt.AuthOptions.Flags.PREVIOUS_FAILED) != 0

        if (isProxyAuth) {
            val proxy = resolveActiveProxy()
            val username = proxy?.username.orEmpty()
            val password = proxy?.password.orEmpty()
            val challengeKey = "proxy:${proxy?.uuid ?: "?"}"
            if (isPreviousFailed) {
                val ctx = host.hostContext
                ctx.toast(R.string.proxy_auth_failed)
            } else if (username.isNotEmpty() && proxyAuthAttempted.add(challengeKey)) {
                return GeckoResult.fromValue(prompt.confirm(username, password))
            }
        } else if (settings.useBasicAuth) {
            val username = settings.basicAuthUsername
            val password = settings.basicAuthPassword
            val ownSite = receivesCredentials(host.policyOrigin, authUri, settings)
            if (username.isNotEmpty() && ownSite && autoAuthAttempted.add(authUri)) {
                return GeckoResult.fromValue(prompt.confirm(username, password))
            }
        }

        val result = Reply()
        val dialog = host.showHttpAuthDialog(
            onResult = { username, password ->
                result.settle(prompt) { prompt.confirm(username, password) }
            },
            onCancel = { result.settle(prompt) { prompt.dismiss() } },
            url = authUri,
        )
        prompt.guardEngineDismiss(dialog, result)
        return result
    }

    private fun resolveActiveProxy(): wtf.mazy.peel.model.Proxy? {
        val uuid = host.webAppUuid ?: return null
        val webApp = DataManager.webApp(uuid) ?: return null
        val via = DataManager.effectiveSandbox(webApp).route as? ProxyRoute.Via ?: return null
        return DataManager.proxy(via.proxyUuid)
    }

    override fun onChoicePrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.ChoicePrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
        Reply().also { showChoices(prompt, it) }

    /** [ticks] are the user's, by label, from a dialog this one replaces. */
    private fun showChoices(
        prompt: GeckoSession.PromptDelegate.ChoicePrompt,
        result: Reply,
        ticks: Map<String, Boolean> = emptyMap(),
    ) {
        val labels = mutableListOf<CharSequence>()
        val choices = mutableListOf<GeckoSession.PromptDelegate.ChoicePrompt.Choice>()
        val enabled = mutableListOf<Boolean>()
        fun walk(items: Array<GeckoSession.PromptDelegate.ChoicePrompt.Choice>, inGroup: Boolean) {
            for (c in items) {
                if (c.separator) continue
                val nested = c.items
                if (nested != null) {
                    if (c.label.isNotEmpty()) {
                        val header = SpannableString(c.label).apply {
                            setSpan(
                                StyleSpan(android.graphics.Typeface.BOLD),
                                0,
                                length,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                        }
                        labels.add(header)
                        choices.add(c)
                        enabled.add(false)
                    }
                    walk(nested, inGroup = true)
                } else {
                    labels.add(if (inGroup) "  ${c.label}" else c.label)
                    choices.add(c)
                    enabled.add(!c.disabled)
                }
            }
        }
        walk(prompt.choices, inGroup = false)

        if (choices.isEmpty()) {
            result.settle(prompt) { prompt.dismiss() }
            return
        }

        // The engine takes the answer from the newest version of the prompt.
        var live = prompt
        host.runOnUi {
            val labelCounts = choices.filterIndexed { i, _ -> enabled[i] }.groupingBy { it.label }.eachCount()
            val checked = BooleanArray(choices.size) { i ->
                val label = choices[i].label
                val tick = ticks[label].takeIf { labelCounts[label] == 1 }
                enabled[i] && (tick ?: choices[i].selected)
            }
            val labelArray: Array<CharSequence> = labels.toTypedArray()
            val builder = MaterialAlertDialogBuilder(host.hostContext)
                .setTitle(prompt.title)
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener { result.settle(live) { live.dismiss() } }

            val dialog = when (prompt.type) {
                GeckoSession.PromptDelegate.ChoicePrompt.Type.MULTIPLE -> {
                    builder
                        .setMultiChoiceItems(labelArray, checked) { dialog, which, _ ->
                            if (!enabled[which]) {
                                checked[which] = false
                                (dialog as AlertDialog).listView.setItemChecked(which, false)
                            }
                        }
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            val picked = choices.filterIndexed { i, _ -> checked[i] && enabled[i] }
                            result.settle(live) { live.confirm(picked.toTypedArray()) }
                        }
                        .show()
                }

                else -> {
                    val initial =
                        choices.indices.firstOrNull { enabled[it] && choices[it].selected } ?: -1
                    builder
                        .setSingleChoiceItems(labelArray, initial) { dialog, which ->
                            if (!enabled[which]) {
                                (dialog as AlertDialog).listView.setItemChecked(which, false)
                                if (initial >= 0) dialog.listView.setItemChecked(initial, true)
                                return@setSingleChoiceItems
                            }
                            result.settle(live) { live.confirm(choices[which]) }
                            dialog.dismiss()
                        }
                        .show()
                }
            }
            prompt.delegate = object : GeckoSession.PromptDelegate.PromptInstanceDelegate {
                override fun onPromptDismiss(closed: GeckoSession.PromptDelegate.BasePrompt) {
                    dialog.dismiss()
                    result.settle(closed) { closed.dismiss() }
                }

                // The page changed its list. The engine reads the answer against the new one, so a
                // tap in the old dialog could pick another option.
                override fun onPromptUpdate(updated: GeckoSession.PromptDelegate.BasePrompt) {
                    if (updated !is GeckoSession.PromptDelegate.ChoicePrompt) return
                    if (updated.type == live.type && updated.choices.sameListAs(live.choices)) {
                        updated.delegate = this
                        live = updated
                        return
                    }
                    dialog.setOnDismissListener(null)
                    dialog.dismiss()
                    // Two options can share a label, and then it does not say which was ticked.
                    val ticked = choices.indices.filter { enabled[it] }
                        .groupBy { choices[it].label }
                        .filterValues { it.size == 1 }
                        .mapValues { (_, same) -> checked[same.single()] }
                    showChoices(updated, result, if (updated.type == live.type) ticked else emptyMap())
                }
            }
        }
    }

    private fun Array<GeckoSession.PromptDelegate.ChoicePrompt.Choice>.sameListAs(
        other: Array<GeckoSession.PromptDelegate.ChoicePrompt.Choice>,
    ): Boolean = size == other.size && indices.all { i ->
        val nested = this[i].items
        val otherNested = other[i].items
        val a = this[i]
        val b = other[i]
        a.id == b.id && a.label == b.label && a.disabled == b.disabled && a.separator == b.separator &&
                (nested === otherNested || nested != null && otherNested != null && nested.sameListAs(otherNested))
    }

    override fun onDateTimePrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.DateTimePrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = Reply()
        val type = when (prompt.type) {
            GeckoSession.PromptDelegate.DateTimePrompt.Type.DATE -> DateTimePickerType.DATE
            GeckoSession.PromptDelegate.DateTimePrompt.Type.MONTH -> DateTimePickerType.MONTH
            GeckoSession.PromptDelegate.DateTimePrompt.Type.WEEK -> DateTimePickerType.WEEK
            GeckoSession.PromptDelegate.DateTimePrompt.Type.TIME -> DateTimePickerType.TIME
            else -> DateTimePickerType.DATETIME_LOCAL
        }

        host.runOnUi {
            val picker = host.showDateTimePicker(
                DateTimePickerRequest(
                    type = type,
                    value = prompt.defaultValue,
                    min = prompt.minValue,
                    max = prompt.maxValue,
                ),
                onResult = { value ->
                    result.settle(prompt) { prompt.confirm(value) }
                },
                onCancel = {
                    result.settle(prompt) { prompt.dismiss() }
                },
            )
            prompt.delegate = object : GeckoSession.PromptDelegate.PromptInstanceDelegate {
                override fun onPromptDismiss(closed: GeckoSession.PromptDelegate.BasePrompt) {
                    picker.dismiss()
                    result.settle(closed) { closed.dismiss() }
                }
            }
        }
        return result
    }

    override fun onColorPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.ColorPrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = Reply()
        val initial = HtmlColor.parse(prompt.defaultValue) ?: Color.BLACK
        host.runOnUi {
            val dialog = host.showColorPicker(
                title = prompt.title,
                initial = initial,
                suggested = prompt.predefinedValues.orEmpty().mapNotNull(HtmlColor::parse).distinct(),
                onResult = { color ->
                    // An unchanged colour goes back as it came: a wide-gamut one would lose precision.
                    val value = prompt.defaultValue?.takeIf { color == initial } ?: HtmlColor.format(color)
                    result.settle(prompt) { prompt.confirm(value) }
                },
                onCancel = { result.settle(prompt) { prompt.dismiss() } },
            )
            prompt.guardEngineDismiss(dialog, result)
        }
        return result
    }

    override fun onSharePrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.SharePrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = Reply()
        prompt.delegate = object : GeckoSession.PromptDelegate.PromptInstanceDelegate {
            override fun onPromptDismiss(closed: GeckoSession.PromptDelegate.BasePrompt) {
                result.settle(closed) { closed.dismiss() }
            }
        }
        host.runOnUi {
            if (prompt.isComplete) return@runOnUi
            val text = listOfNotNull(prompt.text, prompt.uri).filter { it.isNotBlank() }.joinToString(" ")
            val title = prompt.title?.takeIf { it.isNotBlank() }
            host.hostContext.shareText(text, title = title, subject = title)
            result.settle(prompt) { prompt.confirm(GeckoSession.PromptDelegate.SharePrompt.Result.SUCCESS) }
        }
        return result
    }

    override fun onFilePrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.FilePrompt,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = Reply()
        val context = host.hostContext
        val mimeTypes = prompt.mimeTypes ?: emptyArray()
        val isMultiple = prompt.type == GeckoSession.PromptDelegate.FilePrompt.Type.MULTIPLE

        host.filePathCallback?.invoke(null)
        val callback: (Array<Uri>?) -> Unit = { uris ->
            if (!prompt.isComplete) {
                if (!uris.isNullOrEmpty()) {
                    if (isMultiple) {
                        result.settle(prompt) { prompt.confirm(context, uris) }
                    } else {
                        result.settle(prompt) { prompt.confirm(context, uris.first()) }
                    }
                } else {
                    result.settle(prompt) { prompt.dismiss() }
                }
            }
        }
        host.filePathCallback = callback
        prompt.delegate = object : GeckoSession.PromptDelegate.PromptInstanceDelegate {
            override fun onPromptDismiss(closed: GeckoSession.PromptDelegate.BasePrompt) {
                if (host.filePathCallback === callback) {
                    host.filePathCallback = null
                    host.pendingCaptureFile = null
                }
                result.settle(closed) { closed.dismiss() }
            }
        }

        fun matchesAny(prefix: String) =
            mimeTypes.isEmpty() || mimeTypes.any { it.startsWith(prefix) || it == "*/*" }

        fun matchesAll(prefix: String) =
            mimeTypes.isNotEmpty() && mimeTypes.all { it.startsWith(prefix) }

        val wantsCapture = matchesAny("image/") || matchesAny("video/")
        val hasCameraPermission = host.hasPermissions(Manifest.permission.CAMERA)

        fun launchWithCapture(canCapture: Boolean) {
            if (prompt.capture != GeckoSession.PromptDelegate.FilePrompt.Capture.NONE) {
                val directIntent = when {
                    matchesAll("image/") && canCapture -> buildImageCaptureIntent()
                    matchesAll("video/") && canCapture -> Intent(MediaStore.ACTION_VIDEO_CAPTURE)
                    matchesAll("audio/") -> Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION)
                    else -> null
                }
                if (directIntent != null) {
                    if (!host.launchFilePicker(directIntent)) {
                        host.filePathCallback = null
                        host.pendingCaptureFile = null
                        result.settle(prompt) { prompt.dismiss() }
                    }
                    return
                }
            }

            val contentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                if (mimeTypes.isNotEmpty()) {
                    putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes)
                }
                if (isMultiple) {
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
            }

            val extras = mutableListOf<Intent>()
            if (canCapture) {
                if (matchesAny("image/")) {
                    buildImageCaptureIntent()?.let { extras.add(it) }
                }
                if (matchesAny("video/")) {
                    extras.add(Intent(MediaStore.ACTION_VIDEO_CAPTURE))
                }
            }
            if (matchesAny("audio/")) {
                extras.add(Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION))
            }

            val launchIntent = if (extras.isNotEmpty()) {
                Intent.createChooser(contentIntent, null).apply {
                    putExtra(Intent.EXTRA_INITIAL_INTENTS, extras.toTypedArray())
                }
            } else {
                contentIntent
            }

            if (!host.launchFilePicker(launchIntent)) {
                host.filePathCallback = null
                host.pendingCaptureFile = null
                result.settle(prompt) { prompt.dismiss() }
            }
        }

        if (wantsCapture && !hasCameraPermission) {
            host.requestOsPermissions(arrayOf(Manifest.permission.CAMERA)) { granted ->
                if (!prompt.isComplete) launchWithCapture(granted)
            }
        } else {
            launchWithCapture(hasCameraPermission)
        }

        return result
    }

    private fun buildImageCaptureIntent(): Intent? {
        val context = host.hostContext
        val capturesDir = File(context.cacheDir, "captures").apply { mkdirs() }
        capturesDir.deleteEntriesOlderThan()
        val photoFile = try {
            File.createTempFile("img_", ".jpg", capturesDir)
        } catch (_: Exception) {
            return null
        }

        val photoUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            photoFile,
        )
        host.pendingCaptureFile = photoFile
        return Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, photoUri)
            clipData = ClipData.newRawUri(null, photoUri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
