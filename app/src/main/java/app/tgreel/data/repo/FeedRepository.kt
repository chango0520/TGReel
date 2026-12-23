package app.tgreel.data.repo

import app.tgreel.data.db.ChatCursorEntity
import app.tgreel.data.db.DislikedMediaEntity
import app.tgreel.data.db.FeedDao
import app.tgreel.data.db.LikedMediaEntity
import app.tgreel.data.db.PlaybackPositionEntity
import app.tgreel.data.db.SavedItemEntity
import app.tgreel.data.db.SeenMediaEntity
import app.tgreel.data.db.TasteWeightEntity
import app.tgreel.data.model.AppSettings
import app.tgreel.data.model.ChatSourceItem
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

sealed interface SaveResult {
    data object Removed : SaveResult
    data object ForwardedToSaved : SaveResult
    data object SavedAsLinkInTelegram : SaveResult
    data object SavedLocallyOnly : SaveResult
}

class FeedRepository(
    private val td: TdRepository,
    private val dao: FeedDao
) {
    private val fetchSemaphore = Semaphore(3) // Low concurrency for battery & FloodWait safety

    val likedKeys: Flow<List<String>> = dao.observeLikedKeys()
    val savedPostKeys: Flow<List<String>> = dao.observeSavedPostKeys()
    val savedItems: Flow<List<SavedItemEntity>> = dao.observeSavedItems()

    suspend fun getAllChatSources(): List<ChatSourceItem> = td.getAllChatSources()

    suspend fun loadNextBatch(
        folderId: Int,
        settings: AppSettings,
        resetCursors: Boolean = false
    ): List<FeedPost> {
        val rawChatIds = td.getChatsForFolder(folderId, limit = 120)
        val filteredChats = if (settings.selectedChatIds.isNotEmpty()) {
            rawChatIds.filter { it in settings.selectedChatIds }
        } else {
            rawChatIds
        }
        if (filteredChats.isEmpty()) return emptyList()

        // Shuffle chat slice so reopening doesn't always hit the same top 10 chats
        val targets = filteredChats.shuffled().take(12)
        val collected = coroutineScope {
            targets.map { chatId ->
                async {
                    fetchSemaphore.withPermit {
                        val cursor = if (resetCursors) 0L else (dao.getCursor(chatId)?.oldestMessageId ?: 0L)
                        val (items, nextCursor) = td.fetchMediaFromChat(chatId, cursor, limit = 30)
                        if (nextCursor != 0L && nextCursor != cursor) {
                            dao.upsertCursor(
                                ChatCursorEntity(
                                    chatId = chatId,
                                    oldestMessageId = nextCursor,
                                    lastFetchedAtMs = System.currentTimeMillis()
                                )
                            )
                        } else if (items.isEmpty() && cursor != 0L) {
                            // Reached bottom of chat history — wrap back to newest on next cycle
                            dao.deleteCursor(chatId)
                        }
                        items
                    }
                }
            }.awaitAll().flatten()
        }

        if (collected.isEmpty()) return emptyList()

        val disliked = dao.getAllDislikedKeys().toSet()
        val seen = dao.getAllSeenKeys().toSet()
        val liked = dao.observeLikedKeys().first().toSet()
        val saved = dao.observeSavedPostKeys().first().toSet()
        val weights = dao.getAllTasteWeights().associate { it.featureKey to it.score }

        val grouped = TdMessageMapper.groupIntoPosts(
            items = collected,
            chatTitles = td.getChatTitleMap(),
            dislikedKeys = disliked,
            likedKeys = liked,
            savedPostKeys = saved
        ).filter { LocalTasteRanker.passesFilters(it, settings) }

        if (grouped.isEmpty()) return emptyList()

        // Prefer unseen items so reopening always shows fresh content; fall back cleanly if exhausted.
        val unseen = grouped.filter { post -> post.items.none { it.contentKey in seen } }
        val pool = unseen.ifEmpty { grouped }

        return LocalTasteRanker.rankAndInterleave(pool, weights)
    }

    /** Load ALL existing videos & photos straight from Telegram Saved Messages. */
    suspend fun loadSavedMessagesPosts(fromMessageId: Long = 0L): Pair<List<FeedPost>, Long> {
        val (items, nextCursor) = td.fetchSavedMessagesMedia(fromMessageId, limit = 60)
        if (items.isEmpty()) return emptyList<FeedPost>() to nextCursor
        val liked = dao.observeLikedKeys().first().toSet()
        val saved = dao.observeSavedPostKeys().first().toSet()
        val titles = td.getChatTitleMap().toMutableMap().apply {
            if (td.myUserId != 0L) put(td.myUserId, "我的收藏夹")
        }
        val posts = TdMessageMapper.groupIntoPosts(
            items = items,
            chatTitles = titles,
            dislikedKeys = emptySet(),
            likedKeys = liked,
            savedPostKeys = saved
        )
        return posts to nextCursor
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
            adjustTaste(post, LocalTasteRanker.WEIGHT_LIKE)
        } else {
            dao.removeLiked(lead.contentKey)
            adjustTaste(post, -LocalTasteRanker.WEIGHT_LIKE * 0.5f)
        }
    }

    /** Content-level dislike (by fileUniqueId), unrelated to source chat. */
    suspend fun dislike(post: FeedPost) {
        val now = System.currentTimeMillis()
        dao.addDisliked(post.allContentKeys.map { DislikedMediaEntity(it, now) })
        adjustTaste(post, LocalTasteRanker.WEIGHT_DISLIKE)
    }

    suspend fun undoDislike(post: FeedPost) {
        dao.removeDisliked(post.allContentKeys)
        adjustTaste(post, -LocalTasteRanker.WEIGHT_DISLIKE)
    }

    /**
     * Forward directly to Telegram Saved Messages.
     * When the source chat forbids forwarding/saving, automatically save the `t.me` link instead.
     */
    suspend fun toggleSaveToSavedMessages(post: FeedPost, save: Boolean): Result<SaveResult> {
        if (!save) {
            val existing = dao.getSavedByPostKey(post.postKey)
            if (existing != null) {
                td.deleteFromSavedMessages(existing.savedMessageId)
                dao.deleteSaved(post.postKey)
            }
            return Result.success(SaveResult.Removed)
        }

        val lead = post.leadItem
        val thumbPath = lead.thumbFileId?.let { td.getFile(it)?.local?.path }?.takeIf { it.isNotBlank() }
            ?: lead.localPath

        if (post.canBeSaved) {
            val forwardRes = td.forwardToSavedMessages(post.chatId, post.allMessageIds)
            if (forwardRes.isSuccess) {
                val savedMsgId = forwardRes.getOrDefault(0L)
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
                        savedLink = null,
                        savedAtMs = System.currentTimeMillis()
                    )
                )
                adjustTaste(post, LocalTasteRanker.WEIGHT_SAVE)
                return Result.success(SaveResult.ForwardedToSaved)
            }
        }

        // Protected content (or forward rejected): fall back to saving the t.me message link!
        val link = td.getMessageLink(post.chatId, post.primaryMessageId, post.albumId != 0L)
        val savedMsgId = if (link != null) {
            td.sendLinkToSavedMessages(post.chatTitle, post.caption, link).getOrDefault(0L)
        } else {
            0L
        }
        dao.upsertSaved(
            SavedItemEntity(
                postKey = post.postKey,
                contentKey = lead.contentKey,
                chatId = lead.chatId,
                messageId = lead.messageId,
                savedMessageId = savedMsgId,
                chatTitle = post.chatTitle,
                caption = post.caption,
                kind = if (link != null) "LINK" else lead.kind.name,
                durationSec = lead.durationSec,
                width = lead.width,
                height = lead.height,
                thumbLocalPath = thumbPath,
                savedLink = link,
                savedAtMs = System.currentTimeMillis()
            )
        )
        adjustTaste(post, LocalTasteRanker.WEIGHT_SAVE)
        return Result.success(
            if (link != null) SaveResult.SavedAsLinkInTelegram else SaveResult.SavedLocallyOnly
        )
    }

    suspend fun removeSavedRecord(item: SavedItemEntity) {
        td.deleteFromSavedMessages(item.savedMessageId)
        dao.deleteSaved(item.postKey)
    }

    suspend fun resetTasteWeights() {
        dao.clearTasteWeights()
    }

    private suspend fun adjustTaste(post: FeedPost, delta: Float) {
        val features = LocalTasteRanker.extractFeatures(post)
        if (features.isEmpty()) return
        val existing = dao.getTasteWeights(features).associate { it.featureKey to it.score }
        val now = System.currentTimeMillis()
        val updated = features.map { key ->
            val next = ((existing[key] ?: 0f) + delta)
                .coerceIn(-LocalTasteRanker.MAX_ABS_WEIGHT, LocalTasteRanker.MAX_ABS_WEIGHT)
            TasteWeightEntity(key, next, now)
        }
        dao.upsertTasteWeights(updated)
    }

    suspend fun savePosition(item: MediaItem, positionMs: Long) {
        if (item.durationSec < 15) return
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
