package wtf.mazy.peel.gecko

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoSession
import wtf.mazy.peel.util.App
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds

/** Hands a session, and what to do once its host closes, to the activity that will display it. */
object SessionHandoff {

    class HandedSession(val session: GeckoSession, val onClose: (() -> Unit)?)

    private val pending = mutableMapOf<String, HandedSession>()
    private val counter = AtomicLong()

    fun put(session: GeckoSession, onClose: (() -> Unit)? = null): String {
        val key = counter.incrementAndGet().toString()
        synchronized(pending) { pending[key] = HandedSession(session, onClose) }
        App.appScope.launch(Dispatchers.Main) {
            delay(PICKUP_TIMEOUT_MS.milliseconds)
            take(key)?.session?.close()
        }
        return key
    }

    // Android can refuse to open the window without saying so, as it does from the background. Its
    // session would then keep its sandbox in use.
    private const val PICKUP_TIMEOUT_MS = 30_000L

    fun take(key: String): HandedSession? = synchronized(pending) { pending.remove(key) }
}
