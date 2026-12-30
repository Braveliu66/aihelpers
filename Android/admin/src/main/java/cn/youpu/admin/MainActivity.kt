package cn.youpu.admin

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.random.Random

internal val Green = Color(0xFF12684F)
internal val Mint = Color(0xFFE3F4E8)
internal val Ink = Color(0xFF14382D)
internal val publishedTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai"))
internal enum class InboxTab(val label: String) {
    REVIEW("待审核"), POSTS("帖子管理"), REPORTS("用户举报"), FEEDBACK("用户反馈")
}

class MainActivity : ComponentActivity() {
    private val screen by lazy { ComposeView(this) }
    private var destination by mutableStateOf<String?>(null)

    private fun notification(intent: Intent) = intent.action?.takeIf { it == OPEN_FEEDBACK || it == OPEN_REVIEW }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        notification(intent)?.let { destination = it }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        destination = if (savedInstanceState == null) notification(intent) else savedInstanceState.getString("destination")
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(screen)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("destination", destination)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        screen.setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary=Green, secondaryContainer=Mint,
                background=Color(0xFFF5F8F5), onBackground=Ink, surface=Color.White)) {
                Surface(Modifier.fillMaxSize(), color=MaterialTheme.colorScheme.background) {
                    ReviewApp(remember { Device(applicationContext) }, destination) { destination = null }
                }
            }
        }
    }

    override fun onStop() {
        // 后台可能不再绘制下一帧。立即释放正文、确认框和前台连接。
        screen.setContent {}
        screen.disposeComposition()
        super.onStop()
    }
}

@Composable
private fun ReviewApp(device: Device, destination: String?, consume: () -> Unit) {
    val context = LocalContext.current
    var ready by remember { mutableStateOf(false) }
    var token by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf("") }
    var notificationsOn by remember { mutableStateOf(device.notificationsEnabled()) }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsOn = device.notificationsEnabled()
    }
    DisposableEffect(Unit) {
        foreground = true
        context.getSystemService(NotificationManager::class.java).cancelAll()
        onDispose { foreground = false }
    }
    LaunchedEffect(Unit) {
        try { token = withContext(Dispatchers.IO) { device.load() } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { notice = "无法读取本机授权，请重新配对。" }
        if (token == null) consume()
        ready = true
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal=20.dp)) {
        if (!ready) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        val current = token
        if (current == null) {
            PairPhone(notice) { code ->
                val newToken = request("pair",data=JSONObject().put("code",code)).getString("token")
                withContext(Dispatchers.IO) { device.save(newToken) }
                token = newToken
                notice = ""
                if (Build.VERSION.SDK_INT >= 33 &&
                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        } else {
            LaunchedEffect(current) { device.schedule() }
            Inbox(device, current, notice, { notice = it }, notificationsOn, destination, consume) {
                consume()
                token = null
                notice = "本机授权已失效，请在管理后台重新配对。"
                withContext(NonCancellable + Dispatchers.IO) { device.clear() }
            }
        }
    }
}

@Composable
private fun PairPhone(notice: String, pair: suspend (String) -> Unit) {
    var code by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.verticalScroll(rememberScrollState()).padding(top=64.dp),
        verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Text("问小懂管理",style=MaterialTheme.typography.headlineLarge, fontWeight=FontWeight.Bold)
        Text("在电脑管理后台打开「安全设置 → 配对审核手机」，核验密码与动态码后，将一次性配对码输入下方。")
        OutlinedTextField(code,{ code=it.lowercase().filter { c -> c in "0123456789abcdef" }.take(32) },
            Modifier.fillMaxWidth(),label={ Text("32 位配对码") }, supportingText={ Text("5 分钟内有效    "+code.length+"/32") },
            visualTransformation=PasswordVisualTransformation(),singleLine=true,enabled=!busy)
        Button(enabled=!busy && code.length==32, modifier=Modifier.fillMaxWidth().height(52.dp), onClick={
            busy=true
            scope.launch {
                try { pair(code) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    problem = when ((e as? ResponseError)?.status) {
                        401 -> "配对码无效、已使用或已过期。"
                        404 -> "手机审核服务尚未开放。"
                        else -> "未能确认配对。请先在电脑查看设备状态，已配对时撤销后重新签发。"
                    }
                } finally { busy=false }
            }
        }) { Text(if (busy) "正在配对…" else "配对这部手机") }
        Text(problem.ifEmpty { notice },color=MaterialTheme.colorScheme.error)
        Text("普通管理员可审核投稿、管理帖子。超级管理员还可处理举报、申诉，查看用户反馈和服务器资源。原文和图片不会保存在手机上。",
            style=MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ColumnScope.Inbox(device: Device, token: String, notice: String, say: (String) -> Unit,
                              notificationsOn: Boolean, destination: String?, consume: () -> Unit, revoked: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var queue by remember { mutableStateOf(Queue()) }
    var connection by remember { mutableStateOf("正在连接…") }
    var online by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<Pair<Item,JSONObject>?>(null) }
    var results by remember { mutableStateOf<List<JSONObject>?>(null) }
    var resources by remember { mutableStateOf(false) }
    fun back() { detail=null; results=null; resources=false }
    var refresh by remember { mutableIntStateOf(0) }
    var tab by rememberSaveable { mutableStateOf(InboxTab.REVIEW) }
    var refreshList by remember { mutableIntStateOf(0) }
    fun perform(block: suspend () -> Unit) {
        if (!online || busy) return
        busy=true
        say("")
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                when ((e as? ResponseError)?.status) {
                    401 -> revoked()
                    409 -> { detail=null; say("这份稿件已经变更或处理。") }
                    else -> say("未能读取最新状态，请稍后重试。")
                }
            } finally { busy=false }
        }
    }
    LaunchedEffect(refresh) {
        var backoff=1000L
        while (isActive) {
            try {
                updates(token).collect { event ->
                    val fresh = queue.update(event)
                    val added = device.remember(fresh)
                    if (online && fresh.role != queue.role) {
                        back()
                        tab=InboxTab.REVIEW
                        say("")
                    }
                    queue=fresh
                    if (!fresh.canManagePosts || (tab == InboxTab.FEEDBACK && fresh.feedback == null) ||
                        (tab == InboxTab.REPORTS && fresh.reports == null)) tab=InboxTab.REVIEW
                    online=true
                    connection="实时更新"
                    backoff=1000L
                    if (added>0) say("新增 $added 条待审内容")
                    if (detail?.first?.let { it.key !in fresh.keys } == true) detail=null
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                online=false
                queue=queue.copy(feedback=null, reports=null)
                back()
                when ((e as? ResponseError)?.status) {
                    401 -> { revoked(); return@LaunchedEffect }
                    404 -> { connection="手机审核服务尚未开放"; return@LaunchedEffect }
                    else -> connection="连接中断，正在重连…"
                }
                delay(backoff + Random.nextLong(500))
                backoff=(backoff*2).coerceAtMost(30_000L)
            }
        }
    }
    val selected=detail
    val history=results
    val home=selected==null && history==null && !resources
    // 通知仅指明目标页。连接成功后依据本次授权决定是否打开。
    LaunchedEffect(destination, online, busy) {
        if (online && !busy && (destination == OPEN_FEEDBACK || destination == OPEN_REVIEW)) {
            back()
            tab = if (destination == OPEN_FEEDBACK && queue.feedback != null) InboxTab.FEEDBACK else InboxTab.REVIEW
            consume()
        }
    }
    val summary = queue.feedback
    val reports = queue.reports
    suspend fun restricted(status: Int) {
        back()
        if (status == 401) return revoked()
        tab=InboxTab.REVIEW
        queue=queue.copy(role="admin", feedback=null, reports=null)
        device.remember(queue)
        say("管理员权限已变化，正在重新核对。")
        refresh++
    }
    BackHandler(!home || tab != InboxTab.REVIEW) {
        if (!busy) {
            if (home) tab=InboxTab.REVIEW else back()
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically) {
        if (!home) TextButton(onClick={back()},enabled=!busy) { Text("返回") }
        Column(Modifier.weight(1f)) {
            Text(when { selected!=null -> categories.getValue(selected.first.kind)
                history!=null -> "处理结果"; resources -> "服务器资源"; else -> "问小懂管理" },
                style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
            if (home && online) Text(if (queue.superAdmin) "超级管理员" else "普通管理员",
                style=MaterialTheme.typography.labelMedium,color=Green)
        }
        if (home) {
            val muted = remember(summary != null, notificationsOn) {
                if (notificationsOn) device.mutedChannel(summary != null) else null
            }
            if (!notificationsOn || muted != null) NotificationSettings(muted)
            if (!online) TextButton({ refresh++ }) { Text("重连") }
            else if (tab != InboxTab.REVIEW) TextButton({ refreshList++ }) { Text("刷新") }
            else TextButton({ perform { results=request("results",token).getJSONArray("items").rows() } },
                enabled=!busy) { Text("处理结果") }
        }
    }
    if (home && online && queue.canManagePosts) {
        InboxTabs(tab, summary?.unread, reports?.total, !busy) { tab=it; say("") }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (notice.isNotBlank()) Surface(Modifier.fillMaxWidth().padding(bottom=10.dp),
        shape=RoundedCornerShape(12.dp),color=Mint) {
        Text(notice,Modifier.padding(12.dp),color=Ink)
    }
    when {
        selected!=null && online -> key(selected.first.key) {
            val item=selected.first
            Detail(item.kind,selected.second,busy) { action, reason -> perform {
                val decision = item.request().put("action",action).put("reason",reason)
                val completed = try {
                    request("decision",token,decision).getString("action")
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (e is ResponseError && e.status in 400..499) throw e
                    // 连接中断时只查处理记录，不重放提交。
                    detail=null
                    say("提交结果待确认，请查看处理结果。")
                    val recent = try { request("results",token) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        if (e is ResponseError && e.status==401) throw e
                        return@perform
                    }
                    recent.getJSONArray("items").rows().find { Item(it).key==item.key }
                        ?.getString("action") ?: return@perform
                }
                queue=queue.remove(item)
                detail=null
                say(when {
                    completed=="approve" -> "已通过审核"
                    item.kind=="errand" -> "已退回，委托人可查看原因"
                    else -> "已退回修改"
                })
            } }
        }
        history!=null && online -> Results(history)
        resources && queue.canViewResources(online) -> ResourceScreen(token, ::restricted)
        online && tab == InboxTab.POSTS && queue.canManagePosts -> PostsScreen(token, refreshList, revoked)
        online && tab == InboxTab.FEEDBACK && summary != null -> FeedbackScreen(token, summary, refreshList, ::restricted)
        online && tab == InboxTab.REPORTS && reports != null -> ReportsScreen(token, reports, refreshList, ::restricted)
        else -> Pending(queue,connection,online && !busy, openResources = if (queue.canViewResources(online)) {
            { resources=true; say("") }
        } else null) { item -> perform {
            val content=request("detail",token,item.request())
            if (online && item.key in queue.keys) detail=item to content
        } }
    }
}

@Composable
private fun NotificationSettings(channel: String?) {
    val context = LocalContext.current
    TextButton({
        val intent = if (channel == null) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            else Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_CHANNEL_ID, channel)
        try {
            context.startActivity(intent.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        } catch (_: ActivityNotFoundException) {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
        }
    }, contentPadding=PaddingValues(horizontal=8.dp)) { Text("开启通知") }
}

@Composable
internal fun PageButtons(page: Int, hasMore: Boolean, enabled: Boolean, change: (Int) -> Unit) {
    if (!hasMore && page == 1) return
    Row(Modifier.fillMaxWidth().padding(bottom=6.dp), horizontalArrangement=Arrangement.SpaceBetween,
        verticalAlignment=Alignment.CenterVertically) {
        TextButton({ change(page-1) }, enabled=enabled && page > 1) { Text("上一页") }
        Text("第 $page 页", style=MaterialTheme.typography.bodySmall, color=Ink)
        TextButton({ change(page+1) }, enabled=enabled && hasMore) { Text("下一页") }
    }
}

@Composable
private fun Pending(queue: Queue, connection: String, enabled: Boolean, openResources: (() -> Unit)?, open:(Item)->Unit) {
    var filter by remember { mutableStateOf("") }
    var now by remember { mutableLongStateOf(Instant.now().epochSecond) }
    LaunchedEffect(Unit) { while(isActive) { delay(30_000); now=Instant.now().epochSecond } }
    val counts=queue.items.groupingBy { it.kind }.eachCount()
    val visible = queue.items.filter { filter.isEmpty() || it.kind==filter }
    Surface(shape=RoundedCornerShape(22.dp),color=Ink) {
        Row(Modifier.fillMaxWidth().padding(22.dp),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("待审核",color=Mint)
                Text(queue.items.size.toString(),style=MaterialTheme.typography.displaySmall,
                    color=Color.White,fontWeight=FontWeight.Bold)
            }
            Column(horizontalAlignment=Alignment.End) {
                Text(connection,color=Mint,style=MaterialTheme.typography.bodySmall)
                if (openResources != null) TextButton(onClick=openResources,enabled=enabled,
                    contentPadding=PaddingValues(0.dp)) {
                    Text("服务器资源  ›",color=Color.White,fontWeight=FontWeight.SemiBold)
                }
            }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical=8.dp),
        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        (mapOf("" to "全部")+categories).forEach { (kind,label) ->
            FilterChip(filter==kind,{filter=kind},{ Text(if(kind.isEmpty()) label else "$label ${counts[kind] ?: 0}") })
        }
    }
    LazyColumn(verticalArrangement=Arrangement.spacedBy(10.dp)) {
        if (visible.isEmpty()) item { Text(if (enabled) "暂无待审内容" else connection,Modifier.padding(16.dp)) }
        items(visible,key={it.key}) { item ->
            val minutes=((now-item.created)/60).coerceAtLeast(0)
            val wait=when { minutes<1 -> "刚刚提交"; minutes<60 -> "等待 $minutes 分钟"
                else -> "等待 ${minutes/60} 小时 ${minutes%60} 分钟" }
            Surface(onClick={open(item)},enabled=enabled,shape=RoundedCornerShape(16.dp)) {
                Row(Modifier.fillMaxWidth().padding(18.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(categories.getValue(item.kind),fontWeight=FontWeight.SemiBold)
                        Text("#${item.id.takeLast(6)}  ·  ${item.version.takeLast(8)}",
                            style=MaterialTheme.typography.bodySmall,color=Color.DarkGray)
                    }
                    Text("$wait   ›",color=Green,style=MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun Results(records: List<JSONObject>) {
    val format = remember { DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault()) }
    Text("本机最近 50 条操作",style=MaterialTheme.typography.bodySmall)
    LazyColumn(Modifier.padding(top=12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        if (records.isEmpty()) item { Text("暂无处理记录") }
        items(records) { row ->
            val item=Item(row)
            val action=if (row.getString("action")=="approve") "已通过" else "已退回"
            Surface(shape=RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text("${categories[item.kind]}  #${item.id.takeLast(6)}  ·  $action",fontWeight=FontWeight.SemiBold)
                    Text(format.format(Instant.ofEpochSecond(row.getLong("at"))) + "    版本 " +
                        item.version.takeLast(8),style=MaterialTheme.typography.bodySmall)
                    row.optString("reason").takeIf { it.isNotBlank() }?.let { Text(it) }
                }
            }
        }
    }
}
