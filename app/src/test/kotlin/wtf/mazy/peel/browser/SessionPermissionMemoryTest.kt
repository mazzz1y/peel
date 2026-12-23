package wtf.mazy.peel.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionPermissionMemoryTest {

    private val memory = SessionPermissionMemory()

    @Test
    fun aGrantStaysWithItsSchemeAndPort() {
        memory.remember("https://example.com", 1, granted = true, forSession = true)
        assertEquals(true, memory.remembered("https://www.example.com:443/page", 1))
        assertNull(memory.remembered("https://example.com:8443", 1))
        assertNull(memory.remembered("http://example.com", 1))
        assertNull(memory.remembered("https://example.com", 2))
    }
}
