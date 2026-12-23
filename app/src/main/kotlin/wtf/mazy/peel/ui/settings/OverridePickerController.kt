package wtf.mazy.peel.ui.settings

import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import wtf.mazy.peel.model.DataManager
import wtf.mazy.peel.model.Protection
import wtf.mazy.peel.model.SettingDefinition
import wtf.mazy.peel.model.SettingRegistry
import wtf.mazy.peel.model.ShareSecretsPolicy
import wtf.mazy.peel.model.WebAppSettings
import wtf.mazy.peel.ui.ProtectionGate
import wtf.mazy.peel.ui.common.GroupPosition
import wtf.mazy.peel.ui.dialog.OverridePickerDialog

class OverridePickerController(
    private val activity: AppCompatActivity,
    private val settings: WebAppSettings,
    private val container: LinearLayout,
    private val addButton: View,
    private val ownerProtected: Boolean,
) : OverridePickerDialog.OnSettingSelectedListener {

    private var viewFactory = createViewFactory()

    fun setup() {
        // The rows repeat view ids, so a restored screen would give each the last one's state.
        container.isSaveFromParentEnabled = false
        refreshList()
        addButton.setOnClickListener { showPickerDialog() }
    }

    override fun onSettingSelected(setting: SettingDefinition) {
        // The new row starts as a copy of the default, password included; on an unprotected
        // screen that needs the unlock the default settings would ask for.
        val copiesSecret = setting is SettingDefinition.BooleanWithCredentialsSetting &&
                ShareSecretsPolicy.hasSecrets(DataManager.globalSettings.settings)
        ProtectionGate.require(
            activity,
            needed = copiesSecret && Protection.global,
            unlocked = ownerProtected,
        ) { addOverride(setting) }
    }

    private fun addOverride(setting: SettingDefinition) {
        val globalSettings = DataManager.globalSettings.settings
        setting.allFields.forEach { field ->
            settings.setValue(field.key, globalSettings.getValue(field.key))
        }
        // A list nobody has filled in yet is null, which would read as no override.
        if (setting is SettingDefinition.StringListSetting && settings.getValue(setting.key) == null) {
            settings.setValue(setting.key, emptyList<String>())
        }
        refreshList()
    }

    fun refresh() {
        refreshList()
    }

    private fun createViewFactory(): SettingRowFactory =
        SettingRowFactory(
            activity.layoutInflater,
            SettingRowFactory.ButtonStrategy.Override { setting, row ->
                removeOverride(setting.key)
                val rippleDuration =
                    activity.resources.getInteger(android.R.integer.config_shortAnimTime).toLong()
                row.postDelayed({ refreshList() }, rippleDuration)
            },
            activity.lifecycleScope,
        )

    private fun refreshList() {
        val allOverriddenKeys = settings.overriddenKeys
        val compoundKeys =
            SettingRegistry.all.flatMapTo(mutableSetOf()) { setting ->
                setting.allFields.drop(1).map { it.key }
            }
        val overriddenKeys = allOverriddenKeys.filter { it !in compoundKeys }

        val overridden = overriddenKeys.mapNotNull { SettingRegistry.byKey(it) }

        container.removeAllViews()
        overridden.forEachIndexed { index, setting ->
            val position = GroupPosition.of(index, overridden.size)
            container.addView(viewFactory.createView(container, setting, settings, position))
        }
    }

    private fun removeOverride(key: String) {
        val setting = SettingRegistry.byKey(key) ?: return
        setting.allFields.forEach { settings.setValue(it.key, null) }
    }

    private fun showPickerDialog() {
        val dialog = OverridePickerDialog.newInstance(settings, this)
        dialog.show(activity.supportFragmentManager, "OverridePickerDialog")
    }
}
