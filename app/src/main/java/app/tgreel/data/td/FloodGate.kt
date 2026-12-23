package app.tgreel.data.td

import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight FloodWait circuit breaker borrowed from TGFeed's core idea:
 * CLOSED -> OPEN (after 429 or repeated silent timeouts) -> HALF_OPEN (single probe) -> CLOSED.
 */
class FloodGate(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val timeoutThreshold: Int = 3,
    private val timeoutWindowMs: Long = 60_000L,
    private val probeIntervalMs: Long = 5_000L
) {
    enum class State { CLOSED, OPEN, HALF_OPEN }

    private class Bucket {
        var state: State = State.CLOSED
        var silencedUntilMs: Long = 0L
        var consecutiveOpens: Int = 0
        var lastProbeMs: Long = 0L
        val timeoutTimestamps = ArrayDeque<Long>()
    }

    private val buckets = ConcurrentHashMap<String, Bucket>()

    @Synchronized
    fun canSend(family: String): Boolean {
        val now = clockMs()
        val bucket = buckets.getOrPut(family) { Bucket() }
        return when (bucket.state) {
            State.CLOSED -> true
            State.OPEN -> {
                if (now >= bucket.silencedUntilMs) {
                    bucket.state = State.HALF_OPEN
                    bucket.lastProbeMs = now
                    true
                } else {
                    false
                }
            }
            State.HALF_OPEN -> {
                if (now - bucket.lastProbeMs >= probeIntervalMs) {
                    bucket.lastProbeMs = now
                    true
                } else {
                    false
                }
            }
        }
    }

    @Synchronized
    fun reportSuccess(family: String) {
        val bucket = buckets[family] ?: return
        bucket.timeoutTimestamps.clear()
        if (bucket.state == State.HALF_OPEN) {
            bucket.state = State.CLOSED
            bucket.consecutiveOpens = 0
            bucket.silencedUntilMs = 0L
        }
    }

    @Synchronized
    fun reportFloodWait(family: String, retryAfterSec: Long) {
        val now = clockMs()
        val bucket = buckets.getOrPut(family) { Bucket() }
        val waitMs = (retryAfterSec.coerceAtLeast(1L)) * 1000L
        bucket.state = State.OPEN
        bucket.consecutiveOpens++
        bucket.silencedUntilMs = maxOf(bucket.silencedUntilMs, now + waitMs)
    }

    @Synchronized
    fun reportTimeout(family: String) {
        val now = clockMs()
        val bucket = buckets.getOrPut(family) { Bucket() }
        while (bucket.timeoutTimestamps.isNotEmpty() &&
            now - bucket.timeoutTimestamps.first() > timeoutWindowMs
        ) {
            bucket.timeoutTimestamps.removeFirst()
        }
        bucket.timeoutTimestamps.addLast(now)
        if (bucket.state == State.HALF_OPEN || bucket.timeoutTimestamps.size >= timeoutThreshold) {
            bucket.consecutiveOpens++
            val backoffSec = when (bucket.consecutiveOpens) {
                1 -> 60L
                2 -> 180L
                3 -> 600L
                else -> 1800L
            }
            bucket.state = State.OPEN
            bucket.silencedUntilMs = now + backoffSec * 1000L
            bucket.timeoutTimestamps.clear()
        }
    }

    @Synchronized
    fun stateOf(family: String): State = buckets[family]?.state ?: State.CLOSED
}
