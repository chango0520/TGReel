package app.tgreel

import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.tgreel.data.model.AuthUiState
import app.tgreel.ui.auth.AuthScreen
import app.tgreel.ui.feed.FeedEvent
import app.tgreel.ui.feed.FeedScreen
import app.tgreel.ui.feed.FeedViewModel
import app.tgreel.ui.saved.SavedScreen
import app.tgreel.ui.settings.SettingsScreen
import app.tgreel.ui.theme.ReelColors
import app.tgreel.ui.theme.TGReelTheme

private enum class AppTab(val label: String) {
    FEED("刷刷"),
    SAVED("收藏"),
    SETTINGS("设置")
}

class MainActivity : ComponentActivity() {

    private val vm: FeedViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            TGReelTheme {
                val authState by vm.authState.collectAsState()
                val lifecycleState by lifecycle.currentStateFlow.collectAsState()
                val resumed = lifecycleState == Lifecycle.State.RESUMED
                var currentTab by remember { mutableStateOf(AppTab.FEED) }
                var isLandscape by remember { mutableStateOf(false) }
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(isLandscape) {
                    applyLandscapeMode(isLandscape)
                }

                LaunchedEffect(Unit) {
                    vm.events.collect { event ->
                        when (event) {
                            is FeedEvent.Toast -> {
                                snackbarHostState.showSnackbar(
                                    message = event.message,
                                    duration = SnackbarDuration.Short
                                )
                            }
                            is FeedEvent.DislikedWithUndo -> {
                                val res = snackbarHostState.showSnackbar(
                                    message = "已屏蔽此内容",
                                    actionLabel = "撤销",
                                    duration = SnackbarDuration.Short
                                )
                                if (res == SnackbarResult.ActionPerformed) {
                                    vm.undoDislike(event.post)
                                }
                            }
                        }
                    }
                }

                if (authState !is AuthUiState.Ready) {
                    val isSubmitting by vm.authSubmitting.collectAsState()
                    val connectionLabel by vm.connectionLabel.collectAsState()
                    val proxyHint by vm.proxyHint.collectAsState()
                    val settings by vm.settings.collectAsState()
                    AuthScreen(
                        state = authState,
                        isSubmitting = isSubmitting,
                        connectionLabel = connectionLabel,
                        proxyHint = proxyHint,
                        currentProxy = settings.proxy,
                        onSaveApi = vm::saveApiCredentials,
                        onSubmitPhone = vm::submitPhone,
                        onSubmitCode = vm::submitCode,
                        onResendCode = vm::resendCode,
                        onSubmitPassword = vm::submitPassword,
                        onApplyProxy = vm::saveProxy,
                        onProbeProxy = vm::probeLocalProxy
                    )
                } else {
                    Scaffold(
                        containerColor = ReelColors.Black,
                        snackbarHost = { SnackbarHost(snackbarHostState) }
                    ) { _ ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(ReelColors.Black)
                        ) {
                            // Keep FeedScreen permanently mounted underneath so switching tabs
                            // NEVER refreshes video or loses scroll position!
                            FeedScreen(
                                vm = vm,
                                isFeedVisible = resumed && currentTab == AppTab.FEED,
                                isLandscape = isLandscape && currentTab == AppTab.FEED,
                                onToggleLandscape = { isLandscape = !isLandscape },
                                onOpenSettings = {
                                    vm.playerPool.pauseAll()
                                    currentTab = AppTab.SETTINGS
                                }
                            )

                            // Smooth horizontal slide + fade overlay for Saved / Settings
                            AnimatedVisibility(
                                visible = currentTab != AppTab.FEED,
                                enter = slideInHorizontally(
                                    animationSpec = tween(220, easing = FastOutSlowInEasing),
                                    initialOffsetX = { (it * 0.14f).toInt() }
                                ) + fadeIn(tween(180)),
                                exit = slideOutHorizontally(
                                    animationSpec = tween(180, easing = FastOutSlowInEasing),
                                    targetOffsetX = { (it * 0.14f).toInt() }
                                ) + fadeOut(tween(150))
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(ReelColors.Black)
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                            onClick = {}
                                        )
                                ) {
                                    AnimatedContent(
                                        targetState = currentTab,
                                        transitionSpec = {
                                            val forward = targetState.ordinal > initialState.ordinal
                                            (slideInHorizontally(tween(200, easing = FastOutSlowInEasing)) {
                                                if (forward) (it * 0.12f).toInt() else -(it * 0.12f).toInt()
                                            } + fadeIn(tween(160))) togetherWith (
                                                slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) {
                                                    if (forward) -(it * 0.12f).toInt() else (it * 0.12f).toInt()
                                                } + fadeOut(tween(140))
                                            )
                                        },
                                        label = "secondaryTab"
                                    ) { tab ->
                                        when (tab) {
                                            AppTab.SAVED -> SavedScreen(
                                                vm = vm,
                                                isVisible = resumed && currentTab == AppTab.SAVED
                                            )
                                            AppTab.SETTINGS -> SettingsScreen(vm = vm)
                                            AppTab.FEED -> Box(Modifier.fillMaxSize())
                                        }
                                    }
                                }
                            }

                            if (!isLandscape || currentTab != AppTab.FEED) {
                                MinimalBottomBar(
                                    current = currentTab,
                                    onSelect = { tab ->
                                        if (tab != currentTab && tab != AppTab.FEED) {
                                            vm.playerPool.pauseAll()
                                        }
                                        currentTab = tab
                                    },
                                    modifier = Modifier.align(Alignment.BottomCenter)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        (application as TGReelApp).preloadScheduler.cancel()
    }

    private fun applyLandscapeMode(landscape: Boolean) {
        requestedOrientation = if (landscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (landscape) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

@Composable
private fun MinimalBottomBar(
    current: AppTab,
    onSelect: (AppTab) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = if (current == AppTab.FEED) 0.72f else 0.96f))
            .navigationBarsPadding()
    ) {
        // Subtle seam hairline on Saved/Settings (on Feed, the interactive seek bar sits right here!)
        if (current != AppTab.FEED) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(ReelColors.Hairline)
            )
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        ) {
            val tabWidth = maxWidth / AppTab.entries.size
            val indicatorOffset by animateDpAsState(
                targetValue = tabWidth * current.ordinal + (tabWidth - 20.dp) / 2,
                animationSpec = tween(220, easing = FastOutSlowInEasing),
                label = "tabIndicator"
            )

            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                AppTab.entries.forEach { tab ->
                    val active = tab == current
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { onSelect(tab) }
                    ) {
                        Text(
                            text = tab.label,
                            color = if (active) Color.White else Color.White.copy(alpha = 0.5f),
                            fontSize = 15.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }

            // Sliding active pill indicator
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(bottom = 7.dp)
                    .offset(x = indicatorOffset)
                    .width(20.dp)
                    .height(2.dp)
                    .background(Color.White, RoundedCornerShape(1.dp))
            )
        }
    }
}
