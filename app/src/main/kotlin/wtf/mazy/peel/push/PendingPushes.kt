package wtf.mazy.peel.push

/** Push messages whose site has not shown a notification yet, counted per site. */
internal class PendingPushes {

    private val counts = mutableMapOf<String, Int>()

    val isEmpty: Boolean get() = counts.isEmpty()

    fun add(site: String) {
        counts.merge(site, 1, Int::plus)
    }

    fun release(site: String): Boolean {
        val count = counts[site] ?: return false
        if (count > 1) counts[site] = count - 1 else counts.remove(site)
        return true
    }

    fun clear() {
        counts.clear()
    }
}
