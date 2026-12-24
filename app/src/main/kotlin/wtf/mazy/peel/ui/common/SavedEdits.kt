package wtf.mazy.peel.ui.common

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * What a screen has stored so far, starting from the value it opened with. A save writes only what
 * was edited since, so it needs the value the previous one left behind.
 */
class SavedEdits<T : Any>(private var saved: T) {

    private val saving = Mutex()

    /** [store] gets the value the edit started from and reports whether it was written. */
    suspend fun save(value: T, store: suspend (editedFrom: T) -> Boolean): Boolean = saving.withLock {
        store(saved).also { stored -> if (stored) saved = value }
    }
}
