package app.tgreel.ui.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tgreel.data.model.AuthUiState
import app.tgreel.ui.theme.ReelColors

@Composable
fun AuthScreen(
    state: AuthUiState,
    onSaveApi: (Int, String) -> Unit,
    onSubmitPhone: (String) -> Unit,
    onSubmitCode: (String) -> Unit,
    onSubmitPassword: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelColors.Black)
            .imePadding()
            .padding(horizontal = 28.dp),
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
        Spacer(Modifier.height(36.dp))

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
                    text = "首次使用请填写 Telegram API 凭证（my.telegram.org 免费申请）。开启 Clash TUN / VPN 后可直连。",
                    color = ReelColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
                Spacer(Modifier.height(16.dp))
                MinimalField(
                    value = apiIdText,
                    onValueChange = { apiIdText = it.filter(Char::isDigit) },
                    label = "API ID",
                    keyboardType = KeyboardType.Number
                )
                Spacer(Modifier.height(12.dp))
                MinimalField(
                    value = apiHashText,
                    onValueChange = { apiHashText = it },
                    label = "API Hash"
                )
                ErrorText(state.error)
                Spacer(Modifier.height(20.dp))
                PrimaryButton(
                    text = "继续",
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
                    keyboardType = KeyboardType.Phone
                )
                ErrorText(state.error)
                Spacer(Modifier.height(20.dp))
                PrimaryButton(
                    text = "发送验证码",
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
                    keyboardType = KeyboardType.Number
                )
                ErrorText(state.error)
                Spacer(Modifier.height(20.dp))
                PrimaryButton(
                    text = "验证",
                    enabled = code.length >= 4,
                    onClick = { onSubmitCode(code) }
                )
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
                    isPassword = true
                )
                ErrorText(state.error)
                Spacer(Modifier.height(20.dp))
                PrimaryButton(
                    text = "登录",
                    enabled = password.isNotBlank(),
                    onClick = { onSubmitPassword(password) }
                )
            }

            is AuthUiState.Ready -> Unit
        }
    }
}

@Composable
private fun MinimalField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    keyboardType: KeyboardType = KeyboardType.Text,
    isPassword: Boolean = false
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, fontSize = 13.sp) },
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        visualTransformation = if (isPassword) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Color.White,
            unfocusedBorderColor = ReelColors.Hairline,
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            focusedLabelColor = Color.White,
            unfocusedLabelColor = ReelColors.TextSecondary,
            cursorColor = Color.White
        ),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun PrimaryButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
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
