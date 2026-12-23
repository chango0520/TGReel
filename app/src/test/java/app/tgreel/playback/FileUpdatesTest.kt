package app.tgreel.playback

import app.tgreel.data.td.FileUpdates
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class FileUpdatesTest {
    @Test
    fun progressIsReplayedAndLateResponsesCannotReplaceIt() {
        val files = FileUpdates()
        val response = TdApi.File().apply { id = 7 }
        val progress = TdApi.File().apply { id = 7 }
        files.watch(7).use { first ->
            val before = files.latest(7)
            files.publish(progress)
            files.publishResponse(response, before)
            assertSame(progress, first.updates.value)
            files.watch(7).use { second ->
                assertSame(progress, second.updates.value)
            }
            assertSame(progress, files.latest(7))
        }
        assertNull(files.latest(7))
    }
}
