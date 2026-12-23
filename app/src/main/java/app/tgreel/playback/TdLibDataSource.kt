package app.tgreel.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import app.tgreel.data.td.FileUpdates
import app.tgreel.data.td.TdRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.TdApi
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile

/** One replaying file subscription per Media3 open. All blocking work runs on the loader thread. */
@OptIn(UnstableApi::class)
class TdLibDataSource(private val td: TdRepository) : BaseDataSource(true) {
    class Factory(private val td: TdRepository) : DataSource.Factory {
        override fun createDataSource(): DataSource = TdLibDataSource(td)
    }

    private var uri: Uri? = null
    private var fileId = -1
    private var fileSize = 0L
    private var position = 0L
    private var remaining = 0L
    private var readableUntil = 0L
    private var handle: RandomAccessFile? = null
    private var path: String? = null
    private var opened = false
    private var watch: FileUpdates.Watch? = null
    private var reader = Job()

    override fun open(dataSpec: DataSpec): Long {
        reader = Job()
        uri = dataSpec.uri
        fileId = dataSpec.uri.lastPathSegment?.toIntOrNull()
            ?: throw IOException("Invalid TDLib URI")
        position = dataSpec.position
        readableUntil = position
        transferInitializing(dataSpec)

        watch = td.files.watch(fileId)
        val file = blocking { td.getFile(fileId) } ?: throw IOException("Unknown TDLib file $fileId")
        fileSize = file.size.takeIf { it > 0 } ?: file.expectedSize.takeIf { it > 0 }
            ?: dataSpec.uri.getQueryParameter("size")?.toLongOrNull() ?: 0L
        if (fileSize <= 0 || position > fileSize) throw IOException("Invalid size or offset for file $fileId")
        remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) fileSize - position
            else minOf(dataSpec.length, fileSize - position)

        if (remaining > 0) {
            // A cached prefix is valid before the first file descriptor is opened.
            val local = file.local
            if (!useWindow(file) && !local.isDownloadingCompleted && local.path.isNotBlank() &&
                mayHaveCachedRange(position, local.downloadOffset, local.downloadedPrefixSize, local.downloadedSize)
            ) {
                // A seek back from the MP4 index can land in an already cached prefix.
                // downloadedSize alone is never evidence that this particular byte is safe to read.
                val cached = blocking { td.downloadedPrefix(fileId, position) }
                useRange(local.path, cached.coerceAtMost(fileSize - position))
            }
            if (!local.isDownloadingCompleted && readableUntil - position < remaining) {
                // A non-contiguous extractor seek must reposition even an unlimited request.
                td.streams.request(fileId, position, fileSize, retry = position > 0 && readableUntil == position)
            }
        }
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        if (!reader.isActive || Thread.currentThread().isInterrupted) throw InterruptedIOException()

        if (position >= readableUntil) {
            val updates = watch?.updates ?: throw InterruptedIOException()
            // ExoPlayer often drains several buffers between UpdateFile events.
            // Consume any progress that arrived while decoding before suspending.
            if (!useWindow(updates.value)) blocking { awaitWindow() }
        }
        val count = minOf(length.toLong(), remaining, readableUntil - position).toInt()
        val actual = handle?.read(buffer, offset, count) ?: throw IOException("Missing file handle")
        if (actual < 0) throw IOException("TDLib file truncated at $position")
        position += actual
        remaining -= actual
        bytesTransferred(actual)
        return actual
    }

    private suspend fun awaitWindow() {
        val updates = watch?.updates ?: throw InterruptedIOException()
        var retries = 0
        while (true) {
            // A warm extractor at its byte cap sleeps until promotion. It must not
            // request another prefix, spin, or turn a long viewing session into an error.
            val plan = td.streams.plan.first { it.request(fileId, position, fileSize) != null }
            td.streams.request(fileId, position, fileSize, retry = retries > 0)
            val changed = withTimeoutOrNull(UPDATE_TIMEOUT_MS) {
                combine(updates, td.streams.plan) { file, latest ->
                    latest != plan || useWindow(file)
                }.first { it }
            }
            if (readableUntil > position) return
            if (changed == true) continue
            // GetFile is local. Reconcile coalesced or missing TDLib notifications.
            if (useWindow(td.getFile(fileId))) return
            if (++retries >= MAX_WAIT_RETRIES) {
                throw IOException("Timed out waiting for file $fileId at $position")
            }
        }
    }

    private fun useWindow(file: TdApi.File?): Boolean {
        val local = file?.local ?: return false
        if (local.path.isBlank()) return false
        val available = contiguousBytes(
            position, fileSize, local.downloadOffset, local.downloadedPrefixSize, local.isDownloadingCompleted
        )
        return useRange(local.path, available)
    }

    private fun useRange(filePath: String, available: Long): Boolean {
        if (available <= 0) return false
        if (path != filePath) {
            val next = try {
                RandomAccessFile(filePath, "r")
            } catch (_: FileNotFoundException) {
                // TDLib can rename a completed temporary file between the event and open().
                return false
            }
            handle?.close()
            handle = next
            next.seek(position)
            path = filePath
        }
        readableUntil = position + available
        return true
    }

    private fun <T> blocking(block: suspend () -> T): T = try {
        runBlocking(reader) { block() }
    } catch (e: InterruptedException) {
        throw InterruptedIOException("TDLib load interrupted").apply { initCause(e) }
    } catch (e: CancellationException) {
        throw InterruptedIOException("TDLib load cancelled").apply { initCause(e) }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        reader.cancel()
        watch?.close()
        watch = null
        uri = null
        runCatching { handle?.close() }
        handle = null
        path = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    companion object {
        private const val UPDATE_TIMEOUT_MS = 1_200L
        private const val MAX_WAIT_RETRIES = 16

        fun buildUri(fileId: Int, expectedSizeBytes: Long): Uri = Uri.Builder()
            .scheme("tdlib")
            .authority("file")
            .appendPath(fileId.toString())
            .appendQueryParameter("size", expectedSizeBytes.coerceAtLeast(0L).toString())
            .build()
    }
}
