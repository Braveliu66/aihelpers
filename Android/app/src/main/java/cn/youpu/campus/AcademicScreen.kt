package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

private val zone = ZoneId.of("Asia/Shanghai")
private val stamp = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(zone)
private fun String.instant() = runCatching { OffsetDateTime.parse(this).toInstant() }.getOrNull()

internal fun schoolJobStatus(job: JSONObject): String = when {
    job.optString("reason") == "gender_unverified" -> "教务性别未核实，保留已有资料。请稍后重新同步个人信息。"
    job.optString("reason") == "term_not_open" -> if (job.optString("section") == "exams")
        "相邻学期补考未开放，已保留本学期考试" else "部分学期尚未开放"
    else -> when (job.optString("state")) {
        "done" -> "已完成"
        "partial" -> "部分完成"
        "queued" -> "等待同步"
        "running" -> "同步中"
        "verification" -> "需重新验证"
        "cancelled" -> "已取消"
        else -> "未能更新，保留上次核实结果"
    }
}

private fun schoolError(e: Exception) = when (e) {
    is ApiError -> when (e.status) {
        401 -> "登录已过期，请重新登录。"
        403 -> "请使用已核验的本人教务账号登录。"
        429 -> "操作频繁，请稍后重试。"
        else -> "教务服务暂时不可用。"
    }
    is java.net.SocketTimeoutException -> "连接超时，请重试。"
    is java.io.IOException -> "无法连接问小懂，请检查网络。"
    else -> "资料格式异常，暂时无法更新。"
}

@Composable
internal fun ObserveAcademicUpdates(model: CampusModel, owner: String) {
    OnLiveUpdate(model.live, "academic") {
        if (model.reader == owner && model.academic) model.academics.changes.invalidate(owner)
    }
}

@Composable
internal fun AcademicScreen(model: CampusModel, owner: String, first: String, exit: () -> Unit, schedule: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(first) }
    val app = model.getApplication<android.app.Application>()
    val prefs = remember { app.getSharedPreferences("school-display", 0) }
    var hidden by remember(owner) { mutableStateOf(prefs.getBoolean(owner, false)) }
    fun hide(value: Boolean) {
        hidden = value
        prefs.edit().putBoolean(owner, value).apply()
    }
    val current = model.weeks.find { it.number == model.currentWeek }
    val stack = remember { mutableStateListOf<String>() }
    fun back() { if (stack.isEmpty()) exit() else page = stack.removeAt(stack.lastIndex) }
    fun open(next: String) {
        if (next == "schedule") schedule()
        else if (next != page && next in schoolTitles) {
            stack.add(page)
            page = next
        }
    }
    BackHandler { back() }
    key(owner, page) {
        val path = if (page == "hub") "jobs" else page
        var retry by remember { mutableIntStateOf(0) }
        val store = model.academics
        var records by remember(store.cleared) { mutableStateOf(emptyMap<String,JSONObject>()) }
        var loading by remember { mutableStateOf(true) }
        var localChecked by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var handled by remember { mutableIntStateOf(0) }
        val revision = if (page == "rooms") 0 else store.changes.revision
        LaunchedEffect(owner, path, retry, model.academicRevision, revision) {
            loading = true
            error = null
            val names = when (page) {
                "scores" -> listOf(path,"gpa","jobs")
                "rooms","hub" -> listOf(path)
                else -> listOf(path,"jobs")
            }
            try {
                if (page == "rooms" && retry != handled && model.academic) {
                    // 消耗显式点击，页面打开、切换筛选和后台更新都只读取缓存。
                    handled = retry
                    val fresh = store.fetch(owner, "rooms", force = true)
                    if (model.reader == owner) {
                        if (roomSnapshotNeedsSync(fresh, current?.term)) model.refreshSection("rooms")
                        else records = mapOf(path to fresh)
                    }
                    return@LaunchedEffect
                }
                store.readPage(owner,names,records,retry != handled) {
                    if (model.reader == owner) records = it
                    localChecked = true
                }
                handled = retry
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is ApiError && e.status in setOf(401,403)) {
                    records = emptyMap()
                    if (e.status == 401 && model.reader == owner) model.logout()
                }
                error = schoolError(e)
            } finally { loading = false }
        }
        val data = records[path]
        val jobs = records["jobs"]?.optJSONArray("items") ?: JSONArray()
        val gpa = records["gpa"]?.optJSONArray("items")
        val rows = data?.optJSONArray("items") ?: JSONArray()
        val rooms = data?.optJSONObject("batch")
        val states = jobs.objects().distinctBy { it.optString("section") }
        val job = states.find { it.optString("section") == page }
        val colors = MaterialTheme.colorScheme
        Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding().imePadding().mintEnter(page),
            horizontalAlignment = Alignment.CenterHorizontally) {
            val canHide = page == "scores" || page == "gpa" || page == "cet"
            MintTopBar(if (page == "gpa") "学分绩与排名" else schoolTitles.getValue(page), ::back) {
                if (canHide) {
                    IconButton({ hide(!hidden) }, Modifier.mintPress().background(colors.surface, CircleShape)) {
                        Glyph(if (hidden) R.drawable.mint_eye_off else R.drawable.mint_eye,
                            if (hidden) "显示成绩与排名" else "隐藏成绩与排名", colors.onSurface)
                    }
                } else if (page == "rooms") {
                    TextButton({ model.error = null; retry++ }, enabled = !loading && !model.busy) { Text("刷新") }
                } else if (page != "hub" && model.academic) {
                    TextButton({ model.refreshSection(page) }, enabled = !model.busy) { Text("同步教务") }
                }
            }
            if (localChecked && loading && data == null && page != "hub") {
                Box(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(16.dp)) { MintPlaceholder() }
            } else if (model.busy && !model.restoring) LinearProgressIndicator(Modifier.fillMaxWidth())
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = if (page == "rooms") 10.dp else 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(if (page == "rooms") 9.dp else 12.dp)) {
                if (model.busy && !model.restoring) {
                    val progress = if (page == "rooms" && model.stage == "login") loginProgress(model.loginStep)
                        else model.collecting ?: "正在同步…"
                    Text(progress)
                }
                model.error?.let { Text(it, color = colors.error) }
                error?.let {
                    Text(if (data != null) "$it 显示已保存资料。" else it, color = colors.error)
                    OutlinedButton({ retry++ }, enabled = !loading && !model.busy) { Text("重新读取") }
                }
                if (data?.optBoolean("cacheFailed") == true) Text("本机保存失败，当前仍可查看。")
                var checked = ""
                if (page == "rooms") {
                    if (rooms == null && !loading && !model.busy && error == null) {
                        Text(if (model.academic) "暂无空教室数据。点「刷新」会先查公共库，仍为空时使用你的教务会话同步校区空教室。"
                            else "暂无空教室数据。可以稍后刷新，或使用教务账号登录后同步。")
                    }
                } else if (page != "hub") {
                    val time = rows.objects().mapNotNull { it.optString("checkedAt").instant() }.maxOrNull()
                    val info = listOfNotNull(time?.let { "最近核实 ${stamp.format(it)}" }, job?.let(::schoolJobStatus))
                    checked = info.joinToString(" · ")
                    if (!loading && error == null && rows.length() == 0) {
                        if (page == "profile") {
                            if (!model.busy && model.error == null) {
                                model.profileNotice?.let { Text(it, color = colors.error) }
                                Text(if (model.academic) "尚未同步到个人信息，可点「同步教务」重新获取。"
                                    else "尚未同步到个人信息，请使用教务账号登录后同步。")
                            }
                        } else Text(if (job?.optString("state") == "done") "校方暂无记录" else "暂未获取到完整记录")
                    }
                }
                val termMismatch = current != null && rooms != null && rooms.optString("term") != current.term
                if (termMismatch) Text(if (model.academic) "空教室快照属于其他学期，点「刷新」同步本学期数据。"
                    else "空教室快照属于其他学期，请等待本学期更新。")
                else if (page == "rooms" && rooms != null) Rooms(rooms, current, model.weeks)
                else if (page == "hub" || (data != null && (page != "profile" || rows.length() > 0))) {
                    AcademicPage(page, rows, gpa, hidden, ::hide, ::open)
                }
                if (page != "rooms" && page != "hub") {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(checked, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant)
                        if (canHide && model.academic) {
                            TextButton({ model.refreshSection(page) }, enabled = !model.busy) { Text("同步教务") }
                        }
                    }
                }
                if (page == "rooms" && rooms != null && !termMismatch) {
                    val time = rooms.optString("checked_at").instant()
                    val stale = time == null || time.atZone(zone).toLocalDate() < LocalDate.now(zone)
                    val checked = time?.let { stamp.format(it) } ?: "待核实"
                    Text("教务系统 · $checked 更新" + if (stale) " · 今日尚未更新" else "",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                if (page == "hub") {
                    Text("同步管理", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Column(Modifier.fillMaxWidth().background(colors.surface, RoundedCornerShape(22.dp))
                        .padding(horizontal = 16.dp, vertical = 4.dp)) {
                        for ((section, title) in schoolTitles.filterKeys { it != "hub" && it != "rooms" }) {
                            val task = states.find { it.optString("section") == section }
                            if (section != "profile") HorizontalDivider(color = colors.onSurface.copy(alpha = .07f))
                            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(title, fontWeight = FontWeight.Medium)
                                    val time = task?.optString("updatedAt")?.instant()
                                    Text(listOfNotNull(task?.let(::schoolJobStatus) ?: "暂无任务", time?.let { stamp.format(it) }).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                }
                                if (model.academic) TextButton({ model.refreshSection(section) }, enabled = !model.busy) { Text("同步") }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
}
