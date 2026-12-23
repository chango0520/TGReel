package app.tgreel.data.repo

import app.tgreel.data.db.ChatCursorEntity
import app.tgreel.data.db.DislikedMediaEntity
import app.tgreel.data.db.FeedDao
import app.tgreel.data.db.LikedMediaEntity
import app.tgreel.data.db.PlaybackPositionEntity
import app.tgreel.data.db.SavedItemEntity
import app.tgreel.data.db.SeenMediaEntity
import app.tgreel.data.model.FeedPost
import app.tgreel.data.model.MediaItem
import app.tgreel.data.td.TdMessageMapper
import app.tgreel.data.td.TdRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

class FeedRepository(
    private val td: TdRepository,
    private val dao: FeedDao
) {
    private val fetchSemaphore = Semaphore(3) // Keep concurrency low for battery + FloodWait safety

    val likedKeys: Flow<List<String>> = dao.observeLikedKeys()
    val savedPostKeys: Flow<List<String>> = dao.observeSavedPostKeys()
    val savedItems: Flow<List<SavedItemEntity>> = dao.observeSavedItems()

    suspend fun loadNextBatch(folderId: Int, resetCursors: Boolean = false): List<FeedPost> {
        val chatIds = td.getChatsForFolder(folderId, limit = 24)
        if (chatIds.isEmpty()) return emptyList()

        // Fetch a small window from up to 10 chats per batch to stay fast and low-power.
        val targets = chatIds.take(10)
        val collected = coroutineScope {
            targets.map { chatId ->
                async {
                    fetchSemaphore.withPermit {
                        val cursor = if (resetCursors) 0L else (dao.getCursor(chatId)?.oldestMessageId ?: 0L)
                        val (items, nextCursor) = td.fetchMediaFromChat(chatId, cursor, limit = 20)
                        if (items.isNotEmpty() && nextCursor != 0L) {
                            dao.upsertCursor(
                                ChatCursorEntity(
                                    chatId = chatId,
                                    oldestMessageId = nextCursor,
                                    lastFetchedAtMs = System.currentTimeMillis()
                                )
                            )
                        }
                        items
                    }
                }
            }.awaitAll().flatten()
        }

        if (collected.isEmpty()) return emptyList()

        val disliked = dao.getAllDislikedKeys().toSet()
        val liked = dao.observeLikedKeys().first().toSet()
        val saved = dao.observeSavedPostKeys().first().toSet()

        return TdMessageMapper.groupIntoPosts(
            items = collected,
            chatTitles = td.getChatTitleMap(),
            dislikedKeys = disliked,
            likedKeys = liked,
            savedPostKeys = saved
        )
    }

    suspend fun markSeen(post: FeedPost) {
        val now = System.currentTimeMillis()
        dao.markSeen(post.allContentKeys.map { SeenMediaEntity(it, now) })
    }

    suspend fun toggleLike(post: FeedPost, like: Boolean) {
        val lead = post.leadItem
        if (like) {
            dao.addLiked(
                LikedMediaEntity(
                    contentKey = lead.contentKey,
                    chatId = lead.chatId,
                    messageId = lead.messageId,
                    likedAtMs = System.currentTimeMillis()
                )
            )
        } else {
            dao.removeLiked(lead.contentKey)
        }
    }

    /** Content-level dislike (by fileUniqueId), unrelated to the source chat. */
    suspend fun dislike(post: FeedPost) {
        val now = System.currentTimeMillis()
        dao.addDisliked(post.allContentKeys.map { DislikedMediaEntity(it, now) })
    }

    suspend fun undoDislike(post: FeedPost) {
        dao.removeDisliked(post.allContentKeys)
    }

    /** Forward directly to Telegram Saved Messages and mirror index locally in Room. */
    suspend fun toggleSaveToSavedMessages(post: FeedPost, save: Boolean): Result<Boolean> {
        if (!save) {
            val existing = dao.getSavedByPostKey(post.postKey)
            if (existing != null) {
                td.deleteFromSavedMessages(existing.savedMessageId)
                dao.deleteSaved(post.postKey)
            }
            return Result.success(false)
        }

        if (!post.canBeSaved) {
            return Result.failure(IllegalStateException("该群禁止转发或保存内容"))
        }

        val forwardRes = td.forwardToSavedMessages(post.chatId, post.allMessageIds)
        return forwardRes.map { savedMsgId ->
            val lead = post.leadItem
            val thumbPath = lead.thumbFileId?.let { td.getFile(it)?.local?.path }?.takeIf { it.isNotBlank() }
                ?: lead.localPath
            dao.upsertSaved(
                SavedItemEntity(
                    postKey = post.postKey,
                    contentKey = lead.contentKey,
                    chatId = lead.chatId,
                    messageId = lead.messageId,
                    savedMessageId = savedMsgId,
                    chatTitle = post.chatTitle,
                    caption = post.caption,
                    kind = lead.kind.name,
                    durationSec = lead.durationSec,
                    width = lead.width,
                    height = lead.height,
                    thumbLocalPath = thumbPath,
                    savedAtMs = System.currentTimeMillis()
                )
            )
            true
        }
    }

    suspend fun removeSavedRecord(item: SavedItemEntity) {
        td.deleteFromSavedMessages(item.savedMessageId)
        dao.deleteSaved(item.postKey)
    }

    suspend fun savePosition(item: MediaItem, positionMs: Long) {
        if (item.durationSec < 15) return // Only remember positions for videos >= 15s
        if (positionMs < 1_000L) {
            dao.deletePosition(item.contentKey)
        } else {
            dao.upsertPosition(
                PlaybackPositionEntity(
                    contentKey = item.contentKey,
                    positionMs = positionMs,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun getSavedPosition(item: MediaItem): Long {
        if (item.durationSec < 15) return 0L
        return dao.getPosition(item.contentKey) ?: 0L
    }
}
