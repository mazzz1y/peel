package wtf.mazy.peel.browser

internal class StartLoad {

    private var issued = false
    private var offered: String? = null

    fun offer(url: String): Boolean {
        if (issued) return false
        offered = url
        return true
    }

    fun issue(): String? {
        issued = true
        return offered.also { offered = null }
    }

    fun reset() {
        issued = false
        offered = null
    }
}
