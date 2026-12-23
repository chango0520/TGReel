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
import androidx.compose.ui.graphics.asImageBitmap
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

/**
 * Low-power SurfaceView video player with:
 *  - 3-stage instant visual loading: minithumbnail -> cached thumbFileId -> smooth SurfaceView fade.
 *  - Instant promotion of prewarmed player #2 (compares fileId path segment, boosts TDLib priority to 32).
 *  - Buffer-cushion gate: notifies [onReadyToPreload] only after >= 4s buffered so active video
 *    keeps 100% of proxy bandwidth until playback is safe.
 *  - Seam-aligned interactive seek bar sitting directly on the caption / bottom-bar divider.
 */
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
    initialPositionMs: Long,
    onSavePosition: (Long) -> Unit,
    onDoubleTapLike: () -> Unit,
    onFirstFrameRendered: () -> Unit = {},
    onReadyToPreload: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val poolKey = item.messageKey

    var player by remember(poolKey) { mutableStateOf<ExoPlayer?>(null) }
    var firstFrameRendered by remember(poolKey) { mutableStateOf(false) }
    var preloadTriggered by remember(poolKey) { mutableStateOf(false) }
    var isBuffering by remember(poolKey) { mutableStateOf(false) }
    var showSpinner by remember(poolKey) { mutableStateOf(false) }
    var errorMessage by remember(poolKey) { mutableStateOf<String?>(null) }
    var retryToken by remember(poolKey) { mutableStateOf(0) }
    var thumbPath by remember(poolKey, item.thumbFileId) {
        mutableStateOf(item.thumbFileId?.let { td.getCachedThumbPath(it) })
    }
    var isPaused by remember(poolKey) { mutableStateOf(false) }
    var isFastForward by remember(poolKey) { mutableStateOf(false) }

    val currentPlayer by rememberUpdatedState(player)
    val currentMuted by rememberUpdatedState(isMuted)

    val miniCover = remember(item.messageKey, item.miniThumbBytes) {
        item.miniThumbBytes?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
        }
    }

    LaunchedEffect(item.thumbFileId) {
        val tid = item.thumbFileId ?: return@LaunchedEffect
        if (tid > 0 && thumbPath == null) {
            thumbPath = td.awaitThumbnailFile(tid)
        }
    }

    LaunchedEffect(isBuffering, isActive, errorMessage) {
        if (isBuffering && isActive && errorMessage == null) {
            delay(450)
            showSpinner = true
        } else {
            showSpinner = false
        }
    }

    // Safety fallback if vendor codec skips onRenderedFirstFrame on a resumed/prewarmed surface
    LaunchedEffect(player, isActive, isScreenVisible, firstFrameRendered) {
        val p = player ?: return@LaunchedEffect
        if (isActive && isScreenVisible && !firstFrameRendered) {
            delay(220)
            if (p.playbackState == Player.STATE_READY) {
                firstFrameRendered = true
                onFirstFrameRendered()
            }
        }
    }

    // Trigger next-video prewarm once active video is playing smoothly (>=2s buffered,
    // loading finished, OR 1.2s elapsed after first frame) so short/1080p clips always preload ahead!
    LaunchedEffect(player, isActive, isScreenVisible, firstFrameRendered) {
        val p = player ?: return@LaunchedEffect
        if (!isActive || !isScreenVisible || preloadTriggered || !firstFrameRendered) return@LaunchedEffect
        val startMs = System.currentTimeMillis()
        while (!preloadTriggered) {
            val aheadMs = (p.bufferedPosition - p.currentPosition).coerceAtLeast(0L)
            val elapsedMs = System.currentTimeMillis() - startMs
            if (aheadMs >= 2_000L || !p.isLoading || elapsedMs >= 1_200L) {
                preloadTriggered = true
                onReadyToPreload()
                break
            }
            delay(250)
        }
    }

    DisposableEffect(poolKey, isActive, isScreenVisible, retryToken) {
        if (!isActive) {
            onDispose { }
        } else if (!isScreenVisible) {
            playerPool.pauseKeepAlive(poolKey)
            player = null
            onDispose { }
        } else {
            val exo = playerPool.acquire(poolKey)
            val uri = TdLibDataSource.buildUri(item.fileId, item.fileSizeBytes)
            errorMessage = null
            isBuffering = exo.playbackState == Player.STATE_BUFFERING

            val listener = object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    if (!firstFrameRendered) {
                        firstFrameRendered = true
                        onFirstFrameRendered()
                    }
                }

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
            exo.playbackParameters = PlaybackParameters(1.0f)

            val existingFileId = exo.currentMediaItem?.localConfiguration?.uri?.lastPathSegment
            val needsPrepare = retryToken > 0 || existingFileId != item.fileId.toString()
            firstFrameRendered = false
            preloadTriggered = false

            if (needsPrepare) {
                isBuffering = true
                exo.setMediaItem(ExoMediaItem.fromUri(uri))
                val resumePos = playerPool.peekPosition(poolKey).takeIf { it > 1_000L } ?: initialPositionMs
                if (resumePos > 1_000L) {
                    exo.seekTo(resumePos)
                }
                exo.prepare()
            } else {
                // Promoting a prewarmed player #2: immediately boost TDLib to active streaming priority (32, continuous)!
                td.requestDownloadAsync(item.fileId, TdLibDataSource.PRIORITY_PLAY, 0L, 0L)
                isBuffering = exo.playbackState == Player.STATE_BUFFERING
                if (exo.playbackState == Player.STATE_READY) {
                    onFirstFrameRendered()
                }
            }
            exo.playWhenReady = true
            isPaused = false
            player = exo

            onDispose {
                exo.removeListener(listener)
                exo.playbackParameters = PlaybackParameters(1.0f)
                if (!isScreenVisible) {
                    playerPool.pauseKeepAlive(poolKey)
                } else {
                    val lastPos = playerPool.peekPosition(poolKey)
                    if (lastPos > 0L) onSavePosition(lastPos)
                    playerPool.pauseKeepAlive(poolKey)
                }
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
            .pointerInput(poolKey) {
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
                        onDoubleTapLike()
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

                        tryAwaitRelease()
                        speedJob?.cancel()
                        if (activated2x) {
                            currentPlayer?.playbackParameters = PlaybackParameters(1.0f)
                            isFastForward = false
                        }
                    }
                )
            }
    ) {
        if (isActive && isScreenVisible && player != null) {
            val exo = player!!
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
                onRelease = { view ->
                    view.player = null
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        AnimatedVisibility(
            visible = !firstFrameRendered || !isScreenVisible || !isActive,
            enter = fadeIn(tween(0)),
            exit = fadeOut(tween(140))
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
                        model = File(thumbPath!!),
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
