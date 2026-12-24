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
import wtf.mazy.peel.util.biometricUnavailableReason
import wtf.mazy.peel.util.toast

class OverridePickerController(
    private val activity: AppCompatActivity,
    private val settings: WebAppSettings,
    private val container: LinearLayout,
    private val addButton: View,
    private val ownerProtected: Boolean,
    private val inheritsLock: () -> Boolean,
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
        if (setting.locks && Protection.global && refusedWithoutUnlock()) return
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
                val unlocked = settings.isBiometricProtection == false
                if (setting.locks && unlocked && inheritsLock() && refusedWithoutUnlock()) return@Override
                removeOverride(setting.key)
                val rippleDuration =
                    activity.resources.getInteger(android.R.integer.config_shortAnimTime).toLong()
                row.postDelayed({ refreshList() }, rippleDuration)
            },
            activity.lifecycleScope,
        )

    private val SettingDefinition.locks: Boolean
        get() = key == WebAppSettings::isBiometricProtection.name

    // Without a way to unlock, not even this screen would open again to switch it off.
    private fun refusedWithoutUnlock(): Boolean {
        val reason = activity.biometricUnavailableReason() ?: return false
        activity.toast(reason, long = true)
        return true
    }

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
