package app.tgreel.ui.feed

import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.PlaybackException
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
import java.util.Locale

// The warm player can render into the adjacent page while muted. Promotion keeps that SurfaceView.
@OptIn(UnstableApi::class)
@Composable
fun VideoSurface(
    item: MediaItem,
    isActive: Boolean,
    isScreenVisible: Boolean,
    isLandscape: Boolean,
    isMuted: Boolean,
    playerPool: PlayerPool,
    td: TdRepository,
    initialPositionMs: Long?,
    onSavePosition: (Long) -> Unit,
    onDoubleTapLike: () -> Unit,
    onPreloadAllowed: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val poolKey = item.messageKey

    var player by remember(poolKey) { mutableStateOf<ExoPlayer?>(null) }
    var firstFrameRendered by remember(poolKey) { mutableStateOf(false) }
    var isBuffering by remember(poolKey) { mutableStateOf(false) }
    var showSpinner by remember(poolKey) { mutableStateOf(false) }
    var errorMessage by remember(poolKey) { mutableStateOf<String?>(null) }
    var retryToken by remember(poolKey) { mutableStateOf(0) }
    val thumbPath = rememberThumbPath(td, item.thumbFileId)
    val miniCover = rememberMiniCover(item.miniThumbBytes)
    var isPaused by remember(poolKey) { mutableStateOf(false) }
    var isFastForward by remember(poolKey) { mutableStateOf(false) }

    val currentPlayer by rememberUpdatedState(player)
    val currentMuted by rememberUpdatedState(isMuted)
    val currentLike by rememberUpdatedState(onDoubleTapLike)

    val active = isActive && isScreenVisible
    val warm = isScreenVisible && playerPool.warmKey == poolKey
    val surfacePlayer = when {
        active -> player ?: playerPool.peek(poolKey)
        warm -> playerPool.peek(poolKey)
        else -> null
    }

    DisposableEffect(surfacePlayer, retryToken) {
        val target = surfacePlayer
        firstFrameRendered = false
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                firstFrameRendered = true
            }
        }
        target?.addListener(listener)
        onDispose { target?.removeListener(listener) }
    }

    LaunchedEffect(isBuffering, active, errorMessage) {
        showSpinner = false
        if (isBuffering && active && errorMessage == null) {
            delay(350)
            showSpinner = true
        }
    }

    // A paused warm player may already have rendered before a new surface was attached.
    LaunchedEffect(player, active, isBuffering, firstFrameRendered) {
        val p = player ?: return@LaunchedEffect
        if (active && !isBuffering && !firstFrameRendered) {
            delay(220)
            if (p.playbackState == Player.STATE_READY) firstFrameRendered = true
        }
    }

    LaunchedEffect(player, active, firstFrameRendered, isBuffering, errorMessage, retryToken) {
        val p = player ?: return@LaunchedEffect
        if (!active) return@LaunchedEffect
        if (isBuffering || errorMessage != null) {
            // Ignore short seeks and loop transitions, suspend neighbours on a real stall.
            if (isBuffering) delay(250)
            onPreloadAllowed(false)
            return@LaunchedEffect
        }
        if (!firstFrameRendered) return@LaunchedEffect
        while (p.playerError == null) {
            if (p.playbackState == Player.STATE_READY &&
                (p.totalBufferedDuration >= 1_200L || !p.isLoading)
            ) {
                onPreloadAllowed(true)
                break
            }
            delay(150)
        }
    }

    DisposableEffect(poolKey, item.fileId, active, retryToken, initialPositionMs) {
        if (!active || initialPositionMs == null) {
            onDispose { }
        } else {
            val exo = playerPool.acquire(poolKey)
            errorMessage = null
            val listener = object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    isBuffering = playbackState == Player.STATE_BUFFERING
                }

                override fun onPlayerError(error: PlaybackException) {
                    isBuffering = false
                    errorMessage = "加载失败（${error.errorCodeName}）"
                }
            }
            exo.addListener(listener)
            exo.volume = if (currentMuted || item.kind == MediaKind.ANIMATION) 0f else 1f
            exo.playbackParameters = PlaybackParameters.DEFAULT

            val existingId = exo.currentMediaItem?.localConfiguration?.uri?.lastPathSegment
            val resumePos = playerPool.peekPosition(poolKey).takeIf { it > 1_000L } ?: initialPositionMs
            if (existingId != item.fileId.toString() || exo.playbackState == Player.STATE_IDLE) {
                val uri = TdLibDataSource.buildUri(item.fileId, item.fileSizeBytes)
                exo.setMediaItem(ExoMediaItem.fromUri(uri), resumePos)
                exo.prepare()
            } else if (resumePos > 1_000L && exo.currentPosition == 0L) {
                exo.seekTo(resumePos)
            }
            isBuffering = exo.playbackState == Player.STATE_BUFFERING
            exo.playWhenReady = !isPaused
            player = exo

            onDispose {
                exo.removeListener(listener)
                if (playerPool.peek(poolKey) === exo) {
                    exo.playbackParameters = PlaybackParameters.DEFAULT
                    val lastPos = exo.currentPosition
                    if (lastPos > 0L) onSavePosition(lastPos)
                    playerPool.pauseKeepAlive(poolKey)
                }
                isFastForward = false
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
            .pointerInput(poolKey, active) {
                detectTapGestures(
                    onTap = {
                        val p = currentPlayer ?: return@detectTapGestures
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
                        currentLike()
                    },
                    onPress = { offset ->
                        val edgeWidth = size.width * 0.25f
                        val isSide = offset.x <= edgeWidth || offset.x >= size.width - edgeWidth
                        var activated2x = false
                        val speedJob = if (isSide) {
                            scope.launch {
                                delay(260)
                                currentPlayer?.playbackParameters = PlaybackParameters(2.0f)
                                isFastForward = true
                                activated2x = true
                            }
                        } else null

                        try {
                            tryAwaitRelease()
                        } finally {
                            speedJob?.cancel()
                            if (activated2x) {
                                currentPlayer?.playbackParameters = PlaybackParameters.DEFAULT
                                isFastForward = false
                            }
                        }
                    }
                )
            }
    ) {
        if (surfacePlayer != null) {
            val exo = surfacePlayer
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
                onReset = { view -> view.player = null },
                onRelease = { view -> view.player = null },
                modifier = Modifier.fillMaxSize()
            )
        }

        AnimatedVisibility(
            visible = !firstFrameRendered || surfacePlayer == null,
            enter = fadeIn(tween(0)),
            exit = fadeOut(tween(115))
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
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
                        model = File(thumbPath),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        if (showSpinner) {
            CircularProgressIndicator(
                color = Color.White.copy(alpha = 0.78f),
                strokeWidth = 2.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(28.dp)
            )
        }

        if (errorMessage != null && isActive) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(errorMessage!!, color = Color.White.copy(alpha = 0.9f), fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = { retryToken++ }) {
                    Text("重试", color = Color.White, fontSize = 13.sp)
                }
            }
        }

        AnimatedVisibility(
            visible = isPaused && isActive && isScreenVisible && errorMessage == null,
            enter = fadeIn(tween(110)) + scaleIn(tween(140), initialScale = 0.82f),
            exit = fadeOut(tween(100)) + scaleOut(tween(100), targetScale = 1.08f),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = "已暂停",
                tint = Color.White.copy(alpha = 0.72f),
                modifier = Modifier.size(72.dp)
            )
        }

        AnimatedVisibility(
            visible = isFastForward,
            enter = fadeIn(tween(100)),
            exit = fadeOut(tween(120)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 84.dp)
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

        // Interactive seek bar positioned EXACTLY on the seam between caption & bottom nav bar!
        if (isActive && isScreenVisible && player != null && item.kind == MediaKind.VIDEO) {
            SeamSeekBar(
                player = player!!,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = if (isLandscape) 10.dp else 40.dp)
            )
        }
    }
}

@Composable
private fun SeamSeekBar(
    player: ExoPlayer,
    modifier: Modifier = Modifier
) {
    var progress by remember(player) { mutableFloatStateOf(0f) }
    var bufferedProgress by remember(player) { mutableFloatStateOf(0f) }
    var durationMs by remember(player) { mutableLongStateOf(0L) }
    var dragging by remember(player) { mutableStateOf(false) }

    LaunchedEffect(player) {
        while (true) {
            if (!dragging) {
                val dur = player.duration.takeIf { it > 0L } ?: 0L
                durationMs = dur
                if (dur > 0L) {
                    progress = (player.currentPosition.toFloat() / dur).coerceIn(0f, 1f)
                    bufferedProgress = (player.bufferedPosition.toFloat() / dur).coerceIn(0f, 1f)
                } else {
                    progress = 0f
                    bufferedProgress = 0f
                }
            }
            delay(250)
        }
    }

    Box(
        modifier = modifier
    ) {
        // Floating time indicator above the divider while scrubbing
        AnimatedVisibility(
            visible = dragging && durationMs > 0L,
            enter = fadeIn(tween(80)),
            exit = fadeOut(tween(120)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(bottom = 26.dp)
        ) {
            val previewMs = (progress * durationMs).toLong()
            Text(
                text = "${formatTime(previewMs)} / ${formatTime(durationMs)}",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }

        // Generous 24dp invisible touch zone centered right over the divider seam (y = bottom - 12dp)
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(24.dp)
                .pointerInput(player) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            dragging = true
                            progress = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        },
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
                    val centerY = size.height / 2f
                    val topY = centerY - barHeight / 2f

                    // Base track
                    drawRect(
                        color = Color.White.copy(alpha = 0.16f),
                        topLeft = Offset(0f, topY),
                        size = Size(size.width, barHeight)
                    )
                    // Buffered track
                    if (bufferedProgress > 0f) {
                        drawRect(
                            color = Color.White.copy(alpha = 0.34f),
                            topLeft = Offset(0f, topY),
                            size = Size(size.width * bufferedProgress, barHeight)
                        )
                    }
                    // Active playback track
                    drawRect(
                        color = Color.White.copy(alpha = if (dragging) 0.98f else 0.85f),
                        topLeft = Offset(0f, topY),
                        size = Size(size.width * progress, barHeight)
                    )
                    // Crisp thumb dot while scrubbing
                    if (dragging) {
                        drawCircle(
                            color = Color.White,
                            radius = 5.5.dp.toPx(),
                            center = Offset(size.width * progress, centerY)
                        )
                    }
                }
        )
    }
}

private fun formatTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d", min, sec)
}
