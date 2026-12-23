package wtf.mazy.peel.browser

internal class StartLoad {

    data class Request(val url: String, val fresh: Boolean = false)

    var issued = false
        private set
    private var offered: Request? = null

    fun offer(request: Request): Boolean {
        if (issued) return false
        offered = request
        return true
    }

    fun issue(): Request? {
        issued = true
        return offered.also { offered = null }
    }

    fun reset() {
        issued = false
        offered = null
    }
}
