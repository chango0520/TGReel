package app.tgreel.playback

import app.tgreel.data.model.MediaItem
import app.tgreel.data.model.MediaKind
import app.tgreel.data.td.TdMessageMapper
import org.junit.Assert.assertEquals
import org.junit.Test

class PreloadTargetsTest {
    private fun item(id: Int, album: Long = 0, size: Long = 500, kind: MediaKind = MediaKind.VIDEO) =
        MediaItem(
            chatId = 42, messageId = id.toLong(), albumId = album, fileId = id,
            fileUniqueId = "item$id", kind = kind, width = 640, height = 480,
            durationSec = 5, fileSizeBytes = size, mimeType = "video/mp4",
            thumbFileId = null, miniThumbBytes = null, localPath = null,
            caption = "", dateSec = 100 - id, canBeSaved = true
        )

    private fun posts(vararg items: MediaItem) =
        TdMessageMapper.groupIntoPosts(items.toList(), emptyMap())

    @Test
    fun respectsDirectionAndSkipsPhotos() {
        val list = posts(item(1), item(2), item(3, kind = MediaKind.PHOTO), item(4), item(5))
        assertEquals(listOf(item(2), item(1)), preloadTargets(list, 3, item(4), -1, Long.MAX_VALUE))
        assertEquals(listOf(item(4), item(5)), preloadTargets(list, 1, item(2), 1, Long.MAX_VALUE))
    }

    @Test
    fun excludesUnknownAndOversizedFilesOnMeteredNetworks() {
        val list = posts(item(1), item(2, size = 0), item(3, size = 1001), item(4))
        assertEquals(listOf(item(4)), preloadTargets(list, 0, item(1), 1, 1000))
    }

    @Test
    fun usesTheActualAlbumSlideAndNeverExceedsTwoTargets() {
        val list = posts(item(1, 7), item(2, 7), item(3, 7), item(4), item(5))
        assertEquals(listOf(item(4), item(2, 7)), preloadTargets(list, 0, item(1, 7), 1, 1000))
        assertEquals(listOf(item(3, 7), item(4)), preloadTargets(list, 0, item(2, 7), 1, 1000))
    }
}
