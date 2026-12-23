package app.tgreel.ui.feed

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.tgreel.data.model.MediaItem
import app.tgreel.data.td.TdRepository
import app.tgreel.ui.theme.ReelColors
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Progressive TDLib photo viewer with pinch-to-zoom.
 * Notifies [onZoomChanged] so outer vertical/horizontal pagers lock while zoomed.
 */
@Composable
fun PhotoSlide(
    item: MediaItem,
    td: TdRepository,
    onZoomChanged: (Boolean) -> Unit,
    onDoubleTapLike: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var fullPath by remember(item.fileId) { mutableStateOf(item.localPath?.takeIf { item.isDownloaded }) }
    var scale by remember(item.fileId) { mutableFloatStateOf(1f) }
    var offset by remember(item.fileId) { mutableStateOf(Offset.Zero) }
    var showHeart by remember { mutableStateOf(false) }

    val miniCover = remember(item.messageKey, item.miniThumbBytes) {
        item.miniThumbBytes?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
        }
    }

    LaunchedEffect(item.fileId) {
        if (fullPath == null) {
            val file = td.awaitFileDownloaded(item.fileId)
            val path = file?.local?.path?.takeIf { it.isNotBlank() }
            if (path != null) fullPath = path
        }
    }

    LaunchedEffect(scale) {
        onZoomChanged(scale > 1.03f)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ReelColors.Black)
            .pointerInput(item.fileId) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.03f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            onDoubleTapLike()
                            showHeart = true
                            scope.launch {
                                delay(450)
                                showHeart = false
                            }
                        }
                    }
                )
            }
            .pointerInput(item.fileId) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val newScale = (scale * zoom).coerceIn(1f, 4f)
                    if (newScale > 1.03f) {
                        scale = newScale
                        offset += pan
                    } else {
                        scale = 1f
                        offset = Offset.Zero
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val imageModifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            }

        if (fullPath != null) {
            AsyncImage(
                model = File(fullPath!!),
                contentDescription = item.caption.ifBlank { null },
                contentScale = ContentScale.Fit,
                modifier = imageModifier
            )
        } else if (miniCover != null) {
            Image(
                bitmap = miniCover,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = imageModifier
            )
        }

        if (showHeart) {
            Icon(
                imageVector = Icons.Filled.Favorite,
                contentDescription = null,
                tint = ReelColors.LikeRed,
                modifier = Modifier.size(96.dp)
            )
        }
    }
}
