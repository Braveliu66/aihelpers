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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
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
            val state by store.view.collectAsStateWithLifecycle()
            MintTheme(state?.owner ?: GUEST) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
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
        val journal = state.journal?.get()?.takeIf { canSee && it.owner == state.owner && it.canRecordProgress }
        var edit by remember(journal) { mutableStateOf<FocusRecord?>(null) }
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
            MintTopBar(if (immersive) "" else page, ::back) {
                if (page == "番茄专注") {
                    if (canSee && !immersive) {
                        MintIcon(R.drawable.ic_chart_column, "统计") { page = "专注统计" }
                        MintIcon(R.drawable.ic_settings, "设置") { page = "专注设置" }
                    }
                    TextButton({ immersive = !immersive }, Modifier.mintPress()) {
                        Text(if (immersive) "退出沉浸" else "沉浸")
                    }
                }
            }
            when {
                page == "专注设置" && canSee -> FocusSettings(t.prefs, notify, exact, ::permissions) {
                    store.submit(prefs = it, revision = t.revision)
                    back()
                }
                page == "专注统计" && canSee -> {
                    val records by produceState<List<FocusRecord>?>(null, state.version) { value = store.history(state.owner) }
                    records?.let { list ->
                        FocusStats(list,journal,{ edit = it }) { store.submit(delete = it, revision = t.revision) }
                    }
                }
                else -> {
                    BoxWithConstraints(Modifier.weight(1f).widthIn(max = 1100.dp).fillMaxWidth()) {
                        val wide = maxWidth > maxHeight && maxWidth > 540.dp
                        val height = maxHeight
                        val dialHeight by animateDpAsState(if (wide) height else
                            (height * if (immersive) .69f else .51f).coerceIn(275.dp, 500.dp),
                            spring(dampingRatio = .83f, stiffness = 320f))
                        val dial: @Composable () -> Unit = {
                            CoastDial(t, now, active, state.achievement, Modifier.fillMaxWidth().height(dialHeight))
                        }
                        val actions: @Composable () -> Unit = {
                            Column(Modifier.padding(horizontal = 18.dp).animateContentSize(), horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Spacer(Modifier.height(2.dp))
                                FocusActions(t, {
                                    if (t.primary == Action.START && !notify && !asked && Build.VERSION.SDK_INT >= 33) permissions()
                                    store.submit(t.primary, t.revision)
                                }, { confirmStop = t.revision }, { restart = t.revision }, { store.submit(Action.SKIP, t.revision) })
                                val latest = state.latest
                                if (journal != null && latest != null) Row {
                                    FilledTonalButton({ edit = latest }) { Text("记进度与分配时间") }
                                    TextButton({ store.dismissProgress(latest.id) }) { Text("跳过") }
                                }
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
        if (journal != null) {
            edit?.let { record ->
                StudyProgressDialog(journal,focus=record,close={ edit = null; store.dismissProgress(record.id) })
            }
            JournalErrors(journal)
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
    val c = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(t.prefs.mode.title, fontSize = 13.sp, color = c.onSurfaceVariant)
        Spacer(Modifier.width(4.dp))
        repeat(t.prefs.every) {
            val width by animateDpAsState(if (it == t.round - 1) 18.dp else 7.dp)
            Box(Modifier.width(width).height(7.dp)
                .background(if (it < t.round) c.primary else c.onSurface.copy(alpha = .17f), CircleShape))
        }
        Text("  ${t.round} / ${t.prefs.every}", fontSize = 13.sp, color = c.onSurfaceVariant)
    }
    Button(primary, Modifier.fillMaxWidth().heightIn(min = 56.dp).mintPress()) {
        AnimatedContent(t.label, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) }) {
            Text(it, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
    }
    if (t.status != Status.IDLE) Row {
        TextButton(stop, Modifier.mintPress()) { Text("结束", color = c.error) }
        if (t.phase != Phase.FOCUS) TextButton(skip, Modifier.mintPress()) { Text("跳过休息") }
        TextButton(restart, Modifier.mintPress()) { Text("重新开始") }
    }
}

@Composable
private fun TodayFocus(total: DayTotal, goal: Int, open: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val progress by animateFloatAsState((total.count.toFloat() / goal).coerceAtMost(1f), tween(450))
    Column(Modifier.fillMaxWidth().mintPress().clip(RoundedCornerShape(22.dp)).background(c.surface)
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
            Spacer(Modifier.width(8.dp))
            Glyph(R.drawable.mint_chevron_right, tint = c.onSurfaceVariant, size = 16)
        }
        Spacer(Modifier.height(10.dp))
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
    }
}
