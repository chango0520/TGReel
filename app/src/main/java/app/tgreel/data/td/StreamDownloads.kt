package app.tgreel.data.td

import app.tgreel.playback.StreamPlan
import app.tgreel.playback.StreamRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Coalesce contiguous reads and serialize TDLib commands for each file across rapid swipes. */
internal class StreamDownloads(
    private val scope: CoroutineScope,
    private val send: suspend (Int, StreamRequest?) -> Unit
) {
    private val current = MutableStateFlow(StreamPlan())
    val plan = current.asStateFlow()
    private val requests = mutableMapOf<Int, StreamRequest>()
    private val sizes = mutableMapOf<Int, Long>()
    private val locks = Array(8) { Mutex() }

    @Synchronized
    fun select(next: StreamPlan) {
        val previous = current.value
        if (next == previous) return
        current.value = next
        for (id in listOf(previous.active, previous.warm, previous.later)) {
            if (id > 0 && !next.owns(id)) {
                requests.remove(id)
                sizes.remove(id)
                dispatch(id, null)
            }
        }
        // Upgrade an in-flight prefix immediately, even if ExoPlayer is still consuming RAM.
        // If warm only probed an MP4 tail index, start from byte 0 rather than pulling the tail at priority 32.
        if (next.active != previous.active && requests.containsKey(next.active)) {
            val old = requests.getValue(next.active)
            val wasTailProbe = previous.warm == next.active && previous.warmBytes > 0L &&
                old.offset >= previous.warmBytes
            val offset = if (wasTailProbe) 0L else old.offset
            request(next.active, offset, sizes[next.active] ?: Long.MAX_VALUE)
        }
        if (next.later > 0) request(next.later, 0, sizes[next.later] ?: Long.MAX_VALUE)
    }

    @Synchronized
    fun request(id: Int, position: Long, size: Long, retry: Boolean = false) {
        if (size in 1 until Long.MAX_VALUE) sizes[id] = size
        val request = current.value.request(id, position, size) ?: return
        val old = requests[id]
        if (!retry && old != null && old.priority == request.priority && old.offset <= position &&
            (old.limit == 0L || position - old.offset < old.limit)
        ) return
        requests[id] = request
        dispatch(id, request)
    }

    private fun dispatch(id: Int, request: StreamRequest?) {
        scope.launch {
            locks[(id and Int.MAX_VALUE) % locks.size].withLock {
                // A queued cancel must never hit a file that has since become active again.
                val valid = synchronized(this@StreamDownloads) {
                    if (request == null) !current.value.owns(id) else requests[id] === request
                }
                if (valid) send(id, request)
            }
        }
    }
}
