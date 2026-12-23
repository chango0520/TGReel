package app.tgreel.data.td

import app.tgreel.data.model.FeedPost
import app.tgreel.data.model.MediaItem
import app.tgreel.data.model.MediaKind
import org.drinkless.tdlib.TdApi

/**
 * Pure mapper converting TDLib messages into [MediaItem]s and grouping albums
 * (`mediaAlbumId != 0L`) into single swipeable [FeedPost] cards.
 */
object TdMessageMapper {

    fun mapMessage(message: TdApi.Message): MediaItem? {
        val content = message.content ?: return null
        val canSave = message.canBeSaved && message.restrictionInfo == null

        return when (content) {
            is TdApi.MessageVideo -> {
                val video = content.video ?: return null
                val file = video.video ?: return null
                MediaItem(
                    chatId = message.chatId,
                    messageId = message.id,
                    albumId = message.mediaAlbumId,
                    fileId = file.id,
                    fileUniqueId = file.remote?.uniqueId.orEmpty(),
                    kind = MediaKind.VIDEO,
                    width = video.width,
                    height = video.height,
                    durationSec = video.duration,
                    fileSizeBytes = file.expectedSize.takeIf { it > 0 } ?: file.size,
                    mimeType = video.mimeType.orEmpty().ifBlank { "video/mp4" },
                    thumbFileId = video.thumbnail?.file?.id,
                    miniThumbBytes = video.minithumbnail?.data,
                    localPath = file.local?.path?.takeIf { it.isNotBlank() },
                    caption = content.caption?.text.orEmpty(),
                    dateSec = message.date,
                    canBeSaved = canSave,
                    isDownloaded = file.local?.isDownloadingCompleted == true
                )
            }

            is TdApi.MessageAnimation -> {
                val anim = content.animation ?: return null
                val file = anim.animation ?: return null
                MediaItem(
                    chatId = message.chatId,
                    messageId = message.id,
                    albumId = message.mediaAlbumId,
                    fileId = file.id,
                    fileUniqueId = file.remote?.uniqueId.orEmpty(),
                    kind = MediaKind.ANIMATION,
                    width = anim.width,
                    height = anim.height,
                    durationSec = anim.duration,
                    fileSizeBytes = file.expectedSize.takeIf { it > 0 } ?: file.size,
                    mimeType = anim.mimeType.orEmpty().ifBlank { "video/mp4" },
                    thumbFileId = anim.thumbnail?.file?.id,
                    miniThumbBytes = anim.minithumbnail?.data,
                    localPath = file.local?.path?.takeIf { it.isNotBlank() },
                    caption = content.caption?.text.orEmpty(),
                    dateSec = message.date,
                    canBeSaved = canSave,
                    isDownloaded = file.local?.isDownloadingCompleted == true
                )
            }

            is TdApi.MessagePhoto -> {
                val sizes = content.photo?.sizes
                if (sizes.isNullOrEmpty()) return null
                val best = sizes.maxByOrNull { it.width * it.height } ?: return null
                val thumb = sizes.firstOrNull { it.width in 160..480 } ?: sizes.first()
                val file = best.photo ?: return null
                MediaItem(
                    chatId = message.chatId,
                    messageId = message.id,
                    albumId = message.mediaAlbumId,
                    fileId = file.id,
                    fileUniqueId = file.remote?.uniqueId.orEmpty(),
                    kind = MediaKind.PHOTO,
                    width = best.width,
                    height = best.height,
                    durationSec = 0,
                    fileSizeBytes = file.expectedSize.takeIf { it > 0 } ?: file.size,
                    mimeType = "image/jpeg",
                    thumbFileId = thumb.photo?.id,
                    miniThumbBytes = content.photo?.minithumbnail?.data,
                    localPath = file.local?.path?.takeIf { it.isNotBlank() },
                    caption = content.caption?.text.orEmpty(),
                    dateSec = message.date,
                    canBeSaved = canSave,
                    isDownloaded = file.local?.isDownloadingCompleted == true
                )
            }

            is TdApi.MessageDocument -> {
                val doc = content.document ?: return null
                val mime = doc.mimeType.orEmpty().lowercase()
                if (!mime.startsWith("video/") && !mime.startsWith("image/")) return null
                val file = doc.document ?: return null
                val isVideo = mime.startsWith("video/")
                MediaItem(
                    chatId = message.chatId,
                    messageId = message.id,
                    albumId = message.mediaAlbumId,
                    fileId = file.id,
                    fileUniqueId = file.remote?.uniqueId.orEmpty(),
                    kind = if (isVideo) MediaKind.VIDEO else MediaKind.PHOTO,
                    width = doc.thumbnail?.width ?: 0,
                    height = doc.thumbnail?.height ?: 0,
                    durationSec = 0,
                    fileSizeBytes = file.expectedSize.takeIf { it > 0 } ?: file.size,
                    mimeType = mime,
                    thumbFileId = doc.thumbnail?.file?.id,
                    miniThumbBytes = doc.minithumbnail?.data,
                    localPath = file.local?.path?.takeIf { it.isNotBlank() },
                    caption = content.caption?.text.orEmpty(),
                    dateSec = message.date,
                    canBeSaved = canSave,
                    isDownloaded = file.local?.isDownloadingCompleted == true
                )
            }

            else -> null
        }
    }

    /**
     * Groups [items] sharing a non-zero [MediaItem.albumId] within the same chat
     * into a single [FeedPost], deduplicates by [MediaItem.contentKey], and sorts newest-first.
     */
    fun groupIntoPosts(
        items: List<MediaItem>,
        chatTitles: Map<Long, String>,
        dislikedKeys: Set<String> = emptySet(),
        likedKeys: Set<String> = emptySet(),
        savedPostKeys: Set<String> = emptySet()
    ): List<FeedPost> {
        val seenContent = HashSet<String>(items.size)
        val filtered = items.filter { item ->
            if (item.contentKey in dislikedKeys) return@filter false
            seenContent.add(item.contentKey)
        }

        val albums = LinkedHashMap<String, MutableList<MediaItem>>()
        for (item in filtered) {
            val groupKey = if (item.albumId != 0L) {
                "a:${item.chatId}:${item.albumId}"
            } else {
                "m:${item.chatId}:${item.messageId}"
            }
            albums.getOrPut(groupKey) { mutableListOf() }.add(item)
        }

        return albums.entries.map { (postKey, groupItems) ->
            // Within an album, keep ascending messageId order so carousel reads naturally.
            val ordered = groupItems.sortedBy { it.messageId }
            val lead = ordered.first()
            val caption = ordered.firstOrNull { it.caption.isNotBlank() }?.caption.orEmpty()
            val liked = ordered.any { it.contentKey in likedKeys }
            val saved = postKey in savedPostKeys
            FeedPost(
                postKey = postKey,
                chatId = lead.chatId,
                chatTitle = chatTitles[lead.chatId].orEmpty().ifBlank { "Telegram" },
                primaryMessageId = lead.messageId,
                albumId = lead.albumId,
                caption = caption,
                dateSec = ordered.maxOf { it.dateSec },
                items = ordered,
                isLiked = liked,
                isSaved = saved
            )
        }.sortedByDescending { it.dateSec }
    }
}
