package app.tgreel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface FeedDao {

    // Seen
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun markSeen(items: List<SeenMediaEntity>)

    @Query("SELECT contentKey FROM seen_media")
    suspend fun getAllSeenKeys(): List<String>

    @Query("SELECT contentKey FROM seen_media WHERE contentKey IN (:keys)")
    suspend fun getSeenKeys(keys: List<String>): List<String>

    @Query("DELETE FROM seen_media WHERE seenAtMs < :olderThanMs")
    suspend fun pruneSeen(olderThanMs: Long)

    // Disliked (content-level)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addDisliked(items: List<DislikedMediaEntity>)

    @Query("DELETE FROM disliked_media WHERE contentKey IN (:keys)")
    suspend fun removeDisliked(keys: List<String>)

    @Query("SELECT contentKey FROM disliked_media")
    suspend fun getAllDislikedKeys(): List<String>

    // Liked
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addLiked(item: LikedMediaEntity)

    @Query("DELETE FROM liked_media WHERE contentKey = :contentKey")
    suspend fun removeLiked(contentKey: String)

    @Query("SELECT contentKey FROM liked_media")
    fun observeLikedKeys(): Flow<List<String>>

    // Saved Messages index & link bookmarks
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSaved(item: SavedItemEntity)

    @Query("DELETE FROM saved_items WHERE postKey = :postKey")
    suspend fun deleteSaved(postKey: String)

    @Query("SELECT * FROM saved_items ORDER BY savedAtMs DESC")
    fun observeSavedItems(): Flow<List<SavedItemEntity>>

    @Query("SELECT postKey FROM saved_items")
    fun observeSavedPostKeys(): Flow<List<String>>

    @Query("SELECT * FROM saved_items WHERE postKey = :postKey LIMIT 1")
    suspend fun getSavedByPostKey(postKey: String): SavedItemEntity?

    // Playback positions
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPosition(entry: PlaybackPositionEntity)

    @Query("SELECT positionMs FROM playback_positions WHERE contentKey = :contentKey LIMIT 1")
    suspend fun getPosition(contentKey: String): Long?

    @Query("DELETE FROM playback_positions WHERE contentKey = :contentKey")
    suspend fun deletePosition(contentKey: String)

    // Chat cursors
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCursor(cursor: ChatCursorEntity)

    @Query("SELECT * FROM chat_cursors WHERE chatId = :chatId LIMIT 1")
    suspend fun getCursor(chatId: Long): ChatCursorEntity?

    @Query("DELETE FROM chat_cursors WHERE chatId = :chatId")
    suspend fun deleteCursor(chatId: Long)

    // Local taste weights
    @Query("SELECT * FROM taste_weights")
    suspend fun getAllTasteWeights(): List<TasteWeightEntity>

    @Query("SELECT * FROM taste_weights WHERE featureKey IN (:keys)")
    suspend fun getTasteWeights(keys: List<String>): List<TasteWeightEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTasteWeights(weights: List<TasteWeightEntity>)

    @Query("DELETE FROM taste_weights")
    suspend fun clearTasteWeights()
}
