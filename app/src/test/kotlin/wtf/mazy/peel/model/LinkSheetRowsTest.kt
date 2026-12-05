package wtf.mazy.peel.model

import org.junit.Assert.assertEquals
import org.junit.Test
import wtf.mazy.peel.util.linkMatch

class LinkSheetRowsTest {

    private val gitHub = WebApp(baseUrl = "https://github.com", title = "GitHub")
    private val gitLab = WebApp(baseUrl = "https://gitlab.com", title = "GitLab", groupUuid = "work")
    private val news = WebApp(baseUrl = "https://news.example.com", title = "News")
    private val all = listOf(gitHub, gitLab, news)

    @Test
    fun candidatesLeaveOutTheCurrentWindowsWebApp() {
        val cases = listOf(
            LinkOrigin.Outside { true } to all,
            LinkOrigin.Outside { it.groupUuid == "work" } to listOf(gitLab),
            LinkOrigin.Outside { false } to all,
            LinkOrigin.Page(gitHub.uuid) to listOf(gitLab, news),
            LinkOrigin.Page(news.uuid) to listOf(gitHub, gitLab),
            LinkOrigin.Page(null) to all,
            LinkOrigin.Window.App(gitHub) to listOf(gitLab, news),
            LinkOrigin.Window.App(WebApp(baseUrl = "https://example.com", title = "Transient")) to all,
            LinkOrigin.Window.PrivateSession to all,
            LinkOrigin.Window.Extension to all,
        )
        cases.forEach { (origin, expected) ->
            assertEquals(origin.toString(), expected, LinkSheetRows.candidates(all, origin))
        }
    }

    @Test
    fun theRestingSheetShowsTheBestMatchesOnly() {
        data class Case(val name: String, val link: String, val addresses: List<String>, val expected: Int)
        val cases = listOf(
            Case("sibling subdomain waits", "https://app.example.com/inbox",
                listOf("https://app.example.com/", "https://other.example.com/"), 1),
            Case("same address in two sandboxes", "https://example.com/a",
                listOf("https://example.com/", "https://example.com/", "https://docs.example.com/"), 2),
            Case("best is on the parent domain", "https://www.reddit.com/",
                listOf("https://www.reddit.com/r/androiddev/", "https://old.reddit.com/"), 1),
            Case("only unrelated", "https://example.com/a",
                listOf("https://github.com/", "https://gitlab.com/"), 0),
            Case("unrelated after the best is not reached", "https://example.com/a",
                listOf("https://example.com/", "https://github.com/"), 1),
            Case("no rows", "https://example.com/a", emptyList(), 0),
            Case("at most three of many ties", "https://app.example.com/x",
                (1..20).map { "https://s$it.example.com/" }, 3),
        )
        cases.forEach { case ->
            val rows = case.addresses.map { WebApp(baseUrl = it, title = it) }
            val matches = rows.associateWith { linkMatch(it.baseUrl, case.link) { emptyList() } }
            val ordered = rows.sortedByDescending(matches::getValue)
            assertEquals(case.name, case.expected, LinkSheetRows.restingCount(ordered, matches::getValue))
        }
    }
}
