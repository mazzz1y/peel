package wtf.mazy.peel.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class StartLoadTest {

    private val first = "https://example.com/a"
    private val second = "https://example.com/b"

    @Test
    fun addressHandedBeforeTheStartLoadIsUsedOnce() {
        val cases = listOf<Triple<String, StartLoad.() -> Any?, Any?>>(
            Triple("nothing handed", { issue() }, null),
            Triple("handed before issue", { hand(first); issue() }, first),
            Triple("newest handed wins", { hand(first); hand(second); issue() }, second),
            Triple("taken only once", { hand(first); issue(); issue() }, null),
            Triple("refused after issue", { issue(); hand(first) }, false),
            Triple("accepted before issue", { hand(first) }, true),
            Triple("reset reopens", { issue(); reset(); hand(first) }, true),
            Triple("reset drops the handed address", { hand(first); reset(); issue() }, null),
        )
        cases.forEach { (name, steps, expected) ->
            assertEquals(name, expected, StartLoad().steps())
        }
    }
}
