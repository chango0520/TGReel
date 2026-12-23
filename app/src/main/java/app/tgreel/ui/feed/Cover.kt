package app.tgreel.ui.feed

import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.tgreel.data.td.TdRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun rememberMiniCover(bytes: ByteArray?): ImageBitmap? {
    val image by produceState<ImageBitmap?>(null, bytes) {
        value = bytes?.let {
            withContext(Dispatchers.Default) {
                BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap()
            }
        }
    }
    return image
}

@Composable
internal fun rememberThumbPath(td: TdRepository, id: Int?): String? {
    val path by produceState<String?>(null, id) {
        value = id?.takeIf { it > 0 }?.let { td.awaitThumbnailFile(it) }
    }
    return path
}
