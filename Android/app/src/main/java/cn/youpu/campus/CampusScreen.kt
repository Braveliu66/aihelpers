package cn.youpu.campus

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.draw.clip
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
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

internal fun startAsGuest(student: Boolean, hasAccount: Boolean, restoring: Boolean = false) =
    student && !hasAccount && !restoring

@Composable
fun CampusScreen(model: CampusModel) {
    var guestEntry by rememberSaveable { mutableStateOf(BuildConfig.STUDENT_API) }
    // 先恢复原账号，避免启动时短暂切到访客并停止原账号的专注计时。
    val guest = startAsGuest(guestEntry, model.account != null, model.restoring)
    if (enteredCampus(model.account != null, model.preview, guest)) {
        CampusTabs(model, guest) { model.closeJournal(); guestEntry = false }
        if (model.academic && model.stage in listOf("choose", "selected", "code")) {
            AlertDialog(
                onDismissRequest = model::leaveSchool,
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        SchoolChallenge(model)
                    }
                },
                confirmButton = {}
            )
        }
        return
    }
    if (model.restoring) return
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(
        listOf(colors.primaryContainer,colors.background,colors.surface))).safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 500.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 18.dp)) {
            if (model.stage.isEmpty()) {
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))) {
                    Image(painterResource(R.drawable.mint_coast), null, Modifier.fillMaxWidth().aspectRatio(2.55f),
                        contentScale = ContentScale.Crop)
                    Row(Modifier.align(Alignment.CenterStart).padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                        Image(painterResource(R.drawable.wenxiaodong), null, Modifier.size(44.dp).clip(RoundedCornerShape(13.dp)))
                        Text("问小懂", Modifier.padding(start = 10.dp), fontWeight = FontWeight.Bold, fontSize = 26.sp,
                            color = Color(0xFF0E2731))
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
            Column(Modifier.fillMaxWidth().background(colors.surface.copy(alpha=.94f), RoundedCornerShape(24.dp))
                .animateContentSize().padding(16.dp)) {
                if (model.stage.isNotEmpty()) SchoolChallenge(model)
                else LoginForm(model) { guestEntry = true }
            }
        }
    }
}

@Composable
private fun LoginForm(model: CampusModel, preview: () -> Unit) {
    var school by rememberSaveable { mutableStateOf(true) }
    var consent by remember { mutableStateOf(false) }
    var register by rememberSaveable { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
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
        if (granted && password.isNotEmpty()) {
            if (school) model.schoolLogin(name, password) else model.enter(name, password, register)
        }
        else if (!granted) model.error = "请允许访问附近设备，才能连接电脑热点上的服务。"
    }
    fun submit() {
        if (model.busy) return
        if (school && BuildConfig.STUDENT_API && !consent) {
            model.error = "请先阅读并同意《教务登录与同步说明》。"
            return
        }
        focus.clearFocus()
        show = false
        model.error = if (school) {
            if (!name.trim().matches(Regex("[0-9]{4,32}")) || password.isBlank()) "请填写学号和教务密码。" else null
        } else accountError(name, password, if (register) confirmation else null)
        if (model.error != null) return
        if (!BuildConfig.PAIRED_API && !BuildConfig.STUDENT_API && Build.VERSION.SDK_INT >= 37 &&
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        else if (school) model.schoolLogin(name, password) else model.enter(name, password, register)
    }
    Row(Modifier.fillMaxWidth().background(colors.surfaceVariant, shape).padding(4.dp)) {
        for ((key, title) in listOf(true to "教务处登录", false to "账号登录")) {
            val active = school == key
            Surface(
                onClick = {
                    if (!active && !model.busy) {
                        focus.clearFocus()
                        school = key
                        consent = false
                        register = false
                        name = ""; password = ""; confirmation = ""; show = false
                        model.error = null
                    }
                },
                color = animateColorAsState(if (active) colors.surface else Color.Transparent, label = "登录方式").value,
                contentColor = if (active) colors.primary else colors.onSurfaceVariant,
                shape = shape, modifier = Modifier.weight(1f).mintPress()
            ) {
                Box(Modifier.heightIn(min = 46.dp), contentAlignment = Alignment.Center) {
                    Text(title, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    if (school) Row(Modifier.fillMaxWidth().padding(vertical = 6.dp, horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(R.drawable.ic_landmark)
        Text("哈尔滨工业大学（威海）", Modifier.padding(start = 10.dp))
    } else if (register) Text("创建问小懂账号 · 用户名可用汉字、字母、数字、下划线和短横线。")
    val fields = OutlinedTextFieldDefaults.colors(
        unfocusedContainerColor = colors.surfaceVariant.copy(alpha = .52f),
        unfocusedBorderColor = colors.outlineVariant.copy(alpha = .45f)
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        name, { name = it; model.error = null }, leadingIcon = { Glyph(R.drawable.ic_user_round) }, colors = fields,
        placeholder = { Text(if (school) "教务处账号（学号）" else "用户名（3–32 个字符）") }, enabled = !model.busy, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (school) KeyboardType.Number else KeyboardType.Text, imeAction = ImeAction.Next, autoCorrectEnabled = false),
        shape = shape, modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(10.dp))
    OutlinedTextField(
        password, { password = it; model.error = null }, leadingIcon = { Glyph(R.drawable.ic_lock_keyhole) }, colors = fields,
        placeholder = { Text(if (school) "教务处密码" else "密码（8–128 个字符）") }, enabled = !model.busy, singleLine = true,
        trailingIcon = { IconButton({ show = !show }) { Glyph(if (show) R.drawable.ic_eye_off else R.drawable.ic_eye, if (show) "隐藏密码" else "显示密码") } },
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
    if (school) {
        var showNotice by remember { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (BuildConfig.STUDENT_API) {
                Checkbox(consent, { consent = it; model.error = null }, enabled = !model.busy)
                Text("我已阅读并同意", style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(onClick = { showNotice = true }, contentPadding = PaddingValues(0.dp)) {
                Text("《教务登录与同步说明》")
            }
        }
        if (showNotice) {
            AlertDialog(
                onDismissRequest = { showNotice = false },
                title = { Text("教务登录与同步说明") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (BuildConfig.STUDENT_API) {
                            Text("问小懂由学生开发，非学校官方应用。请仅使用本人账号。开发者的个人服务器会接收学号、密码和验证码，代为登录并保存校方会话和同步资料。退出手机不会删除服务器上的资料。")
                            Text("HTTPS 请求优先由 Sealos 北京的 FRP 转发加密流量。连接失败时自动改用 Cloudflare，届时 Cloudflare 会解密请求并加密转发。")
                        }
                        Text("登录后自动同步并保存个人资料、课表、考试、学分绩、成绩、学习进度、四六级和创新学分。AI 读取需另行授权。账号和密码在手机加密保存，退出即删除。")
                        Text("每天首次有人进入新教务平台时，系统会用该次登录自动同步空教室。公共库只保存校区、教室和空闲时段，不保存个人信息。")
                    }
                },
                confirmButton = { TextButton({ showNotice = false }) { Text("关闭") } }
            )
        }
    }
    Spacer(Modifier.height(14.dp))
    Button(onClick = ::submit, enabled = !model.busy, shape = shape,
        modifier = Modifier.fillMaxWidth().mintPress().heightIn(min = 52.dp)) {
        Text(if (model.busy) "正在连接…" else if (school) "教务处登录" else if (register) "注册并登录" else "登录",
            fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
    }
    FilledTonalButton(preview, enabled = !model.busy, shape = shape,
        modifier = Modifier.fillMaxWidth().mintPress().padding(top = 8.dp).heightIn(min = 48.dp)) { Text("先体验一下") }
    if (!school && (!BuildConfig.PAIRED_API || BuildConfig.STUDENT_API)) Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        Text(if (register) "已有账号？" else "还没有账号？", color = colors.onSurfaceVariant)
        TextButton(onClick = ::changeMode, enabled = !model.busy) { Text(if (register) "去登录" else "注册账号") }
    }
}
