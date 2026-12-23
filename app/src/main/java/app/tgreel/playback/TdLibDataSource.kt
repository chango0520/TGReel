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
 * High-throughput Media3 DataSource reading directly from TDLib's local cache file:
 *  - Active playback uses continuous streaming (`limit = 0L`) so high-RTT proxies never stall
 *    waiting for serial 512 KB chunk round-trips!
 *  - MP4 tail `moov` probes fetch only the remaining tail bytes in a single quick call.
 *  - Prewarmed player #2 runs at lower priority (`PRIORITY_PREWARM = 16`) and capped prefix,
 *    never fighting the active video (`PRIORITY_PLAY = 32`).
 *  - Caches verified contiguous download window in memory + exits immediately on `close()`.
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
    private var requestPriority: Int = PRIORITY_PLAY
    private var fileSize: Long = C.LENGTH_UNSET.toLong()
    private var readPosition: Long = 0L
    private var bytesRemaining: Long = 0L
    private var raf: RandomAccessFile? = null
    private var currentPath: String? = null
    private var opened: Boolean = false

    @Volatile
    private var closed: Boolean = false

    private var cachedWinStart: Long = 0L
    private var cachedWinEnd: Long = 0L
    private var cachedCompleted: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        closed = false
        uri = dataSpec.uri
        fileId = dataSpec.uri.lastPathSegment?.toIntOrNull()
            ?: throw IOException("Invalid TDLib URI: ${dataSpec.uri}")
        val hintedSize = dataSpec.uri.getQueryParameter("size")?.toLongOrNull() ?: 0L
        requestPriority = dataSpec.uri.getQueryParameter("p")?.toIntOrNull() ?: PRIORITY_PLAY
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
            val reqLimit = computeRequestLimit(readPosition)
            // Kick off continuous/large window immediately so TCP pipe fills while ExoPlayer initializes
            td.requestDownloadAsync(fileId, requestPriority, readPosition, reqLimit)
            file = runBlocking {
                val updates = td.fileUpdates(fileId)
                if (updates != null) {
                    withTimeoutOrNull(OPEN_WAIT_MS) {
                        updates.first { f -> closed || availableFrom(f, readPosition) > 0L }
                    } ?: td.getFile(fileId)
                } else {
                    td.downloadFileChunkSync(fileId, requestPriority, readPosition, min(INITIAL_SYNC_CHUNK, reqLimitIfPositive(reqLimit)))
                }
            } ?: file
            updateWindowCache(file)
        } else if (requestPriority >= PRIORITY_PLAY && !cachedCompleted && !isTailProbe(readPosition)) {
            // Already have a prewarmed head — silently extend into continuous stream so playback never hits a cliff!
            td.requestDownloadAsync(fileId, requestPriority, readPosition, 0L)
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
        var requestedOnce = false
        while (true) {
            if (closed || Thread.currentThread().isInterrupted) {
                throw IOException("Read interrupted")
            }

            if (!requestedOnce || attempts % 3 == 0) {
                td.requestDownloadAsync(fileId, requestPriority, targetPos, computeRequestLimit(targetPos))
                requestedOnce = true
            }

            val updatedFile = runBlocking {
                val updates = td.fileUpdates(fileId)
                if (updates != null) {
                    withTimeoutOrNull(WAIT_UPDATE_TIMEOUT_MS) {
                        updates.first { f ->
                            closed || availableFrom(f, targetPos) > 0L
                        }
                    } ?: td.getFile(fileId)
                } else {
                    val lim = reqLimitIfPositive(computeRequestLimit(targetPos))
                    td.downloadFileChunkSync(fileId, requestPriority, targetPos, min(INITIAL_SYNC_CHUNK, lim))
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

    private fun isTailProbe(pos: Long): Boolean = (fileSize - pos) <= TAIL_PROBE_BYTES && pos > 0L

    private fun computeRequestLimit(pos: Long): Long {
        val remaining = (fileSize - pos).coerceAtLeast(1L)
        return when {
            isTailProbe(pos) -> remaining
            requestPriority < PRIORITY_PLAY -> min(PREWARM_LIMIT_BYTES, remaining)
            // Continuous stream (0 = full remaining file) eliminates serial stop-and-wait RTT penalties!
            else -> 0L
        }
    }

    private fun reqLimitIfPositive(lim: Long): Long = if (lim > 0L) lim else INITIAL_SYNC_CHUNK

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
        const val PRIORITY_PLAY = 32
        const val PRIORITY_PREWARM = 16
        private const val TAIL_PROBE_BYTES = 1024L * 1024L
        private const val PREWARM_LIMIT_BYTES = 3L * 1024L * 1024L
        private const val INITIAL_SYNC_CHUNK = 512L * 1024L
        private const val OPEN_WAIT_MS = 2_500L
        private const val WAIT_UPDATE_TIMEOUT_MS = 1_500L
        private const val MAX_WAIT_RETRIES = 16

        fun buildUri(fileId: Int, expectedSizeBytes: Long, priority: Int = PRIORITY_PLAY): Uri {
            return Uri.Builder()
                .scheme(SCHEME)
                .authority("file")
                .appendPath(fileId.toString())
                .appendQueryParameter("size", expectedSizeBytes.coerceAtLeast(0L).toString())
                .appendQueryParameter("p", priority.toString())
                .build()
        }
    }
}
