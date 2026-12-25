package cn.youpu.campus

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.*
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.*
import androidx.lifecycle.compose.*
import kotlinx.coroutines.delay
import java.time.*

class FocusActivity : ComponentActivity() {
    private var confirmStop by mutableStateOf<String?>(null)
    private var refreshed by mutableIntStateOf(0)
    private val store by lazy { FocusStore.get(this) }

    override fun onResume() {
        super.onResume()
        refreshed++
        store.submit()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        confirmStop = intent.getStringExtra("stop")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        confirmStop = savedInstanceState?.getString("stop") ?: intent.getStringExtra("stop")
        setContent {
            val dark = isSystemInDarkTheme()
            val palette = if (dark) darkColorScheme(primary = Color(0xFF9DE0C7), onPrimary = Color(0xFF103E39),
                background = Color(0xFF102729), surface = Color(0xFF163333), onSurface = Color(0xFFE5F5EA),
                onSurfaceVariant = Color(0xFFBAD1CA), surfaceVariant = Color(0xFF294847))
            else lightColorScheme(primary = Color(0xFF176355), onPrimary = Color.White,
                background = Color(0xFFFAF8EF), surface = Color(0xFFFFFEF8), onSurface = Color(0xFF133F39),
                onSurfaceVariant = Color(0xFF486760), surfaceVariant = Color(0xFFE1EEE5))
            MaterialTheme(colorScheme = palette) {
                val state by store.view.collectAsStateWithLifecycle()
                Surface(Modifier.fillMaxSize(), color = palette.background) {
                    state?.let { key(it.owner) { Content(it) } }
                }
            }
        }
    }

    @Composable
    private fun Content(state: FocusView) {
        val t = state.timer
        val c = MaterialTheme.colorScheme
        var page by rememberSaveable { mutableStateOf("番茄专注") }
        var immersive by rememberSaveable { mutableStateOf(false) }
        var restart by remember { mutableStateOf<String?>(null) }
        val canSee = state.canSee
        if (canSee) ObserveUsage(state.owner, page)
        val active = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
        val view = LocalView.current
        val awake = active && t.running && t.phase == Phase.FOCUS && t.prefs.awake
        DisposableEffect(awake) {
            view.keepScreenOn = awake
            onDispose { view.keepScreenOn = false }
        }
        var now by remember(t.revision) { mutableStateOf(moment()) }
        LaunchedEffect(active, t.revision, refreshed) {
            if (!active) return@LaunchedEffect
            while (true) {
                now = moment()
                if (t.running && t.left(now) == 0L) {
                    store.submit()
                    break
                }
                delay(if (t.running) (t.left(now) - 1) % 1000 + 1 else 1000)
            }
        }
        val notify = remember(refreshed) { getSystemService(NotificationManager::class.java).areNotificationsEnabled() }
        val exact = remember(refreshed) { exactAllowed() }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refreshed++; store.submit() }
        var asked by rememberSaveable { mutableStateOf(false) }
        fun permissions() {
            if (!notify && !asked && Build.VERSION.SDK_INT >= 33) {
                asked = true
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                val target = if (!notify) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                else Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))
                if (target.resolveActivity(packageManager) != null) startActivity(target)
                else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
        fun back() {
            when {
                page != "番茄专注" -> page = "番茄专注"
                immersive -> immersive = false
                else -> finish()
            }
        }
        BackHandler { back() }
        Column(Modifier.safeDrawingPadding().fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ back() }) {
                    Box(Modifier.rotate(180f)) { Glyph(R.drawable.ic_chevron_right, "返回", c.onSurface, 24) }
                }
                Text(if (immersive) "" else page, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 20.sp)
                if (page == "番茄专注") {
                    if (canSee && !immersive) {
                        IconButton({ page = "专注统计" }) { Glyph(R.drawable.ic_chart_column, "统计", c.onSurface, 22) }
                        IconButton({ page = "专注设置" }) { Glyph(R.drawable.ic_settings, "设置", c.onSurface, 22) }
                    }
                    TextButton({ immersive = !immersive }) { Text(if (immersive) "退出沉浸" else "沉浸") }
                }
            }
            when {
                page == "专注设置" && canSee -> FocusSettings(t.prefs, notify, exact, ::permissions) {
                    store.submit(prefs = it, revision = t.revision)
                    back()
                }
                page == "专注统计" && canSee -> {
                    val records by produceState<List<FocusRecord>?>(null, state.version) { value = store.history(state.owner) }
                    records?.let { list -> FocusStats(list) { store.submit(delete = it, revision = t.revision) } }
                }
                else -> {
                    BoxWithConstraints(Modifier.weight(1f).widthIn(max = 1100.dp).fillMaxWidth()) {
                        val wide = maxWidth > maxHeight && maxWidth > 540.dp
                        val height = maxHeight
                        val dial: @Composable () -> Unit = {
                            CoastDial(t, now, active, state.achievement, Modifier.fillMaxWidth()
                                .height(if (wide) height else (height * if (immersive) .69f else .51f).coerceIn(275.dp, 500.dp)))
                        }
                        val actions: @Composable () -> Unit = {
                            Column(Modifier.padding(horizontal = 22.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Spacer(Modifier.height(2.dp))
                                FocusActions(t, {
                                    if (t.primary == Action.START && !notify && !asked && Build.VERSION.SDK_INT >= 33) permissions()
                                    store.submit(t.primary, t.revision)
                                }, { confirmStop = t.revision }, { restart = t.revision }, { store.submit(Action.SKIP, t.revision) })
                                if (!immersive) {
                                    if (canSee) {
                                        val zone = ZoneId.systemDefault()
                                        val today = Instant.ofEpochMilli(now.wall).atZone(zone).toLocalDate()
                                        val total by produceState(DayTotal(), state.version, today, zone) {
                                            value = store.total(state.owner, today, zone) ?: DayTotal()
                                        }
                                        TodayFocus(total, t.prefs.goal) { page = "专注统计" }
                                    } else Text("重新登录原账号后可查看统计与设置", color = c.onSurfaceVariant)
                                    if (!notify || !exact) TextButton({ permissions() }) {
                                        Text(if (!notify) "通知已关闭 · 开启到点提醒 ›" else "后台提醒可能延迟 · 开启准时提醒 ›", fontSize = 13.sp)
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                            }
                        }
                        if (wide) Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1.15f)) { dial() }
                            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { actions() }
                        } else Column(Modifier.verticalScroll(rememberScrollState())) { dial(); actions() }
                    }
                }
            }
        }
        val reset = restart != null
        val expected = restart ?: confirmStop
        fun dismiss() { restart = null; confirmStop = null }
        if (expected == t.revision && t.status != Status.IDLE) {
            AlertDialog(onDismissRequest = ::dismiss, title = { Text(if (reset) "重新开始专注？" else "结束本轮？") },
                text = { Text("已专注的时间会保留，未完成的专注不计入番茄数。") },
                confirmButton = { TextButton({
                    store.submit(if (reset) Action.RESTART else Action.STOP, expected)
                    dismiss()
                }) { Text(if (reset) "重新开始" else "确认结束") } },
                dismissButton = { TextButton(::dismiss) { Text("取消") } })
        }
    }
}

@Composable
private fun FocusActions(t: FocusTimer, primary: () -> Unit, stop: () -> Unit, restart: () -> Unit, skip: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) .98f else 1f, tween(if (pressed) 80 else 220))
    val c = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(t.prefs.mode.title, fontSize = 13.sp, color = c.onSurfaceVariant)
        Spacer(Modifier.width(4.dp))
        repeat(t.prefs.every) {
            Box(Modifier.size(if (it == t.round - 1) 10.dp else 7.dp)
                .background(if (it < t.round) c.primary else c.onSurface.copy(alpha = .17f), CircleShape))
        }
        Text("  ${t.round} / ${t.prefs.every}", fontSize = 13.sp, color = c.onSurfaceVariant)
    }
    Button(primary, Modifier.fillMaxWidth().heightIn(min = 58.dp).scale(scale), interactionSource = source) {
        AnimatedContent(t.label, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) }) {
            Text(it, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
    }
    if (t.status != Status.IDLE) Row {
        TextButton(stop) { Text("结束") }
        if (t.phase != Phase.FOCUS) TextButton(skip) { Text("跳过休息") }
        TextButton(restart) { Text("重新开始") }
    }
}

@Composable
private fun TodayFocus(total: DayTotal, goal: Int, open: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.surfaceVariant)
        .clickable(onClick = open).padding(horizontal = 18.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("今日专注", color = c.onSurfaceVariant, fontSize = 13.sp)
                Text(durationText(total.ms), fontWeight = FontWeight.Bold, fontSize = 19.sp)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("每日目标", color = c.onSurfaceVariant, fontSize = 13.sp)
                Text("${total.count} / $goal 个", fontWeight = FontWeight.Bold, fontSize = 19.sp)
            }
            Glyph(R.drawable.ic_chevron_right, size = 18)
        }
        Spacer(Modifier.height(10.dp))
        LinearProgressIndicator(progress = { (total.count.toFloat() / goal).coerceAtMost(1f) }, modifier = Modifier.fillMaxWidth())
    }
}
