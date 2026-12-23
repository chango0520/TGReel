package app.tgreel.playback

import app.tgreel.data.td.StreamDownloads
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamPolicyTest {
    @Test
    fun probesSparseSeeksButSkipsContiguousReadsAndEmptyFiles() {
        assertTrue(mayHaveCachedRange(0, 9000, 1000, 5000))
        assertTrue(mayHaveCachedRange(9000, 0, 4000, 5000))
        assertFalse(mayHaveCachedRange(3999, 0, 4000, 5000))
        assertFalse(mayHaveCachedRange(4000, 0, 4000, 5000))
        assertFalse(mayHaveCachedRange(8000, 0, 4000, 4000))
        assertFalse(mayHaveCachedRange(0, 0, 0, 0))
    }

    @Test
    fun onlyReadsContiguousBytesFromTheRequestedPosition() {
        assertEquals(0L, contiguousBytes(49, 200, 50, 30, false))
        assertEquals(30L, contiguousBytes(50, 200, 50, 30, false))
        assertEquals(1L, contiguousBytes(79, 200, 50, 30, false))
        assertEquals(0L, contiguousBytes(80, 200, 50, 30, false))
        assertEquals(1L, contiguousBytes(199, 200, 0, 300, false))
        assertEquals(150L, contiguousBytes(50, 200, 130, 10, true))
        assertEquals(0L, contiguousBytes(200, 200, 0, 300, true))
    }

    @Test
    fun capsWarmReadsAcrossOpensButAllowsAnMp4IndexAtTheEnd() {
        val size = 12_000_000L
        val plan = StreamPlan(active = 1, warm = 2, warmBytes = 2_000_000, later = 3, laterBytes = 500_000)
        assertEquals(StreamRequest(32, 4_000_000, 0), plan.request(1, 4_000_000, size))
        assertEquals(StreamRequest(20, 1_999_990, 10), plan.request(2, 1_999_990, size))
        assertNull(plan.request(2, 2_000_000, size))
        assertEquals(StreamRequest(20, size - 100, 100), plan.request(2, size - 100, size))
        assertEquals(StreamRequest(4, 0, 500_000), plan.request(3, 0, size))
        assertNull(plan.request(3, size - 100, size))
        assertNull(plan.request(99, 0, size))
        assertNull(plan.request(1, size, size))
    }

    @Test
    fun promotionDoesNotWaitForAnotherReadOrRestartAtByteZero() = runTest {
        val sent = mutableListOf<Pair<Int, StreamRequest?>>()
        val downloads = StreamDownloads(this) { id, request -> sent.add(id to request) }
        downloads.select(StreamPlan(active = 1, warm = 2, warmBytes = 1024))
        downloads.request(2, 256, 10_000)
        yield()
        downloads.select(StreamPlan(active = 2))
        downloads.request(1, 0, 10_000) // obsolete player trying to restart
        downloads.request(2, 512, 10_000)
        yield()
        assertEquals(
            listOf(2 to StreamRequest(20, 256, 768), 1 to null, 2 to StreamRequest(32, 256, 0)),
            sent
        )
    }

    @Test
    fun rebufferStopsNeighboursWithoutRestartingCurrentStream() = runTest {
        val sent = mutableListOf<Pair<Int, StreamRequest?>>()
        val downloads = StreamDownloads(this) { id, request -> sent.add(id to request) }
        val window = StreamPlan(active = 1, warm = 2, warmBytes = 1024, later = 3, laterBytes = 128)
        downloads.select(window)
        downloads.request(1, 900, 10_000)
        downloads.request(2, 0, 10_000)
        yield()
        sent.clear()
        downloads.select(StreamPlan(active = 1))
        downloads.request(1, 1000, 10_000)
        downloads.request(2, 500, 10_000)
        yield()
        assertEquals(listOf(2 to null, 3 to null), sent)
        sent.clear()
        downloads.select(window)
        downloads.request(2, 500, 10_000)
        yield()
        assertEquals(listOf(3 to StreamRequest(4, 0, 128), 2 to StreamRequest(20, 500, 524)), sent)
    }

    @Test
    fun rapidReturnDiscardsStaleCancelAndQueuedDownload() = runTest {
        val sent = mutableListOf<Pair<Int, StreamRequest?>>()
        val downloads = StreamDownloads(this) { id, request -> sent.add(id to request) }
        downloads.select(StreamPlan(active = 1))
        downloads.request(1, 0, 1000)
        downloads.select(StreamPlan(active = 2))
        downloads.request(2, 0, 1000)
        downloads.select(StreamPlan(active = 1))
        downloads.request(1, 123, 1000)
        yield()
        assertEquals(listOf(2 to null, 1 to StreamRequest(32, 123, 0)), sent)
    }

    @Test
    fun promotingWarmTailProbeRestartsAtByteZero() = runTest {
        val sent = mutableListOf<Pair<Int, StreamRequest?>>()
        val downloads = StreamDownloads(this) { id, request -> sent.add(id to request) }
        downloads.select(StreamPlan(active = 1, warm = 2, warmBytes = 1024))
        downloads.request(2, 9_500, 10_000)
        yield()
        downloads.select(StreamPlan(active = 2))
        yield()
        assertEquals(
            listOf(2 to StreamRequest(20, 9_500, 500), 1 to null, 2 to StreamRequest(32, 0, 0)),
            sent
        )
    }
}
