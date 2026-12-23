package app.tgreel.data.td

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.drinkless.tdlib.TdApi
import java.io.Closeable

/** Subscribe before GetFile / DownloadFile so even a completion between calls is replayed. */
internal class FileUpdates {
    private class Entry {
        val state = MutableStateFlow<TdApi.File?>(null)
        var readers = 0
    }

    private val entries = mutableMapOf<Int, Entry>()

    @Synchronized
    fun watch(id: Int): Watch {
        val entry = entries.getOrPut(id) { Entry() }
        entry.readers++
        return Watch(entry.state) {
            synchronized(this) {
                entry.readers--
                if (entry.readers == 0) entries.remove(id)
                Unit
            }
        }
    }

    @Synchronized
    fun latest(id: Int): TdApi.File? = entries[id]?.state?.value

    @Synchronized
    fun publishResponse(file: TdApi.File, before: TdApi.File?) {
        // DownloadFile and UpdateFile arrive on different coroutines. Don't overwrite newer progress.
        entries[file.id]?.state?.compareAndSet(before, file)
    }

    @Synchronized
    fun publish(file: TdApi.File) {
        entries[file.id]?.state?.value = file
    }

    class Watch(val updates: StateFlow<TdApi.File?>, private val release: () -> Unit) : Closeable {
        override fun close() = release()
    }
}
