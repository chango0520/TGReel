package app.tgreel.ui.feed

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntSize
import app.tgreel.data.model.MediaItem
import app.tgreel.data.td.TdRepository
import app.tgreel.ui.theme.ReelColors
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

/**
 * Pager-safe progressive TDLib photo viewer:
 *   minithumbnail (0ms) -> cached/fetched thumbFileId (~20KB) -> full original photo.
 *
 * Uses selective `awaitEachGesture` (same pattern as Telegram/Mihon/Zoomable):
 *  - At 1x zoom with 1 finger: NEVER consumes touch events -> VerticalPager & HorizontalPager
 *    scroll natively with zero lockups!
 *  - With 2+ fingers: consumes for smooth clamped pinch-to-zoom.
 *  - When zoomed (>1.03x) with 1 finger: consumes only while panning inside image bounds;
 *    at edges, lets drag yield cleanly to parent pager!
 */
@Composable
fun PhotoSlide(
    item: MediaItem,
    isActive: Boolean,
    td: TdRepository,
    onDoubleTapLike: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val currentLike by rememberUpdatedState(onDoubleTapLike)
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var fullPath by remember(item.fileId) { mutableStateOf<String?>(null) }
    var fullShown by remember(item.fileId) { mutableStateOf(false) }
    var thumbShown by remember(item.fileId) { mutableStateOf(false) }
    val thumbPath = rememberThumbPath(td, item.thumbFileId.takeUnless { fullShown })
    var scale by remember(item.fileId) { mutableFloatStateOf(1f) }
    var offset by remember(item.fileId) { mutableStateOf(Offset.Zero) }

    val miniCover = rememberMiniCover(item.miniThumbBytes.takeUnless { fullShown || thumbShown })

    // Reset zoom automatically when scrolling away so returning never locks the viewer
    LaunchedEffect(isActive) {
        if (!isActive && scale > 1f) {
            scale = 1f
            offset = Offset.Zero
        }
    }

    LaunchedEffect(item.fileId, isActive) {
        if (fullPath == null) {
            fullPath = withContext(Dispatchers.IO) {
                item.localPath?.takeIf { item.isDownloaded && File(it).isFile }
            }
            if (isActive && fullPath == null) {
                fullPath = td.awaitFileDownloaded(item.fileId)?.local?.path
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ReelColors.Black)
            .onSizeChanged { containerSize = it }
            .pointerInput(item.fileId) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.03f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentLike()
                        }
                    }
                )
            }
            .pointerInput(item.fileId) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var pinchActive = false

                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break

                        if (pressed.size >= 2) {
                            pinchActive = true
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val nextScale = (scale * zoomChange).coerceIn(1f, 4f)
                            scale = nextScale
                            offset = if (nextScale > 1.03f) {
                                clampOffset(offset + panChange, nextScale, containerSize)
                            } else {
                                Offset.Zero
                            }
                            event.changes.forEach { it.consume() }
                        } else if (pinchActive) {
                            // One finger lifted during pinch — consume until release to avoid accidental fling
                            event.changes.forEach { it.consume() }
                        } else if (scale > 1.03f) {
                            val pan = event.calculatePan()
                            val maxX = containerSize.width * (scale - 1f) / 2f
                            val maxY = containerSize.height * (scale - 1f) / 2f
                            val target = offset + pan
                            val clamped = Offset(
                                target.x.coerceIn(-maxX, maxX),
                                target.y.coerceIn(-maxY, maxY)
                            )
                            val canConsumeX = abs(pan.x) >= abs(pan.y) && abs(clamped.x - offset.x) > 0.5f
                            val canConsumeY = abs(pan.y) > abs(pan.x) && abs(clamped.y - offset.y) > 0.5f
                            offset = clamped
                            if (canConsumeX || canConsumeY) {
                                event.changes.forEach { it.consume() }
                            }
                            // Otherwise, at the edge — leave unconsumed so parent Pager smoothly turns page!
                        }
                        // When scale <= 1.03f and 1 finger: DO NOT consume anything!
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

        // A path means the bytes are available. Keep the previous layer until Coil finishes decoding.
        if (!fullShown && !thumbShown && miniCover != null) {
            Image(
                bitmap = miniCover,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = imageModifier
            )
        }
        if (!fullShown && thumbPath != null && thumbPath != fullPath) {
            AsyncImage(
                model = File(thumbPath),
                contentDescription = null,
                onSuccess = { thumbShown = true },
                onError = { thumbShown = false },
                contentScale = ContentScale.Fit,
                modifier = imageModifier
            )
        }
        fullPath?.let { path ->
            AsyncImage(
                model = File(path),
                contentDescription = item.caption.ifBlank { null },
                onSuccess = { fullShown = true },
                onError = { fullShown = false },
                contentScale = ContentScale.Fit,
                modifier = imageModifier
            )
        }
    }
}

private fun clampOffset(offset: Offset, scale: Float, size: IntSize): Offset {
    if (size.width == 0 || size.height == 0) return Offset.Zero
    val maxX = size.width * (scale - 1f) / 2f
    val maxY = size.height * (scale - 1f) / 2f
    return Offset(
        offset.x.coerceIn(-maxX, maxX),
        offset.y.coerceIn(-maxY, maxY)
    )
}
