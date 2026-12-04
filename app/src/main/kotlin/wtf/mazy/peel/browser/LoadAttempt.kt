package wtf.mazy.peel.browser

internal class LoadAttempt {

    var pendingUrl: String? = null
        private set

    private var active = false
    private var settled = false

    // Gecko reports a download before the page start of the load it came from.
    private var downloadPending = false
    private var endedInDownload = false

    // Gecko stops the running load before the next one starts, so that stop comes while this is
    // above zero.
    private var directLoadsAhead = 0

    val retryUrl: String?
        get() = pendingUrl.takeUnless { endedInDownload }

    fun start(url: String) {
        if (isBlankDocument(url)) return
        if (directLoadsAhead > 0) directLoadsAhead--
        pendingUrl = url
        active = true
        settled = downloadPending
        endedInDownload = downloadPending
        downloadPending = false
    }

    fun settleActive() {
        if (active) settled = true
    }

    fun directLoadAllowed() {
        directLoadsAhead++
    }

    fun clearDirectLoads() {
        directLoadsAhead = 0
    }

    fun downloadStarted() {
        if (active) {
            settled = true
            endedInDownload = true
        } else {
            downloadPending = true
        }
    }

    /** Returns the URL of the load that just stopped, unless something else answered it. */
    fun stop(): String? {
        if (!active) return null
        active = false
        downloadPending = false
        if (directLoadsAhead > 0) return null
        return pendingUrl.takeUnless { settled }
    }

    fun reset() {
        pendingUrl = null
        active = false
        settled = false
        downloadPending = false
        endedInDownload = false
        directLoadsAhead = 0
    }
}
