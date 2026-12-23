package app.tgreel.playback

import android.content.Context
import android.net.ConnectivityManager
import app.tgreel.data.model.FeedPost
import app.tgreel.data.model.MediaItem
import app.tgreel.data.td.TdRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext

/** Main-thread owner of the playback slots, shared by the feed and Saved Messages. */
class PreloadScheduler(
    context: Context,
    private val td: TdRepository,
    private val pool: PlayerPool
) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var current: MediaItem? = null

    fun activate(item: MediaItem) {
        if (item == current) return
        current = item
        td.streams.select(StreamPlan(active = item.fileId))
        if (item.isVideoLike && !item.isDownloaded && pool.peek(item.messageKey) == null) {
            // Overlap the first network request with player creation and the Room position lookup.
            td.streams.request(item.fileId, 0L, item.fileSizeBytes)
        }
        pool.activate(item.messageKey.takeIf { item.isVideoLike })
    }

    /** Give a fast fling a head start without allocating another decoder or changing the audio. */
    suspend fun preview(item: MediaItem, cellularMaxMb: Int) {
        val owner = current ?: return
        if (!item.isVideoLike || item.fileId <= 0 || td.streams.plan.value.owns(item.fileId)) return
        if (isMetered() && item.fileSizeBytes !in 1L..(cellularMaxMb * MIB)) return
        val previous = td.streams.plan.value
        if (current != owner || previous.owns(item.fileId)) return
        val preview = previous.copy(later = item.fileId, laterBytes = MIB / 2)
        td.streams.select(preview)
        try {
            awaitCancellation()
        } finally {
            // Restore the prior window only if the drag was abandoned before promotion.
            if (td.streams.plan.value === preview) td.streams.select(previous)
        }
    }

    private suspend fun isMetered() = withContext(Dispatchers.IO) {
        connectivity?.isActiveNetworkMetered != false
    }

    /** Keep any prepared frames but give the foreground stream all available bandwidth. */
    fun pausePreloads(item: MediaItem) {
        if (item == current) td.streams.select(StreamPlan(active = item.fileId))
    }

    suspend fun schedule(
        posts: List<FeedPost>,
        index: Int,
        item: MediaItem,
        direction: Int,
        cellularMaxMb: Int
    ) {
        if (item != current) return
        val metered = isMetered()
        if (item != current) return
        val maxBytes = if (metered) cellularMaxMb * MIB else Long.MAX_VALUE
        val targets = preloadTargets(posts, index, item, direction, maxBytes)
        val warm = targets.firstOrNull()
        val later = targets.getOrNull(1)
        td.streams.select(
            StreamPlan(
                active = item.fileId,
                warm = warm?.fileId ?: 0,
                warmBytes = if (metered) 2 * MIB else 4 * MIB,
                later = later?.fileId ?: 0,
                laterBytes = if (metered) MIB / 2 else MIB
            )
        )
        if (warm != null) {
            pool.prewarm(warm.messageKey, warm.fileId, warm.fileSizeBytes, item.messageKey)
        } else if (pool.warmKey != null) {
            pool.activate(item.messageKey.takeIf { item.isVideoLike })
        }
    }

    fun cancel() {
        current = null
        td.streams.select(StreamPlan())
        pool.pauseAll()
    }

    private companion object {
        const val MIB = 1024L * 1024
    }
}

/** Prefer the swipe direction. Include the next album item without scheduling the active file twice. */
internal fun preloadTargets(
    posts: List<FeedPost>,
    index: Int,
    item: MediaItem,
    direction: Int,
    maxBytes: Long
): List<MediaItem> {
    val post = posts.getOrNull(index) ?: return emptyList()
    val targets = ArrayList<MediaItem>(2)
    fun add(candidate: MediaItem?) {
        if (candidate == null || !candidate.isVideoLike || candidate.fileId <= 0 ||
            candidate.fileId == item.fileId || targets.any { it.fileId == candidate.fileId }) return
        if (maxBytes < Long.MAX_VALUE && candidate.fileSizeBytes !in 1L..maxBytes) return
        targets.add(candidate)
    }
    val albumIndex = post.items.indexOf(item)
    if (albumIndex < 0) return emptyList()
    val nextSlide = post.items.getOrNull(albumIndex + 1)
    if (albumIndex > 0) add(nextSlide)
    val step = if (direction < 0 && index > 0) -1 else 1
    for (distance in 1..6) {
        add(posts.getOrNull(index + distance * step)?.leadItem)
        if (targets.size == 2) break
        if (distance == 1 && albumIndex == 0) add(nextSlide)
        if (targets.size == 2) break
    }
    return targets
}
