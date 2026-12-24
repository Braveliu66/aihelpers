package cn.youpu.campus

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun CampusScreen(model: CampusModel) {
    val colors = MaterialTheme.colorScheme
    val account = model.account
    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 500.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("有谱", fontWeight = FontWeight.Bold, color = colors.primary, fontSize = 25.sp, letterSpacing = 2.sp)
                Spacer(Modifier.weight(1f))
                Text(if (account == null) "校园助手" else "我的账号", color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.height(18.dp))
            Coast()
            Spacer(Modifier.height(24.dp))
            if (account == null) LoginForm(model) else MyAccount(model, account)
        }
    }
}

@Composable
private fun LoginForm(model: CampusModel) {
    var register by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    fun changeMode() {
        focus.clearFocus()
        register = !register
        password = ""
        confirmation = ""
        show = false
        model.error = null
    }
    BackHandler(register && !model.busy) { changeMode() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && password.isNotEmpty()) model.enter(name, password, register)
        else if (!granted) model.error = "请允许访问附近设备，才能连接电脑热点上的服务。"
    }
    fun submit() {
        if (model.busy) return
        focus.clearFocus()
        show = false
        model.error = accountError(name, password, if (register) confirmation else null)
        if (model.error != null) return
        if (Build.VERSION.SDK_INT >= 37 &&
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        else model.enter(name, password, register)
    }
    Text(if (register) "创建有谱账号" else "欢迎回来", fontWeight = FontWeight.Bold,
        style = MaterialTheme.typography.headlineMedium)
    Spacer(Modifier.height(6.dp))
    Text(if (register) "用户名可用汉字、字母、数字、下划线和短横线。" else "使用有谱账号登录",
        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    Spacer(Modifier.height(16.dp))
    OutlinedTextField(
        name, { name = it; model.error = null }, label = { Text("用户名") },
        placeholder = { Text("3–32 个字符") }, enabled = !model.busy, singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next, autoCorrectEnabled = false),
        shape = shape, modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(10.dp))
    OutlinedTextField(
        password, { password = it; model.error = null }, label = { Text("密码") },
        placeholder = { Text("8–128 个字符") }, enabled = !model.busy, singleLine = true,
        trailingIcon = { TextButton(onClick = { show = !show }) { Text(if (show) "隐藏" else "显示") } },
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = if (register) ImeAction.Next else ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        shape = shape, modifier = Modifier.fillMaxWidth()
    )
    if (register) {
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            confirmation, { confirmation = it; model.error = null }, label = { Text("确认密码") },
            enabled = !model.busy, singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            shape = shape, modifier = Modifier.fillMaxWidth()
        )
    }
    model.error?.let {
        Spacer(Modifier.height(10.dp))
        Text(it, color = colors.error, style = MaterialTheme.typography.bodyMedium)
    }
    Spacer(Modifier.height(22.dp))
    Button(onClick = ::submit, enabled = !model.busy, shape = shape,
        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
        Text(if (model.busy) "正在连接…" else if (register) "注册并登录" else "登录",
            fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
    }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        Text(if (register) "已有账号？" else "还没有账号？", color = colors.onSurfaceVariant)
        TextButton(onClick = ::changeMode, enabled = !model.busy) { Text(if (register) "去登录" else "注册账号") }
    }
}

@Composable
private fun MyAccount(model: CampusModel, account: Account) {
    val colors = MaterialTheme.colorScheme
    Text("你好，${account.username}", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(20.dp))
    Surface(shape = RoundedCornerShape(20.dp), color = colors.surface, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("账号信息", fontWeight = FontWeight.Bold, color = colors.primary)
            Text("用户名　${account.username}")
            HorizontalDivider()
            Text(model.lastCheck?.let { "上次验证　$it" } ?: "正在核对账号信息…")
            Text("本次登录有效期为 15 分钟。", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            model.error?.let { Text(it, color = colors.error) }
        }
    }
    Spacer(Modifier.height(24.dp))
    OutlinedButton(onClick = model::refresh, enabled = !model.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Text("刷新账号信息")
    }
    TextButton(onClick = model::logout, enabled = !model.busy, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text("退出登录", color = colors.error)
    }
}
