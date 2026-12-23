package app.tgreel

import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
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
                    ) { innerPadding ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(ReelColors.Black)
                                .padding(bottom = 0.dp)
                        ) {
                            // Keep FeedScreen mounted (paused & SurfaceView detached when hidden)
                            // so switching tabs NEVER loses scroll position or reloads the video!
                            FeedScreen(
                                vm = vm,
                                isFeedVisible = currentTab == AppTab.FEED,
                                isLandscape = isLandscape && currentTab == AppTab.FEED,
                                onToggleLandscape = { isLandscape = !isLandscape },
                                onOpenSettings = {
                                    vm.playerPool.pauseAll()
                                    currentTab = AppTab.SETTINGS
                                }
                            )

                            if (currentTab != AppTab.FEED) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(ReelColors.Black)
                                        .clickable(
                                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                            indication = null,
                                            onClick = {}
                                        )
                                ) {
                                    when (currentTab) {
                                        AppTab.SAVED -> SavedScreen(vm = vm)
                                        AppTab.SETTINGS -> SettingsScreen(vm = vm)
                                        AppTab.FEED -> Unit
                                    }
                                }
                            }

                            if (!isLandscape || currentTab != AppTab.FEED) {
                                MinimalBottomBar(
                                    current = currentTab,
                                    onSelect = { tab ->
                                        if (tab != AppTab.FEED) {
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
        // Immediately pause playback when app goes to background to save battery & data.
        (application as TGReelApp).playerPool.pauseAll()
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
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = if (current == AppTab.FEED) 0.52f else 0.96f))
            .navigationBarsPadding()
            .height(52.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        AppTab.entries.forEach { tab ->
            val active = tab == current
            Text(
                text = tab.label,
                color = if (active) Color.White else Color.White.copy(alpha = 0.5f),
                fontSize = 15.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier
                    .clickable { onSelect(tab) }
                    .padding(horizontal = 24.dp, vertical = 10.dp)
            )
        }
    }
}
