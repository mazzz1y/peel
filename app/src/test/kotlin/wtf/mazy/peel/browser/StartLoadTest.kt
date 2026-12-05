package wtf.mazy.peel.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class StartLoadTest {

    private val first = "https://example.com/a"
    private val second = "https://example.com/b"

    @Test
    fun startLoadTakesTheNewestOfferedAddressOnce() {
        val cases = listOf<Triple<String, StartLoad.() -> String?, String?>>(
            Triple("nothing offered", { issue() }, null),
            Triple("offered before issue", { offer(first); issue() }, first),
            Triple("newest offer wins", { offer(first); offer(second); issue() }, second),
            Triple("taken only once", { offer(first); issue(); issue() }, null),
            Triple("reset drops the offered address", { offer(first); reset(); issue() }, null),
        )
        cases.forEach { (name, steps, expected) ->
            assertEquals(name, expected, StartLoad().steps())
        }
    }

    @Test
    fun offerIsAcceptedOnlyBeforeTheStartLoad() {
        val cases = listOf<Triple<String, StartLoad.() -> Boolean, Boolean>>(
            Triple("before issue", { offer(first) }, true),
            Triple("after issue", { issue(); offer(first) }, false),
            Triple("after reset", { issue(); reset(); offer(first) }, true),
        )
        cases.forEach { (name, steps, expected) ->
            assertEquals(name, expected, StartLoad().steps())
        }
    }
}
