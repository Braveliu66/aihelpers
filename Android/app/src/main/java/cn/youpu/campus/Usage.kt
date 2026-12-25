package cn.youpu.campus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import java.time.*

internal data class UsageHour(val day: LocalDate, val hour: Int, val page: String, val ms: Long,
                              val visits: Int, val opens: Int)

// 按本地自然小时汇总，只落盘功能名和计数，不保留页面参数或原始访问轨迹。
internal data class UsageSpan(val page: String, val start: Long, val ms: Long, val visits: Int, val opens: Int) {
    fun split(zone: ZoneId) = buildList {
        var at = start
        do {
            val instant = Instant.ofEpochMilli(at)
            val local = instant.atZone(zone)
            // 先在固定偏移下计算下一整点，再按夏令时切换点切开，避免回拨半小时后游标倒退。
            val hourEnd = local.toOffsetDateTime().withMinute(0).withSecond(0).withNano(0)
                .plusHours(1).toInstant().toEpochMilli()
            val transition = zone.rules.nextTransition(instant)?.instant?.toEpochMilli() ?: Long.MAX_VALUE
            val until = minOf(start + ms, hourEnd, transition)
            add(UsageHour(local.toLocalDate(),local.hour,page,until-at,
                if (at == start) visits else 0,if (at == start) opens else 0))
            at = until
        } while (at < start + ms)
    }
}

private val pages = mapOf(
    "assistant" to "AI 助手", "assistant-settings" to "模型设置", "goals" to "目标与规划",
    "insights" to "管理关注", "experiences" to "经验分享", "shares" to "好物分享",
    "market" to "闲置集市", "friendship" to "同频交友", "tasks" to "待办清单", "review" to "每日复盘",
    "employment" to "校招信息", "today" to "校园资讯", "daily" to "AI 日报", "statistics" to "数据统计",
    "messages" to "消息中心", "message-settings" to "消息通知", "home-edit" to "首页卡片"
)

// 主页面与独立番茄钟 Activity 交接时短暂重叠，不能把切换功能计为又一次启动。
internal class UsageVisits {
    private val started = mutableSetOf<Any>()
    private var previous = ""
    private var open = true
    fun start(key: Any) { started.add(key) }
    fun stop(key: Any, rotating: Boolean) {
        if (started.remove(key) && started.isEmpty() && !rotating) open = true
    }
    fun enter(page: String, time: Long): UsageSpan {
        val span = UsageSpan(page,time,0,if (open || previous != page) 1 else 0,if (open) 1 else 0)
        open = false
        previous = page
        return span
    }
}

private class UsageDb(context: Context) : SQLiteOpenHelper(context,"usage.db",null,1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE hours(owner TEXT,day TEXT,hour INTEGER,page TEXT,ms INTEGER,visits INTEGER,opens INTEGER,PRIMARY KEY(owner,day,hour,page))")
    }
    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) = Unit

    fun save(owner: String, rows: List<UsageHour>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (row in rows) {
                val keys = arrayOf<Any>(owner,row.day.toString(),row.hour,row.page)
                db.execSQL("INSERT OR IGNORE INTO hours VALUES(?,?,?,?,0,0,0)",keys)
                db.execSQL("UPDATE hours SET ms=ms+?, visits=visits+?, opens=opens+? WHERE owner=? AND day=? AND hour=? AND page=?",
                    arrayOf<Any>(row.ms,row.visits,row.opens,*keys))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun read(owner: String, range: StatRange) = readableDatabase.rawQuery(
        "SELECT day,hour,page,ms,visits,opens FROM hours WHERE owner=? AND day BETWEEN ? AND ?",
        arrayOf(owner,range.first.toString(),range.last.toString())).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(UsageHour(LocalDate.parse(cursor.getString(0)),cursor.getInt(1),
                cursor.getString(2),cursor.getLong(3),cursor.getInt(4),cursor.getInt(5)))
        }
    }
}

internal class UsageMeter private constructor(context: Context, val owner: String) {
    companion object {
        private var current: UsageMeter? = null
        private var database: UsageDb? = null
        @OptIn(ExperimentalCoroutinesApi::class)
        private val worker = Dispatchers.IO.limitedParallelism(1)
        private val scope = CoroutineScope(SupervisorJob() + worker)
        fun get(context: Context, owner: String): UsageMeter {
            val app = context.applicationContext
            if (database == null) database = UsageDb(app)
            return current?.takeIf { it.owner == owner } ?: UsageMeter(app,owner).also { current = it }
        }
    }
    private val db = requireNotNull(database)
    private val prefs = context.getSharedPreferences("usage-settings",Context.MODE_PRIVATE)
    private val account = readOwner("usage", owner)
    var enabled by mutableStateOf(prefs.getBoolean(account,false))
        private set
    var since by mutableStateOf(prefs.getString("$account-start", null))
        private set
    var failed by mutableStateOf(false)
        private set
    private var active: UsageSpan? = null
    private var elapsed = 0L
    private var token: Any? = null
    val visits = UsageVisits()
    fun enter(key: Any, page: String) {
        if (!enabled || token === key) return
        leave(token)
        token = key
        elapsed = SystemClock.elapsedRealtime()
        active = visits.enter(page,System.currentTimeMillis())
    }
    private fun currentRows() = active?.copy(ms = SystemClock.elapsedRealtime()-elapsed)
        ?.split(ZoneId.systemDefault()).orEmpty()
    fun leave(key: Any?) {
        if (token !== key || active == null) return
        val rows = currentRows()
        active = null
        token = null
        scope.launch {
            try { db.save(account,rows) }
            catch (_: android.database.SQLException) { failed = true }
        }
    }
    fun enable(value: Boolean) {
        if (!value) leave(token)
        if (value && since == null) since = LocalDate.now().toString()
        enabled = value
        prefs.edit().putBoolean(account,value).putString("$account-start",since).apply()
    }
    suspend fun read(range: StatRange): List<UsageHour> {
        val rows = currentRows().filter { it.day in range }
        return withContext(worker) { db.read(account,range) + rows }
    }
    suspend fun clear() {
        enable(false)
        withContext(worker) { db.writableDatabase.delete("hours","owner=?",arrayOf(account)) }
        prefs.edit().remove("$account-start").apply()
        since = null
        failed = false
    }
}

@Composable
internal fun ObserveUsage(owner: String, page: String) {
    if (owner == GUEST) return
    val context = LocalContext.current
    val meter = remember(owner) { UsageMeter.get(context,owner) }
    if (!meter.enabled) return
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val focused = LocalWindowInfo.current.isWindowFocused
    DisposableEffect(meter,lifecycle) {
        val key = Any()
        val observer = LifecycleEventObserver { _, event ->
            when(event) {
                Lifecycle.Event.ON_START -> meter.visits.start(key)
                Lifecycle.Event.ON_STOP -> meter.visits.stop(key,activity?.isChangingConfigurations == true)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); meter.visits.stop(key,activity?.isChangingConfigurations == true) }
    }
    DisposableEffect(meter,lifecycle,page,focused) {
        val key = Any()
        val name = pages[page] ?: schoolTitles[page.removePrefix("school/")] ?: when(page) {
            "首页","功能","我的","课程表","番茄专注","专注统计","专注设置" -> page
            else -> "其他"
        }
        val observer = LifecycleEventObserver { _, event ->
            if (focused && event == Lifecycle.Event.ON_RESUME) meter.enter(key,name)
            if (event == Lifecycle.Event.ON_PAUSE) meter.leave(key)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); meter.leave(key) }
    }
}
