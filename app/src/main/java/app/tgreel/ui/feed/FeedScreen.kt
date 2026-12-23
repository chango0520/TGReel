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
import androidx.compose.material3.CircularProgressIndicator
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
import app.tgreel.ui.theme.ReelColors

@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
fun FeedScreen(
    vm: FeedViewModel,
    isFeedVisible: Boolean,
    isLandscape: Boolean,
    onToggleLandscape: () -> Unit
) {
    val posts by vm.posts.collectAsState()
    val folders by vm.folders.collectAsState()
    val activeFolderId by vm.activeFolderId.collectAsState()
    val loading by vm.loading.collectAsState()
    val isMuted by vm.isMuted.collectAsState()
    val connectionLabel by vm.connectionLabel.collectAsState()

    var isInnerZoomed by remember { mutableStateOf(false) }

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
                    Text("当前分组暂无视频或图片", color = ReelColors.TextSecondary, fontSize = 14.sp)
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
                    onZoomChanged = { zoomed ->
                        if (pagerState.currentPage == page) {
                            isInnerZoomed = zoomed
                        }
                    }
                )
            }
        }

        // Ultra-minimal top Chat Folder tabs (hidden in landscape fullscreen)
        if (!isLandscape) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally),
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
                            .padding(vertical = 2.dp)
                    )
                }
            }
        }
    }
}
