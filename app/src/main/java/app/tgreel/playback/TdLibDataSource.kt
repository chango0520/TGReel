package app.tgreel.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import app.tgreel.data.td.TdRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.TdApi
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.min

/**
 * Custom Media3 DataSource reading directly from TDLib's local cache file:
 *  - Zero loopback TCP sockets / HTTP framing overhead.
 *  - Caches verified contiguous download window in memory to avoid calling `td.getFile()`
 *    on every sequential read() buffer fill.
 *  - Uses UpdateFile Flow wakeup instead of busy Thread.sleep polling.
 *  - Never serves unverified sparse holes.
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

    @Volatile
    private var closed: Boolean = false

    // Cached verified contiguous window to eliminate per-read IPC calls
    private var cachedWinStart: Long = 0L
    private var cachedWinEnd: Long = 0L
    private var cachedCompleted: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        closed = false
        uri = dataSpec.uri
        fileId = dataSpec.uri.lastPathSegment?.toIntOrNull()
            ?: throw IOException("Invalid TDLib URI: ${dataSpec.uri}")
        val hintedSize = dataSpec.uri.getQueryParameter("size")?.toLongOrNull() ?: 0L
        readPosition = dataSpec.position
        resetWindowCache()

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

        updateWindowCache(file)
        if (cachedAvailableFrom(readPosition) <= 0L) {
            val chunkLen = min(CHUNK_BYTES, fileSize - readPosition)
            file = runBlocking {
                td.downloadFileChunkSync(fileId, PRIORITY_PLAY, readPosition, chunkLen)
            } ?: file
            updateWindowCache(file)
        }

        if (file.local?.path?.isNotBlank() == true) {
            ensureHandle(file.local.path)
        }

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
        if (closed || Thread.currentThread().isInterrupted) {
            throw IOException("Read interrupted")
        }

        val toRead = min(length.toLong(), bytesRemaining)
        var availableBytes = cachedAvailableFrom(readPosition)

        if (availableBytes <= 0L) {
            availableBytes = awaitMoreBytes(readPosition)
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

    private fun awaitMoreBytes(targetPos: Long): Long {
        var attempts = 0
        while (true) {
            if (closed || Thread.currentThread().isInterrupted) {
                throw IOException("Read interrupted")
            }

            val reqLen = min(CHUNK_BYTES, fileSize - targetPos)
            td.requestDownloadAsync(fileId, PRIORITY_PLAY, targetPos, reqLen)

            val updatedFile = runBlocking {
                val updates = td.fileUpdates(fileId)
                if (updates != null) {
                    withTimeoutOrNull(WAIT_UPDATE_TIMEOUT_MS) {
                        updates.first { f ->
                            closed || availableFrom(f, targetPos) > 0L
                        }
                    } ?: td.getFile(fileId)
                } else {
                    td.downloadFileChunkSync(fileId, PRIORITY_PLAY, targetPos, reqLen)
                }
            }

            if (closed) throw IOException("DataSource closed")

            if (updatedFile != null) {
                updateWindowCache(updatedFile)
                val avail = cachedAvailableFrom(targetPos)
                if (avail > 0L && updatedFile.local?.path?.isNotBlank() == true) {
                    ensureHandle(updatedFile.local.path)
                    return avail
                }
            }

            if (++attempts >= MAX_WAIT_RETRIES) {
                throw IOException("Timed out waiting for TDLib chunk at offset $targetPos (file $fileId)")
            }
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        closed = true
        uri = null
        resetWindowCache()
        closeHandle()
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private fun resetWindowCache() {
        cachedWinStart = 0L
        cachedWinEnd = 0L
        cachedCompleted = false
    }

    private fun updateWindowCache(file: TdApi.File) {
        val local = file.local ?: return
        if (local.path.isBlank()) return
        if (local.isDownloadingCompleted) {
            cachedCompleted = true
            cachedWinStart = 0L
            cachedWinEnd = fileSize
        } else {
            cachedCompleted = false
            cachedWinStart = local.downloadOffset
            cachedWinEnd = local.downloadOffset + local.downloadedPrefixSize
        }
    }

    private fun cachedAvailableFrom(start: Long): Long {
        if (raf == null && !cachedCompleted) return 0L
        if (cachedCompleted) return (fileSize - start).coerceAtLeast(0L)
        if (start in cachedWinStart until cachedWinEnd) {
            return (cachedWinEnd - start).coerceAtLeast(0L)
        }
        return 0L
    }

    private fun availableFrom(file: TdApi.File, start: Long): Long {
        val local = file.local ?: return 0L
        if (local.path.isBlank()) return 0L
        if (local.isDownloadingCompleted) return (fileSize - start).coerceAtLeast(0L)
        val winStart = local.downloadOffset
        val winEnd = winStart + local.downloadedPrefixSize
        if (start in winStart until winEnd) return (winEnd - start).coerceAtLeast(0L)
        if (winStart == 0L && start < local.downloadedPrefixSize) {
            return (local.downloadedPrefixSize - start).coerceAtLeast(0L)
        }
        return 0L
    }

    private fun ensureHandle(path: String) {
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

    companion object {
        const val SCHEME = "tdlib"
        private const val PRIORITY_PLAY = 32
        private const val CHUNK_BYTES = 512L * 1024L
        private const val WAIT_UPDATE_TIMEOUT_MS = 2_000L
        private const val MAX_WAIT_RETRIES = 12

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
