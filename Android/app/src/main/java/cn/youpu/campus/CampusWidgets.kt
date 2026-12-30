package cn.youpu.campus

import android.app.*
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.*
import android.net.Uri
import android.os.Build
import android.util.SizeF
import android.widget.RemoteViews
import android.widget.Toast
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime

internal enum class WidgetKind(val title: String, val destination: String, val provider: Class<out AppWidgetProvider>) {
    NEXT("下一节课","课程表",NextClassWidget::class.java),
    CLASSES("今日课表","课程表",DayClassesWidget::class.java),
    TASKS("待办清单","待办清单",TaskListWidget::class.java),
    EXAM("考试倒计时","考试安排",NextExamWidget::class.java),
    TODAY("今日概览","重要事情",TodayWidget::class.java)
}

private const val OPEN = "cn.youpu.campus.WIDGET_OPEN"
private const val TOGGLE = "cn.youpu.campus.WIDGET_TOGGLE"
private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
private val jobs = CoroutineScope(SupervisorJob()+Dispatchers.IO)
private val lock = Mutex()
internal val widgetWrites = MutableStateFlow(0L)

internal fun widgetTarget(intent: Intent): Pair<String,String>? {
    if (intent.action != OPEN) return null
    val dest = intent.getStringExtra("destination") ?: return null
    if (dest != "新增待办" && WidgetKind.entries.none { it.destination == dest }) return null
    return (intent.getStringExtra("owner") ?: return null) to dest
}

internal fun Context.openWidget(owner: String, dest: String): PendingIntent =
    PendingIntent.getActivity(this,dest.hashCode(),Intent(this,MainActivity::class.java).setAction(OPEN)
        .putExtra("owner",owner).putExtra("destination",dest)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),FLAGS)

internal fun Context.widgetToggle(owner: String, item: JSONObject, undo: Boolean): PendingIntent {
    val tag = widgetTaskTag(item)
    val intent = Intent(this,CampusWidgetReceiver::class.java).setAction(TOGGLE)
        .setData(Uri.parse("campus-widget://task/$owner/$tag/$undo"))
        .putExtra("id",item.getString("id")).putExtra("owner",owner).putExtra("tag",tag).putExtra("undo",undo)
    return PendingIntent.getBroadcast(this,0,intent,FLAGS)
}

private suspend fun Application.widgetWrite(account: Account, intent: Intent) {
    val owner = account.owner
    if (intent.getStringExtra("owner") != owner || !currentMessages(owner)) return
    val id = intent.getStringExtra("id") ?: return
    val tag = intent.getStringExtra("tag") ?: return
    val undo = intent.getBooleanExtra("undo",false)
    val prefs = widgetPrefs(owner)
    if (!prefs.getBoolean("titles",true)) return
    if (undo && (prefs.getString("undo",null) != tag || prefs.getString("undoDate",null) != LocalDate.now().toString())) return
    val saved = JournalStore(this,owner).use { db ->
        db.atomic {
            val item = widgetTaskChange(db.taskDocs(),tag,undo,LocalDateTime.now(),id)
            if (item == null || !currentMessages(owner)) return@atomic null
            db.saveDocs(listOf(item))
            db.taskDocs().first { it.getString("id") == id }
        }
    }
    if (saved == null) {
        withContext(Dispatchers.Main) { Toast.makeText(this@widgetWrite,"待办已变化，已刷新桌面。",Toast.LENGTH_SHORT).show() }
        return
    }
    prefs.edit().putString("undoId",id.takeUnless { undo })
        .putString("undoDate",LocalDate.now().toString().takeUnless { undo })
        .putString("undo",if (undo) null else widgetTaskTag(saved)).apply()
    widgetWrites.value++
    rescheduleReminders(this,owner)
}

private fun Application.updateCards(kind: WidgetKind, id: Int, model: WidgetSnapshot?) {
    val manager = AppWidgetManager.getInstance(this)
    val options = manager.getAppWidgetOptions(id)
    val narrow = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,220)
    val wide = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH,narrow)
    val low = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,110)
    val high = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT,low)
    fun card(w: Int,h: Int) = widgetLayout(kind,model,w,h)
    val layout = if (Build.VERSION.SDK_INT >= 31) {
        RemoteViews(mapOf(SizeF(110f,110f) to card(110,110), SizeF(220f,110f) to card(235,110),
            SizeF(220f,195f) to card(235,195), SizeF(220f,245f) to card(245,245)))
    } else RemoteViews(card(wide,low),card(narrow,high))
    manager.updateAppWidget(id,layout)
}

private suspend fun Application.renderCampusWidgets(intent: Intent?) = lock.withLock {
    val manager = AppWidgetManager.getInstance(this)
    val ids = WidgetKind.entries.associateWith { manager.getAppWidgetIds(ComponentName(this,it.provider)) }
        .filterValues { it.isNotEmpty() }
    val alarm = getSystemService(AlarmManager::class.java)
    val tick = PendingIntent.getBroadcast(this,0,Intent(this,CampusWidgetReceiver::class.java),FLAGS)
    if (ids.isEmpty()) {
        alarm.cancel(tick)
        return@withLock
    }
    val snapshot = try {
        DeviceSession(this).restore()?.takeIf { it.canUse(it.owner,Instant.now().epochSecond) }?.let { account ->
            if (intent?.action == TOGGLE) widgetWrite(account,intent)
            widgetSnapshot(account,WidgetKind.TASKS in ids || WidgetKind.TODAY in ids,ids.keys.any { it != WidgetKind.TASKS })
        }
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) {
        if (intent?.action == TOGGLE) withContext(Dispatchers.Main) {
            Toast.makeText(this@renderCampusWidgets,"请打开问小懂核对待办。",Toast.LENGTH_SHORT).show()
        }
        null
    }
    val valid = snapshot?.takeIf { currentMessages(it.owner) }
    for ((kind,group) in ids) for (id in group) {
        updateCards(kind,id,valid?.takeIf { currentMessages(it.owner) })
    }
    if (valid == null) return@withLock alarm.cancel(tick)
    if (exactAllowed()) {
        try {
            alarm.setExact(AlarmManager.RTC,valid.nextRefresh,tick)
            return@withLock
        } catch (_: SecurityException) { /* 用户改变了闹钟权限，退回非精确更新 */ }
    }
    alarm.set(AlarmManager.RTC,valid.nextRefresh,tick)
}

internal fun Application.refreshCampusWidgets(intent: Intent? = null, finish: () -> Unit = {}) {
    jobs.launch {
        try { renderCampusWidgets(intent) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            // 桌面可能刚移除这张卡。下次更新将重新获取组件编号。
            if (intent?.action == TOGGLE) withContext(Dispatchers.Main) {
                Toast.makeText(this@refreshCampusWidgets,"请打开问小懂核对待办。",Toast.LENGTH_SHORT).show()
            }
        } finally { finish() }
    }
}

class CampusWidgetReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        (context.applicationContext as Application).refreshCampusWidgets(intent) { result.finish() }
    }
}

open class CampusWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context,intent)
        val result = goAsync()
        (context.applicationContext as Application).refreshCampusWidgets { result.finish() }
    }
}

class NextClassWidget : CampusWidget()
class DayClassesWidget : CampusWidget()
class TaskListWidget : CampusWidget()
class NextExamWidget : CampusWidget()
class TodayWidget : CampusWidget()
