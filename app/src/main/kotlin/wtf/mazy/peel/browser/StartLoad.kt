package wtf.mazy.peel.browser

internal class StartLoad {

    private var issued = false
    private var handed: String? = null

    fun hand(url: String): Boolean {
        if (issued) return false
        handed = url
        return true
    }

    fun issue(): String? {
        issued = true
        return handed.also { handed = null }
    }

    fun reset() {
        issued = false
        handed = null
    }
}
