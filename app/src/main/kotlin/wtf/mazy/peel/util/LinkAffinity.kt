package wtf.mazy.peel.util

import wtf.mazy.peel.model.DataManager
import wtf.mazy.peel.model.EffectiveSettings
import wtf.mazy.peel.model.UrlRule
import wtf.mazy.peel.model.WebApp

fun belongsToApp(origin: String, url: String, settings: EffectiveSettings): Boolean {
    val base = settings.upgradeUrl(origin)
    return isSameCanonicalHost(base, url) || linkMatch(base, url, settings).belongs
}

/**
 * Whether [url] may be sent the web app's stored password unasked: its own host, one below it, or
 * a same-app address. Not a neighbour such as another `*.duckdns.org`, which can be anyone's, nor
 * plain HTTP when the web app uses HTTPS.
 */
fun receivesCredentials(origin: String, url: String, settings: EffectiveSettings): Boolean {
    val base = settings.upgradeUrl(origin)
    val own = WebOrigin.of(base) ?: return false
    val target = WebOrigin.of(url) ?: return false
    val hosts = setOf(WebOrigin.rawHost(base), WebOrigin.rawHost(url))
    if (hosts.size > 1 && hosts.any(WebOrigin::isAmbiguousHost)) return false
    if (own.scheme == "https" && target.scheme != "https") return false
    return own.canonicalHost == target.canonicalHost ||
            target.host.endsWith(".${own.host}") ||
            SameAppDomainMatcher.matches(url, settings.sameAppDomains.filterNot(UrlRule::hasAmbiguousHost))
}

fun linkMatch(appAddress: String, url: String, settings: EffectiveSettings): LinkMatch =
    linkMatch(appAddress, url) { SameAppDomainMatcher.matching(it, settings.sameAppDomains) }

/** The web app's address as it opens, after its HTTPS upgrade. */
val WebApp.address: String get() = DataManager.effectiveSettings(this).upgradeUrl(baseUrl)

fun WebApp.linkMatch(url: String): LinkMatch =
    linkMatch(address, url, DataManager.effectiveSettings(this))

fun List<WebApp>.byAffinity(url: String): Map<WebApp, LinkMatch> {
    val matches = associateWith { it.linkMatch(url) }
    return sortedWith(compareByDescending<WebApp> { matches.getValue(it) }.thenBy { it.title })
        .associateWith(matches::getValue)
}
