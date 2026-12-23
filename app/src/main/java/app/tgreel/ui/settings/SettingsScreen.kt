package app.tgreel.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tgreel.data.model.MediaFilter
import app.tgreel.data.model.ProxyConfig
import app.tgreel.data.model.ProxyMode
import app.tgreel.ui.feed.FeedViewModel
import app.tgreel.ui.theme.ReelColors

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: FeedViewModel) {
    val settings by vm.settings.collectAsState()
    val connectionLabel by vm.connectionLabel.collectAsState()
    val availableChats by vm.availableChats.collectAsState()
    val chatsLoading by vm.chatsLoading.collectAsState()

    var proxyMode by remember(settings.proxy.mode) { mutableStateOf(settings.proxy.mode) }
    var proxyHost by remember(settings.proxy.host) { mutableStateOf(settings.proxy.host) }
    var proxyPort by remember(settings.proxy.port) { mutableStateOf(settings.proxy.port.toString()) }
    var mutedKeywordsText by remember(settings.mutedKeywords) { mutableStateOf(settings.mutedKeywords) }
    var showChannelsSheet by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelColors.Black)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp)
    ) {
        Text(
            text = "设置",
            color = Color.White,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "连接状态：$connectionLabel",
            color = ReelColors.TextMuted,
            fontSize = 12.sp
        )

        Spacer(Modifier.height(22.dp))
        SectionLabel("内容源与过滤")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ReelColors.Surface, RoundedCornerShape(12.dp))
                .clickable {
                    vm.loadAvailableChats()
                    showChannelsSheet = true
                }
                .padding(horizontal = 14.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("首页订阅频道 / 群聊", color = Color.White, fontSize = 15.sp)
                Text(
                    text = if (settings.selectedChatIds.isEmpty()) {
                        "当前：全部已加入群聊与频道"
                    } else {
                        "当前：已勾选 ${settings.selectedChatIds.size} 个来源"
                    },
                    color = ReelColors.TextMuted,
                    fontSize = 12.sp
                )
            }
            Text("管理 →", color = Color.White, fontSize = 13.sp)
        }

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MediaFilter.entries.forEach { filter ->
                val selected = settings.mediaFilter == filter
                Text(
                    text = filter.label,
                    color = if (selected) Color.Black else Color.White,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .background(
                            if (selected) Color.White else ReelColors.SurfaceRaised,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { vm.setMediaFilter(filter) }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Text("最大视频时长", color = ReelColors.TextMuted, fontSize = 12.sp)
        Spacer(Modifier.height(6.dp))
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
                val selected = settings.maxDurationSec == sec
                Text(
                    text = label,
                    color = if (selected) Color.Black else Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .background(
                            if (selected) Color.White else ReelColors.SurfaceRaised,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { vm.setMaxDurationSec(sec) }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = mutedKeywordsText,
            onValueChange = { mutedKeywordsText = it },
            label = { Text("广告屏蔽词（逗号分隔）", fontSize = 12.sp) },
            singleLine = true,
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = { vm.resetTasteWeights() }) {
                Text("重置本地口味权重", color = ReelColors.TextSecondary, fontSize = 12.sp)
            }
            TextButton(onClick = { vm.setMutedKeywords(mutedKeywordsText) }) {
                Text("保存屏蔽词", color = Color.White, fontSize = 13.sp)
            }
        }

        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = ReelColors.Hairline)
        Spacer(Modifier.height(20.dp))

        SectionLabel("网络与代理（默认 Clash TUN 直连）")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                ProxyMode.NONE to "直连/TUN",
                ProxyMode.SOCKS5 to "SOCKS5",
                ProxyMode.HTTP to "HTTP"
            ).forEach { (mode, label) ->
                val selected = proxyMode == mode
                Text(
                    text = label,
                    color = if (selected) Color.Black else Color.White,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .background(
                            if (selected) Color.White else ReelColors.SurfaceRaised,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { proxyMode = mode }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        if (proxyMode != ProxyMode.NONE) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = proxyHost,
                    onValueChange = { proxyHost = it },
                    label = { Text("主机") },
                    singleLine = true,
                    colors = fieldColors(),
                    modifier = Modifier.weight(2f)
                )
                OutlinedTextField(
                    value = proxyPort,
                    onValueChange = { proxyPort = it.filter(Char::isDigit) },
                    label = { Text("端口") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = fieldColors(),
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(8.dp))
        }

        Button(
            onClick = {
                vm.saveProxy(
                    ProxyConfig(
                        mode = proxyMode,
                        host = proxyHost.ifBlank { "127.0.0.1" },
                        port = proxyPort.toIntOrNull() ?: 7890
                    )
                )
            },
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("应用网络设置", fontWeight = FontWeight.Medium)
        }

        Spacer(Modifier.height(22.dp))
        HorizontalDivider(color = ReelColors.Hairline)
        Spacer(Modifier.height(22.dp))

        SectionLabel("播放")
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("默认静音起播", color = Color.White, fontSize = 15.sp)
                Text("可在视频「更多」里随时开关", color = ReelColors.TextMuted, fontSize = 12.sp)
            }
            Switch(
                checked = settings.defaultMuted,
                onCheckedChange = { vm.setDefaultMuted(it) },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.Black,
                    checkedTrackColor = Color.White
                )
            )
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = "蜂窝网络自动预载上限：${settings.cellularAutoPlayMaxMb} MB",
            color = Color.White,
            fontSize = 14.sp
        )
        Slider(
            value = settings.cellularAutoPlayMaxMb.toFloat(),
            onValueChange = { vm.setCellularMaxMb(it.toInt()) },
            valueRange = 5f..100f,
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White)
        )

        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = ReelColors.Hairline)
        Spacer(Modifier.height(22.dp))

        SectionLabel("缓存管理")
        Text(
            text = "临时缓存上限：${settings.cacheLimitMb} MB",
            color = Color.White,
            fontSize = 14.sp
        )
        Slider(
            value = settings.cacheLimitMb.toFloat(),
            onValueChange = { vm.setCacheLimitMb(it.toInt()) },
            valueRange = 256f..4096f,
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White)
        )
        TextButton(onClick = { vm.clearCacheNow() }) {
            Text("立即清理临时缓存", color = Color.White)
        }

        Spacer(Modifier.height(18.dp))
        HorizontalDivider(color = ReelColors.Hairline)
        Spacer(Modifier.height(18.dp))

        TextButton(onClick = { vm.logout() }) {
            Text("退出 Telegram 账号", color = Color(0xFFFF6B6B))
        }

        Spacer(Modifier.height(84.dp))
    }

    if (showChannelsSheet) {
        var query by remember { mutableStateOf("") }
        var draftSelection by remember(settings.selectedChatIds) {
            mutableStateOf(settings.selectedChatIds)
        }

        ModalBottomSheet(
            onDismissRequest = { showChannelsSheet = false },
            containerColor = ReelColors.Surface,
            contentColor = Color.White
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.75f)
                    .padding(horizontal = 16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("选择首页订阅来源", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    TextButton(onClick = {
                        vm.updateSelectedChats(draftSelection)
                        showChannelsSheet = false
                    }) {
                        Text("保存", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
                Text(
                    text = "不勾选任何项 = 默认接入全部已加入群聊与频道",
                    color = ReelColors.TextMuted,
                    fontSize = 11.sp
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("搜索频道或群名", fontSize = 13.sp) },
                    singleLine = true,
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = { draftSelection = emptySet() }) {
                        Text("重置为全部", color = ReelColors.TextSecondary, fontSize = 12.sp)
                    }
                }

                if (chatsLoading) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
                    }
                } else {
                    val filtered = availableChats.filter {
                        query.isBlank() || it.title.contains(query, ignoreCase = true)
                    }
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(filtered, key = { it.chatId }) { chat ->
                            val checked = chat.chatId in draftSelection
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        draftSelection = if (checked) {
                                            draftSelection - chat.chatId
                                        } else {
                                            draftSelection + chat.chatId
                                        }
                                    }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { on ->
                                        draftSelection = if (on) {
                                            draftSelection + chat.chatId
                                        } else {
                                            draftSelection - chat.chatId
                                        }
                                    },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = Color.White,
                                        checkmarkColor = Color.Black,
                                        uncheckedColor = ReelColors.TextMuted
                                    )
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = chat.title,
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (chat.isChannel) "频道" else "群组",
                                        color = ReelColors.TextMuted,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        color = ReelColors.TextSecondary,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(bottom = 8.dp)
    )
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Color.White,
    unfocusedBorderColor = ReelColors.Hairline,
    focusedTextColor = Color.White,
    unfocusedTextColor = Color.White,
    focusedLabelColor = Color.White,
    unfocusedLabelColor = ReelColors.TextSecondary,
    cursorColor = Color.White
)
