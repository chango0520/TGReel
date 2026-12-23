package app.tgreel.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tgreel.data.model.ProxyConfig
import app.tgreel.data.model.ProxyMode
import app.tgreel.ui.feed.FeedViewModel
import app.tgreel.ui.theme.ReelColors

@Composable
fun SettingsScreen(vm: FeedViewModel) {
    val settings by vm.settings.collectAsState()
    val connectionLabel by vm.connectionLabel.collectAsState()

    var proxyMode by remember(settings.proxy.mode) { mutableStateOf(settings.proxy.mode) }
    var proxyHost by remember(settings.proxy.host) { mutableStateOf(settings.proxy.host) }
    var proxyPort by remember(settings.proxy.port) { mutableStateOf(settings.proxy.port.toString()) }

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

        Spacer(Modifier.height(24.dp))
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
