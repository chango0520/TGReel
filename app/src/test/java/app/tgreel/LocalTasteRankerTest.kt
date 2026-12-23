package app.tgreel

import app.tgreel.data.model.AppSettings
import app.tgreel.data.model.FeedPost
import app.tgreel.data.model.MediaFilter
import app.tgreel.data.model.MediaItem
import app.tgreel.data.model.MediaKind
import app.tgreel.data.repo.LocalTasteRanker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class LocalTasteRankerTest {

    private fun post(
        chatId: Long,
        msgId: Long,
        kind: MediaKind = MediaKind.VIDEO,
        durationSec: Int = 25,
        width: Int = 1080,
        height: Int = 1920,
        caption: String = ""
    ): FeedPost {
        val item = MediaItem(
            chatId = chatId,
            messageId = msgId,
            albumId = 0L,
            fileId = msgId.toInt(),
            fileUniqueId = "u_${chatId}_$msgId",
            kind = kind,
            width = width,
            height = height,
            durationSec = durationSec,
            fileSizeBytes = 1024L,
            mimeType = if (kind == MediaKind.PHOTO) "image/jpeg" else "video/mp4",
            thumbFileId = null,
            miniThumbBytes = null,
            localPath = null,
            caption = caption,
            dateSec = 100,
            canBeSaved = true
        )
        return FeedPost(
            postKey = "m:${chatId}:$msgId",
            chatId = chatId,
            chatTitle = "Chat $chatId",
            primaryMessageId = msgId,
            albumId = 0L,
            caption = caption,
            dateSec = 100,
            items = listOf(item)
        )
    }

    @Test
    fun extractsHashtagsDurationAndOrientationFeatures() {
        val p = post(1, 1, MediaKind.VIDEO, durationSec = 20, width = 1080, height = 1920, caption = "Nice #Anime #Clips")
        val features = LocalTasteRanker.extractFeatures(p)
        assertTrue(features.contains("dur:short"))
        assertTrue(features.contains("ori:portrait"))
        assertTrue(features.contains("tag:anime"))
        assertTrue(features.contains("tag:clips"))
    }

    @Test
    fun filtersByMediaTypeMaxDurationAndMutedKeywords() {
        val shortVid = post(1, 1, MediaKind.VIDEO, durationSec = 45, caption = "Clean clip")
        val longVid = post(1, 2, MediaKind.VIDEO, durationSec = 400, caption = "Full movie")
        val photo = post(1, 3, MediaKind.PHOTO, durationSec = 0, caption = "Wallpaper")
        val adPost = post(1, 4, MediaKind.VIDEO, durationSec = 15, caption = "加微信领资料")

        val videoOnly = AppSettings(mediaFilter = MediaFilter.VIDEO, maxDurationSec = 180, mutedKeywords = "加微信, 代购")
        assertTrue(LocalTasteRanker.passesFilters(shortVid, videoOnly))
        assertFalse(LocalTasteRanker.passesFilters(longVid, videoOnly))
        assertFalse(LocalTasteRanker.passesFilters(photo, videoOnly))
        assertFalse(LocalTasteRanker.passesFilters(adPost, videoOnly))

        val photoOnly = AppSettings(mediaFilter = MediaFilter.PHOTO)
        assertTrue(LocalTasteRanker.passesFilters(photo, photoOnly))
        assertFalse(LocalTasteRanker.passesFilters(shortVid, photoOnly))
    }

    @Test
    fun interleavesAcrossChatsSoOneChannelDoesNotDominate() {
        val list = listOf(
            post(1, 1),
            post(1, 2),
            post(1, 3),
            post(2, 10),
            post(2, 11)
        )
        val mixed = LocalTasteRanker.rankAndInterleave(list, emptyMap(), Random(42))
        assertEquals(5, mixed.size)
        // First two items must come from two different chats
        assertTrue(mixed[0].chatId != mixed[1].chatId)
    }

    @Test
    fun samplesJitterOnlyOnceForEachPostInAChat() {
        var draws = 0
        val random = object : Random() {
            override fun nextBits(bitCount: Int): Int {
                draws++
                return 0
            }
        }
        val posts = (1L..100L).map { post(1, it) }
        val ranked = LocalTasteRanker.rankAndInterleave(posts, emptyMap(), random)
        assertEquals(posts.size, draws)
        assertEquals(posts, ranked)
    }

    @Test
    fun scoresPreferredTagsHigherWithinChat() {
        val liked = post(1, 1, caption = "#favorite")
        val disliked = post(1, 2, caption = "#boring")
        val weights = mapOf("tag:favorite" to 5.0f, "tag:boring" to -5.0f)

        val ranked = LocalTasteRanker.rankAndInterleave(listOf(disliked, liked), weights, Random(1))
        assertEquals(liked.postKey, ranked.first().postKey)
    }
}
