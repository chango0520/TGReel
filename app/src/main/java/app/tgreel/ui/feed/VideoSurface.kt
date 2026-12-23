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

/**
 * Low-power, OSS-best-practice SurfaceView video player:
 *  - 3-stage instant visual loading: minithumbnail -> cached thumbFileId -> smooth fade to SurfaceView.
 *  - Settle-aware: only binds & plays when [isActive] (pager settled on this page).
 *  - Tab-switch keep-alive: when [isScreenVisible] flips false, pauses without stop/clearMediaItems
 *    and detaches SurfaceView so zero punch-hole leak occurs and returning resumes instantly!
 *  - Clean surface detach (`view.player = null`) in `onRelease` prevents Media3 stuck-frame bug (#1433).
 *  - Gesture detector keyed on `poolKey` (never torn down mid-press when player initializes).
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoSurface(
    item: MediaItem,
    isActive: Boolean,
    isScreenVisible: Boolean,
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

    // Warm crisp medium thumbnail immediately (also works for preloaded adjacent pages)
    LaunchedEffect(item.thumbFileId) {
        val tid = item.thumbFileId ?: return@LaunchedEffect
        if (tid > 0 && thumbPath == null) {
            thumbPath = td.awaitThumbnailFile(tid)
        }
    }

    // Delay buffering spinner 450ms so instant prewarmed switches never flash a spinner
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

    // Acquire/play strictly when active & visible; keep-alive pause on tab switch!
    DisposableEffect(poolKey, isActive, isScreenVisible, retryToken) {
        if (!isActive) {
            onDispose { }
        } else if (!isScreenVisible) {
            // Switching tabs (刷刷 -> 收藏/设置): pause without clearing buffers so return is instant!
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
                    if (playbackState == Player.STATE_READY && !firstFrameRendered) {
                        // Safety fallback if surface was already displaying last frame on resume
                        firstFrameRendered = true
                        onFirstFrameRendered()
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    isBuffering = false
                    errorMessage = "加载失败（${error.errorCodeName}）"
                }
            }
            exo.addListener(listener)
            exo.volume = if (currentMuted || item.kind == MediaKind.ANIMATION) 0f else 1f
            exo.playbackParameters = PlaybackParameters(1.0f)

            val needsPrepare = retryToken > 0 || exo.currentMediaItem?.localConfiguration?.uri != uri
            firstFrameRendered = false
            if (needsPrepare) {
                isBuffering = true
                exo.setMediaItem(ExoMediaItem.fromUri(uri))
                val resumePos = playerPool.peekPosition(poolKey).takeIf { it > 1_000L } ?: initialPositionMs
                if (resumePos > 1_000L) {
                    exo.seekTo(resumePos)
                }
                exo.prepare()
            } else {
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
                // Only full-release if the user scrolled away; if just hidden for tab switch, pauseKeepAlive!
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
        // Hardware-overlay SurfaceView mounted strictly while active & visible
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
                    // Explicitly clear Surface association to prevent stuck frames when reusing pool slots
                    view.player = null
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // Smooth cover fade-out once first decoded frame lands (zero black flash)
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

        // Subtle delayed buffering spinner
        if (showSpinner) {
            CircularProgressIndicator(
                color = Color.White.copy(alpha = 0.78f),
                strokeWidth = 2.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(28.dp)
            )
        }

        // Honest inline retry on decoder/stream failure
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

        // Paused glyph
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
        if (isActive && isScreenVisible && player != null && item.kind == MediaKind.VIDEO) {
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
