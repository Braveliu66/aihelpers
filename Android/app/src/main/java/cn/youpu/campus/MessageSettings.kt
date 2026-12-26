package cn.youpu.campus

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalTime

@Composable
private fun NotificationSwitch(title: String, value: Boolean, enabled: Boolean = true, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f))
        Switch(value, set, enabled = enabled)
    }
}

@Composable
internal fun MessageSettings(app: Application, owner: String, back: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val prefs = remember(owner) { MessagePrefs(app, owner) }
    val data = prefs.data
    val daily = remember(owner) { DailyState(DailyDevice(app, owner)) }
    val scope = rememberCoroutineScope()
    val manager = app.getSystemService(NotificationManager::class.java)
    var permitted by remember { mutableStateOf(manager.areNotificationsEnabled()) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permitted = manager.areNotificationsEnabled()
    }
    var revision by remember(owner) { mutableIntStateOf(0) }
    var saving by remember(owner) { mutableStateOf(false) }
    var error by remember(owner) { mutableStateOf("") }
    var editing by remember { mutableStateOf<String?>(null) }
    val signedIn = app.currentMessages(owner)
    DisposableEffect(data) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        data.registerOnSharedPreferenceChangeListener(listener)
        onDispose { data.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LaunchedEffect(owner, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            permitted = manager.areNotificationsEnabled()
            if (signedIn) daily.refresh(detail = false, home = false)
        }
    }
    fun refresh() {
        scope.launch {
            try { checkReminders(app, owner, setOf("local")) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "设置已保存，暂时无法更新定时提醒。" }
        }
    }
    fun toggle(key: String, value: Boolean) {
        data.edit().putBoolean(key, value).apply()
        refresh()
    }
    BackHandler { back() }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(back) { Text("返回") }
                Text("消息通知", style = MaterialTheme.typography.titleLarge)
            }
            if (!signedIn) {
                Text("登录后可以管理个人消息与通知。")
                return@Column
            }
            val scroll = rememberScrollState()
            Column(Modifier.weight(1f).widthIn(max = 640.dp).fillMaxWidth().verticalScroll(scroll)
                .padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (permitted) "系统通知已开启" else "系统通知未开启", fontWeight = FontWeight.Bold)
                Text("开关控制本机系统通知，关闭后仍可在消息中心查看。锁屏不显示敏感正文。",
                    style = MaterialTheme.typography.bodySmall)
                if (!permitted && Build.VERSION.SDK_INT >= 33) Button({
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }) { Text("允许系统通知") }
                TextButton({
                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName))
                }) { Text("打开系统通知设置") }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                val options = remember(revision, owner) { data.all }
                messageTypes.entries.groupBy { messageCategory(it.key) }.forEach { (category, types) ->
                    HorizontalDivider()
                    Text(category, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    for ((type, label) in types) {
                        if (type == "daily") {
                            val subscription = daily.status
                            NotificationSwitch("订阅 AI 日报", subscription?.subscribed == true,
                                !daily.busy && subscription != null) { on ->
                                scope.launch { daily.subscribe(on) }
                            }
                            if (daily.error.isNotBlank()) Text(daily.error, color = MaterialTheme.colorScheme.error)
                            if (subscription?.subscribed == true) {
                                NotificationSwitch("AI 日报新刊提醒", daily.alerts, !daily.busy) {
                                    daily.toggleAlerts(it)
                                    if (it && daily.blocked) error = "请先在系统中允许 AI 日报通知。"
                                    else error = ""
                                }
                            }
                        } else NotificationSwitch(label, options["on-$type"] as? Boolean ?: prefs.enabled(type)) {
                            toggle("on-$type", it)
                        }
                        if (type in listOf("course", "exam", "task")) {
                            val minutes = (options["minutes-$type"] as? String) ?: prefs.minutes(type).joinToString(",")
                            TextButton({ editing = type }) { Text("提前 ${minutes.replace(",", "、")} 分钟 ›") }
                            if (type == "course") CourseTimes(app, owner)
                        }
                    }
                }
                HorizontalDivider()
                Text("免打扰", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                val night = options["night"] == true
                NotificationSwitch("自定义时段", night) { toggle("night", it) }
                if (night) Row {
                    for ((name, fallback) in listOf("start" to 1320, "end" to 420)) {
                        val now = LocalTime.ofSecondOfDay(((options[name] as? Int) ?: fallback) * 60L)
                        TextButton({
                            TimePickerDialog(context, { _, h, m ->
                                data.edit().putInt(name, h * 60 + m).apply()
                                refresh()
                            }, now.hour, now.minute, true).show()
                        }) { Text((if (name == "start") "开始 " else "结束 ") + now) }
                    }
                }
                NotificationSwitch("上课期间", options["inClass"] == true) { toggle("inClass", it) }
                NotificationSwitch("专注期间", options["focus"] != false) { toggle("focus", it) }
                NotificationSwitch("允许重要提醒打扰", options["urgent"] == true) { toggle("urgent", it) }
                Text("上课期间依赖已设置的课程时间。重要提醒仍遵守手机系统的通知设置。",
                    style = MaterialTheme.typography.bodySmall)
                HorizontalDivider()
                Text("管理员通知与回执", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Text("问小懂可使用已获准的学校、学院、年级和专业匹配通知。管理员可以查看本人收到管理员通知的账号、送达及阅读时间。关闭定向后仍可接收全体公告和指定账号通知。")
                NotificationSwitch("按学籍接收定向通知", options["targeting"] != false, !saving) {
                    saving = true
                    error = ""
                    scope.launch {
                        try { changeTargeting(app, owner, it) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { error = "定向通知设置未能同步，请联网后核对。" }
                        finally { saving = false }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
    editing?.let { type ->
        var value by remember(type) { mutableStateOf(prefs.minutes(type).joinToString(",")) }
        val values = value.replace('，', ',').split(',').map { it.trim().toIntOrNull() }
        val valid = values.all { it != null && it >= 0 }
        AlertDialog(onDismissRequest = { editing = null }, title = { Text("${messageTypes[type]} · 提前时间") },
            text = { OutlinedTextField(value, { value = it }, label = { Text("提前分钟数") }, isError = !valid,
                supportingText = { Text("多个时间用逗号隔开。0 表示到时提醒。") }) },
            confirmButton = {
                TextButton({
                    data.edit().putString("minutes-$type", values.filterNotNull().distinct().sortedDescending().joinToString(",")).apply()
                    refresh()
                    editing = null
                }, enabled = valid) { Text("保存") }
            }, dismissButton = { TextButton({ editing = null }) { Text("取消") } })
    }
}
