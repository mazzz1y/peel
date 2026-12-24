package wtf.mazy.peel.ui.settings

import android.app.Activity
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.mozilla.geckoview.TranslationsController
import wtf.mazy.peel.R
import wtf.mazy.peel.gecko.TranslationLanguages
import wtf.mazy.peel.gecko.label
import wtf.mazy.peel.model.SettingDefinition
import wtf.mazy.peel.model.UrlRule
import wtf.mazy.peel.model.WebAppSettings
import wtf.mazy.peel.ui.bindDropdown
import wtf.mazy.peel.ui.common.GroupPosition
import wtf.mazy.peel.ui.common.SettingsSurface
import wtf.mazy.peel.util.CertificatePem
import wtf.mazy.peel.util.biometricUnavailableReason
import wtf.mazy.peel.util.toast

class SettingRowFactory(
    private val inflater: LayoutInflater,
    private val buttonStrategy: ButtonStrategy,
    private val coroutineScope: CoroutineScope,
    private val certificateImporter: (() -> Unit)? = null,
) {

    private val activity: Activity get() = inflater.context as Activity

    sealed interface ButtonStrategy {
        data object GlobalDefaults : ButtonStrategy

        class Override(val onRemove: (SettingDefinition, View) -> Unit) : ButtonStrategy
    }

    private fun EditText.replaceWatcher(action: (Editable?) -> Unit) {
        (getTag(R.id.tag_text_watcher) as? TextWatcher)?.let { removeTextChangedListener(it) }
        setTag(R.id.tag_text_watcher, doAfterTextChanged(action))
    }

    private fun resetWidgetListeners(view: View) {
        view.findViewById<MaterialSwitch?>(R.id.switchSetting)?.setOnCheckedChangeListener(null)
        view.findViewById<EditText?>(R.id.editTextNumber)?.apply {
            onFocusChangeListener = null
            setOnEditorActionListener(null)
        }
    }

    fun createView(
        container: LinearLayout,
        setting: SettingDefinition,
        settings: WebAppSettings,
        position: GroupPosition,
    ): View {
        val view = inflater.inflate(setting.layoutRes, container, false)
        bindView(view, setting, settings, position)
        return view
    }

    fun bindView(
        view: View,
        setting: SettingDefinition,
        settings: WebAppSettings,
        position: GroupPosition,
    ) {
        SettingsSurface.apply(view, position)
        when (setting) {
            is SettingDefinition.BooleanSetting -> setupBoolean(view, setting, settings)
            is SettingDefinition.ChoiceSetting -> setupDropdown(view, setting, settings)
            is SettingDefinition.BooleanWithIntSetting -> setupBooleanWithInt(
                view,
                setting,
                settings
            )

            is SettingDefinition.BooleanWithCredentialsSetting -> setupBooleanWithCredentials(
                view,
                setting,
                settings
            )

            is SettingDefinition.BooleanWithStringSetting -> setupBooleanWithString(
                view,
                setting,
                settings
            )

            is SettingDefinition.StringMapSetting -> setupStringMap(view, setting, settings)
            is SettingDefinition.StringListSetting -> setupStringList(view, setting, settings)
            is SettingDefinition.BooleanWithSiteListSetting -> setupBooleanWithSiteList(
                view,
                setting,
                settings,
            )
            is SettingDefinition.LanguagePairMapSetting -> setupLanguagePairMap(
                view,
                setting,
                settings,
            )
        }
    }

    private fun setupBoolean(
        view: View,
        setting: SettingDefinition.BooleanSetting,
        settings: WebAppSettings,
    ) {
        val switch = view.findViewById<MaterialSwitch>(R.id.switchSetting)
        val btnRemove = view.findViewById<MaterialButton>(R.id.btnRemoveOverride)
        val btnUndo = view.findViewById<MaterialButton>(R.id.btnUndo)

        resetWidgetListeners(view)
        bindLabel(view, setting)
        switch.isChecked = settings.getValue(setting.key) as? Boolean ?: false

        val switchListener = { button: CompoundButton?, isChecked: Boolean ->
            // Without a way to unlock, not even this screen would open again to switch it off.
            val refused = if (isChecked && setting.key == WebAppSettings::isBiometricProtection.name) {
                activity.biometricUnavailableReason()
            } else null
            if (refused != null) {
                activity.toast(refused, long = true)
                button?.isChecked = false
            } else {
                settings.setValue(setting.key, isChecked)
                updateUndoVisibility(btnUndo, setting, settings)
            }
        }

        configureButtons(view, btnRemove, btnUndo, setting, settings) {
            switch.setOnCheckedChangeListener(null)
            switch.isChecked = settings.getValue(setting.key) as? Boolean ?: false
            switch.setOnCheckedChangeListener(switchListener)
        }

        switch.setOnCheckedChangeListener(switchListener)
    }

    private fun setupDropdown(
        view: View,
        setting: SettingDefinition.ChoiceSetting,
        settings: WebAppSettings,
    ) {
        val context = view.context
        val txtValue = view.findViewById<MaterialButton>(R.id.txtDropdownValue)
        val btnRemove = view.findViewById<MaterialButton>(R.id.btnRemoveOverride)
        val btnUndo = view.findViewById<MaterialButton>(R.id.btnUndo)

        bindLabel(view, setting)
        val labels = setting.labels.map { context.getString(it) }
        val shortLabels = setting.shortLabels.map { context.getString(it) }

        fun currentIndex(): Int {
            val current = settings.getValue(setting.key) as? Int ?: setting.values[0]
            return setting.values.indexOf(current).coerceAtLeast(0)
        }

        txtValue.bindDropdown(
            items = labels,
            currentIndex = ::currentIndex,
            onSelected = { i ->
                settings.setValue(setting.key, setting.values[i])
                updateUndoVisibility(btnUndo, setting, settings)
            },
            buttonItems = shortLabels,
        )

        configureButtons(view, btnRemove, btnUndo, setting, settings) {
            txtValue.text = shortLabels[currentIndex()]
        }
    }

    private fun setupBooleanWithInt(
        view: View,
        setting: SettingDefinition.BooleanWithIntSetting,
        settings: WebAppSettings,
    ) {
        val switch = view.findViewById<MaterialSwitch>(R.id.switchSetting)
        val btnRemove = view.findViewById<MaterialButton>(R.id.btnRemoveOverride)
        val btnUndo = view.findViewById<MaterialButton>(R.id.btnUndo)
        val layout = view.findViewById<View>(R.id.rowNumberInput)
        val hairline = view.findViewById<View>(R.id.hairlineEntries)
        val editText = view.findViewById<TextInputEditText>(R.id.editTextNumber)

        val intKey = setting.intField.key
        val intDefault = setting.intField.defaultValue as? Int ?: 0
        resetWidgetListeners(view)
        bindLabel(view, setting)
        view.findViewById<TextView>(R.id.textNumberLabel).setText(setting.intLabelResId)

        fun ensureIntDefault() {
            val current = settings.getValue(intKey) as? Int ?: 0
            if (current <= 0) settings.setValue(intKey, intDefault)
        }

        fun syncUi() {
            val boolVal = settings.getValue(setting.key) as? Boolean ?: false
            switch.isChecked = boolVal
            ensureIntDefault()
            editText.setText((settings.getValue(intKey) as? Int)?.toString() ?: "")
            layout.isVisible = boolVal
            hairline.isVisible = boolVal
            updateUndoVisibility(btnUndo, setting, settings)
        }

        var listenersActive = false

        editText.replaceWatcher { s ->
            if (!listenersActive) return@replaceWatcher
            settings.setValue(intKey, s?.toString()?.toIntOrNull() ?: intDefault)
            updateUndoVisibility(btnUndo, setting, settings)
        }

        val switchListener = { _: CompoundButton?, isChecked: Boolean ->
            if (listenersActive) {
                settings.setValue(setting.key, isChecked)
                listenersActive = false
                ensureIntDefault()
                editText.setText((settings.getValue(intKey) as? Int)?.toString() ?: "")
                layout.isVisible = isChecked
                hairline.isVisible = isChecked
                if (isChecked) editText.post { editText.requestFocus() }
                listenersActive = true
                updateUndoVisibility(btnUndo, setting, settings)
            }
        }

        syncUi()
        editText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                editText.clearFocus()
                true
            } else false
        }
        editText.onFocusChangeListener =
            View.OnFocusChangeListener { _, hasFocus ->
                if (!hasFocus && listenersActive) {
                    listenersActive = false
                    ensureIntDefault()
                    editText.setText((settings.getValue(intKey) as? Int)?.toString() ?: "")
                    listenersActive = true
                }
            }
        switch.setOnCheckedChangeListener(switchListener)
        listenersActive = true

        configureButtons(view, btnRemove, btnUndo, setting, settings) {
            listenersActive = false
            syncUi()
            listenersActive = true
        }
    }

    private fun setupBooleanWithCredentials(
        view: View,
        setting: SettingDefinition.BooleanWithCredentialsSetting,
        settings: WebAppSettings,
    ) {
        val usernameKey = setting.usernameField.key
        val passwordKey = setting.passwordField.key
        fun username(): String = settings.getValue(usernameKey) as? String ?: ""
        fun password(): String = settings.getValue(passwordKey) as? String ?: ""
        setupBooleanWithValue(
            view,
            setting,
            settings,
            value = ::username,
            isEmpty = { username().isEmpty() && password().isEmpty() },
        ) { onCancel, onSaved ->
            SettingDialogs.showCredentials(
                view.context,
                setting.displayNameResId,
                username(),
                password(),
                onCancel = onCancel,
            ) { credentials ->
                settings.setValue(usernameKey, credentials.username)
                settings.setValue(passwordKey, credentials.password)
                onSaved()
            }
        }
    }

    private fun setupBooleanWithString(
        view: View,
        setting: SettingDefinition.BooleanWithStringSetting,
        settings: WebAppSettings,
    ) {
        val stringKey = setting.stringField.key
        fun value(): String = settings.getValue(stringKey) as? String ?: ""
        setupBooleanWithValue(
            view,
            setting,
            settings,
            value = ::value,
            isEmpty = { value().isEmpty() },
        ) { onCancel, onSaved ->
            SettingDialogs.showString(
                view.context,
                setting.displayNameResId,
                setting.hintResId,
                value(),
                maxLines = 3,
                onCancel = onCancel,
            ) { text ->
                settings.setValue(stringKey, text)
                onSaved()
            }
        }
    }

    // A switch whose "on" state needs a value: enabling with no value opens the editor, and
    // cancelling or saving an empty value turns the switch back off.
    private fun setupBooleanWithValue(
        view: View,
        setting: SettingDefinition,
        settings: WebAppSettings,
        value: () -> String,
        isEmpty: () -> Boolean,
        showDialog: (onCancel: () -> Unit, onSaved: () -> Unit) -> Unit,
    ) {
        val switch = view.findViewById<MaterialSwitch>(R.id.switchSetting)
        val btnRemove = view.findViewById<MaterialButton>(R.id.btnRemoveOverride)
        val btnUndo = view.findViewById<MaterialButton>(R.id.btnUndo)
        val rowValue = view.findViewById<View>(R.id.rowValue)
        val hairline = view.findViewById<View>(R.id.hairlineEntries)
        val textValue = view.findViewById<TextView>(R.id.textValue)
        val btnEditValue = view.findViewById<MaterialButton>(R.id.btnEditValue)

        resetWidgetListeners(view)
        bindLabel(view, setting)

        fun renderValue() {
            val enabled = settings.getValue(setting.key) as? Boolean ?: false
            rowValue.isVisible = enabled
            hairline.isVisible = enabled
            textValue.text = value()
            updateUndoVisibility(btnUndo, setting, settings)
        }

        lateinit var switchListener: (CompoundButton?, Boolean) -> Unit

        fun setChecked(checked: Boolean) {
            switch.setOnCheckedChangeListener(null)
            switch.isChecked = checked
            switch.setOnCheckedChangeListener(switchListener)
        }

        fun turnOff() {
            settings.setValue(setting.key, false)
            setChecked(false)
            renderValue()
        }

        fun openDialog(onCancel: () -> Unit = {}) {
            showDialog(onCancel) {
                if (isEmpty()) turnOff() else renderValue()
            }
        }

        switchListener = { _: CompoundButton?, isChecked: Boolean ->
            settings.setValue(setting.key, isChecked)
            renderValue()
            if (isChecked && isEmpty()) openDialog { if (isEmpty()) turnOff() }
        }

        switch.isChecked = settings.getValue(setting.key) as? Boolean ?: false
        renderValue()
        switch.setOnCheckedChangeListener(switchListener)
        rowValue.setOnClickListener { openDialog() }
        btnEditValue.setOnClickListener { openDialog() }

        configureButtons(view, btnRemove, btnUndo, setting, settings) {
            setChecked(settings.getValue(setting.key) as? Boolean ?: false)
            renderValue()
        }
    }

    private fun setupLanguagePairMap(
        view: View,
        setting: SettingDefinition.LanguagePairMapSetting,
        settings: WebAppSettings,
    ) {
        val switchToggle = view.findViewById<MaterialSwitch>(R.id.switchToggle)
        val btnRemove = view.findViewById<MaterialButton>(R.id.btnRemoveOverride)
        val btnUndo = view.findViewById<MaterialButton>(R.id.btnUndo)
        val container = view.findViewById<LinearLayout>(R.id.containerEntries)
        val hairline = view.findViewById<View>(R.id.hairlineEntries)
        val rowAdd = view.findViewById<View>(R.id.rowAddEntry)
        val mapKey = setting.mapField.key

        bindLabel(view, setting)
        bindAddRow(view, R.string.add_language_pair)

        fun isEnabled(): Boolean = settings.getValue(setting.key) as? Boolean ?: false

        fun hasFreshFromAvailable(support: TranslationsController.RuntimeTranslation.TranslationSupport): Boolean {
            val used = getMap(settings, mapKey).orEmpty().keys
            val fromLanguages = support.fromLanguages ?: emptyList()
            return fromLanguages.any { it.code !in used } ||
                    TranslationLanguages.ANY_LANGUAGE !in used
        }

        fun applyAddButtonVisibility() {
            val support = TranslationLanguages.cachedSupport
            val canAdd = isEnabled() && support != null && hasFreshFromAvailable(support)
            rowAdd.isVisible = canAdd
            hairline.isVisible = isEnabled()
            updateUndoVisibility(btnUndo, setting, settings)
        }

        fun applyEnabledState() {
            val enabled = isEnabled()
            container.isVisible = enabled
            applyAddButtonVisibility()
        }

        fun rebuild(support: TranslationsController.RuntimeTranslation.TranslationSupport) {
            container.removeAllViews()
            getMap(settings, mapKey)?.forEach { (from, to) ->
                container.addView(
                    buildLanguagePairEntry(
                        container, settings, setting, support, from, to,
                        onAfterChange = { applyAddButtonVisibility() },
                    ),
                )
            }
        }

        fun loadAndRebuild(then: ((TranslationsController.RuntimeTranslation.TranslationSupport) -> Unit)? = null) {
            coroutineScope.launch {
                val loaded = TranslationLanguages.listSupportedLanguages() ?: return@launch
                rebuild(loaded)
                applyAddButtonVisibility()
                then?.invoke(loaded)
            }
        }

        val switchListener = { _: CompoundButton?, checked: Boolean ->
            settings.setValue(setting.key, checked)
            if (!checked) {
                setMap(settings, mapKey, null)
                container.removeAllViews()
            }
            applyEnabledState()
        }

        fun syncUi() {
            switchToggle.setOnCheckedChangeListener(null)
            switchToggle.isChecked = isEnabled()
            switchToggle.setOnCheckedChangeListener(switchListener)
            applyEnabledState()
            val cached = TranslationLanguages.cachedSupport
            if (cached != null) {
                rebuild(cached)
                applyAddButtonVisibility()
            } else {
                loadAndRebuild()
            }
        }

        syncUi()

        configureButtons(
            view, btnRemove, btnUndo, setting, settings,
            onBeforeRemove = {
                settings.setValue(setting.key, null)
                setMap(settings, mapKey, null)
            },
            onUndoRefreshUi = ::syncUi,
        )

        rowAdd.setOnClickListener {
            if (!isEnabled()) return@setOnClickListener
            val support = TranslationLanguages.cachedSupport
            if (support != null) {
                addFreshEntry(settings, setting, support, container, ::applyAddButtonVisibility)
            } else {
                loadAndRebuild { loaded ->
                    addFreshEntry(settings, setting, loaded, container, ::applyAddButtonVisibility)
                }
            }
        }
    }

    private fun addFreshEntry(
        settings: WebAppSettings,
        setting: SettingDefinition.LanguagePairMapSetting,
        support: TranslationsController.RuntimeTranslation.TranslationSupport,
        container: LinearLayout,
        onAfterChange: () -> Unit,
    ) {
        val mapKey = setting.mapField.key
        val newFrom = pickFreshFrom(settings, setting, support)
        val newTo = pickFreshTo(support, newFrom)
        if (newFrom.isEmpty() || newTo.isEmpty() || newFrom == newTo) return
        val map = getMap(settings, mapKey).orEmpty().toMutableMap()
        map[newFrom] = newTo
        setMap(settings, mapKey, map)
        container.addView(
            buildLanguagePairEntry(
                container,
                settings,
                setting,
                support,
                newFrom,
                newTo,
                onAfterChange
            ),
        )
        onAfterChange()
    }

    private fun pickFreshFrom(
        settings: WebAppSettings,
        setting: SettingDefinition.LanguagePairMapSetting,
        support: TranslationsController.RuntimeTranslation.TranslationSupport,
    ): String {
        val used = getMap(settings, setting.mapField.key).orEmpty().keys
        val fromLanguages = (support.fromLanguages ?: emptyList()).sorted()
        fromLanguages.firstOrNull { it.code !in used }?.let { return it.code }
        if (TranslationLanguages.ANY_LANGUAGE !in used) return TranslationLanguages.ANY_LANGUAGE
        return ""
    }

    private fun pickFreshTo(
        support: TranslationsController.RuntimeTranslation.TranslationSupport,
        fromCode: String,
    ): String {
        val toLanguages = (support.toLanguages ?: emptyList()).sorted()
        return toLanguages.firstOrNull { it.code != fromCode }?.code.orEmpty()
    }

    private fun buildLanguagePairEntry(
        container: LinearLayout,
        settings: WebAppSettings,
        setting: SettingDefinition.LanguagePairMapSetting,
        support: TranslationsController.RuntimeTranslation.TranslationSupport,
        initialFrom: String,
        initialTo: String,
        onAfterChange: () -> Unit,
    ): View {
        val entryView = inflater.inflate(R.layout.item_language_pair_entry, container, false)
        val btnFrom = entryView.findViewById<MaterialButton>(R.id.btnLanguageFrom)
        val btnTo = entryView.findViewById<MaterialButton>(R.id.btnLanguageTo)
        val btnRemoveEntry = entryView.findViewById<MaterialButton>(R.id.btnRemoveEntry)

        val anyLanguageLabel =
            entryView.context.getString(R.string.setting_auto_translate_any_language)
        val realFromLanguages = (support.fromLanguages ?: emptyList()).sorted()
        val toLanguages = (support.toLanguages ?: emptyList()).sorted()
        val allFromCodes =
            listOf(TranslationLanguages.ANY_LANGUAGE) + realFromLanguages.map { it.code }
        val allFromLabels = listOf(anyLanguageLabel) + realFromLanguages.map { it.label() }

        val mapKey = setting.mapField.key
        var currentFrom = initialFrom
        var currentTo = initialTo

        fun persistEntry(previousFromCode: String, newFromCode: String, newToCode: String) {
            val map = getMap(settings, mapKey).orEmpty().toMutableMap()
            if (previousFromCode.isNotEmpty() && previousFromCode != newFromCode) {
                map.remove(previousFromCode)
            }
            if (newFromCode.isNotEmpty() && newToCode.isNotEmpty() && newFromCode != newToCode) {
                map[newFromCode] = newToCode
            }
            setMap(settings, mapKey, map)
        }

        fun fromCodesUsedByOtherRows(): Set<String> =
            getMap(settings, mapKey).orEmpty().keys - currentFrom

        val fromLabels = allFromCodes.zip(allFromLabels).toMap()

        fun availableFromCodes(): List<String> {
            val taken = fromCodesUsedByOtherRows()
            return allFromCodes.filter { it !in taken && it != currentTo }
        }

        fun availableToLanguages(): List<TranslationsController.Language> =
            toLanguages.filter { it.code != currentFrom }

        btnFrom.bindDropdown(
            optionsProvider = ::availableFromCodes,
            label = { fromLabels.getValue(it) },
            current = { currentFrom.takeIf { it in fromLabels } ?: availableFromCodes().firstOrNull() },
            onSelected = { code ->
                val previousFromCode = currentFrom
                currentFrom = code
                persistEntry(previousFromCode, currentFrom, currentTo)
                onAfterChange()
            },
        )
        btnTo.bindDropdown(
            optionsProvider = ::availableToLanguages,
            label = { it.label() },
            current = {
                availableToLanguages().let { languages ->
                    languages.find { it.code == currentTo } ?: languages.firstOrNull()
                }
            },
            onSelected = { language ->
                currentTo = language.code
                persistEntry(currentFrom, currentFrom, currentTo)
            },
        )

        btnRemoveEntry.setOnClickListener {
            val map = getMap(settings, mapKey).orEmpty().toMutableMap()
            map.remove(currentFrom)
            setMap(settings, mapKey, map)
            container.removeView(entryView)
            onAfterChange()
        }

        return entryView
    }

    @Suppress("UNCHECKED_CAST")
    private fun getMap(settings: WebAppSettings, key: String): Map<String, String>? =
        settings.getValue(key) as? Map<String, String>

    private fun setMap(settings: WebAppSettings, key: String, value: Map<String, String>?) {
        settings.setValue(key, value)
    }

    @Suppress("UNCHECKED_CAST")
    private fun getList(settings: WebAppSettings, key: String): List<String>? =
        settings.getValue(key) as? List<String>

    private fun setList(settings: WebAppSettings, key: String, value: List<String>?) {
        settings.setValue(key, value)
    }

    private fun setupStringList(
        view: View,
        setting: SettingDefinition.StringListSetting,
        settings: WebAppSettings,
    ) {
        val btnRemove = view.findViewById<MaterialButton>(R.id.btnRemoveOverride)
        val btnUndo = view.findViewById<MaterialButton>(R.id.btnUndo)
        val container = view.findViewById<LinearLayout>(R.id.containerEntries)
        val rowAdd = view.findViewById<View>(R.id.rowAddEntry)

        bindLabel(view, setting)
        bindAddRow(
            view,
            when (setting.entryKind) {
                SettingDefinition.StringListSetting.EntryKind.DOMAIN -> R.string.add_domain
                SettingDefinition.StringListSetting.EntryKind.CERTIFICATE -> R.string.add_certificate
            },
        )

        fun renderEntries() {
            container.removeAllViews()
            val entries = getList(settings, setting.key).orEmpty()
            entries.forEach { entry ->
                if (setting.entryKind == SettingDefinition.StringListSetting.EntryKind.CERTIFICATE) {
                    addCertificateEntryView(view.context, container, settings, setting.key, entry, ::renderEntries)
                } else {
                    addUrlRuleEntryView(
                        container, settings, setting.key, setting.displayNameResId,
                        UrlRuleDialog.allKinds, entry, ::renderEntries,
                    )
                }
            }
            updateUndoVisibility(btnUndo, setting, settings)
        }

        configureButtons(
            view, btnRemove, btnUndo, setting, settings,
            onBeforeRemove = { setList(settings, setting.key, null) },
            onUndoRefreshUi = ::renderEntries,
        )

        renderEntries()

        fun addEntry(entry: String) {
            val values = getList(settings, setting.key).orEmpty()
            if (entry !in values) {
                setList(settings, setting.key, values + entry)
                renderEntries()
            }
        }

        rowAdd.setOnClickListener {
            when (setting.entryKind) {
                SettingDefinition.StringListSetting.EntryKind.DOMAIN ->
                    UrlRuleDialog.show(activity, setting.displayNameResId, null) { rule ->
                        addEntry(rule.stored)
                    }

                SettingDefinition.StringListSetting.EntryKind.CERTIFICATE ->
                    certificateImporter?.invoke()
            }
        }
    }

    private fun addUrlRuleEntryView(
        container: LinearLayout,
        settings: WebAppSettings,
        key: String,
        @StringRes titleRes: Int,
        kinds: List<UrlRule.Kind>,
        value: String,
        onChanged: () -> Unit,
    ) {
        val entryView = inflater.inflate(R.layout.item_string_collection_entry, container, false)
        val imageKind = entryView.findViewById<ImageView>(R.id.imageEntryKind)
        val textValue = entryView.findViewById<TextView>(R.id.textEntryValue)
        val rule = UrlRule.parse(value)
        textValue.text = rule?.value ?: value
        if (rule != null) {
            imageKind.isVisible = true
            imageKind.setImageResource(kindIcon(rule.kind))
            textValue.contentDescription = container.context.getString(
                R.string.url_rule_accessibility,
                container.context.getString(UrlRuleDialog.kindName(rule.kind)),
                rule.value,
            )
        }
        textValue.setOnClickListener {
            UrlRuleDialog.show(activity, titleRes, rule, prefill = rule?.value ?: value, kinds = kinds) { edited ->
                val values = getList(settings, key).orEmpty()
                if (edited.stored == value || edited.stored in values) return@show
                setList(settings, key, values.map { if (it == value) edited.stored else it })
                onChanged()
            }
        }
        bindRemoveEntry(entryView, settings, key, value, onChanged)
        container.addView(entryView)
    }

    private fun addCertificateEntryView(
        context: android.content.Context,
        container: LinearLayout,
        settings: WebAppSettings,
        key: String,
        value: String,
        onChanged: () -> Unit,
    ) {
        val entryView = inflater.inflate(R.layout.item_string_collection_entry, container, false)
        val textValue = entryView.findViewById<TextView>(R.id.textEntryValue)
        textValue.text = entryLabel(context, value)
        textValue.isClickable = false
        textValue.background = null
        bindRemoveEntry(entryView, settings, key, value, onChanged)
        container.addView(entryView)
    }

    private fun bindRemoveEntry(
        entryView: View,
        settings: WebAppSettings,
        key: String,
        value: String,
        onChanged: () -> Unit,
    ) {
        entryView.findViewById<MaterialButton>(R.id.btnRemoveEntry).setOnClickListener {
            setList(settings, key, getList(settings, key).orEmpty() - value)
            onChanged()
        }
    }

    private fun setupBooleanWithSiteList(
        view: View,
        setting: SettingDefinition.BooleanWithSiteListSetting,
        settings: WebAppSettings,
    ) {
        val switch = view.findViewById<MaterialSwitch>(R.id.switchToggle)
        val btnRemove = view.findViewById<MaterialButton>(R.id.btnRemoveOverride)
        val btnUndo = view.findViewById<MaterialButton>(R.id.btnUndo)
        val container = view.findViewById<LinearLayout>(R.id.containerEntries)
        val hairline = view.findViewById<View>(R.id.hairlineEntries)
        val rowAdd = view.findViewById<View>(R.id.rowAddEntry)
        val listKey = setting.listField.key
        val siteKinds = listOf(UrlRule.Kind.DOMAIN)

        bindLabel(view, setting)
        bindAddRow(view, R.string.add_site_exception)

        fun isEnabled(): Boolean = settings.getValue(setting.key) as? Boolean ?: false

        fun render() {
            container.removeAllViews()
            val enabled = isEnabled()
            if (enabled) {
                getList(settings, listKey).orEmpty().forEach { entry ->
                    addUrlRuleEntryView(
                        container, settings, listKey, setting.displayNameResId, siteKinds, entry, ::render,
                    )
                }
            }
            container.isVisible = enabled
            hairline.isVisible = enabled
            rowAdd.isVisible = enabled
            updateUndoVisibility(btnUndo, setting, settings)
        }

        val switchListener = { _: CompoundButton?, checked: Boolean ->
            settings.setValue(setting.key, checked)
            render()
        }

        fun syncUi() {
            switch.setOnCheckedChangeListener(null)
            switch.isChecked = isEnabled()
            switch.setOnCheckedChangeListener(switchListener)
            render()
        }

        syncUi()

        rowAdd.setOnClickListener {
            UrlRuleDialog.show(activity, setting.displayNameResId, null, kinds = siteKinds) { rule ->
                val values = getList(settings, listKey).orEmpty()
                if (rule.stored !in values) {
                    setList(settings, listKey, values + rule.stored)
                    render()
                }
            }
        }

        configureButtons(
            view, btnRemove, btnUndo, setting, settings,
            onBeforeRemove = {
                settings.setValue(setting.key, null)
                setList(settings, listKey, null)
            },
            onUndoRefreshUi = ::syncUi,
        )
    }

    private fun entryLabel(context: android.content.Context, value: String): String =
        CertificatePem.label(value)
            ?: context.getString(R.string.setting_trusted_certificates_unnamed)

    @DrawableRes
    private fun kindIcon(kind: UrlRule.Kind): Int = when (kind) {
        UrlRule.Kind.DOMAIN -> R.drawable.ic_symbols_dns_24
        UrlRule.Kind.URL_PREFIX -> R.drawable.ic_symbols_link_24
        UrlRule.Kind.URL_REGEX, UrlRule.Kind.HOST_REGEX -> R.drawable.ic_symbols_regular_expression_24
    }

    private fun setupStringMap(
        view: View,
        setting: SettingDefinition.StringMapSetting,
        settings: WebAppSettings,
    ) {
        val btnRemove = view.findViewById<MaterialButton>(R.id.btnRemoveOverride)
        val btnUndo = view.findViewById<MaterialButton>(R.id.btnUndo)
        val container = view.findViewById<LinearLayout>(R.id.containerEntries)
        val rowAdd = view.findViewById<View>(R.id.rowAddEntry)

        bindLabel(view, setting)
        bindAddRow(view, R.string.add_preference)

        fun renderEntries() {
            container.removeAllViews()
            val entries = getMap(settings, setting.key).orEmpty()
            entries.forEach { (k, v) ->
                addStringMapEntryView(container, settings, setting, k, v) { renderEntries() }
            }
            updateUndoVisibility(btnUndo, setting, settings)
        }

        if (buttonStrategy is ButtonStrategy.Override && getMap(settings, setting.key) == null) {
            setMap(settings, setting.key, emptyMap())
        }
        configureButtons(
            view, btnRemove, btnUndo, setting, settings,
            onBeforeRemove = { setMap(settings, setting.key, null) },
            onUndoRefreshUi = ::renderEntries,
        )

        renderEntries()

        rowAdd.setOnClickListener {
            showStringMapDialog(view.context, setting, "", "") { key, value ->
                val map = getMap(settings, setting.key).orEmpty().toMutableMap()
                map[key] = value
                setMap(settings, setting.key, map)
                renderEntries()
            }
        }
    }

    private fun showStringMapDialog(
        context: android.content.Context,
        setting: SettingDefinition.StringMapSetting,
        key: String,
        value: String,
        onCommit: (String, String) -> Unit,
    ) {
        SettingDialogs.showKeyValue(
            context,
            setting.displayNameResId,
            setting.keyHintResId,
            setting.valueHintResId,
            key,
            value,
            onCommit,
        )
    }

    private fun addStringMapEntryView(
        container: LinearLayout,
        settings: WebAppSettings,
        setting: SettingDefinition.StringMapSetting,
        key: String,
        value: String,
        onChanged: () -> Unit,
    ) {
        val entryView = inflater.inflate(R.layout.item_string_collection_entry, container, false)
        val textValue = entryView.findViewById<TextView>(R.id.textEntryValue)
        val btnRemoveEntry = entryView.findViewById<MaterialButton>(R.id.btnRemoveEntry)

        textValue.text = entryView.context.getString(R.string.setting_key_value_entry, key, value)

        fun edit() {
            showStringMapDialog(entryView.context, setting, key, value) { newKey, newValue ->
                val map = getMap(settings, setting.key).orEmpty().toMutableMap()
                if (newKey != key) map.remove(key)
                map[newKey] = newValue
                setMap(settings, setting.key, map)
                onChanged()
            }
        }

        textValue.setOnClickListener { edit() }
        btnRemoveEntry.setOnClickListener {
            val map = getMap(settings, setting.key).orEmpty().toMutableMap()
            map.remove(key)
            setMap(settings, setting.key, map)
            onChanged()
        }

        container.addView(entryView)
    }

    private fun bindAddRow(view: View, labelRes: Int) {
        view.findViewById<TextView>(R.id.textAddEntry).setText(labelRes)
        view.findViewById<View>(R.id.hairlineEntries).isVisible = true
    }

    private fun bindLabel(view: View, setting: SettingDefinition) {
        view.findViewById<TextView>(R.id.textSettingName)
            .setText(setting.displayNameResId)

        val description = view.findViewById<TextView>(R.id.textSettingDescription)
        description.setText(setting.descriptionResId)
        description.isVisible = buttonStrategy is ButtonStrategy.GlobalDefaults
    }

    private fun configureButtons(
        view: View,
        btnRemove: MaterialButton,
        btnUndo: MaterialButton,
        setting: SettingDefinition,
        settings: WebAppSettings,
        onBeforeRemove: () -> Unit = {},
        onUndoRefreshUi: () -> Unit,
    ) {
        when (val strategy = buttonStrategy) {
            is ButtonStrategy.Override -> {
                btnUndo.visibility = View.GONE
                btnRemove.visibility = View.VISIBLE
                btnRemove.setOnClickListener {
                    onBeforeRemove()
                    strategy.onRemove(setting, view)
                }
            }

            is ButtonStrategy.GlobalDefaults -> {
                btnRemove.visibility = View.GONE
                updateUndoVisibility(btnUndo, setting, settings)
                btnUndo.setOnClickListener {
                    resetSettingToDefault(setting, settings)
                    onUndoRefreshUi()
                    updateUndoVisibility(btnUndo, setting, settings)
                }
            }
        }
    }

    private fun updateUndoVisibility(
        btnUndo: MaterialButton,
        setting: SettingDefinition,
        settings: WebAppSettings,
    ) {
        if (buttonStrategy !is ButtonStrategy.GlobalDefaults) return
        btnUndo.visibility =
            if (isSettingNonDefault(setting, settings)) View.VISIBLE else View.INVISIBLE
    }

    private fun isSettingNonDefault(setting: SettingDefinition, settings: WebAppSettings): Boolean {
        return setting.allFields.any { field ->
            normalize(settings.getValue(field.key)) != normalize(WebAppSettings.DEFAULTS[field.key])
        }
    }

    private fun normalize(value: Any?): Any? = when (value) {
        is Collection<*> -> value.takeIf { it.isNotEmpty() }
        is Map<*, *> -> value.takeIf { it.isNotEmpty() }
        else -> value
    }

    private fun resetSettingToDefault(setting: SettingDefinition, settings: WebAppSettings) {
        setting.allFields.forEach { field -> settings.setValue(field.key, field.defaultValue) }
    }
}
