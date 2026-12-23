package app.tgreel.ui.feed

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tgreel.data.model.FeedPost
import app.tgreel.data.model.MediaItem
import app.tgreel.data.td.TdRepository
import app.tgreel.playback.PlayerPool
import app.tgreel.ui.theme.ReelColors
import kotlin.math.abs

/**
 * Single full-screen post page.
 * Album count badge sits cleanly below the top bar so it never collides with the filter icon.
 */
@kotlin.OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun PostPage(
    post: FeedPost,
    isActive: Boolean,
    isScreenVisible: Boolean,
    isLandscape: Boolean,
    isMuted: Boolean,
    playerPool: PlayerPool,
    td: TdRepository,
    loadInitialPosition: suspend (MediaItem) -> Long,
    onSavePosition: (MediaItem, Long) -> Unit,
    onToggleLike: () -> Unit,
    onForceLike: () -> Unit,
    onToggleSave: () -> Unit,
    onDislike: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleLandscape: () -> Unit,
    onOpenOriginal: () -> Unit,
    pageOffset: () -> Float,
    onActivate: (MediaItem) -> Unit,
    onPreloadAllowed: (MediaItem, Boolean) -> Unit
) {
    val albumPagerState = rememberPagerState(pageCount = { post.items.size })
    var captionExpanded by remember(post.postKey) { mutableStateOf(false) }
    var showMoreSheet by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelColors.Black)
    ) {
        if (post.items.size == 1) {
            val item = post.items.first()
            MediaSlideContent(
                item = item,
                isActive = isActive,
                isScreenVisible = isScreenVisible,
                isLandscape = isLandscape,
                isMuted = isMuted,
                playerPool = playerPool,
                td = td,
                loadInitialPosition = loadInitialPosition,
                onSavePosition = onSavePosition,
                onDoubleTapLike = onForceLike,
                onActivate = onActivate,
                onPreloadAllowed = onPreloadAllowed
            )
        } else {
            HorizontalPager(
                state = albumPagerState,
                modifier = Modifier.fillMaxSize()
            ) { pageIndex ->
                val item = post.items[pageIndex]
                MediaSlideContent(
                    item = item,
                    isActive = isActive && albumPagerState.settledPage == pageIndex,
                    isScreenVisible = isScreenVisible,
                    isLandscape = isLandscape,
                    isMuted = isMuted,
                    playerPool = playerPool,
                    td = td,
                    loadInitialPosition = loadInitialPosition,
                    onSavePosition = onSavePosition,
                    onDoubleTapLike = onForceLike,
                    onActivate = onActivate,
                    onPreloadAllowed = onPreloadAllowed
                )
            }

            // Positioned cleanly below the top folder bar (zero overlap with filter icon!)
            Text(
                text = "${albumPagerState.currentPage + 1}/${post.items.size}",
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = if (isLandscape) 16.dp else 54.dp, end = 14.dp)
                    .background(Color.Black.copy(alpha = 0.52f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }

        if (!isLandscape) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(170.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f))
                        )
                    )
            )
        }

        if (!isLandscape) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .navigationBarsPadding()
                    .padding(start = 16.dp, end = 78.dp, bottom = 68.dp)
                    .widthIn(max = 360.dp)
                    .graphicsLayer {
                        val distance = pageOffset().coerceIn(-1f, 1f)
                        translationY = -distance * 22.dp.toPx()
                        alpha = 1f - abs(distance) * 0.7f
                    }
                    .animateContentSize(tween(170))
                    .clickable(enabled = post.caption.isNotBlank()) { captionExpanded = !captionExpanded }
            ) {
                Text(
                    text = post.chatTitle,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = overlayTextStyle
                )
                if (post.caption.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = post.caption,
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        maxLines = if (captionExpanded) 8 else 2,
                        overflow = TextOverflow.Ellipsis,
                        style = overlayTextStyle
                    )
                }
            }
        }

        if (!isLandscape) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 10.dp, bottom = 68.dp)
                    .graphicsLayer {
                        val distance = abs(pageOffset()).coerceIn(0f, 1f)
                        alpha = 1f - distance * 0.65f
                        translationX = distance * 12.dp.toPx()
                    },
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                RailButton(
                    icon = if (post.isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                    label = "喜欢",
                    tint = if (post.isLiked) ReelColors.LikeRed else Color.White,
                    onClick = onToggleLike
                )
                RailButton(
                    icon = if (post.isSaved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                    label = if (post.canBeSaved) "收藏" else "存链",
                    tint = if (post.isSaved) ReelColors.SaveGold else Color.White,
                    onClick = onToggleSave
                )
                RailButton(
                    icon = Icons.Outlined.ThumbDown,
                    label = "不看",
                    tint = Color.White.copy(alpha = 0.88f),
                    onClick = onDislike
                )
                RailButton(
                    icon = Icons.Outlined.ScreenRotation,
                    label = "横屏",
                    tint = Color.White.copy(alpha = 0.88f),
                    onClick = onToggleLandscape
                )
                RailButton(
                    icon = Icons.Outlined.MoreHoriz,
                    label = "更多",
                    tint = Color.White.copy(alpha = 0.88f),
                    onClick = { showMoreSheet = true }
                )
            }
        } else {
            IconButton(
                onClick = onToggleLandscape,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
                    .background(Color.Black.copy(alpha = 0.4f), RoundedCornerShape(20.dp))
            ) {
                Icon(
                    imageVector = Icons.Outlined.ScreenRotation,
                    contentDescription = "退出横屏",
                    tint = Color.White
                )
            }
        }
    }

    if (showMoreSheet) {
        ModalBottomSheet(
            onDismissRequest = { showMoreSheet = false },
            containerColor = ReelColors.Surface,
            contentColor = Color.White
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 28.dp)
            ) {
                SheetRow(
                    icon = if (isMuted) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp,
                    label = if (isMuted) "当前静音 · 点击开启声音" else "声音已开 · 点击静音",
                    onClick = {
                        onToggleMute()
                        showMoreSheet = false
                    }
                )
                SheetRow(
                    icon = Icons.AutoMirrored.Outlined.OpenInNew,
                    label = "在 Telegram 中查看原消息",
                    onClick = {
                        showMoreSheet = false
                        onOpenOriginal()
                    }
                )
            }
        }
    }
}

@Composable
private fun MediaSlideContent(
    item: MediaItem,
    isActive: Boolean,
    isScreenVisible: Boolean,
    isLandscape: Boolean,
    isMuted: Boolean,
    playerPool: PlayerPool,
    td: TdRepository,
    loadInitialPosition: suspend (MediaItem) -> Long,
    onSavePosition: (MediaItem, Long) -> Unit,
    onDoubleTapLike: () -> Unit,
    onActivate: (MediaItem) -> Unit,
    onPreloadAllowed: (MediaItem, Boolean) -> Unit
) {
    DisposableEffect(item, isActive, isScreenVisible) {
        if (isActive && isScreenVisible) onActivate(item)
        onDispose { }
    }
    if (item.isVideoLike) {
        var initialPos by remember(item.messageKey) {
            mutableStateOf<Long?>(if (item.durationSec < 15) 0L else null)
        }
        LaunchedEffect(item.messageKey) {
            if (initialPos == null) initialPos = loadInitialPosition(item)
        }
        VideoSurface(
            item = item,
            isActive = isActive,
            isScreenVisible = isScreenVisible,
            isLandscape = isLandscape,
            isMuted = isMuted,
            playerPool = playerPool,
            td = td,
            initialPositionMs = initialPos,
            onSavePosition = { pos -> onSavePosition(item, pos) },
            onDoubleTapLike = onDoubleTapLike,
            onPreloadAllowed = { onPreloadAllowed(item, it) }
        )
    } else {
        PhotoSlide(
            item = item,
            isActive = isActive && isScreenVisible,
            td = td,
            onDoubleTapLike = onDoubleTapLike
        )
    }
}

@Composable
private fun RailButton(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 0.86f else 1f, tween(if (pressed) 65 else 135), label = "railPress"
    )
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(25.dp)
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.85f),
            fontSize = 10.sp,
            style = overlayTextStyle
        )
    }
}

@Composable
private fun SheetRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 16.dp)
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
        Spacer(Modifier.size(16.dp))
        Text(text = label, color = Color.White, fontSize = 15.sp)
    }
}

private val overlayTextStyle = TextStyle(
    shadow = Shadow(
        color = Color.Black.copy(alpha = 0.7f),
        offset = Offset(0f, 1.5f),
        blurRadius = 4f
    )
)
