package dev.maxxing.github.network

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Thread-safe request recorder for MockEngine tests that exercise parallel HTTP requests. */
internal class TestRequestLog {
    private val mutex = Mutex()
    private val entries = mutableListOf<String>()

    suspend fun record(value: String) {
        mutex.withLock { entries += value }
    }

    suspend fun values(): List<String> = mutex.withLock { entries.toList() }
}
