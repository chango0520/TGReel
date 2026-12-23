package app.tgreel.ui.feed

import android.graphics.BitmapFactory
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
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
import androidx.compose.material.icons.filled.Favorite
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import app.tgreel.playback.PlayerPool
import app.tgreel.playback.TdLibDataSource
import app.tgreel.ui.theme.ReelColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Low-power video player view:
 *  - Uses PlayerView's default SurfaceView (hardware overlay composition — no TextureView GPU copy).
 *  - Pure black backdrop (no real-time blur).
 *  - Instant minithumbnail cover hidden on first rendered frame.
 *  - Douyin gestures: single tap = pause/play, double tap = like + heart burst,
 *    long press left/right edge (25%) = 2.0x speed.
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoSurface(
    item: MediaItem,
    isActive: Boolean,
    isMuted: Boolean,
    playerPool: PlayerPool,
    initialPositionMs: Long,
    onSavePosition: (Long) -> Unit,
    onDoubleTapLike: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val poolKey = item.messageKey

    var player by remember(poolKey) { mutableStateOf<ExoPlayer?>(null) }
    var firstFrameRendered by remember(poolKey) { mutableStateOf(false) }
    var isPaused by remember(poolKey) { mutableStateOf(false) }
    var isFastForward by remember(poolKey) { mutableStateOf(false) }
    var showHeart by remember { mutableStateOf(false) }
    val heartScale = remember { Animatable(0f) }

    val miniCover = remember(item.messageKey, item.miniThumbBytes) {
        item.miniThumbBytes?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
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
                    firstFrameRendered = true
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
                        onDoubleTapLike()
                        showHeart = true
                        scope.launch {
                            heartScale.snapTo(0.4f)
                            heartScale.animateTo(1.15f, tween(180))
                            heartScale.animateTo(1.0f, tween(100))
                            delay(280)
                            showHeart = false
                        }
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

        // Instant minithumbnail cover until first decoded frame arrives
        if (!firstFrameRendered && miniCover != null) {
            Image(
                bitmap = miniCover,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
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

        // Double-tap heart burst
        if (showHeart) {
            Icon(
                imageVector = Icons.Filled.Favorite,
                contentDescription = null,
                tint = ReelColors.LikeRed,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(96.dp)
                    .graphicsLayer {
                        scaleX = heartScale.value
                        scaleY = heartScale.value
                        alpha = 0.92f
                    }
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
            delay(250) // 4 Hz — imperceptibly smooth for hairline bar, minimal CPU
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
