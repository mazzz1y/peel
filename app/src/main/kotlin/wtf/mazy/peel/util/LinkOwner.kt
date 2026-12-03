package wtf.mazy.peel.util

import wtf.mazy.peel.model.EquivalentDomains

sealed interface LinkOwner<out T> {
    data class One<T>(val app: T) : LinkOwner<T>
    data class Tie<T>(val apps: List<T>) : LinkOwner<T>
    data object None : LinkOwner<Nothing>
}

// A better match that does not take the link leaves it to the sheet, even if a weaker one would.
fun <T> List<T>.ownerOf(match: (T) -> LinkMatch, takes: (T) -> Boolean): LinkOwner<T> {
    val matches = associateWith(match)
    val top = matches.values.maxOrNull()?.takeIf { it.related } ?: return LinkOwner.None
    val best = matches.filterValues { it == top }.keys
    val takers = best.filter(takes)
    return when {
        best.size == 1 && takers.size == 1 -> LinkOwner.One(takers.single())
        takers.size > 1 -> LinkOwner.Tie(takers)
        else -> LinkOwner.None
    }
}

fun isOnSite(appAddress: String, url: String, sameAppDomains: List<String>): Boolean {
    if (SameAppDomainMatcher.matches(url, sameAppDomains)) return true
    val appAt = WebAddress.of(appAddress) ?: return false
    val link = WebAddress.of(url) ?: return false
    val app = appAt.origin
    val scope = appAt.path.substringBeforeLast('/') + "/"
    if (EquivalentDomains.onlySiteOf(link.origin.canonicalHost) == app.canonicalHost) return scope == "/"
    return link.origin.canonicalHost == app.canonicalHost &&
        link.origin.explicitPort == app.explicitPort &&
        link.path.startsWith(scope)
}

private val WebOrigin.explicitPort: Int? get() = port.takeUnless { hasDefaultPort }
