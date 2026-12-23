package wtf.mazy.peel.util

import org.junit.Assert.assertEquals
import org.junit.Test
import wtf.mazy.peel.model.WebAppSettings
import wtf.mazy.peel.model.effective

class ReceivesCredentialsTest {

    private fun settings(vararg sameApp: String) =
        WebAppSettings.createWithDefaults().copy(isAlwaysHttps = false, sameAppDomains = sameApp.toList()).effective()

    @Test
    fun onlyTheAppsOwnSiteAndSameAppAddresses() {
        val cases = listOf(
            Triple("https://example.com/", "https://example.com/private", true),
            Triple("https://example.com/", "https://www.example.com/", true),
            Triple("https://example.com/", "https://files.example.com/", true),
            Triple("https://example.com/", "https://example.org/", false),
            Triple("https://alice.duckdns.org/", "https://evil.duckdns.org/", false),
            Triple("https://example.com/", "https://notexample.com/", false),
            Triple("https://m.duckdns.org/", "https://evil.duckdns.org/", false),
            Triple("https://www.duckdns.org/", "https://evil.duckdns.org/", false),
            Triple("https://example.com/", "http://example.com/", false),
            Triple("http://nas:5000/", "http://nas:5000/x", true),
            Triple("https://example.com/", "https://auth.partner.net/", true),
            Triple("https://example.com/", "https://other.net/", false),
            Triple("https://example.com/", "", false),
        )
        cases.forEach { (app, url, expected) ->
            assertEquals("$app -> $url", expected, receivesCredentials(app, url, settings("auth.partner.net")))
        }
    }

    @Test
    fun upgradesAnyCaseOfHttp() {
        val upgrading = WebAppSettings.createWithDefaults().copy(isAlwaysHttps = true).effective()
        assertEquals("https://Example.com/A?b=http://c", upgrading.upgradeUrl("HTTP://Example.com/A?b=http://c"))
        assertEquals("https://example.com/", upgrading.upgradeUrl("https://example.com/"))
    }
}
