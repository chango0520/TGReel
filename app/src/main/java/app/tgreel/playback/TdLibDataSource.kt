package app.tgreel.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import app.tgreel.data.td.TdRepository
import kotlinx.coroutines.runBlocking
import org.drinkless.tdlib.TdApi
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.min

/**
 * Custom Media3 DataSource that reads directly from TDLib's local cache file
 * and synchronously fetches missing 512 KB chunks via TDLib.
 *
 * Compared to running a local HTTP ServerSocket proxy:
 *  - Zero loopback TCP sockets
 *  - Zero HTTP header framing / thread-pool starvation
 *  - Lower CPU and battery overhead during continuous scrolling
 *
 * Preserves TGFeed's core safety guarantee: never serve bytes outside
 * TDLib's verified downloaded window.
 */
@OptIn(UnstableApi::class)
class TdLibDataSource(
    private val td: TdRepository
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(private val td: TdRepository) : DataSource.Factory {
        override fun createDataSource(): DataSource = TdLibDataSource(td)
    }

    private var uri: Uri? = null
    private var fileId: Int = -1
    private var fileSize: Long = C.LENGTH_UNSET.toLong()
    private var readPosition: Long = 0L
    private var bytesRemaining: Long = 0L
    private var raf: RandomAccessFile? = null
    private var currentPath: String? = null
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        fileId = dataSpec.uri.lastPathSegment?.toIntOrNull()
            ?: throw IOException("Invalid TDLib URI: ${dataSpec.uri}")
        val hintedSize = dataSpec.uri.getQueryParameter("size")?.toLongOrNull() ?: 0L
        readPosition = dataSpec.position

        transferInitializing(dataSpec)

        var file = runBlocking { td.getFile(fileId) }
            ?: throw IOException("TDLib file $fileId not found")

        val knownSize = maxOf(file.expectedSize, file.size, hintedSize)
        if (knownSize <= 0L) {
            throw IOException("Unknown size for TDLib file $fileId")
        }
        fileSize = knownSize

        if (readPosition > fileSize) {
            throw IOException("Seek position $readPosition exceeds file size $fileSize")
        }

        // Kick off chunk fetch from readPosition if not yet available locally
        if (!isRangeAvailable(file, readPosition, 1L)) {
            val chunkLen = min(CHUNK_BYTES, fileSize - readPosition)
            file = runBlocking {
                td.downloadFileChunkSync(fileId, PRIORITY_PLAY, readPosition, chunkLen)
            } ?: file
        }

        ensureHandle(file)
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            min(dataSpec.length, fileSize - readPosition)
        } else {
            fileSize - readPosition
        }

        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        if (Thread.currentThread().isInterrupted) {
            throw IOException("Read interrupted")
        }

        val toRead = min(length.toLong(), bytesRemaining)
        var attempts = 0
        var availableBytes: Long

        while (true) {
            if (Thread.currentThread().isInterrupted) {
                throw IOException("Read interrupted")
            }
            var file = runBlocking { td.getFile(fileId) }
                ?: throw IOException("TDLib file $fileId disappeared")

            availableBytes = availableFrom(file, readPosition)
            if (availableBytes > 0L) {
                ensureHandle(file)
                break
            }

            if (attempts++ >= MAX_WAIT_RETRIES) {
                throw IOException("Timed out waiting for TDLib chunk at offset $readPosition (file $fileId)")
            }

            val reqLen = min(CHUNK_BYTES, fileSize - readPosition)
            file = runBlocking {
                td.downloadFileChunkSync(fileId, PRIORITY_PLAY, readPosition, reqLen)
            } ?: file

            availableBytes = availableFrom(file, readPosition)
            if (availableBytes > 0L) {
                ensureHandle(file)
                break
            }

            try {
                Thread.sleep(WAIT_BACKOFF_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Interrupted waiting for TDLib data")
            }
        }

        val readLen = min(toRead, availableBytes).toInt()
        val handle = raf ?: throw IOException("File handle unavailable for TDLib file $fileId")
        val actual = synchronized(handle) {
            handle.seek(readPosition)
            handle.read(buffer, offset, readLen)
        }

        if (actual == -1) {
            return C.RESULT_END_OF_INPUT
        }

        readPosition += actual
        bytesRemaining -= actual
        bytesTransferred(actual)
        return actual
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        closeHandle()
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private fun ensureHandle(file: TdApi.File) {
        val path = file.local?.path.orEmpty()
        if (path.isBlank()) {
            throw IOException("TDLib file $fileId has empty local path")
        }
        if (raf == null || currentPath != path) {
            closeHandle()
            raf = RandomAccessFile(path, "r")
            currentPath = path
        }
    }

    private fun closeHandle() {
        runCatching { raf?.close() }
        raf = null
        currentPath = null
    }

    private fun isRangeAvailable(file: TdApi.File, start: Long, minBytes: Long): Boolean {
        return availableFrom(file, start) >= minBytes
    }

    /**
     * Returns contiguous verified readable bytes starting at [start].
     * Never exposes unverified sparse holes.
     */
    private fun availableFrom(file: TdApi.File, start: Long): Long {
        val local = file.local ?: return 0L
        if (local.path.isBlank()) return 0L
        if (local.isDownloadingCompleted) {
            return (fileSize - start).coerceAtLeast(0L)
        }
        val winStart = local.downloadOffset
        val winEnd = winStart + local.downloadedPrefixSize
        if (start in winStart until winEnd) {
            return (winEnd - start).coerceAtLeast(0L)
        }
        // Fallback for prefix-from-0 window
        if (winStart == 0L && start < local.downloadedPrefixSize) {
            return (local.downloadedPrefixSize - start).coerceAtLeast(0L)
        }
        return 0L
    }

    companion object {
        const val SCHEME = "tdlib"
        private const val PRIORITY_PLAY = 32
        private const val CHUNK_BYTES = 512L * 1024L
        private const val MAX_WAIT_RETRIES = 24
        private const val WAIT_BACKOFF_MS = 180L

        fun buildUri(fileId: Int, expectedSizeBytes: Long): Uri {
            return Uri.Builder()
                .scheme(SCHEME)
                .authority("file")
                .appendPath(fileId.toString())
                .appendQueryParameter("size", expectedSizeBytes.coerceAtLeast(0L).toString())
                .build()
        }
    }
}
