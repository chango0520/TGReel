package app.tgreel.ui.auth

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tgreel.data.model.AuthUiState
import app.tgreel.data.model.ProxyConfig
import app.tgreel.data.model.ProxyMode
import app.tgreel.ui.theme.ReelColors

@Composable
fun AuthScreen(
    state: AuthUiState,
    isSubmitting: Boolean,
    connectionLabel: String,
    proxyHint: String?,
    currentProxy: ProxyConfig,
    onSaveApi: (Int, String) -> Unit,
    onSubmitPhone: (String) -> Unit,
    onSubmitCode: (String) -> Unit,
    onResendCode: () -> Unit,
    onSubmitPassword: (String) -> Unit,
    onApplyProxy: (ProxyConfig) -> Unit,
    onProbeProxy: () -> Unit
) {
    var showProxyConfig by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelColors.Black)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 40.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "TGReel",
            color = ReelColors.TextPrimary,
            fontSize = 32.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "极简 · 高效 · 低功耗",
            color = ReelColors.TextSecondary,
            fontSize = 13.sp
        )

        if (state !is AuthUiState.NeedsApiCredentials) {
            Spacer(Modifier.height(14.dp))
            ConnectionStatusRow(label = connectionLabel)
        }
        if (!proxyHint.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = proxyHint,
                color = ReelColors.TextMuted,
                fontSize = 11.sp
            )
        }

        Spacer(Modifier.height(30.dp))

        when (state) {
            is AuthUiState.Loading -> {
                CircularProgressIndicator(
                    color = Color.White,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(Modifier.height(14.dp))
                Text("正在连接 Telegram…", color = ReelColors.TextSecondary, fontSize = 13.sp)
            }

            is AuthUiState.NeedsApiCredentials -> {
                var apiIdText by remember { mutableStateOf("") }
                var apiHashText by remember { mutableStateOf("") }

                Text(
                    text = "首次使用请填写 Telegram API 凭证（my.telegram.org 免费申请）。开启 Clash TUN / 代理后可自动连接。",
                    color = ReelColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
                Spacer(Modifier.height(16.dp))
                MinimalField(
                    value = apiIdText,
                    onValueChange = { apiIdText = it.filter(Char::isDigit) },
                    label = "API ID",
                    enabled = !isSubmitting,
                    keyboardType = KeyboardType.Number
                )
                Spacer(Modifier.height(12.dp))
                MinimalField(
                    value = apiHashText,
                    onValueChange = { apiHashText = it },
                    label = "API Hash",
                    enabled = !isSubmitting
                )
                ErrorText(state.error)
                Spacer(Modifier.height(20.dp))
                PrimaryButton(
                    text = "继续",
                    loading = isSubmitting,
                    enabled = apiIdText.toIntOrNull() != null && apiHashText.isNotBlank(),
                    onClick = { onSaveApi(apiIdText.toInt(), apiHashText.trim()) }
                )
            }

            is AuthUiState.NeedsPhone -> {
                var phone by remember { mutableStateOf("") }
                MinimalField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = "手机号（含区号，如 +86138…）",
                    enabled = !isSubmitting,
                    keyboardType = KeyboardType.Phone
                )
                ErrorText(state.error)
                Spacer(Modifier.height(20.dp))
                PrimaryButton(
                    text = "发送验证码",
                    loading = isSubmitting,
                    enabled = phone.length >= 6,
                    onClick = { onSubmitPhone(phone) }
                )
            }

            is AuthUiState.NeedsCode -> {
                var code by remember { mutableStateOf("") }
                Text(
                    text = "验证码已发送至 ${state.phone.ifBlank { "Telegram" }}",
                    color = ReelColors.TextSecondary,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(14.dp))
                MinimalField(
                    value = code,
                    onValueChange = { code = it.filter(Char::isDigit) },
                    label = "验证码",
                    enabled = !isSubmitting,
                    keyboardType = KeyboardType.Number
                )
                ErrorText(state.error)
                Spacer(Modifier.height(20.dp))
                PrimaryButton(
                    text = if (isSubmitting) "验证中…" else "验证",
                    loading = isSubmitting,
                    enabled = code.length >= 4,
                    onClick = { onSubmitCode(code) }
                )
                Spacer(Modifier.height(6.dp))
                TextButton(
                    onClick = onResendCode,
                    enabled = !isSubmitting
                ) {
                    Text("重新发送验证码", color = ReelColors.TextSecondary, fontSize = 12.sp)
                }
            }

            is AuthUiState.NeedsPassword -> {
                var password by remember { mutableStateOf("") }
                if (state.hint.isNotBlank()) {
                    Text(
                        text = "两步验证提示：${state.hint}",
                        color = ReelColors.TextSecondary,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(14.dp))
                }
                MinimalField(
                    value = password,
                    onValueChange = { password = it },
                    label = "两步验证密码",
                    enabled = !isSubmitting,
                    isPassword = true
                )
                ErrorText(state.error)
                Spacer(Modifier.height(20.dp))
                PrimaryButton(
                    text = if (isSubmitting) "登录中…" else "登录",
                    loading = isSubmitting,
                    enabled = password.isNotBlank(),
                    onClick = { onSubmitPassword(password) }
                )
            }

            is AuthUiState.Ready -> Unit
        }

        if (state !is AuthUiState.NeedsApiCredentials && state !is AuthUiState.Ready) {
            Spacer(Modifier.height(18.dp))
            Text(
                text = if (showProxyConfig) "收起代理设置" else "连不上？代理设置",
                color = ReelColors.TextMuted,
                fontSize = 12.sp,
                modifier = Modifier
                    .clickable { showProxyConfig = !showProxyConfig }
                    .padding(6.dp)
            )
            if (showProxyConfig) {
                InlineProxyPanel(
                    initial = currentProxy,
                    onApply = onApplyProxy,
                    onAutoProbe = onProbeProxy
                )
            }
        }
    }
}

@Composable
private fun ConnectionStatusRow(label: String) {
    val dotColor = when (label) {
        "已连接" -> Color(0xFF4ADE80)
        "等待网络" -> Color(0xFFFF6B6B)
        else -> Color(0xFFFACC15)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .background(dotColor, CircleShape)
        )
        Spacer(Modifier.width(6.dp))
        Text(text = label, color = ReelColors.TextSecondary, fontSize = 12.sp)
    }
}

@Composable
private fun InlineProxyPanel(
    initial: ProxyConfig,
    onApply: (ProxyConfig) -> Unit,
    onAutoProbe: () -> Unit
) {
    var mode by remember(initial.mode) { mutableStateOf(initial.mode) }
    var host by remember(initial.host) { mutableStateOf(initial.host) }
    var port by remember(initial.port) { mutableStateOf(initial.port.toString()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .background(ReelColors.Surface, RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                ProxyMode.NONE to "直连/TUN",
                ProxyMode.SOCKS5 to "SOCKS5",
                ProxyMode.HTTP to "HTTP"
            ).forEach { (m, label) ->
                val selected = mode == m
                Text(
                    text = label,
                    color = if (selected) Color.Black else Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .background(
                            if (selected) Color.White else ReelColors.SurfaceRaised,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { mode = m }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
        if (mode != ProxyMode.NONE) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MinimalField(
                    value = host,
                    onValueChange = { host = it },
                    label = "主机",
                    modifier = Modifier.weight(2f)
                )
                MinimalField(
                    value = port,
                    onValueChange = { port = it.filter(Char::isDigit) },
                    label = "端口",
                    keyboardType = KeyboardType.Number,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = onAutoProbe) {
                Text("自动探测本机代理", color = ReelColors.TextSecondary, fontSize = 12.sp)
            }
            TextButton(onClick = {
                onApply(
                    ProxyConfig(
                        mode = mode,
                        host = host.ifBlank { "127.0.0.1" },
                        port = port.toIntOrNull() ?: 7890
                    )
                )
            }) {
                Text("应用", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun MinimalField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    isPassword: Boolean = false
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, fontSize = 13.sp) },
        singleLine = true,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Color.White,
            unfocusedBorderColor = ReelColors.Hairline,
            disabledBorderColor = ReelColors.Hairline.copy(alpha = 0.5f),
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            disabledTextColor = ReelColors.TextSecondary,
            focusedLabelColor = Color.White,
            unfocusedLabelColor = ReelColors.TextSecondary,
            cursorColor = Color.White
        ),
        modifier = modifier.fillMaxWidth()
    )
}

@Composable
private fun PrimaryButton(
    text: String,
    enabled: Boolean,
    loading: Boolean = false,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.White,
            contentColor = Color.Black,
            disabledContainerColor = ReelColors.SurfaceRaised,
            disabledContentColor = ReelColors.TextMuted
        ),
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
    ) {
        if (loading) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(10.dp))
        }
        Text(text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

@Composable
private fun ErrorText(error: String?) {
    if (!error.isNullOrBlank()) {
        Spacer(Modifier.height(10.dp))
        Text(text = error, color = Color(0xFFFF6B6B), fontSize = 12.sp)
    }
}
