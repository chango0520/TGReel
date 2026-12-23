package app.tgreel.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Tracks viewed content by cross-chat fingerprint (fileUniqueId). */
@Entity(tableName = "seen_media")
data class SeenMediaEntity(
    @PrimaryKey val contentKey: String,
    val seenAtMs: Long
)

/** Content-level "not interested" blacklist (cross-chat via fileUniqueId). */
@Entity(tableName = "disliked_media")
data class DislikedMediaEntity(
    @PrimaryKey val contentKey: String,
    val dislikedAtMs: Long
)

/** Local like state (lightweight, survives restarts). */
@Entity(tableName = "liked_media")
data class LikedMediaEntity(
    @PrimaryKey val contentKey: String,
    val chatId: Long,
    val messageId: Long,
    val likedAtMs: Long
)

/**
 * Local index of items forwarded to Telegram "Saved Messages"
 * (or link-bookmarked when the source chat forbids forwarding).
 */
@Entity(
    tableName = "saved_items",
    indices = [Index(value = ["contentKey"], unique = true)]
)
data class SavedItemEntity(
    @PrimaryKey val postKey: String,
    val contentKey: String,
    val chatId: Long,
    val messageId: Long,
    val savedMessageId: Long, // message ID inside Saved Messages (me chat)
    val chatTitle: String,
    val caption: String,
    val kind: String, // VIDEO / ANIMATION / PHOTO / LINK
    val durationSec: Int,
    val width: Int,
    val height: Int,
    val thumbLocalPath: String?,
    val savedLink: String?,
    val savedAtMs: Long
)

/** Resume playback position ledger for longer videos. */
@Entity(tableName = "playback_positions")
data class PlaybackPositionEntity(
    @PrimaryKey val contentKey: String,
    val positionMs: Long,
    val updatedAtMs: Long
)

/** Per-chat paging cursor so multi-chat polling never re-scans full history. */
@Entity(tableName = "chat_cursors")
data class ChatCursorEntity(
    @PrimaryKey val chatId: Long,
    val oldestMessageId: Long,
    val lastFetchedAtMs: Long
)

/** Offline local taste weights for hashtags, duration buckets, and aspect ratio. */
@Entity(tableName = "taste_weights")
data class TasteWeightEntity(
    @PrimaryKey val featureKey: String,
    val score: Float,
    val updatedAtMs: Long
)
