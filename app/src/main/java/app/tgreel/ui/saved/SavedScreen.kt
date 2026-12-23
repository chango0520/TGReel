package app.tgreel.ui.saved

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tgreel.data.db.SavedItemEntity
import app.tgreel.data.model.FeedPost
import app.tgreel.ui.feed.FeedViewModel
import app.tgreel.ui.feed.PostPage
import app.tgreel.ui.theme.ReelColors
import coil.compose.AsyncImage
import java.io.File

private enum class SavedTab(val label: String) {
    MEDIA("媒体"),
    LINKS("链接书签")
}

@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
fun SavedScreen(vm: FeedViewModel) {
    val savedPosts by vm.savedPosts.collectAsState()
    val savedLoading by vm.savedLoading.collectAsState()
    val savedItems by vm.savedItems.collectAsState()
    val isMuted by vm.isMuted.collectAsState()

    val linkItems = remember(savedItems) { savedItems.filter { !it.savedLink.isNullOrBlank() } }
    var activeTab by remember { mutableStateOf(SavedTab.MEDIA) }
    var viewerStartIndex by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(Unit) {
        if (savedPosts.isEmpty()) {
            vm.refreshSavedMessages()
        }
    }

    // Full-screen swipeable viewer for all saved videos & photos straight from Telegram Saved Messages
    val startIdx = viewerStartIndex
    if (startIdx != null && savedPosts.isNotEmpty()) {
        val pagerState = rememberPagerState(
            initialPage = startIdx.coerceIn(0, savedPosts.lastIndex),
            pageCount = { savedPosts.size }
        )
        var innerZoomed by remember { mutableStateOf(false) }

        Box(modifier = Modifier.fillMaxSize().background(ReelColors.Black)) {
            VerticalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                userScrollEnabled = !innerZoomed,
                key = { idx -> savedPosts.getOrNull(idx)?.postKey ?: idx },
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val post = savedPosts[page]
                PostPage(
                    post = post,
                    isActive = pagerState.currentPage == page,
                    isLandscape = false,
                    isMuted = isMuted,
                    playerPool = vm.playerPool,
                    td = vm.td,
                    loadInitialPosition = { vm.loadInitialPosition(it) },
                    onSavePosition = { item, pos -> vm.savePosition(item, pos) },
                    onToggleLike = { vm.toggleLike(post) },
                    onForceLike = { vm.forceLike(post) },
                    onToggleSave = { vm.toggleSave(post) },
                    onDislike = { vm.dislike(post) },
                    onToggleMute = { vm.toggleMute() },
                    onToggleLandscape = {},
                    onOpenOriginal = {
                        vm.openOriginalMessage(post.chatId, post.primaryMessageId, post.albumId != 0L)
                    },
                    onZoomChanged = { zoomed ->
                        if (pagerState.currentPage == page) innerZoomed = zoomed
                    }
                )
            }
            IconButton(
                onClick = {
                    vm.playerPool.pauseAll()
                    viewerStartIndex = null
                },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(12.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "返回",
                    tint = Color.White
                )
            }
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelColors.Black)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "收藏夹",
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold
            )
            IconButton(onClick = { vm.refreshSavedMessages() }) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = "刷新",
                    tint = Color.White.copy(alpha = 0.8f)
                )
            }
        }

        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            SavedTab.entries.forEach { tab ->
                val selected = activeTab == tab
                val label = if (tab == SavedTab.LINKS && linkItems.isNotEmpty()) {
                    "${tab.label} (${linkItems.size})"
                } else {
                    tab.label
                }
                Text(
                    text = label,
                    color = if (selected) Color.White else ReelColors.TextMuted,
                    fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier
                        .clickable { activeTab = tab }
                        .padding(vertical = 4.dp)
                )
            }
        }

        when (activeTab) {
            SavedTab.MEDIA -> {
                if (savedPosts.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (savedLoading) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(
                                    color = Color.White,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(26.dp)
                                )
                                Spacer(Modifier.height(10.dp))
                                Text("正在同步 Telegram「我的收藏夹」…", color = ReelColors.TextSecondary, fontSize = 13.sp)
                            }
                        } else {
                            Text("Telegram「我的收藏夹」中暂无视频或图片", color = ReelColors.TextSecondary, fontSize = 14.sp)
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        contentPadding = PaddingValues(start = 2.dp, end = 2.dp, bottom = 84.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        itemsIndexed(savedPosts, key = { _, p -> p.postKey }) { index, post ->
                            if (index >= savedPosts.lastIndex - 6) {
                                LaunchedEffect(savedPosts.size) { vm.loadMoreSavedMessages() }
                            }
                            SavedMediaCell(
                                post = post,
                                vm = vm,
                                onClick = { viewerStartIndex = index }
                            )
                        }
                    }
                }
            }

            SavedTab.LINKS -> {
                if (linkItems.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("暂无禁止转发内容的链接书签", color = ReelColors.TextSecondary, fontSize = 14.sp)
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(1),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(linkItems, key = { it.postKey }) { item ->
                            SavedLinkRow(
                                item = item,
                                onOpen = { vm.openUrl(item.savedLink!!) },
                                onRemove = { vm.removeSaved(item) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedMediaCell(
    post: FeedPost,
    vm: FeedViewModel,
    onClick: () -> Unit
) {
    val lead = post.leadItem
    var thumbPath by remember(lead.thumbFileId) {
        mutableStateOf(lead.localPath?.takeIf { lead.isDownloaded })
    }

    LaunchedEffect(lead.thumbFileId) {
        val tid = lead.thumbFileId ?: return@LaunchedEffect
        if (thumbPath == null && tid > 0) {
            thumbPath = vm.td.awaitThumbnailFile(tid)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(0.75f)
            .background(ReelColors.Surface)
            .clickable(onClick = onClick)
    ) {
        if (!thumbPath.isNullOrBlank()) {
            AsyncImage(
                model = File(thumbPath!!),
                contentDescription = post.caption,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        if (lead.isVideoLike) {
            Icon(
                imageVector = Icons.Outlined.PlayCircleOutline,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.85f),
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(28.dp)
            )
        }
        if (post.items.size > 1) {
            Text(
                text = "${post.items.size}",
                color = Color.White,
                fontSize = 10.sp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            )
        }
    }
}

@Composable
private fun SavedLinkRow(
    item: SavedItemEntity,
    onOpen: () -> Unit,
    onRemove: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(ReelColors.Surface)
            .clickable(onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Outlined.Link,
            contentDescription = null,
            tint = ReelColors.SaveGold,
            modifier = Modifier.size(20.dp)
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp)
        ) {
            Text(
                text = item.chatTitle,
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (item.caption.isNotBlank()) {
                Text(
                    text = item.caption,
                    color = ReelColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        IconButton(onClick = onRemove) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = "移除",
                tint = ReelColors.TextMuted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
