package app.tgreel.data.model

import androidx.compose.runtime.Immutable

enum class MediaKind {
    VIDEO,
    ANIMATION, // TG GIFs are silent looping MP4s
    PHOTO
}

enum class MediaFilter(val label: String) {
    ALL("全部"),
    VIDEO("仅视频"),
    PHOTO("仅图片")
}

@Immutable
data class MediaItem(
    val chatId: Long,
    val messageId: Long,
    val albumId: Long,
    val fileId: Int,
    val fileUniqueId: String,
    val kind: MediaKind,
    val width: Int,
    val height: Int,
    val durationSec: Int,
    val fileSizeBytes: Long,
    val mimeType: String,
    val thumbFileId: Int?,
    val miniThumbBytes: ByteArray?,
    val localPath: String?,
    val caption: String,
    val dateSec: Int,
    val canBeSaved: Boolean,
    val isDownloaded: Boolean = false
) {
    /** Content identity used for cross-chat deduplication and dislike filtering. */
    val contentKey: String
        get() = fileUniqueId.ifBlank { "${chatId}:${messageId}" }

    val messageKey: String
        get() = "${chatId}:${messageId}"

    val isVideoLike: Boolean
        get() = kind == MediaKind.VIDEO || kind == MediaKind.ANIMATION

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MediaItem) return false
        return chatId == other.chatId &&
            messageId == other.messageId &&
            fileId == other.fileId &&
            fileUniqueId == other.fileUniqueId &&
            localPath == other.localPath &&
            isDownloaded == other.isDownloaded &&
            thumbFileId == other.thumbFileId
    }

    override fun hashCode(): Int {
        var result = chatId.hashCode()
        result = 31 * result + messageId.hashCode()
        result = 31 * result + fileId
        result = 31 * result + fileUniqueId.hashCode()
        result = 31 * result + (localPath?.hashCode() ?: 0)
        result = 31 * result + isDownloaded.hashCode()
        return result
    }
}

/**
 * A vertical-feed card. Single media has 1 item; TG albums (mediaAlbumId != 0)
 * are grouped into a single post with horizontal carousel items.
 */
@Immutable
data class FeedPost(
    val postKey: String,
    val chatId: Long,
    val chatTitle: String,
    val primaryMessageId: Long,
    val albumId: Long,
    val caption: String,
    val dateSec: Int,
    val items: List<MediaItem>,
    val isLiked: Boolean = false,
    val isSaved: Boolean = false
) {
    val leadItem: MediaItem get() = items.first()
    val allContentKeys: List<String> get() = items.map { it.contentKey }
    val allMessageIds: LongArray get() = items.map { it.messageId }.toLongArray()
    val canBeSaved: Boolean get() = items.all { it.canBeSaved }
}

@Immutable
data class ChatFolderItem(
    val id: Int, // 0 = All chats (main list)
    val title: String
)

@Immutable
data class ChatSourceItem(
    val chatId: Long,
    val title: String,
    val isChannel: Boolean
)

enum class ProxyMode {
    NONE,   // Default: rely on system VPN / Clash TUN mode
    SOCKS5,
    HTTP
}

@Immutable
data class ProxyConfig(
    val mode: ProxyMode = ProxyMode.NONE,
    val host: String = "127.0.0.1",
    val port: Int = 7890,
    val username: String = "",
    val password: String = ""
)

@Immutable
data class AppSettings(
    val apiId: Int = 0,
    val apiHash: String = "",
    val proxy: ProxyConfig = ProxyConfig(),
    val defaultMuted: Boolean = false,
    val cellularAutoPlayMaxMb: Int = 30,
    val cacheLimitMb: Int = 1024,
    /** Empty = include all joined groups & channels. Non-empty = whitelist only. */
    val selectedChatIds: Set<Long> = emptySet(),
    val mediaFilter: MediaFilter = MediaFilter.ALL,
    /** 0 = unlimited; otherwise max video duration in seconds. */
    val maxDurationSec: Int = 0,
    /** Comma-separated ad/noise keywords to skip locally. */
    val mutedKeywords: String = ""
) {
    val mutedKeywordList: List<String>
        get() = mutedKeywords
            .split(',', '，', '\n')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
}

sealed interface AuthUiState {
    data object Loading : AuthUiState
    data class NeedsApiCredentials(val error: String? = null) : AuthUiState
    data class NeedsPhone(val error: String? = null) : AuthUiState
    data class NeedsCode(val phone: String, val error: String? = null) : AuthUiState
    data class NeedsPassword(val hint: String, val error: String? = null) : AuthUiState
    data object Ready : AuthUiState
}
