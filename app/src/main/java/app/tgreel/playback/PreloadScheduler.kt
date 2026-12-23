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
 * Prefix-only preload scheduler borrowed from TGFeed's hard-won benchmark:
 * Never download the full next video concurrently — it splits proxy/VPN bandwidth in half.
 * Instead fetch only the head prefix (moov + first seconds), skipping photo posts ahead.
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

        job = scope.launch(Dispatchers.IO) {
            val end = minOf(currentIndex + LOOKAHEAD_POSTS, posts.lastIndex)
            var videoCount = 0
            for (i in (currentIndex + 1)..end) {
                val lead = posts[i].leadItem
                if (!lead.isVideoLike || lead.fileId <= 0) {
                    // For photos, only warm the small thumbnail if not yet local
                    if (lead.thumbFileId != null && lead.thumbFileId > 0) {
                        td.requestDownloadAsync(lead.thumbFileId, PRIORITY_THUMB, 0L, 0L)
                    }
                    continue
                }
                if (!onWifi && lead.fileSizeBytes > maxBytes) continue

                videoCount++
                if (videoCount == 1) {
                    td.requestDownloadAsync(lead.fileId, PRIORITY_NEXT, 0L, NEXT_PREFIX_BYTES)
                } else {
                    td.requestDownloadAsync(lead.fileId, PRIORITY_LATER, 0L, LATER_PREFIX_BYTES)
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
        private const val PRIORITY_NEXT = 16
        private const val PRIORITY_THUMB = 8
        private const val PRIORITY_LATER = 1
        private const val NEXT_PREFIX_BYTES = 5L * 1024L * 1024L
        private const val LATER_PREFIX_BYTES = 2L * 1024L * 1024L
    }
}
