package wtf.mazy.peel.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoadAttemptTest {

    private val url = "https://example.com/start"
    private val next = "https://example.com/next"

    @Test
    fun unansweredLoadReportsItsUrl() {
        val attempt = LoadAttempt()
        attempt.start(url)
        assertEquals(url, attempt.stop())
        assertEquals(url, attempt.pendingUrl)
    }

    @Test
    fun settledLoadReportsNothing() {
        val attempt = LoadAttempt()
        attempt.start(url)
        attempt.settleActive()
        assertNull(attempt.stop())
    }

    @Test
    fun settlingWithNoActiveLoadDoesNotTouchTheNextOne() {
        val attempt = LoadAttempt()
        attempt.settleActive()
        attempt.start(url)
        assertEquals(url, attempt.stop())
    }

    @Test
    fun settlingDoesNotCarryIntoTheNextLoad() {
        val attempt = LoadAttempt()
        attempt.start(url)
        attempt.settleActive()
        attempt.stop()
        attempt.start(next)
        assertEquals(next, attempt.stop())
    }

    @Test
    fun downloadReportedBeforeItsPageStartSettles() {
        val attempt = LoadAttempt()
        attempt.downloadStarted()
        attempt.start(url)
        assertNull(attempt.stop())
    }

    @Test
    fun downloadDuringTheLoadSettles() {
        val attempt = LoadAttempt()
        attempt.start(url)
        attempt.downloadStarted()
        assertNull(attempt.stop())
    }

    @Test
    fun downloadDoesNotCarryPastItsLoad() {
        val attempt = LoadAttempt()
        attempt.downloadStarted()
        attempt.start(url)
        attempt.stop()
        attempt.start(next)
        assertEquals(next, attempt.stop())
    }

    @Test
    fun blankDocumentsAreIgnored() {
        val attempt = LoadAttempt()
        attempt.start("about:blank")
        assertNull(attempt.stop())
        assertNull(attempt.pendingUrl)
    }

    @Test
    fun blankStartKeepsTheRealLoadPending() {
        val attempt = LoadAttempt()
        attempt.start(url)
        attempt.start("about:blank")
        assertEquals(url, attempt.stop())
    }

    @Test
    fun secondStopWithoutStartReportsNothing() {
        val attempt = LoadAttempt()
        attempt.start(url)
        attempt.stop()
        assertNull(attempt.stop())
    }

    @Test
    fun retryRepeatsTheLastLoadUnlessItWasADownload() {
        val cases = listOf<Triple<String, LoadAttempt.() -> Unit, String?>>(
            Triple("settled by an error", { start(url); settleActive(); stop() }, url),
            Triple("download during the load", { start(url); downloadStarted(); stop() }, null),
            Triple("download before its start", { downloadStarted(); start(url); stop() }, null),
            Triple("page after a download", {
                start(url); downloadStarted(); stop(); start(next); stop()
            }, next),
        )
        cases.forEach { (name, steps, expected) ->
            assertEquals(name, expected, LoadAttempt().apply(steps).retryUrl)
        }
    }

    @Test
    fun loadReplacedByADirectLoadIsNotReported() {
        val cases = listOf<Triple<String, LoadAttempt.() -> Unit, String?>>(
            Triple("running load replaced", {
                start(url); directLoadAllowed()
            }, null),
            Triple("replacing load reported", {
                start(url); directLoadAllowed(); stop(); start(next)
            }, next),
            Triple("two direct loads before any start", {
                directLoadAllowed(); directLoadAllowed(); start(url); stop(); start(next)
            }, next),
            Triple("direct load that started first", {
                directLoadAllowed(); start(url)
            }, url),
            Triple("used up by its own start", {
                directLoadAllowed(); start(url); stop(); start(next)
            }, next),
            Triple("cleared by a committed page", {
                directLoadAllowed(); clearDirectLoads(); start(url)
            }, url),
            Triple("cleared by reset", {
                directLoadAllowed(); reset(); start(url)
            }, url),
        )
        cases.forEach { (name, steps, expected) ->
            assertEquals(name, expected, LoadAttempt().apply(steps).stop())
        }
    }

    @Test
    fun resetForgetsThePendingLoad() {
        val attempt = LoadAttempt()
        attempt.start(url)
        attempt.reset()
        assertNull(attempt.pendingUrl)
        assertNull(attempt.stop())
    }
}
