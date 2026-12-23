package app.tgreel

import app.tgreel.data.model.MediaItem
import app.tgreel.data.model.MediaKind
import app.tgreel.data.td.TdMessageMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TdMessageMapperTest {

    private fun item(
        chatId: Long,
        messageId: Long,
        albumId: Long = 0L,
        uniqueId: String = "u_${chatId}_$messageId",
        caption: String = "",
        dateSec: Int = 100,
        canBeSaved: Boolean = true
    ) = MediaItem(
        chatId = chatId,
        messageId = messageId,
        albumId = albumId,
        fileId = messageId.toInt(),
        fileUniqueId = uniqueId,
        kind = MediaKind.PHOTO,
        width = 1080,
        height = 1920,
        durationSec = 0,
        fileSizeBytes = 1024L,
        mimeType = "image/jpeg",
        thumbFileId = null,
        miniThumbBytes = null,
        localPath = null,
        caption = caption,
        dateSec = dateSec,
        canBeSaved = canBeSaved
    )

    @Test
    fun groupsAlbumMessagesIntoSinglePostInAscendingOrder() {
        val items = listOf(
            item(chatId = 1, messageId = 12, albumId = 999L, caption = "", dateSec = 200),
            item(chatId = 1, messageId = 10, albumId = 999L, caption = "Album title", dateSec = 200),
            item(chatId = 1, messageId = 11, albumId = 999L, caption = "", dateSec = 200),
            item(chatId = 1, messageId = 20, albumId = 0L, caption = "Single", dateSec = 300)
        )

        val posts = TdMessageMapper.groupIntoPosts(items, mapOf(1L to "Group A"))
        assertEquals(2, posts.size)
        // Newest first
        assertEquals("Single", posts[0].caption)
        assertEquals(1, posts[0].items.size)
        // Album grouped and sorted ascending by messageId
        assertEquals("Album title", posts[1].caption)
        assertEquals(listOf(10L, 11L, 12L), posts[1].items.map { it.messageId })
        assertEquals("Group A", posts[1].chatTitle)
    }

    @Test
    fun deduplicatesForwardedContentAcrossChatsByUniqueId() {
        val items = listOf(
            item(chatId = 1, messageId = 1, uniqueId = "same_video", dateSec = 500),
            item(chatId = 2, messageId = 99, uniqueId = "same_video", dateSec = 400),
            item(chatId = 3, messageId = 5, uniqueId = "other_video", dateSec = 300)
        )

        val posts = TdMessageMapper.groupIntoPosts(items, emptyMap())
        assertEquals(2, posts.size)
        assertEquals(setOf("same_video", "other_video"), posts.map { it.leadItem.contentKey }.toSet())
    }

    @Test
    fun filtersDislikedContentGloballyRegardlessOfChat() {
        val items = listOf(
            item(chatId = 1, messageId = 1, uniqueId = "blocked_fp", dateSec = 500),
            item(chatId = 9, messageId = 42, uniqueId = "blocked_fp", dateSec = 400),
            item(chatId = 1, messageId = 2, uniqueId = "ok_fp", dateSec = 300)
        )

        val posts = TdMessageMapper.groupIntoPosts(
            items = items,
            chatTitles = emptyMap(),
            dislikedKeys = setOf("blocked_fp")
        )
        assertEquals(1, posts.size)
        assertEquals("ok_fp", posts[0].leadItem.contentKey)
    }

    @Test
    fun propagatesLikedSavedAndProtectedFlags() {
        val items = listOf(
            item(chatId = 1, messageId = 1, uniqueId = "k1", canBeSaved = false)
        )
        val posts = TdMessageMapper.groupIntoPosts(
            items = items,
            chatTitles = mapOf(1L to "Private"),
            likedKeys = setOf("k1"),
            savedPostKeys = setOf("m:1:1")
        )
        assertTrue(posts[0].isLiked)
        assertTrue(posts[0].isSaved)
        assertFalse(posts[0].canBeSaved)
    }
}
