package app.tgreel.ui.feed

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tgreel.data.model.FeedPost
import app.tgreel.data.td.TdRepository
import app.tgreel.playback.PlayerPool
import app.tgreel.ui.theme.ReelColors

/**
 * Single full-screen post page.
 * Handles both single media and TG albums (mediaAlbumId) via an inner HorizontalPager.
 * Ultra-minimal chrome: bottom-left title/caption + right-side 5-icon rail.
 */
@kotlin.OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun PostPage(
    post: FeedPost,
    isActive: Boolean,
    isLandscape: Boolean,
    isMuted: Boolean,
    playerPool: PlayerPool,
    td: TdRepository,
    loadInitialPosition: suspend (app.tgreel.data.model.MediaItem) -> Long,
    onSavePosition: (app.tgreel.data.model.MediaItem, Long) -> Unit,
    onToggleLike: () -> Unit,
    onForceLike: () -> Unit,
    onToggleSave: () -> Unit,
    onDislike: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleLandscape: () -> Unit,
    onOpenOriginal: () -> Unit,
    onZoomChanged: (Boolean) -> Unit
) {
    val albumPagerState = rememberPagerState(pageCount = { post.items.size })
    var innerZoomed by remember(post.postKey) { mutableStateOf(false) }
    var captionExpanded by remember(post.postKey) { mutableStateOf(false) }
    var showMoreSheet by remember { mutableStateOf(false) }

    LaunchedEffect(innerZoomed) {
        onZoomChanged(innerZoomed)
    }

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
                isMuted = isMuted,
                playerPool = playerPool,
                td = td,
                loadInitialPosition = loadInitialPosition,
                onSavePosition = onSavePosition,
                onDoubleTapLike = onForceLike,
                onZoomChanged = { innerZoomed = it }
            )
        } else {
            HorizontalPager(
                state = albumPagerState,
                userScrollEnabled = !innerZoomed,
                modifier = Modifier.fillMaxSize()
            ) { pageIndex ->
                val item = post.items[pageIndex]
                MediaSlideContent(
                    item = item,
                    isActive = isActive && albumPagerState.currentPage == pageIndex,
                    isMuted = isMuted,
                    playerPool = playerPool,
                    td = td,
                    loadInitialPosition = loadInitialPosition,
                    onSavePosition = onSavePosition,
                    onDoubleTapLike = onForceLike,
                    onZoomChanged = { innerZoomed = it }
                )
            }

            // Minimal album index pill (e.g. 2/6)
            Text(
                text = "${albumPagerState.currentPage + 1}/${post.items.size}",
                color = Color.White,
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = if (isLandscape) 16.dp else 56.dp, end = 16.dp)
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }

        // Subtle bottom scrim only for text readability (no blur!)
        if (!isLandscape) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(140.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f))
                        )
                    )
            )
        }

        // Bottom-left group title + caption
        if (!isLandscape) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .navigationBarsPadding()
                    .padding(start = 16.dp, end = 84.dp, bottom = 74.dp)
                    .widthIn(max = 360.dp)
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

        // Minimal right-side action rail (5 icons only)
        if (!isLandscape) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 10.dp, bottom = 76.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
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
                    label = "收藏",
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
            // In landscape mode, show only a discreet exit-landscape button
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
    item: app.tgreel.data.model.MediaItem,
    isActive: Boolean,
    isMuted: Boolean,
    playerPool: PlayerPool,
    td: TdRepository,
    loadInitialPosition: suspend (app.tgreel.data.model.MediaItem) -> Long,
    onSavePosition: (app.tgreel.data.model.MediaItem, Long) -> Unit,
    onDoubleTapLike: () -> Unit,
    onZoomChanged: (Boolean) -> Unit
) {
    if (item.isVideoLike) {
        var initialPos by remember(item.messageKey) { mutableLongStateOf(0L) }
        LaunchedEffect(item.messageKey, isActive) {
            if (isActive) {
                initialPos = loadInitialPosition(item)
            }
        }
        VideoSurface(
            item = item,
            isActive = isActive,
            isMuted = isMuted,
            playerPool = playerPool,
            initialPositionMs = initialPos,
            onSavePosition = { pos -> onSavePosition(item, pos) },
            onDoubleTapLike = onDoubleTapLike
        )
    } else {
        PhotoSlide(
            item = item,
            td = td,
            onZoomChanged = onZoomChanged,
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
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(28.dp)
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
