package wtf.mazy.peel.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebAppSettingsTest {

    @Test
    fun anEditKeepsWhatChangedElsewhereMeanwhile() {
        val opened = WebAppSettings(isUseBasicAuth = true, basicAuthUsername = "old")
        val edited = opened.copy(basicAuthUsername = "new")
        val stored = opened.copy(sameAppDomains = listOf("added.example"))

        val merged = stored.withChanges(from = opened, to = edited)

        assertEquals("new", merged.basicAuthUsername)
        assertEquals(listOf("added.example"), merged.sameAppDomains)
        assertEquals(true, merged.isUseBasicAuth)
    }

    @Test
    fun anEditCanRemoveAnOverride() {
        val opened = WebAppSettings(isUseBasicAuth = true)
        assertNull(opened.withChanges(from = opened, to = WebAppSettings()).isUseBasicAuth)
    }

    @Test
    fun aSwitchTurnedOffForOneWebAppStaysOff() {
        val key = SettingRegistry.all
            .filterIsInstance<SettingDefinition.LanguagePairMapSetting>().single().key
        val settings = WebAppSettings().apply { setValue(key, false) }
        settings.sanitize(asOverride = true)
        assertEquals(false, settings.getValue(key))
    }
}
