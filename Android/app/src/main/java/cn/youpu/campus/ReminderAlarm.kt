package cn.youpu.campus

import android.app.*
import android.content.*
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

private val localLock = Mutex()
private val localJobs = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private fun Application.bells(owner: String) = getSharedPreferences("class-times-$owner",Context.MODE_PRIVATE)
private val clockFormat = DateTimeFormatter.ofPattern("H:mm").withResolverStyle(ResolverStyle.STRICT)

internal fun classRange(text: String): Pair<LocalTime,LocalTime>? = runCatching {
    val times = text.trim().split('-').map { LocalTime.parse(it.trim(),clockFormat) }
    require(times.size == 2 && times[0] < times[1])
    times[0] to times[1]
}.getOrNull()

internal fun classTimes(context: Context, owner: String, slot: Int) =
    classRange((context.applicationContext as Application).bells(owner).getString("slot$slot","").orEmpty())

@Composable
internal fun CourseTimes(app: Application, owner: String) {
    val prefs = remember(owner) { app.bells(owner) }
    var edit by remember(owner) { mutableStateOf(false) }
    if (!app.exactAllowed()) Text("未允许精确闹钟，课程、考试与待办的定时提醒可能延迟。可在系统的「闹钟和提醒」中开启。",
        style=MaterialTheme.typography.bodySmall)
    TextButton({ edit = !edit }) { Text(if (edit) "收起上课时间" else "设置上课时间") }
    if (!edit) return
    val slots = remember(owner) { (1..6).map { prefs.getString("slot$it","").orEmpty() }.toMutableStateList() }
    Column {
        Text("按校区作息填写北京时间，如 08:00-09:35。留空的节次不安排定时提醒和上课免打扰。")
        slots.forEachIndexed { index, value ->
            OutlinedTextField(value,{ slots[index] = it.take(16) }, singleLine = true,
                label = { Text("第 ${index * 2 + 1}–${index * 2 + 2} 节") },
                isError = value.isNotBlank() && classRange(value) == null)
        }
        Button({
            prefs.edit().apply { slots.forEachIndexed { i,s -> putString("slot${i+1}",s.trim()) } }.apply()
            rescheduleReminders(app,owner)
            edit = false
        }, enabled = slots.all { it.isBlank() || classRange(it) != null }) { Text("保存上课时间") }
    }
}

internal fun reminderQuiet(app: Application, owner: String, course: Boolean, focus: Boolean): Boolean {
    if (focus) FocusStore.get(app).view.value?.takeIf { it.owner == owner && it.canSee }?.timer?.let {
        if (it.phase == Phase.FOCUS && it.running && it.left(app.moment()) > 0) return true
    }
    if (!course) return false
    val now = System.currentTimeMillis()
    return app.bells(owner).getStringSet("ranges",emptySet()).orEmpty().any {
        now >= it.substringBefore(':').toLong() && now < it.substringAfter(':').toLong()
    }
}

private fun alarmIntent(app: Application, wake: Boolean) = PendingIntent.getBroadcast(app,if (wake) 1 else 0,
    Intent(app,ReminderReceiver::class.java),PendingIntent.FLAG_IMMUTABLE)

internal fun cancelReminderAlarm(app: Application) {
    val alarm = app.getSystemService(AlarmManager::class.java)
    for (wake in listOf(true,false)) alarm.cancel(alarmIntent(app,wake))
}

private fun schedule(app: Application, time: Long?, wake: Boolean) {
    val alarm = app.getSystemService(AlarmManager::class.java)
    val intent = alarmIntent(app,wake)
    if (time == null) return alarm.cancel(intent)
    if (!wake) return alarm.set(AlarmManager.RTC,time,intent)
    try {
        if (app.exactAllowed()) {
            alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,time,intent)
            return
        }
    } catch (_: SecurityException) { /* 排程期间权限可能变化 */ }
    alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,time,intent)
}

internal fun rescheduleReminders(context: Context, owner: String) {
    val app = context.applicationContext as Application
    localJobs.launch {
        try { refreshAlarms(app,owner) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* 下次前台进入和定期补查重排 */ }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as Application
        val pending = goAsync()
        localJobs.launch {
            try {
                val owner = app.getSharedPreferences("active-session",Context.MODE_PRIVATE).getString("owner",null)
                if (owner != null) refreshAlarms(app,owner)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* 重连后再核对 */ }
            finally { pending.finish() }
        }
    }
}

internal fun dueChecks(at: Long, last: Long, now: Long, minutes: List<Int>) =
    minutes.filter { lead ->
        val time = at - lead * 60_000L
        time > last && time <= now && (now < at || lead == 0)
    }.minOrNull()?.let { listOf(it) }.orEmpty()

internal fun taskLeads(doc: JSONObject, defaults: List<Int>): List<Int> {
    val alerts = doc.optJSONArray("alerts") ?: return (defaults + 0).distinct()
    return (0 until alerts.length()).map { alerts.optInt(it, -1) }.filter { it >= 0 }.distinct()
}

private data class AlarmItem(val type:String,val id:String,val title:String,val at:Long,val target:String,
                             val leads: List<Int>? = null)

internal suspend fun refreshAlarms(app: Application, owner: String) = localLock.withLock {
    if (owner == GUEST || owner == previewOwner) return@withLock
    val account = DeviceSession(app).restore() ?: return@withLock
    if (!account.canUse(owner,Instant.now().epochSecond)) return@withLock
    val data = EncryptedFile(app,"reminders-$owner").load() ?: JSONObject()
    val now = System.currentTimeMillis()
    val prefs = MessagePrefs(app,owner)
    val bells = app.bells(owner)
    val ranges = mutableSetOf<String>()
    val items = mutableListOf<AlarmItem>()
    val occupied = mutableListOf<LongRange>()
    val times = (1..6).associateWith { classTimes(app,owner,it) }
    for (lesson in data.optJSONArray("courses")?.objects().orEmpty()) {
        val day = LocalDate.parse(lesson.getString("date"))
        val slot = lesson.getInt("slot")
        val (start,end) = times[slot] ?: continue
        fun stamp(time: LocalTime) = day.atTime(time).atZone(beijing).toInstant().toEpochMilli()
        occupied += stamp(start) until stamp(end)
        ranges.add("${stamp(start)}:${stamp(end)}")
        val summary=listOf(lesson.getString("name"),lesson.optString("room",""))
            .filter { it.isNotBlank() && it!="null" }.joinToString(" · ")
        items += AlarmItem("course",lesson.toString(),summary,stamp(start),"课程表")
    }
    if (ranges != bells.getStringSet("ranges",emptySet())) bells.edit().putStringSet("ranges",ranges).apply()
    for (exam in data.optJSONArray("exams")?.objects().orEmpty()) {
        if (!exam.isNull("at") && !exam.isNull("end")) occupied += exam.getLong("at") until exam.getLong("end")
        if (!exam.isNull("at")) items += AlarmItem("exam",exam.getString("key"),exam.getString("title"),
            exam.getLong("at"),"考试安排")
    }
    JournalStore(app,owner).use { db ->
        val defaults = prefs.minutes("task")
        db.taskDocs().forEach { task ->
            if (task.optLong("removed") > 0L || task.optBoolean("done") || task.optBoolean("paused") ||
                task.optBoolean("abandoned") || task.optString("kind") == "folder") return@forEach
            val deadline = task.optString("deadline").takeIf { it.isNotBlank() } ?: return@forEach
            val leads = taskLeads(task, defaults)
            if (leads.isEmpty()) return@forEach
            val at = runCatching { deadline.taskEpoch() }.getOrNull() ?: return@forEach
            items += AlarmItem("task",task.getString("id"),task.getString("title"),at,"待办清单",leads)
        }
    }
    val file = EncryptedFile(app,"alarm-state-$owner")
    val old = file.load() ?: JSONObject()
    val previous = old.optLong("time",now)
    val known = old.optJSONObject("known") ?: JSONObject()
    val current = JSONObject()
    val messages = mutableListOf<AppMessage>()
    val manager = app.getSystemService(NotificationManager::class.java)
    val resolved = mutableListOf<String>()
    val wakeTypes = if (manager.areNotificationsEnabled()) setOf("exam","course","task").filter { prefs.enabled(it) }
        else emptyList()
    val minutes = items.map { it.type }.distinct().associateWith { prefs.minutes(it) }
    var nextWake: Long? = null
    var nextQuiet: Long? = null
    for (item in items) {
        val leads = item.leads ?: minutes.getValue(item.type)
        val key = readOwner(item.type,"${item.id}:${item.at}")
        val last = if (known.has(key)) previous else now
        val conflict = "conflict:$key"
        val posted = JSONArray(known.strings(key).filterNot { it == conflict })
        if (item.type == "task" && item.at > now && occupied.any { item.at in it }) {
            if (conflict !in known.strings(key)) {
                messages += AppMessage(conflict,"task","待办截止时间与课程或考试冲突",
                    "「${item.title}」请预留完成时间，原计划未调整。","待办清单")
            }
            posted.put(conflict)
        } else if (conflict in known.strings(key)) resolved += conflict
        for (lead in dueChecks(item.at,last,now,leads)) {
            val id = "due:$key:$lead"
            if (id in known.strings(key)) continue
            val title = when (item.type) {
                "course" -> courseAlertTitle(item.at,now)
                "exam" -> "考试提醒"
                else -> if (now >= item.at) "待办已到截止时间" else "待办即将截止"
            }
            val date = Instant.ofEpochMilli(item.at).atZone(if (item.type == "task") ZoneId.systemDefault() else beijing)
            messages += AppMessage(id,item.type,title,"${item.title} · ${date.format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))}",
                item.target,important = item.type == "exam")
            posted.put(id)
        }
        if (item.at > now || item.type == "task") current.put(key,posted)
        known.remove(key)
        for (lead in leads) {
            val due = item.at - lead * 60_000L
            if (due <= now) continue
            if (item.type in wakeTypes) nextWake = minOf(due,nextWake ?: due)
            else nextQuiet = minOf(due,nextQuiet ?: due)
        }
    }
    if (app.getSharedPreferences("active-session",Context.MODE_PRIVATE).getString("owner",null) != owner) return@withLock
    // 每类仅登记最近一次，未开启系统通知的消息不唤醒休眠手机。
    schedule(app,nextWake,true)
    schedule(app,nextQuiet?.takeIf { it < (nextWake ?: Long.MAX_VALUE) },false)
    removeMessages(app,owner,resolved + known.keys().asSequence().flatMap { known.strings(it) }.toList())
    if (messages.isNotEmpty()) postMessages(app,owner,messages)
    file.save(JSONObject().put("time",now).put("known",current))
}
