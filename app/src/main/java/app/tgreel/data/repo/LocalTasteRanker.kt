package app.tgreel.data.repo

import app.tgreel.data.model.AppSettings
import app.tgreel.data.model.FeedPost
import app.tgreel.data.model.MediaFilter
import app.tgreel.data.model.MediaKind
import kotlin.random.Random

/**
 * Pure offline content-only taste ranker & diversity interleaver.
 * Zero network calls, zero censorship, zero battery overhead.
 *
 * Content features extracted (deliberately excludes chatId on dislike):
 *  - #hashtags (lowercased)
 *  - duration bucket (dur:short / dur:mid / dur:long / dur:photo)
 *  - orientation bucket (ori:portrait / ori:landscape / ori:square)
 */
object LocalTasteRanker {

    const val WEIGHT_LIKE = 1.5f
    const val WEIGHT_SAVE = 2.5f
    const val WEIGHT_DISLIKE = -3.0f
    const val MAX_ABS_WEIGHT = 12.0f

    private val HASHTAG_REGEX = Regex("#([\\p{L}\\p{N}_]{2,24})")

    fun extractFeatures(post: FeedPost): List<String> {
        val features = LinkedHashSet<String>()
        val lead = post.leadItem

        // Duration bucket
        val durBucket = when {
            lead.kind == MediaKind.PHOTO -> "dur:photo"
            lead.durationSec in 1..30 -> "dur:short"
            lead.durationSec in 31..120 -> "dur:mid"
            lead.durationSec > 120 -> "dur:long"
            else -> "dur:unknown_video"
        }
        features.add(durBucket)

        // Orientation bucket
        if (lead.width > 0 && lead.height > 0) {
            val ratio = lead.width.toFloat() / lead.height.toFloat()
            val ori = when {
                ratio < 0.85f -> "ori:portrait"
                ratio > 1.18f -> "ori:landscape"
                else -> "ori:square"
            }
            features.add(ori)
        }

        // Caption hashtags (capped to avoid spammy tag stuffing dominating)
        if (post.caption.isNotBlank()) {
            HASHTAG_REGEX.findAll(post.caption)
                .map { "tag:${it.groupValues[1].lowercase()}" }
                .take(6)
                .forEach { features.add(it) }
        }

        return features.toList()
    }

    fun scorePost(post: FeedPost, weights: Map<String, Float>): Float {
        if (weights.isEmpty()) return 0f
        return extractFeatures(post).sumOf { (weights[it] ?: 0f).toDouble() }.toFloat()
    }

    fun passesFilters(post: FeedPost, settings: AppSettings): Boolean {
        val lead = post.leadItem

        when (settings.mediaFilter) {
            MediaFilter.ALL -> Unit
            MediaFilter.VIDEO -> if (!post.items.any { it.isVideoLike }) return false
            MediaFilter.PHOTO -> if (!post.items.any { it.kind == MediaKind.PHOTO }) return false
        }

        if (settings.maxDurationSec > 0 && lead.kind == MediaKind.VIDEO && lead.durationSec > settings.maxDurationSec) {
            return false
        }

        val keywords = settings.mutedKeywordList
        if (keywords.isNotEmpty() && post.caption.isNotBlank()) {
            val lower = post.caption.lowercase()
            if (keywords.any { kw -> lower.contains(kw) }) return false
        }

        return true
    }

    /**
     * Ranks candidate posts by local taste score (with subtle jitter so reopening never replays
     * the exact same sequence) and round-robin interleaves across chats so no single channel
     * dominates consecutive swipes.
     */
    fun rankAndInterleave(
        posts: List<FeedPost>,
        weights: Map<String, Float>,
        random: Random = Random.Default
    ): List<FeedPost> {
        if (posts.size <= 1) return posts

        // Bucket by chatId and sort inside each chat by taste score + slight randomness
        val buckets = posts
            .groupBy { it.chatId }
            .mapValues { (_, list) ->
                // Sample once per post so the comparator is transitive, even on ties.
                list.map { post -> post to (scorePost(post, weights) + random.nextFloat() * 1.25f) }
                    .sortedByDescending { it.second }
                    .iterator()
            }

        // Shuffle chat order slightly so reopening starts from a fresh chat
        val chatOrder = buckets.keys.shuffled(random)
        val result = ArrayList<FeedPost>(posts.size)

        var added = true
        while (added) {
            added = false
            for (chatId in chatOrder) {
                val bucket = buckets[chatId] ?: continue
                if (bucket.hasNext()) {
                    result.add(bucket.next().first)
                    added = true
                }
            }
        }
        return result
    }
}
