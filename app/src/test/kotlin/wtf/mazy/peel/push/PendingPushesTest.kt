package wtf.mazy.peel.push

import org.junit.Assert.assertEquals
import org.junit.Test

class PendingPushesTest {

    private val a = "https://a.example^"
    private val b = "https://b.example^"

    @Test
    fun emptiesOnlyWhenEverySiteHasShown() {
        val cases = listOf<Triple<String, PendingPushes.() -> Unit, Boolean>>(
            Triple("nothing held", {}, true),
            Triple("one held", { add(a) }, false),
            Triple("one held and shown", { add(a); release(a) }, true),
            Triple("two from one site, one shown", { add(a); add(a); release(a) }, false),
            Triple("two from one site, both shown", { add(a); add(a); release(a); release(a) }, true),
            Triple("another site shown", { add(a); release(b) }, false),
            Triple("shown without a push", { release(a) }, true),
            Triple("two sites, both shown", { add(a); add(b); release(b); release(a) }, true),
            Triple("cleared", { add(a); add(b); clear() }, true),
        )
        cases.forEach { (name, steps, expected) ->
            assertEquals(name, expected, PendingPushes().apply(steps).isEmpty)
        }
    }

    @Test
    fun releaseTellsWhetherAnythingWasPending() {
        val cases = listOf<Triple<String, PendingPushes.() -> Unit, Boolean>>(
            Triple("pending", { add(a) }, true),
            Triple("never added", {}, false),
            Triple("cleared by the deadline", { add(a); clear() }, false),
            Triple("already released", { add(a); release(a) }, false),
        )
        cases.forEach { (name, steps, expected) ->
            assertEquals(name, expected, PendingPushes().apply(steps).release(a))
        }
    }
}
