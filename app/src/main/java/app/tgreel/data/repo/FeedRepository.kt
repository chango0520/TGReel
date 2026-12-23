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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

sealed interface SaveResult {
    data object Removed : SaveResult
    data object ForwardedToSaved : SaveResult
    data object SavedAsLinkInTelegram : SaveResult
    data object SavedLocallyOnly : SaveResult
}

data class FeedBatchResult(
    val posts: List<FeedPost>,
    val hasMore: Boolean
)

class FeedRepository(
    private val td: TdRepository,
    private val dao: FeedDao
) {
    private val fetchSemaphore = Semaphore(3)
    private val exhaustedChatsByFolder = ConcurrentHashMap<Int, MutableSet<Long>>()

    val likedKeys: Flow<List<String>> = dao.observeLikedKeys()
    val savedPostKeys: Flow<List<String>> = dao.observeSavedPostKeys()
    val savedItems: Flow<List<SavedItemEntity>> = dao.observeSavedItems()

    suspend fun getAllChatSources(): List<ChatSourceItem> = td.getAllChatSources()

    suspend fun loadNextBatch(
        folderId: Int,
        settings: AppSettings,
        existingPostKeys: Set<String> = emptySet(),
        resetCursors: Boolean = false
    ): FeedBatchResult = withContext(Dispatchers.Default) {
        if (resetCursors) {
            exhaustedChatsByFolder[folderId]?.clear()
        }
        val rawChatIds = td.getChatsForFolder(folderId, limit = 200, forceRefresh = resetCursors)
        val filteredChats = if (settings.selectedChatIds.isNotEmpty()) {
            rawChatIds.filter { it in settings.selectedChatIds }
        } else {
            rawChatIds
        }
        if (filteredChats.isEmpty()) return@withContext FeedBatchResult(emptyList(), hasMore = false)

        val exhausted = exhaustedChatsByFolder.getOrPut(folderId) {
            java.util.Collections.newSetFromMap(ConcurrentHashMap())
        }
        val disliked = dao.getAllDislikedKeys().toSet()
        val liked = dao.observeLikedKeys().first().toSet()
        val saved = dao.observeSavedPostKeys().first().toSet()
        val weights = dao.getAllTasteWeights().associate { it.featureKey to it.score }

        val triedThisCall = HashSet<Long>()
        var freshPosts: List<FeedPost> = emptyList()

        // Try up to 3 slices if the first slice consists of empty/text-only/already-loaded chats.
        repeat(3) {
            if (freshPosts.size >= 8) return@repeat
            val remaining = filteredChats.filter { it !in exhausted && it !in triedThisCall }
            if (remaining.isEmpty()) return@repeat

            val targets = remaining.shuffled().take(12)
            triedThisCall.addAll(targets)

            val collected = coroutineScope {
                targets.map { chatId ->
                    async {
                        fetchSemaphore.withPermit {
                            val cursor = if (resetCursors) 0L else (dao.getCursor(chatId)?.oldestMessageId ?: 0L)
                            val res = td.fetchMediaFromChat(chatId, cursor, limit = 35)
                            if (res.succeeded) {
                                if (res.nextCursor != 0L && res.nextCursor != cursor) {
                                    dao.upsertCursor(
                                        ChatCursorEntity(
                                            chatId = chatId,
                                            oldestMessageId = res.nextCursor,
                                            lastFetchedAtMs = System.currentTimeMillis()
                                        )
                                    )
                                } else {
                                    // End of history for this chat in this scroll session
                                    exhausted.add(chatId)
                                    if (cursor != 0L) {
                                        dao.deleteCursor(chatId)
                                    }
                                }
                            }
                            res.items
                        }
                    }
                }.awaitAll().flatten()
            }

            if (collected.isEmpty()) return@repeat

            val grouped = TdMessageMapper.groupIntoPosts(
                items = collected,
                chatTitles = td.getChatTitleMap(),
                dislikedKeys = disliked,
                likedKeys = liked,
                savedPostKeys = saved
            )
                .filter { LocalTasteRanker.passesFilters(it, settings) }
                .filter { it.postKey !in existingPostKeys }

            if (grouped.isEmpty()) return@repeat

            // Prefer unseen posts, but seamlessly fall back to older non-duplicate posts so paging never stalls!
            // At most 12 chats x 35 messages per slice, below SQLite's bind parameter limit.
            val seen = dao.getSeenKeys(grouped.flatMap { it.allContentKeys }).toSet()
            val unseen = grouped.filter { post -> post.items.none { it.contentKey in seen } }
            val roundPool = if (unseen.size >= 3) unseen else grouped
            val ranked = LocalTasteRanker.rankAndInterleave(roundPool, weights)

            val seenNow = HashSet<String>(freshPosts.map { it.postKey })
            freshPosts = freshPosts + ranked.filter { seenNow.add(it.postKey) }
        }

        val hasMore = filteredChats.any { it !in exhausted }
        FeedBatchResult(freshPosts, hasMore)
    }

    /** Load ALL existing videos & photos straight from Telegram Saved Messages. */
    suspend fun loadSavedMessagesPosts(fromMessageId: Long = 0L): Pair<List<FeedPost>, Long> =
        withContext(Dispatchers.Default) {
            val (items, nextCursor) = td.fetchSavedMessagesMedia(fromMessageId, limit = 60)
            if (items.isEmpty()) return@withContext emptyList<FeedPost>() to nextCursor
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
            posts to nextCursor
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

    suspend fun dislike(post: FeedPost) {
        val now = System.currentTimeMillis()
        dao.addDisliked(post.allContentKeys.map { DislikedMediaEntity(it, now) })
        adjustTaste(post, LocalTasteRanker.WEIGHT_DISLIKE)
    }

    suspend fun undoDislike(post: FeedPost) {
        dao.removeDisliked(post.allContentKeys)
        adjustTaste(post, -LocalTasteRanker.WEIGHT_DISLIKE)
    }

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
        val thumbPath = lead.thumbFileId?.let { td.getCachedThumbPath(it) ?: td.getFile(it)?.local?.path }
            ?.takeIf { it.isNotBlank() }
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
