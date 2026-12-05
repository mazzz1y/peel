package wtf.mazy.peel.model

import wtf.mazy.peel.util.LinkMatch

object LinkSheetRows {

    /** The web apps the sheet may list for [origin], before they are ordered for the link. */
    fun candidates(all: List<WebApp>, origin: LinkOrigin): List<WebApp> = when (origin) {
        is LinkOrigin.Outside -> all.filter(origin.preferred).ifEmpty { all }
        is LinkOrigin.Page -> all.filter { it.uuid != origin.ownerUuid }
        is LinkOrigin.Window.App -> all.filter { it.uuid != origin.app.uuid }
        is LinkOrigin.Window -> all
    }

    private const val RESTING_WEB_APPS = 3

    fun restingCount(rows: List<WebApp>, match: (WebApp) -> LinkMatch): Int {
        val best = rows.firstOrNull()?.let(match)?.takeIf { it.related } ?: return 0
        return rows.take(RESTING_WEB_APPS).takeWhile { match(it) == best }.size
    }
}
