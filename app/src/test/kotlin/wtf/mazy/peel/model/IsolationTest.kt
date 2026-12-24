package wtf.mazy.peel.model

import org.junit.Assert.assertEquals
import org.junit.Test

class IsolationTest {

    @Test
    fun changingTheLifetimeKeepsAProxyChosenElsewhere() {
        val opened = Isolation.Sandboxed(ephemeral = false, proxy = ProxyRoute.Direct)
        val stored = Isolation.Sandboxed(ephemeral = false, proxy = ProxyRoute.Via("p"))

        val merged = Isolation.withChanges(stored, from = opened, to = opened.copy(ephemeral = true))

        assertEquals(Isolation.Sandboxed(ephemeral = true, proxy = ProxyRoute.Via("p")), merged)
    }

    @Test
    fun anUnchangedScreenKeepsWhatIsStored() {
        val stored = Isolation.Sandboxed(ephemeral = true, proxy = ProxyRoute.Direct)
        assertEquals(stored, Isolation.withChanges(stored, from = Isolation.Shared, to = Isolation.Shared))
    }
}
