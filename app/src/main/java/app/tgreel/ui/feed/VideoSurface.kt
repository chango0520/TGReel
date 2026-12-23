package app.tgreel.ui.feed

import android.graphics.BitmapFactory
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.tgreel.data.model.MediaItem
import app.tgreel.data.model.MediaKind
import app.tgreel.data.td.TdRepository
import app.tgreel.playback.PlayerPool
import app.tgreel.playback.TdLibDataSource
import app.tgreel.ui.theme.ReelColors
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Low-power video player view with 3-stage instant visual loading:
 *   minithumbnail (0ms) -> crisp thumbFileId (~20KB) -> SurfaceView first decoded frame.
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoSurface(
    item: MediaItem,
    isActive: Boolean,
    isMuted: Boolean,
    playerPool: PlayerPool,
    td: TdRepository,
    initialPositionMs: Long,
    onSavePosition: (Long) -> Unit,
    onDoubleTapLike: () -> Unit,
    onFirstFrameRendered: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val poolKey = item.messageKey

    var player by remember(poolKey) { mutableStateOf<ExoPlayer?>(null) }
    var firstFrameRendered by remember(poolKey) { mutableStateOf(false) }
    var thumbPath by remember(poolKey, item.thumbFileId) { mutableStateOf<String?>(null) }
    var isPaused by remember(poolKey) { mutableStateOf(false) }
    var isFastForward by remember(poolKey) { mutableStateOf(false) }

    val miniCover = remember(item.messageKey, item.miniThumbBytes) {
        item.miniThumbBytes?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
        }
    }

    // Fetch crisp medium thumbnail immediately (~20-30KB) to replace the tiny mosaic quickly
    LaunchedEffect(item.thumbFileId) {
        val tid = item.thumbFileId ?: return@LaunchedEffect
        if (tid > 0 && thumbPath == null) {
            thumbPath = td.awaitThumbnailFile(tid)
        }
    }

    // Acquire/release player strictly when active
    DisposableEffect(poolKey, isActive) {
        if (!isActive) {
            onDispose { }
        } else {
            val exo = playerPool.acquire(poolKey)
            val uri = TdLibDataSource.buildUri(item.fileId, item.fileSizeBytes)
            val listener = object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    if (!firstFrameRendered) {
                        firstFrameRendered = true
                        onFirstFrameRendered()
                    }
                }
            }
            exo.addListener(listener)
            exo.volume = if (isMuted || item.kind == MediaKind.ANIMATION) 0f else 1f
            exo.playbackParameters = PlaybackParameters(1.0f)

            val needsPrepare = exo.currentMediaItem?.localConfiguration?.uri != uri
            if (needsPrepare) {
                firstFrameRendered = false
                exo.setMediaItem(ExoMediaItem.fromUri(uri))
                if (initialPositionMs > 1_000L) {
                    exo.seekTo(initialPositionMs)
                }
                exo.prepare()
            } else {
                firstFrameRendered = true
                onFirstFrameRendered()
            }
            exo.playWhenReady = true
            isPaused = false
            player = exo

            onDispose {
                val lastPos = playerPool.peekPosition(poolKey)
                if (lastPos > 0L) onSavePosition(lastPos)
                exo.removeListener(listener)
                exo.playbackParameters = PlaybackParameters(1.0f)
                playerPool.release(poolKey)
                player = null
            }
        }
    }

    LaunchedEffect(isMuted, player) {
        player?.volume = if (isMuted || item.kind == MediaKind.ANIMATION) 0f else 1f
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ReelColors.Black)
            .pointerInput(poolKey, player) {
                detectTapGestures(
                    onTap = {
                        val p = player ?: return@detectTapGestures
                        if (p.isPlaying) {
                            p.pause()
                            isPaused = true
                        } else {
                            p.play()
                            isPaused = false
                        }
                    },
                    onDoubleTap = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onDoubleTapLike()
                    },
                    onPress = { offset ->
                        val edgeWidth = size.width * 0.25f
                        val isSide = offset.x <= edgeWidth || offset.x >= size.width - edgeWidth
                        var activated2x = false
                        val speedJob = if (isSide) {
                            scope.launch {
                                delay(260)
                                player?.playbackParameters = PlaybackParameters(2.0f)
                                isFastForward = true
                                activated2x = true
                            }
                        } else null

                        tryAwaitRelease()
                        speedJob?.cancel()
                        if (activated2x) {
                            player?.playbackParameters = PlaybackParameters(1.0f)
                            isFastForward = false
                        }
                    }
                )
            }
    ) {
        // Hardware-overlay SurfaceView via PlayerView
        player?.let { exo ->
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setBackgroundColor(android.graphics.Color.BLACK)
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                        this.player = exo
                    }
                },
                update = { view ->
                    if (view.player !== exo) view.player = exo
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // Progressive cover before first decoded frame: minithumbnail -> crisp thumbFileId
        if (!firstFrameRendered) {
            if (miniCover != null) {
                Image(
                    bitmap = miniCover,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
            if (!thumbPath.isNullOrBlank()) {
                AsyncImage(
                    model = File(thumbPath!!),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Paused glyph
        AnimatedVisibility(
            visible = isPaused && isActive,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(120)),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = "已暂停",
                tint = Color.White.copy(alpha = 0.72f),
                modifier = Modifier.size(72.dp)
            )
        }

        // 2x speed indicator pill
        AnimatedVisibility(
            visible = isFastForward,
            enter = fadeIn(tween(100)),
            exit = fadeOut(tween(120)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 64.dp)
        ) {
            Text(
                text = "2.0x 快进",
                color = Color.White,
                fontSize = 12.sp,
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }

        // Isolated hairline seek bar (never recomposes parent PostPage!)
        if (isActive && player != null && item.kind == MediaKind.VIDEO) {
            HairlineSeekBar(
                player = player!!,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
            )
        }
    }
}

@Composable
private fun HairlineSeekBar(
    player: ExoPlayer,
    modifier: Modifier = Modifier
) {
    var progress by remember { mutableFloatStateOf(0f) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }

    LaunchedEffect(player) {
        while (true) {
            if (!dragging) {
                val dur = player.duration.takeIf { it > 0L } ?: 0L
                durationMs = dur
                progress = if (dur > 0L) (player.currentPosition.toFloat() / dur).coerceIn(0f, 1f) else 0f
            }
            delay(250)
        }
    }

    Box(
        modifier = modifier
            .height(22.dp)
            .pointerInput(player) {
                detectHorizontalDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = {
                        if (durationMs > 0L) {
                            player.seekTo((progress * durationMs).toLong())
                        }
                        dragging = false
                    },
                    onDragCancel = { dragging = false },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        progress = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                    }
                )
            }
            .drawBehind {
                val barHeight = if (dragging) 4.dp.toPx() else 2.dp.toPx()
                val y = size.height - barHeight
                drawRect(
                    color = Color.White.copy(alpha = 0.22f),
                    topLeft = Offset(0f, y),
                    size = Size(size.width, barHeight)
                )
                drawRect(
                    color = Color.White.copy(alpha = if (dragging) 0.95f else 0.72f),
                    topLeft = Offset(0f, y),
                    size = Size(size.width * progress, barHeight)
                )
            }
    )
}
