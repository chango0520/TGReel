package app.tgreel.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.tgreel.data.model.FeedPost
import app.tgreel.data.td.TdRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Clean single-owner preload scheduler:
 *  - Cancels stale queued video preloads whenever the user advances so TDLib never piles up
 *    old background downloads competing with the active stream.
 *  - Accepts [prewarmedFileId] so it does NOT issue a duplicate/conflicting DownloadFile call
 *    for the next video that `PlayerPool.prewarm()` is already loading!
 *  - Priority order strictly: Active (32) > Next Video (20) > Thumbnails (14) > Video #2 (4).
 */
class PreloadScheduler(
    private val context: Context,
    private val td: TdRepository,
    private val scope: CoroutineScope
) {
    private var job: Job? = null
    private val queuedVideoIds = mutableSetOf<Int>()

    fun schedule(
        posts: List<FeedPost>,
        currentIndex: Int,
        cellularMaxMb: Int,
        prewarmedFileId: Int = -1
    ) {
        job?.cancel()
        if (posts.isEmpty()) return

        val onWifi = isUnmeteredNetwork()
        val maxBytes = if (onWifi) Long.MAX_VALUE else cellularMaxMb.toLong() * 1024L * 1024L
        val nextPrefix = if (onWifi) NEXT_PREFIX_WIFI_BYTES else NEXT_PREFIX_CELL_BYTES
        val laterPrefix = if (onWifi) LATER_PREFIX_WIFI_BYTES else LATER_PREFIX_CELL_BYTES

        job = scope.launch(Dispatchers.IO) {
            val end = minOf(currentIndex + LOOKAHEAD_POSTS, posts.lastIndex)
            val newVideoTargets = mutableSetOf<Int>()
            var videoCount = 0

            for (i in (currentIndex + 1)..end) {
                val lead = posts[i].leadItem
                if (!lead.isVideoLike || lead.fileId <= 0) continue
                if (!onWifi && lead.fileSizeBytes > maxBytes) continue

                videoCount++
                newVideoTargets.add(lead.fileId)
                // If PlayerPool.prewarm is already managing video #1, skip issuing a duplicate call!
                if (videoCount == 1 && lead.fileId != prewarmedFileId) {
                    td.requestDownloadAsync(lead.fileId, PRIORITY_NEXT, 0L, nextPrefix)
                } else if (videoCount == 2) {
                    td.requestDownloadAsync(lead.fileId, PRIORITY_LATER, 0L, laterPrefix)
                }
                if (videoCount >= MAX_AHEAD_VIDEOS) break
            }

            // Cancel any previously queued video preload that is no longer in the lookahead window
            // (and never cancel the active playing file!)
            val activeFileId = posts.getOrNull(currentIndex)?.leadItem?.fileId ?: -1
            synchronized(queuedVideoIds) {
                val stale = queuedVideoIds.filter { it !in newVideoTargets && it != activeFileId && it != prewarmedFileId }
                stale.forEach { td.cancelDownload(it, onlyIfPending = false) }
                queuedVideoIds.clear()
                queuedVideoIds.addAll(newVideoTargets)
            }

            // Warm crisp thumbnails at lower priority than the next video so they never starve it
            for (i in (currentIndex + 1)..minOf(currentIndex + 4, posts.lastIndex)) {
                val lead = posts[i].leadItem
                lead.thumbFileId?.takeIf { it > 0 && td.getCachedThumbPath(it) == null }?.let { thumbId ->
                    td.requestDownloadAsync(thumbId, PRIORITY_THUMB, 0L, 0L)
                }
            }
        }
    }

    fun isUnmeteredNetwork(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun cancel() {
        job?.cancel()
        job = null
        synchronized(queuedVideoIds) {
            queuedVideoIds.forEach { td.cancelDownload(it, onlyIfPending = false) }
            queuedVideoIds.clear()
        }
    }

    companion object {
        private const val LOOKAHEAD_POSTS = 6
        private const val MAX_AHEAD_VIDEOS = 2
        private const val PRIORITY_NEXT = 20
        private const val PRIORITY_THUMB = 14
        private const val PRIORITY_LATER = 4
        private const val NEXT_PREFIX_WIFI_BYTES = 4L * 1024L * 1024L
        private const val LATER_PREFIX_WIFI_BYTES = 1536L * 1024L
        private const val NEXT_PREFIX_CELL_BYTES = 2L * 1024L * 1024L
        private const val LATER_PREFIX_CELL_BYTES = 512L * 1024L
    }
}
