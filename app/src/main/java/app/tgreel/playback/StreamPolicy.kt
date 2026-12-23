package app.tgreel.playback

/** TDLib may have holes in the file. Only the reported contiguous interval is readable. */
internal fun contiguousBytes(position: Long, size: Long, offset: Long, prefix: Long, complete: Boolean): Long {
    if (position !in 0 until size) return 0
    if (complete) return size - position
    if (position < offset) return 0
    return (prefix - (position - offset)).coerceIn(0L, size - position)
}

/** Only a seek outside the reported range, with evidence of other bytes, warrants a TDLib query. */
internal fun mayHaveCachedRange(position: Long, offset: Long, prefix: Long, downloaded: Long): Boolean =
    downloaded > prefix && (position < offset || position - offset > prefix)

internal data class StreamRequest(val priority: Int, val offset: Long, val limit: Long)

internal data class StreamPlan(
    val active: Int = 0,
    val warm: Int = 0,
    val warmBytes: Long = 0,
    val later: Int = 0,
    val laterBytes: Long = 0
) {
    fun owns(id: Int) = id > 0 && (id == active || id == warm || id == later)

    /** A paused extractor can repeatedly read ahead. Bound the prefix across all its reads. */
    fun request(id: Int, position: Long, size: Long): StreamRequest? {
        if (id <= 0 || position !in 0 until size) return null
        val remaining = size - position
        return when {
            id == active -> StreamRequest(32, position, 0)
            id == warm && position < warmBytes ->
                StreamRequest(20, position, minOf(remaining, warmBytes - position))
            // Some MP4s store the sample index at the end.
            id == warm && remaining <= TAIL_BYTES -> StreamRequest(20, position, remaining)
            id == later && position < laterBytes ->
                StreamRequest(4, position, minOf(remaining, laterBytes - position))
            else -> null
        }
    }

    private companion object {
        const val TAIL_BYTES = 512L * 1024
    }
}
