package app.tgreel.ui.feed

import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import app.tgreel.data.model.FeedPost
import app.tgreel.data.model.MediaItem
import kotlinx.coroutines.flow.collectLatest

private data class Selection(val page: Int, val item: MediaItem, val direction: Int)

/** Keep the audio owner stable during a drag. Only a settled page can promote a warm player. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReelPager(
    vm: FeedViewModel,
    posts: List<FeedPost>,
    pager: PagerState,
    isVisible: Boolean,
    isLandscape: Boolean,
    isMuted: Boolean,
    onToggleLandscape: () -> Unit
) {
    val latestPosts by rememberUpdatedState(posts)
    var selection by remember(pager) { mutableStateOf<Selection?>(null) }
    var ready by remember(pager) { mutableStateOf<MediaItem?>(null) }

    DisposableEffect(isVisible) {
        onDispose {
            if (isVisible) {
                ready = null
                vm.preloadScheduler.cancel()
            }
        }
    }
    LaunchedEffect(pager, isVisible, posts.size) {
        if (!isVisible) return@LaunchedEffect
        snapshotFlow { pager.targetPage.takeIf { ready != null && it != pager.settledPage } }
            .collectLatest { target ->
                val candidate = target?.let { latestPosts.getOrNull(it)?.leadItem } ?: return@collectLatest
                vm.preloadScheduler.preview(candidate, vm.settings.value.cellularAutoPlayMaxMb)
            }
    }
    LaunchedEffect(selection, ready, posts.size, isVisible) {
        val selected = selection ?: return@LaunchedEffect
        if (isVisible && selected.item == ready) {
            vm.preloadScheduler.schedule(
                posts, selected.page, selected.item, selected.direction,
                vm.settings.value.cellularAutoPlayMaxMb
            )
        }
    }

    VerticalPager(
        state = pager,
        beyondViewportPageCount = 1,
        userScrollEnabled = isVisible,
        flingBehavior = PagerDefaults.flingBehavior(
            state = pager,
            snapAnimationSpec = spring(dampingRatio = 1f, stiffness = 550f),
            snapPositionalThreshold = 0.35f
        ),
        key = { posts.getOrNull(it)?.postKey ?: it },
        modifier = Modifier.fillMaxSize()
    ) { page ->
        val post = posts[page]
        PostPage(
            post = post,
            isActive = pager.settledPage == page,
            isScreenVisible = isVisible,
            isLandscape = isLandscape,
            isMuted = isMuted,
            playerPool = vm.playerPool,
            td = vm.td,
            loadInitialPosition = vm::loadInitialPosition,
            onSavePosition = vm::savePosition,
            onToggleLike = { vm.toggleLike(post) },
            onForceLike = { vm.forceLike(post) },
            onToggleSave = { vm.toggleSave(post) },
            onDislike = { vm.dislike(post) },
            onToggleMute = vm::toggleMute,
            onToggleLandscape = onToggleLandscape,
            onOpenOriginal = {
                vm.openOriginalMessage(post.chatId, post.primaryMessageId, post.albumId != 0L)
            },
            pageOffset = { (page - pager.currentPage) - pager.currentPageOffsetFraction },
            onActivate = { item ->
                val previous = selection
                val direction = when {
                    previous == null -> 1
                    previous.page == page -> previous.direction
                    page > previous.page -> 1
                    else -> -1
                }
                vm.preloadScheduler.activate(item)
                selection = Selection(page, item, direction)
                ready = item.takeUnless { it.isVideoLike }
            },
            onPreloadAllowed = { item, allowed ->
                if (selection?.item == item) {
                    ready = item.takeIf { allowed }
                    if (!allowed) vm.preloadScheduler.pausePreloads(item)
                }
            }
        )
    }
}
