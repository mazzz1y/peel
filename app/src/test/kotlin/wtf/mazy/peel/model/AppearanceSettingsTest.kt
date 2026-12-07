package wtf.mazy.peel.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class AppearanceSettingsTest {
    @Test
    fun olderSettingsKeepWebPagesClearOfSystemBars() {
        val restored = Json.decodeFromString<WebAppSettings>("{}")
        assertEquals(true, restored.effective().avoidSystemBars)
    }

    @Test
    fun systemBarSettingBelongsToGlobalAppearance() {
        val key = "isAvoidSystemBars"
        val setting = SettingRegistry.byKey(key)
        assertEquals(SettingSection.GLOBAL, setting?.section)
        assertEquals(SettingCategory.APPEARANCE, setting?.category)
        assertEquals(null, SettingRegistry.forSection(SettingSection.APPEARANCE).find { it.key == key })
    }

    @Test
    fun appearanceSettingRemembersWhenWebPagesCanExtendUnderSystemBars() {
        val key = "isAvoidSystemBars"
        val global = WebAppSettings().apply { setValue(key, false) }
        val restored = Json.decodeFromString<WebAppSettings>(Json.encodeToString(global))
        assertEquals(false, WebAppSettings().effective(restored).avoidSystemBars)
    }
}
