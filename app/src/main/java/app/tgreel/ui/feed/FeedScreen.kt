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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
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
    val isMuted by vm.isMuted.collectAsState()
    val connectionLabel by vm.connectionLabel.collectAsState()
    val settings by vm.settings.collectAsState()

    var isInnerZoomed by remember { mutableStateOf(false) }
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
            val pagerState = rememberPagerState(pageCount = { posts.size })

            LaunchedEffect(pagerState.currentPage, posts.size) {
                if (posts.isNotEmpty()) {
                    vm.loadMoreIfNeeded(pagerState.currentPage.coerceIn(0, posts.lastIndex))
                }
            }

            VerticalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                userScrollEnabled = !isInnerZoomed,
                key = { idx -> posts.getOrNull(idx)?.postKey ?: idx },
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val post = posts[page]
                val active = isFeedVisible && pagerState.currentPage == page
                PostPage(
                    post = post,
                    isActive = active,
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
                    onZoomChanged = { zoomed ->
                        if (pagerState.currentPage == page) {
                            isInnerZoomed = zoomed
                        }
                    }
                )
            }
        }

        // Ultra-minimal top Chat Folder tabs + subtle filter button (hidden in landscape fullscreen)
        if (!isLandscape) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    folders.forEach { folder ->
                        val active = folder.id == activeFolderId
                        Text(
                            text = folder.title,
                            color = if (active) Color.White else Color.White.copy(alpha = 0.55f),
                            fontSize = if (active) 16.sp else 15.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier
                                .clickable { vm.selectFolder(folder.id) }
                                .padding(horizontal = 4.dp, vertical = 6.dp)
                        )
                    }
                }
                IconButton(onClick = { showFilterSheet = true }) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = "筛选",
                        tint = Color.White.copy(
                            alpha = if (settings.mediaFilter != MediaFilter.ALL || settings.maxDurationSec > 0) 1f else 0.7f
                        ),
                        modifier = Modifier.size(22.dp)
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
