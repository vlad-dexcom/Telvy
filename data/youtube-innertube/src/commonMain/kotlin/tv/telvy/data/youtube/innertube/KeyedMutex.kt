package tv.telvy.data.youtube.innertube

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One FIFO [Mutex] per key (§3.3 "Mutations"): callers with the same key run in call order, others concurrently.
 * Entries are removed when no caller holds or waits for them.
 */
internal class KeyedMutex {
    private class Entry {
        val mutex = Mutex()
        var users = 0
    }

    private val lock = Mutex()
    private val entries = mutableMapOf<Any, Entry>()

    suspend fun <T> withLock(key: Any, block: suspend () -> T): T {
        val entry = lock.withLock { entries.getOrPut(key, ::Entry).also { it.users++ } }
        try {
            return entry.mutex.withLock { block() }
        } finally {
            withContext(NonCancellable) {
                lock.withLock {
                    entry.users--
                    if (entry.users == 0) entries.remove(key)
                }
            }
        }
    }
}
