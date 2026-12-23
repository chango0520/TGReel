package app.tgreel.ui.feed

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tgreel.data.model.MediaFilter
import app.tgreel.ui.theme.ReelColors

@kotlin.OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun FeedScreen(
    vm: FeedViewModel,
    isFeedVisible: Boolean,
    isLandscape: Boolean,
    onToggleLandscape: () -> Unit,
    onOpenSettings: () -> Unit = {}
) {
    val posts by vm.posts.collectAsState()
    val folders by vm.folders.collectAsState()
    val activeFolderId by vm.activeFolderId.collectAsState()
    val loading by vm.loading.collectAsState()
    val loadingMore by vm.loadingMore.collectAsState()
    val hasMore by vm.hasMore.collectAsState()
    val isMuted by vm.isMuted.collectAsState()
    val connectionLabel by vm.connectionLabel.collectAsState()
    val settings by vm.settings.collectAsState()
    val scrollToTopToken by vm.scrollToTopToken.collectAsState()

    var showFilterSheet by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelColors.Black)
    ) {
        if (posts.isEmpty()) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(Modifier.height(12.dp))
                    Text("加载群聊媒体中…", color = ReelColors.TextSecondary, fontSize = 13.sp)
                } else {
                    Text("当前筛选下暂无视频或图片", color = ReelColors.TextSecondary, fontSize = 14.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(connectionLabel, color = ReelColors.TextMuted, fontSize = 12.sp)
                    Spacer(Modifier.height(12.dp))
                    TextButton(onClick = { vm.refresh() }) {
                        Text("重新加载", color = Color.White)
                    }
                }
            }
        } else {
            val pagerState = rememberPagerState(
                initialPage = vm.currentFeedIndex.coerceIn(0, (posts.size - 1).coerceAtLeast(0)),
                pageCount = { posts.size }
            )

            LaunchedEffect(scrollToTopToken) {
                if (scrollToTopToken > 0 && posts.isNotEmpty() && pagerState.currentPage != 0) {
                    pagerState.scrollToPage(0)
                }
            }

            LaunchedEffect(pagerState.settledPage, posts.size, isFeedVisible) {
                if (posts.isNotEmpty() && isFeedVisible) {
                    vm.onPageSettled(pagerState.settledPage.coerceIn(0, posts.lastIndex), true)
                }
            }

            VerticalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                userScrollEnabled = isFeedVisible,
                key = { idx -> posts.getOrNull(idx)?.postKey ?: idx },
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val post = posts[page]
                val isSettledActive = pagerState.settledPage == page
                PostPage(
                    post = post,
                    isActive = isSettledActive,
                    isScreenVisible = isFeedVisible,
                    isLandscape = isLandscape,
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
                    onToggleLandscape = onToggleLandscape,
                    onOpenOriginal = {
                        vm.openOriginalMessage(post.chatId, post.primaryMessageId, post.albumId != 0L)
                    },
                    onFirstFrameRendered = { vm.onActiveFirstFrame(post.postKey) },
                    onReadyToPreload = { vm.onActiveReadyToPreload(post.postKey) }
                )
            }

            if (!isLandscape && pagerState.currentPage >= posts.lastIndex) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 66.dp)
                ) {
                    when {
                        loadingMore -> Text(
                            "正在加载更多…",
                            color = Color.White.copy(alpha = 0.7f),
                            fontSize = 11.sp,
                            modifier = Modifier
                                .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 3.dp)
                        )
                        hasMore -> Text(
                            "继续加载",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 11.sp,
                            modifier = Modifier
                                .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                                .clickable { vm.retryLoadMore() }
                                .padding(horizontal = 10.dp, vertical = 3.dp)
                        )
                        else -> Text(
                            "已刷完本组 · 点此重刷",
                            color = Color.White.copy(alpha = 0.8f),
                            fontSize = 11.sp,
                            modifier = Modifier
                                .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                                .clickable { vm.refresh() }
                                .padding(horizontal = 10.dp, vertical = 3.dp)
                        )
                    }
                }
            }
        }

        // Top gradient scrim + Chat Folder bar with clean separation from the filter icon
        if (!isLandscape) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(92.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Black.copy(alpha = 0.58f), Color.Transparent)
                        )
                    )
            )
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    folders.forEach { folder ->
                        val active = folder.id == activeFolderId
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clickable { vm.selectFolder(folder.id) }
                                .padding(horizontal = 2.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = folder.title,
                                color = if (active) Color.White else Color.White.copy(alpha = 0.6f),
                                fontSize = if (active) 15.sp else 14.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
                            )
                            Spacer(Modifier.height(3.dp))
                            Box(
                                modifier = Modifier
                                    .width(if (active) 16.dp else 0.dp)
                                    .height(2.dp)
                                    .background(
                                        if (active) Color.White else Color.Transparent,
                                        RoundedCornerShape(1.dp)
                                    )
                            )
                        }
                    }
                }
                val hasActiveFilter = settings.mediaFilter != MediaFilter.ALL || settings.maxDurationSec > 0
                IconButton(
                    onClick = { showFilterSheet = true },
                    modifier = Modifier
                        .size(34.dp)
                        .background(Color.Black.copy(alpha = 0.32f), CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = "筛选",
                        tint = if (hasActiveFilter) Color(0xFF4DA8FF) else Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }

    if (showFilterSheet) {
        ModalBottomSheet(
            onDismissRequest = { showFilterSheet = false },
            containerColor = ReelColors.Surface,
            contentColor = Color.White
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text("内容筛选", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Color.White)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MediaFilter.entries.forEach { filter ->
                        val selected = settings.mediaFilter == filter
                        ChipButton(
                            label = filter.label,
                            selected = selected,
                            onClick = { vm.setMediaFilter(filter) }
                        )
                    }
                }

                Text("最大视频时长", color = ReelColors.TextSecondary, fontSize = 12.sp)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        0 to "不限",
                        60 to "≤1分钟",
                        180 to "≤3分钟",
                        300 to "≤5分钟",
                        600 to "≤10分钟"
                    ).forEach { (sec, label) ->
                        ChipButton(
                            label = label,
                            selected = settings.maxDurationSec == sec,
                            onClick = { vm.setMaxDurationSec(sec) }
                        )
                    }
                }

                TextButton(
                    onClick = {
                        showFilterSheet = false
                        onOpenSettings()
                    },
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("管理订阅频道 / 屏蔽词 →", color = Color.White, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun ChipButton(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        color = if (selected) Color.Black else Color.White,
        fontSize = 13.sp,
        modifier = Modifier
            .background(
                if (selected) Color.White else ReelColors.SurfaceRaised,
                RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}
