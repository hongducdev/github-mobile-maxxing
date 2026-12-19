package dev.maxxing.github.network

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class LruMemoryCacheEpochTest {

    @Test
    fun invalidateWhereRejectsOlderInFlightPutsAndAllowsFreshOnes() = runTest {
        val cache = LruMemoryCache<String, String>(ttl = 5.minutes, maxEntries = 4)
        cache.put("a", "old-a")
        cache.put("b", "old-b")
        val inFlightVersion = cache.version("a")

        cache.invalidateWhere { it == "b" }

        assertNull(cache.peek("b"))
        assertEquals("old-a", cache.peek("a"))
        assertFalse(
            cache.putIfVersion("a", "stale-a", inFlightVersion),
            "invalidateWhere must bump the clear epoch"
        )
        assertEquals("old-a", cache.peek("a"))

        assertTrue(cache.putIfVersion("a", "fresh-a", cache.version("a")))
        assertEquals("fresh-a", cache.peek("a"))
    }

    @Test
    fun clearRejectsOlderInFlightPutsUntilNewVersion() = runTest {
        val cache = LruMemoryCache<String, String>(ttl = 5.minutes, maxEntries = 4)
        cache.put("a", "old-a")
        val inFlightVersion = cache.version("a")

        cache.clear()

        assertNull(cache.peek("a"))
        assertFalse(cache.putIfVersion("a", "stale-a", inFlightVersion))
        assertNull(cache.peek("a"))
        assertTrue(cache.putIfVersion("a", "fresh-a", cache.version("a")))
        assertEquals("fresh-a", cache.peek("a"))
    }

    @Test
    fun invalidateAndUpdateIsAtomicAndRejectsOlderInFlightPut() = runTest {
        val cache = LruMemoryCache<String, String>(ttl = 5.minutes, maxEntries = 4)
        cache.put("a", "v1")
        val inFlight = cache.version("a")

        assertTrue(cache.invalidateAndUpdate("a") { "$it-updated" })
        assertEquals("v1-updated", cache.peek("a"))
        assertFalse(cache.putIfVersion("a", "stale", inFlight))

        // Missing key still advances its epoch so an in-flight put cannot resurrect it.
        val missingVersion = cache.version("missing")
        assertFalse(cache.invalidateAndUpdate("missing") { it })
        assertNull(cache.peek("missing"))
        assertFalse(cache.putIfVersion("missing", "stale", missingVersion))
        assertTrue(cache.putIfVersion("missing", "fresh", cache.version("missing")))
        assertEquals("fresh", cache.peek("missing"))
    }

    @Test
    fun keyEpochMapCapResetsEpochAndStillRejectsStaleInFlightPut() = runTest {
        val cache = LruMemoryCache<String, String>(ttl = 5.minutes, maxEntries = 2)
        val inFlightVersion = cache.version("target")

        // Fill the bounded key-epoch map to the cap; the next new key clears and bumps clearEpoch.
        cache.invalidate("a")
        cache.invalidate("b")
        cache.invalidate("c")

        assertFalse(
            cache.putIfVersion("target", "stale-target", inFlightVersion),
            "Cap reset must keep stale in-flight puts rejected via clearEpoch"
        )
        assertNull(cache.peek("target"))

        assertTrue(cache.putIfVersion("target", "fresh-target", cache.version("target")))
        assertEquals("fresh-target", cache.peek("target"))

        // Invalidation after reset still advances that key and blocks an older version.
        val beforeInvalidate = cache.version("target")
        cache.invalidate("target")
        assertNull(cache.peek("target"))
        assertFalse(cache.putIfVersion("target", "stale-target-2", beforeInvalidate))
        assertTrue(cache.putIfVersion("target", "fresh-target-2", cache.version("target")))
        assertEquals("fresh-target-2", cache.peek("target"))
    }
}
