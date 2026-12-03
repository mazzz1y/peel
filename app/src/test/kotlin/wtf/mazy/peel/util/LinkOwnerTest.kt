package wtf.mazy.peel.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.mazy.peel.model.UrlRule

class LinkOwnerTest {

    private data class Site(val app: String, val url: String, val expected: Boolean, val sameApp: List<String> = emptyList())

    @Test
    fun tellsTheSite() {
        val cases = listOf(
            Site("https://github.com/", "https://github.com/x", true),
            Site("https://github.com/", "https://www.github.com/x", true),
            Site("https://github.com/", "https://gist.github.com/y", false),
            Site("https://github.com/", "https://example.github.io/", false),
            Site("https://mail.google.com/", "https://mail.google.com/mail/u/0/", true),
            Site("https://mail.google.com/", "https://docs.google.com/d/1", false),
            Site("https://mail.google.com/", "https://www.google.com/search?q=x", false),
            Site("https://m.youtube.com/", "https://www.youtube.com/watch?v=x", true),
            Site("https://m.youtube.com/", "https://youtu.be/x", true),
            Site("https://www.youtube.com/feed/", "https://youtu.be/x", false),
            Site("https://example.com/home", "https://example.com/post/1", true),
            Site("https://example.com/?feed=home", "https://example.com/post/1", true),
            Site("https://example.com/wiki/", "https://example.com/wiki/Page", true),
            Site("https://example.com/wiki/", "https://example.com/wikipedia", false),
            Site("https://example.com/wiki/", "https://example.com/blog/post", false),
            Site("https://example.com/wiki", "https://example.com/blog/post", true),
            Site("https://example.com/", "https://example.de/", false),
            Site("https://example.com/", "https://docs.example.com/page", true, sameApp = listOf("docs.example.com")),
            Site("https://www.google.com/", "https://goo.gl/x", false),
            Site("http://nas.local:5000/", "http://nas.local:8096/web", false),
            Site("http://nas.local:5000/", "http://nas.local:5000/files", true),
        )
        val mismatches = cases.mapNotNull { case ->
            val actual = isOnSite(case.app, case.url, case.sameApp)
            "${case.app} ← ${case.url}: expected ${case.expected}, got $actual".takeIf { actual != case.expected }
        }
        assertTrue(mismatches.joinToString("\n"), mismatches.isEmpty())
    }

    private data class App(val name: String, val address: String, val default: Boolean, val sameApp: List<String> = emptyList())

    private data class Owner(val name: String, val apps: List<App>, val link: String, val expected: LinkOwner<String>)

    @Test
    fun picksTheOwner() {
        val example = App("example", "https://example.com/", true, listOf("docs.example.com"))
        val docsOff = App("docs", "https://docs.example.com/", false)
        val docsOn = docsOff.copy(default = true)
        val mailFirst = App("first", "https://mail.google.com/mail/u/0/", true)
        val mailSecond = App("second", "https://mail.google.com/mail/u/1/", true)
        val work = App("work", "https://github.com/", true)
        val personal = App("personal", "https://github.com/", true)
        val cases = listOf(
            Owner("own site", listOf(example), "https://example.com/x", LinkOwner.One("example")),
            Owner("setting off", listOf(docsOff), "https://docs.example.com/page", LinkOwner.None),
            Owner("better match without the setting", listOf(example, docsOff), "https://docs.example.com/page", LinkOwner.None),
            Owner("both set, more precise wins", listOf(example, docsOn), "https://docs.example.com/page", LinkOwner.One("docs")),
            Owner("both set, own host", listOf(example, docsOn), "https://example.com/x", LinkOwner.One("example")),
            Owner("second account", listOf(mailFirst, mailSecond), "https://mail.google.com/mail/u/1/#inbox", LinkOwner.One("second")),
            Owner("first account", listOf(mailFirst, mailSecond), "https://mail.google.com/mail/u/0/#inbox", LinkOwner.One("first")),
            Owner("two sandboxes tie", listOf(work, personal), "https://github.com/x", LinkOwner.Tie(listOf("work", "personal"))),
            Owner("tie with one unset", listOf(work, personal.copy(default = false)), "https://github.com/x", LinkOwner.None),
            Owner("off its site", listOf(example), "https://other.example.org/", LinkOwner.None),
        )
        val mismatches = cases.mapNotNull { case ->
            val owner = case.apps.ownerOf({ linkMatch(it.address, case.link) { url -> rulesFor(url, it.sameApp) } }) {
                it.default && isOnSite(it.address, case.link, it.sameApp)
            }
            val actual = when (owner) {
                is LinkOwner.One -> LinkOwner.One(owner.app.name)
                is LinkOwner.Tie -> LinkOwner.Tie(owner.apps.map { it.name })
                LinkOwner.None -> LinkOwner.None
            }
            "${case.name}: expected ${case.expected}, got $actual".takeIf { actual != case.expected }
        }
        assertEquals(mismatches.joinToString("\n"), 0, mismatches.size)
    }

    private fun rulesFor(url: String, entries: List<String>): List<UrlRule> =
        SameAppDomainMatcher.matching(url, entries)
}
