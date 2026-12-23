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
 * Bandwidth-aware prefix-only preload scheduler:
 *  - Caller triggers this AFTER the active video renders its first frame (or for photo posts),
 *    so weak proxy connections never split bandwidth against the currently loading video.
 *  - Warms crisp thumbnails (`thumbFileId`) aggressively since they are tiny (~20–30 KB).
 */
class PreloadScheduler(
    private val context: Context,
    private val td: TdRepository,
    private val scope: CoroutineScope
) {
    private var job: Job? = null

    fun schedule(posts: List<FeedPost>, currentIndex: Int, cellularMaxMb: Int) {
        job?.cancel()
        if (posts.isEmpty()) return

        val onWifi = isUnmeteredNetwork()
        val maxBytes = if (onWifi) Long.MAX_VALUE else cellularMaxMb.toLong() * 1024L * 1024L
        val nextPrefix = if (onWifi) NEXT_PREFIX_WIFI_BYTES else NEXT_PREFIX_CELL_BYTES
        val laterPrefix = if (onWifi) LATER_PREFIX_WIFI_BYTES else LATER_PREFIX_CELL_BYTES

        job = scope.launch(Dispatchers.IO) {
            val end = minOf(currentIndex + LOOKAHEAD_POSTS, posts.lastIndex)
            var videoCount = 0
            for (i in (currentIndex + 1)..end) {
                val lead = posts[i].leadItem
                // Always warm the crisp medium thumbnail first (tiny, huge perceived speed win)
                lead.thumbFileId?.takeIf { it > 0 }?.let { thumbId ->
                    td.requestDownloadAsync(thumbId, PRIORITY_THUMB, 0L, 0L)
                }
                if (!lead.isVideoLike || lead.fileId <= 0) {
                    continue
                }
                if (!onWifi && lead.fileSizeBytes > maxBytes) continue

                videoCount++
                if (videoCount == 1) {
                    td.requestDownloadAsync(lead.fileId, PRIORITY_NEXT, 0L, nextPrefix)
                } else {
                    td.requestDownloadAsync(lead.fileId, PRIORITY_LATER, 0L, laterPrefix)
                }
                if (videoCount >= MAX_AHEAD_VIDEOS) break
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
    }

    companion object {
        private const val LOOKAHEAD_POSTS = 6
        private const val MAX_AHEAD_VIDEOS = 2
        private const val PRIORITY_THUMB = 20
        private const val PRIORITY_NEXT = 16
        private const val PRIORITY_LATER = 1
        private const val NEXT_PREFIX_WIFI_BYTES = 3L * 1024L * 1024L
        private const val LATER_PREFIX_WIFI_BYTES = 1L * 1024L * 1024L
        private const val NEXT_PREFIX_CELL_BYTES = 1536L * 1024L
        private const val LATER_PREFIX_CELL_BYTES = 512L * 1024L
    }
}
