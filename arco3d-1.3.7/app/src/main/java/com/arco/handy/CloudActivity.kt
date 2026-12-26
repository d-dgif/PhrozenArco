package com.arco.handy

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Patterns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

// 与主程序一致的配色
private val C_BG = Color(0xFFFFF2F5)
private val C_CARD = Color(0xFFFFFFFF)
private val C_CARD2 = Color(0xFFFFE6ED)
private val C_LINE = Color(0xFFF6D0DC)
private val C_TXT = Color(0xFF2B1E24)
private val C_SUB = Color(0xFF9A7C88)
private val C_ACCENT = Color(0xFFE8466F)
private val C_WARN = Color(0xFFCC8A00)
private val C_ERR = Color(0xFFD9364A)
private val C_INFO = Color(0xFF3E7BD8)

private const val PREFS = "arco_cloud"

/**
 * Phrozen 官方云（PhrozenGO）试验页：
 * 登录 PhrozenGO 账号 → 扫打印机屏幕「设置 → 远程控制」二维码绑定 → 看状态 / 暂停 / 继续 / 停止。
 */
class CloudActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = C_ACCENT, background = C_BG, surface = C_CARD)) {
                CloudRoot(prefs) { finish() }
            }
        }
    }
}

@Composable
private fun CloudRoot(prefs: SharedPreferences, onClose: () -> Unit) {
    var token by remember { mutableStateOf(prefs.getString("token", "").orEmpty()) }
    var email by remember { mutableStateOf(prefs.getString("email", "").orEmpty()) }
    var loginMsg by remember { mutableStateOf("") }
    var scanMode by remember { mutableStateOf(false) }
    var registerMode by remember { mutableStateOf(false) }
    var pendingQr by remember { mutableStateOf<String?>(null) }

    when {
        scanMode -> QrScanScreen(
            onCancel = { scanMode = false },
            onScanned = { txt -> scanMode = false; pendingQr = txt }
        )

        token.isEmpty() && registerMode -> RegisterScreen(
            initialEmail = email,
            onBack = { registerMode = false },
            onRegistered = { e ->
                registerMode = false
                email = e
                loginMsg = "注册成功，请用新账号登录"
            }
        )

        token.isEmpty() -> LoginScreen(
            initialEmail = email,
            msg = loginMsg,
            onClose = onClose,
            onGoRegister = { loginMsg = ""; registerMode = true },
            onLoggedIn = { t, e ->
                prefs.edit().putString("token", t).putString("email", e).apply()
                token = t
                email = e
                loginMsg = ""
            }
        )

        else -> DeviceScreen(
            token = token,
            email = email,
            pendingQr = pendingQr,
            onPendingQr = { pendingQr = it },
            onPendingQrConsumed = { pendingQr = null },
            onScan = { scanMode = true },
            onClose = onClose,
            onLogout = {
                prefs.edit().remove("token").apply()
                token = ""
                pendingQr = null
                loginMsg = ""
            },
            onExpired = {
                prefs.edit().remove("token").apply()
                token = ""
                pendingQr = null
                loginMsg = "登录已过期，请重新登录"
            }
        )
    }
}

// ---------------------------------------------------------------- 登录页

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoginScreen(
    initialEmail: String,
    msg: String,
    onClose: () -> Unit,
    onGoRegister: () -> Unit,
    onLoggedIn: (String, String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf(initialEmail) }
    var pwd by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf(msg) }

    Column(
        Modifier
            .fillMaxSize()
            .background(C_BG)
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Phrozen 官方云", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = C_TXT, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text("返回", color = C_SUB) }
        }
        Spacer(Modifier.height(6.dp))
        Text("用 PhrozenGO 账号登录", fontSize = 13.sp, color = C_SUB)
        Spacer(Modifier.height(18.dp))

        OutlinedTextField(
            value = email,
            onValueChange = { email = it.trim() },
            label = { Text("邮箱") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = pwd,
            onValueChange = { pwd = it },
            label = { Text("密码") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                busy = true
                err = ""
                scope.launch {
                    try {
                        val t = withContext(Dispatchers.IO) { CloudApi.login(email, pwd) }
                        onLoggedIn(t, email)
                    } catch (e: CloudApi.ApiException) {
                        err = e.message ?: "登录失败"
                    } catch (e: Exception) {
                        err = "登录失败：" + (e.message ?: e.javaClass.simpleName)
                    }
                    busy = false
                }
            },
            enabled = email.isNotBlank() && pwd.isNotBlank() && !busy,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = C_ACCENT, contentColor = Color.White, disabledContainerColor = C_CARD2, disabledContentColor = C_SUB),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text(if (busy) "登录中…" else "登录", fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onGoRegister, enabled = !busy) {
                Text("没有账号？点这里注册", color = C_ACCENT, fontSize = 13.sp)
            }
        }
        if (err.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(err, color = C_ERR, fontSize = 13.sp)
        }
        Spacer(Modifier.height(18.dp))
        Text(
            "账号就是 PhrozenGO App 的账号（邮箱 + 密码），没有账号可以直接点上面的「点这里注册」，用邮箱验证码注册。\n\n" +
                "这一页负责登录、扫码绑定和账号管理；绑定好之后，回到设备页打开「官方服务器」开关，设备页就能看官方云的实时状态、官方摄像头实时画面 / 截图，并做暂停 / 继续 / 停止。点动、温度、Z 偏移等还是走原生的本地连接。\n\n" +
                "官方接口未公开，属于逆向调用，官方更新后可能失效。",
            fontSize = 12.sp,
            color = C_SUB,
            lineHeight = 18.sp
        )
    }
}

// ---------------------------------------------------------------- 注册页（官方 App 同款注册接口）

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RegisterScreen(
    initialEmail: String,
    onBack: () -> Unit,
    onRegistered: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var userName by remember { mutableStateOf("") }
    var email by remember { mutableStateOf(initialEmail) }
    var pwd by remember { mutableStateOf("") }
    var pwd2 by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var countdown by remember { mutableStateOf(0) }
    var err by remember { mutableStateOf("") }
    var info by remember { mutableStateOf("") }

    val emailOk = Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches()

    LaunchedEffect(countdown) {
        if (countdown > 0) {
            delay(1000)
            countdown -= 1
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(C_BG)
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("注册 Phrozen 账号", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = C_TXT, modifier = Modifier.weight(1f))
            TextButton(onClick = onBack, enabled = !busy) { Text("返回登录", color = C_SUB) }
        }
        Spacer(Modifier.height(6.dp))
        Text("和官方 PhrozenGO App 是同一套账号，注册接口与官方 App 注册页一致", fontSize = 13.sp, color = C_SUB)
        Spacer(Modifier.height(18.dp))

        OutlinedTextField(
            value = userName,
            onValueChange = { userName = it.trim() },
            label = { Text("用户名") },
            singleLine = true,
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = email,
            onValueChange = { email = it.trim() },
            label = { Text("邮箱") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = pwd,
            onValueChange = { pwd = it },
            label = { Text("密码（8-16 位）") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = pwd2,
            onValueChange = { pwd2 = it },
            label = { Text("再次输入密码") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = code,
                onValueChange = { code = it.trim() },
                label = { Text("邮箱验证码") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = fieldColors(),
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            TextButton(
                onClick = {
                    if (!emailOk) {
                        err = "邮箱格式不对"
                        return@TextButton
                    }
                    sending = true
                    err = ""
                    info = ""
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { CloudApi.getVerifyCode(email.trim()) }
                            info = "验证码已发送到 " + email.trim() + "，请查收邮箱"
                            countdown = 60
                        } catch (e: CloudApi.ApiException) {
                            err = e.message ?: "发送失败"
                        } catch (e: Exception) {
                            err = "发送失败：" + (e.message ?: e.javaClass.simpleName)
                        }
                        sending = false
                    }
                },
                enabled = emailOk && countdown == 0 && !sending && !busy
            ) {
                Text(
                    if (sending) "发送中…" else if (countdown > 0) countdown.toString() + "s 后重发" else "获取验证码",
                    color = if (emailOk && countdown == 0 && !sending) C_ACCENT else C_SUB,
                    fontSize = 13.sp
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                err = ""
                info = ""
                when {
                    userName.isBlank() -> err = "请填写用户名"
                    !emailOk -> err = "邮箱格式不对"
                    pwd.length !in 8..16 -> err = "密码需为 8-16 位"
                    pwd != pwd2 -> err = "两次输入的密码不一致"
                    code.isBlank() -> err = "请先获取并填写邮箱验证码"
                    else -> {
                        busy = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { CloudApi.register(userName.trim(), email.trim(), pwd, code.trim()) }
                                onRegistered(email.trim())
                            } catch (e: CloudApi.ApiException) {
                                err = e.message ?: "注册失败"
                            } catch (e: Exception) {
                                err = "注册失败：" + (e.message ?: e.javaClass.simpleName)
                            }
                            busy = false
                        }
                    }
                }
            },
            enabled = !busy,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = C_ACCENT, contentColor = Color.White, disabledContainerColor = C_CARD2, disabledContentColor = C_SUB),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text(if (busy) "注册中…" else "注册", fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
        if (info.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(info, color = C_INFO, fontSize = 13.sp)
        }
        if (err.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(err, color = C_ERR, fontSize = 13.sp)
        }
        Spacer(Modifier.height(18.dp))
        Text(
            "注册就是官方 PhrozenGO 的账号（用户名 + 邮箱 + 密码），验证码会发到填写的邮箱里。\n\n" +
                "注册成功后回到登录页用邮箱 + 密码登录即可；官方接口未公开，属于逆向调用，官方更新后可能失效。",
            fontSize = 12.sp,
            color = C_SUB,
            lineHeight = 18.sp
        )
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = C_ACCENT,
    focusedLabelColor = C_ACCENT,
    cursorColor = C_ACCENT,
    unfocusedBorderColor = C_LINE,
    unfocusedLabelColor = C_SUB
)

// ---------------------------------------------------------------- 设备页

@Composable
private fun DeviceScreen(
    token: String,
    email: String,
    pendingQr: String?,
    onPendingQr: (String) -> Unit,
    onPendingQrConsumed: () -> Unit,
    onScan: () -> Unit,
    onClose: () -> Unit,
    onLogout: () -> Unit,
    onExpired: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var loadErr by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var kick by remember { mutableStateOf(0) }
    var busyKey by remember { mutableStateOf("") }
    var updatedAt by remember { mutableStateOf("") }
    var stopTarget by remember { mutableStateOf<JSONObject?>(null) }
    var bindMsg by remember { mutableStateOf<String?>(null) }
    var binding by remember { mutableStateOf(false) }
    var manualOpen by remember { mutableStateOf(false) }
    var manualText by remember { mutableStateOf("") }

    // 每 3 秒拉一次设备列表；kick 变化会立即重拉
    LaunchedEffect(token, kick) {
        while (isActive) {
            try {
                val ds = withContext(Dispatchers.IO) { CloudApi.devices(token) }
                devices = ds
                loadErr = ""
                loaded = true
                updatedAt = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            } catch (e: CloudApi.ApiException) {
                if (e.bizStatus == 5 || e.httpCode == 401 || e.httpCode == 403) {
                    onExpired()
                    return@LaunchedEffect
                }
                if (!loaded) loadErr = e.message ?: "加载失败"
            } catch (e: Exception) {
                if (!loaded) loadErr = e.message ?: "加载失败"
            }
            delay(3000)
        }
    }

    fun act(d: JSONObject, action: String, label: String) {
        val id = s(d, "id")
        if (id.isEmpty()) {
            note = "设备缺少 id，无法操作"
            return
        }
        busyKey = id + ":" + action
        note = ""
        scope.launch {
            try {
                withContext(Dispatchers.IO) { CloudApi.control(token, id, action) }
                note = label + "指令已发送"
                delay(500)
                kick++
            } catch (e: CloudApi.ApiException) {
                if (e.bizStatus == 5) onExpired() else note = label + "失败：" + e.message
            } catch (e: Exception) {
                note = label + "失败：" + (e.message ?: e.javaClass.simpleName)
            }
            busyKey = ""
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(C_BG)
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Phrozen 官方云", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = C_TXT, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text("关闭", color = C_SUB) }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("账号：" + email, fontSize = 12.sp, color = C_SUB, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = onLogout) { Text("退出登录", color = C_SUB, fontSize = 12.sp) }
        }

        ArcoCard {
            Text("通过官方服务器（device.phrozen3d.com）读状态和控制，只能做 暂停 / 继续 / 停止。官方接口未公开，仅作试验通道，随时可能失效。", fontSize = 12.sp, color = C_SUB, lineHeight = 17.sp)
        }

        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onScan,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = C_ACCENT, contentColor = Color.White),
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
            ) { Text("扫码绑定打印机", fontSize = 14.sp, fontWeight = FontWeight.Medium) }
            Button(
                onClick = { kick++ },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = C_CARD2, contentColor = C_TXT),
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier
                    .width(88.dp)
                    .height(44.dp)
            ) { Text("刷新", fontSize = 14.sp) }
        }
        TextButton(onClick = { manualOpen = true }) { Text("扫不出来？手动粘贴二维码内容", fontSize = 12.sp, color = C_SUB) }

        if (note.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(note, fontSize = 13.sp, color = C_ACCENT)
        }
        if (loadErr.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            ArcoCard(background = Color(0x14D9364A)) {
                Text("加载失败：" + loadErr, color = C_ERR, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = { kick++ }, contentPadding = PaddingValues(0.dp)) { Text("重试", color = C_ACCENT) }
            }
        }

        Spacer(Modifier.height(10.dp))
        if (loaded && devices.isEmpty() && loadErr.isEmpty()) {
            ArcoCard {
                Text("还没有绑定的打印机", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = C_TXT)
                Spacer(Modifier.height(4.dp))
                Text(
                    "在打印机屏幕上打开「设置 → 远程控制」显示二维码，再点上面的「扫码绑定打印机」。扫完还要在打印机屏幕上点确认，然后点刷新。",
                    fontSize = 12.sp,
                    color = C_SUB,
                    lineHeight = 17.sp
                )
            }
        }

        devices.forEach { d ->
            val id = s(d, "id")
            DeviceCard(
                d = d,
                busyKey = busyKey,
                onPause = { act(d, "pause", "暂停") },
                onResume = { act(d, "resume", "继续") },
                onStop = { stopTarget = d }
            )
            Spacer(Modifier.height(10.dp))
        }

        if (updatedAt.isNotEmpty()) {
            Text("每 3 秒自动刷新 · 最后更新 " + updatedAt, fontSize = 11.sp, color = C_SUB, modifier = Modifier.padding(top = 2.dp, bottom = 20.dp))
        } else {
            Spacer(Modifier.height(20.dp))
        }
    }

    // 停止确认
    val st = stopTarget
    if (st != null) {
        AlertDialog(
            onDismissRequest = { stopTarget = null },
            title = { Text("停止打印？", color = C_TXT) },
            text = { Text("将停止「" + displayName(st) + "」当前的打印任务，确定吗？", color = C_TXT) },
            confirmButton = {
                TextButton(onClick = {
                    stopTarget = null
                    act(st, "stop", "停止")
                }) { Text("停止", color = C_ERR, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { stopTarget = null }) { Text("再想想", color = C_SUB) } }
        )
    }

    // 扫码结果确认 + 绑定
    if (pendingQr != null) {
        val parsed = remember(pendingQr) { runCatching { JSONObject(pendingQr) }.getOrNull() }
        val kind = parsed?.let { s(it, "kind") } ?: ""
        val kindOk = kind == "bind" || kind == "bing"
        AlertDialog(
            onDismissRequest = { if (!binding) onPendingQrConsumed() },
            title = { Text("绑定打印机", color = C_TXT) },
            text = {
                Column {
                    if (parsed == null) {
                        Text("扫描到的内容不是 JSON，可能不是打印机绑定二维码。", color = C_ERR, fontSize = 13.sp)
                    } else if (!kindOk) {
                        Text("这不是打印机的绑定二维码（kind=" + kind + "）。", color = C_ERR, fontSize = 13.sp)
                    } else {
                        Text("识别到绑定二维码：", fontSize = 13.sp, color = C_TXT)
                        Spacer(Modifier.height(4.dp))
                        Text("SN：" + s(parsed, "sn").ifEmpty { "（二维码里没有 sn 字段）" }, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = C_TXT)
                        Spacer(Modifier.height(6.dp))
                        Text(pendingQr, fontSize = 10.sp, color = C_SUB, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(8.dp))
                        Text("点确认后会发给官方云，随后需要在那台打印机屏幕上点允许/确认。", fontSize = 11.sp, color = C_SUB, lineHeight = 16.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = parsed != null && kindOk && !binding,
                    onClick = {
                        binding = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { CloudApi.bind(token, parsed!!) }
                                bindMsg = "绑定请求已提交"
                                kick++
                            } catch (e: CloudApi.ApiException) {
                                if (e.bizStatus == 5) onExpired() else bindMsg = "绑定失败：" + e.message
                            } catch (e: Exception) {
                                bindMsg = "绑定失败：" + (e.message ?: e.javaClass.simpleName)
                            }
                            binding = false
                            onPendingQrConsumed()
                        }
                    }
                ) { Text(if (binding) "绑定中…" else "确认绑定", color = C_ACCENT, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { onPendingQrConsumed() }, enabled = !binding) { Text("取消", color = C_SUB) } }
        )
    }

    if (bindMsg != null) {
        AlertDialog(
            onDismissRequest = { bindMsg = null },
            title = { Text("绑定结果", color = C_TXT) },
            text = {
                Text(
                    bindMsg + "\n\n如果打印机屏幕上弹出确认提示，请在屏幕上点允许/确认，然后点「刷新」等它出现在列表里。",
                    fontSize = 13.sp,
                    color = C_TXT,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    bindMsg = null
                    kick++
                }) { Text("知道了", color = C_ACCENT) }
            }
        )
    }

    if (manualOpen) {
        AlertDialog(
            onDismissRequest = { manualOpen = false },
            title = { Text("粘贴二维码内容", color = C_TXT) },
            text = {
                Column {
                    Text("把打印机屏幕二维码扫出来的文本整段粘到这里（应为 JSON，含 kind=bind）。", fontSize = 12.sp, color = C_SUB)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = manualText,
                        onValueChange = { manualText = it },
                        label = { Text("二维码文本") },
                        colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val t = manualText.trim()
                    manualOpen = false
                    if (t.isNotEmpty()) onPendingQr(t)
                }) { Text("解析", color = C_ACCENT, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { manualOpen = false }) { Text("取消", color = C_SUB) } }
        )
    }
}

@Composable
private fun DeviceCard(d: JSONObject, busyKey: String, onPause: () -> Unit, onResume: () -> Unit, onStop: () -> Unit) {
    val id = s(d, "id")
    val dev = d.optJSONObject("device") ?: JSONObject()
    val name = displayName(d)
    val sn = s(d, "sn")
    val model = s(dev, "name")
    val rawState = s(d, "state")
    val st = rawState.lowercase()
    val (stateLabel, stateColor) = stateInfo(rawState)
    val curLayer = i(d, "currentLayer")
    val totalLayer = i(d, "totalLayer")
    val curTime = i(d, "currentTime")
    val totalTime = i(d, "totalTime")
    val fileName = s(d, "fileName")
    val pct = when {
        totalLayer > 0 -> curLayer * 100 / totalLayer
        totalTime > 0 -> curTime * 100 / totalTime
        else -> -1
    }.coerceIn(-1, 100)

    val active = st == "print" || st == "prepareprint" || st == "resumeprint" || st == "resuming" || st == "pausing"
    val paused = st == "pause" || st == "pausing"
    val canPause = st == "print" || st == "prepareprint" || st == "resumeprint"
    val canResume = st == "pause" || st == "pausing"
    val canStop = active || paused
    val idle = busyKey.isEmpty()

    ArcoCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(name, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = C_TXT, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Box(
                Modifier
                    .background(stateColor.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) { Text(stateLabel, fontSize = 11.sp, color = stateColor, fontWeight = FontWeight.Medium) }
        }
        Spacer(Modifier.height(4.dp))
        val sub = buildString {
            if (sn.isNotEmpty()) append("SN ").append(sn)
            if (model.isNotEmpty()) { if (isNotEmpty()) append(" · "); append(model) }
        }
        if (sub.isNotEmpty()) Text(sub, fontSize = 11.sp, color = C_SUB, maxLines = 1, overflow = TextOverflow.Ellipsis)

        if (fileName.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text("文件：" + fileName, fontSize = 12.sp, color = C_TXT, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (pct >= 0 && (active || paused || st == "done")) {
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .background(C_CARD2, RoundedCornerShape(4.dp))
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(if (st == "done") 1f else (pct.coerceAtLeast(0) / 100f))
                        .height(8.dp)
                        .background(C_ACCENT, RoundedCornerShape(4.dp))
                )
            }
            Spacer(Modifier.height(4.dp))
            val line = buildString {
                append(pct).append("%")
                if (totalLayer > 0) append(" · 第 ").append(curLayer).append("/").append(totalLayer).append(" 层")
                if (totalTime > 0) append(" · ").append(fmtTime(curTime)).append(" / ").append(fmtTime(totalTime))
            }
            Text(line, fontSize = 12.sp, color = C_SUB)
        }

        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CloudBtn("暂停", enabled = canPause && idle, bg = C_CARD2, fg = C_TXT, busy = busyKey == id + ":pause", onClick = onPause)
            CloudBtn("继续", enabled = canResume && idle, bg = C_ACCENT, fg = Color.White, busy = busyKey == id + ":resume", onClick = onResume)
            CloudBtn("停止", enabled = canStop && idle, bg = Color(0x1AD9364A), fg = C_ERR, busy = busyKey == id + ":stop", onClick = onStop)
        }
        if (!canPause && !canResume && !canStop) {
            Spacer(Modifier.height(6.dp))
            Text("空闲/离线状态下没有可用的打印控制", fontSize = 11.sp, color = C_SUB)
        }
    }
}

@Composable
private fun RowScope.CloudBtn(text: String, enabled: Boolean, bg: Color, fg: Color, busy: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled && !busy,
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(0.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = bg,
            contentColor = fg,
            disabledContainerColor = C_CARD2,
            disabledContentColor = C_SUB
        ),
        modifier = Modifier
            .weight(1f)
            .height(40.dp)
    ) { Text(if (busy) "发送中…" else text, fontSize = 13.sp, fontWeight = FontWeight.Medium) }
}

@Composable
private fun ArcoCard(background: Color = C_CARD, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = background,
        border = BorderStroke(1.dp, C_LINE),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
    ) {
        Column(Modifier.padding(14.dp), content = content)
    }
}

// ---------------------------------------------------------------- 扫码页

@Composable
private fun QrScanScreen(onCancel: () -> Unit, onScanned: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok }
    LaunchedEffect(Unit) { if (!granted) permLauncher.launch(Manifest.permission.CAMERA) }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val done = remember { AtomicBoolean(false) }
    val started = remember { AtomicBoolean(false) }
    val decoder = remember { QrDecoder() }
    val cameraRef = remember { mutableStateOf<Camera?>(null) }
    var torch by remember { mutableStateOf(false) }
    var camErr by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        onDispose {
            try {
                ProcessCameraProvider.getInstance(context).get().unbindAll()
            } catch (_: Throwable) {
            }
            executor.shutdownNow()
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (!granted) {
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("需要相机权限才能扫描打印机屏幕上的二维码", color = Color.White, fontSize = 14.sp)
                Spacer(Modifier.height(12.dp))
                Button(onClick = { permLauncher.launch(Manifest.permission.CAMERA) }) { Text("授予相机权限") }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onCancel) { Text("取消", color = Color.White) }
            }
        } else {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    }
                },
                update = { view ->
                    if (!started.compareAndSet(false, true)) return@AndroidView
                    val future = ProcessCameraProvider.getInstance(context)
                    future.addListener({
                        try {
                            val provider = future.get()
                            val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
                            val analysis = ImageAnalysis.Builder()
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                            analysis.setAnalyzer(executor) { image ->
                                try {
                                    if (!done.get()) {
                                        val text = decoder.decode(image)
                                        if (text != null && done.compareAndSet(false, true)) {
                                            mainHandler.post { onScanned(text) }
                                        }
                                    }
                                } catch (_: Throwable) {
                                } finally {
                                    image.close()
                                }
                            }
                            provider.unbindAll()
                            val cam = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                            cameraRef.value = cam
                        } catch (e: Throwable) {
                            camErr = "相机启动失败：" + (e.message ?: e.javaClass.simpleName)
                        }
                    }, ContextCompat.getMainExecutor(context))
                }
            )

            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(260.dp)
                    .border(3.dp, Color.White, RoundedCornerShape(18.dp))
            )

            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(top = 42.dp, start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "对准打印机屏幕上的绑定二维码",
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onCancel) { Text("取消", color = Color.White) }
            }

            if (camErr.isNotEmpty()) {
                Text(
                    camErr,
                    color = Color.White,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 120.dp)
                )
            } else {
                Button(
                    onClick = {
                        val cam = cameraRef.value ?: return@Button
                        torch = !torch
                        cam.cameraControl.enableTorch(torch)
                    },
                    enabled = cameraRef.value != null,
                    shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0x66000000), contentColor = Color.White, disabledContainerColor = Color(0x33000000), disabledContentColor = Color(0x88FFFFFF)),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 56.dp)
                ) { Text(if (torch) "关闭手电筒" else "打开手电筒", fontSize = 13.sp) }
            }
            Text(
                "二维码位置：打印机屏幕 → 设置 → 远程控制",
                color = Color(0xCCFFFFFF),
                fontSize = 12.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 20.dp)
            )
        }
    }
}

private class QrDecoder {
    private val reader = MultiFormatReader().apply {
        val hints = HashMap<DecodeHintType, Any>()
        hints[DecodeHintType.POSSIBLE_FORMATS] = listOf(BarcodeFormat.QR_CODE)
        hints[DecodeHintType.TRY_HARDER] = true
        setHints(hints)
    }
    private var lastAt = 0L

    fun decode(image: ImageProxy): String? {
        val now = System.currentTimeMillis()
        if (now - lastAt < 200) return null
        lastAt = now
        val w = image.width
        val h = image.height
        if (w <= 0 || h <= 0) return null
        val plane = image.planes[0]
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val data = ByteArray(w * h)
        buf.rewind()
        if (rowStride == w) {
            val n = minOf(buf.remaining(), data.size)
            if (n > 0) buf.get(data, 0, n)
        } else {
            val row = ByteArray(rowStride)
            var out = 0
            var y = 0
            while (y < h && buf.remaining() > 0 && out < data.size) {
                val read = minOf(rowStride, buf.remaining())
                buf.get(row, 0, read)
                val copy = minOf(w, read, data.size - out)
                if (copy <= 0) break
                System.arraycopy(row, 0, data, out, copy)
                out += copy
                y++
            }
        }
        val src = PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false)
        val first = try {
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(src))).text
        } catch (_: Throwable) {
            null
        } finally {
            reader.reset()
        }
        if (first != null) return first
        return try {
            reader.decodeWithState(BinaryBitmap(GlobalHistogramBinarizer(src))).text
        } catch (_: Throwable) {
            null
        } finally {
            reader.reset()
        }
    }
}

// ---------------------------------------------------------------- 小工具

private fun s(o: JSONObject, key: String): String {
    val v = o.opt(key)
    if (v == null || v == JSONObject.NULL) return ""
    return v.toString()
}

private fun i(o: JSONObject, key: String): Int {
    val v = o.opt(key)
    return when (v) {
        is Number -> v.toInt()
        is String -> v.toIntOrNull() ?: 0
        else -> 0
    }
}

private fun displayName(d: JSONObject): String {
    val dev = d.optJSONObject("device")
    val n1 = s(d, "name")
    if (n1.isNotEmpty()) return n1
    if (dev != null) {
        val n2 = s(dev, "name")
        if (n2.isNotEmpty()) return n2
    }
    val sn = s(d, "sn")
    return sn.ifEmpty { "未命名打印机" }
}

private fun stateInfo(raw: String): Pair<String, Color> = when (raw.lowercase()) {
    "idle" -> "空闲" to C_SUB
    "print" -> "打印中" to C_ACCENT
    "pause", "pausing" -> "已暂停" to C_WARN
    "resumeprint", "resuming" -> "继续中" to C_ACCENT
    "prepareprint" -> "准备打印" to C_ACCENT
    "done" -> "已完成" to C_INFO
    "error", "foreignobjectdetect", "highfailuredetect", "printinterrupteddetect" -> "异常" to C_ERR
    "stop", "stopped", "cancel", "stophand", "stophandend" -> "已停止" to C_SUB
    "disconnect" -> "离线" to C_SUB
    "" -> "未知" to C_SUB
    else -> raw to C_SUB
}

private fun fmtTime(sec: Int): String {
    if (sec <= 0) return "0:00"
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
}