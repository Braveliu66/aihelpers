package cn.youpu.campus

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime

internal fun importantNotice(title: String, until: Long?, now: Long) =
    (until == null || until > now) && (listOf("重要","紧急","停课","调课").any { it in title } ||
        until != null && until - now <= 48 * 3600000L)

internal data class ImportantItem(
    val id: String, val version: String, val title: String, val detail: String, val target: String,
    val due: Long? = null, val expires: Long? = null, val exam: ExamEntry? = null,
    val changedAt: Long = 0, val watched: Boolean = false, val content: String? = null, val campus: Boolean = false
) {
    val key = readOwner("event", "$id:$version:$changedAt")
    fun summary(now: LocalDateTime) = listOfNotNull(exam?.countdown(now)?.ifBlank { null },detail).joinToString(" · ")
}

internal fun mergeAcademic(previous: List<ImportantItem>, academic: List<ImportantItem>) =
    academic + previous.filter { it.campus }

internal fun sameEvents(previous: List<ImportantItem>, next: List<ImportantItem>): Boolean =
    previous.size == next.size && previous.indices.all { i ->
        val a = previous[i]
        val b = next[i]
        a.copy(exam = null) == b.copy(exam = null) && a.exam?.start == b.exam?.start && a.exam?.end == b.exam?.end
    }

internal fun rankImportant(items: List<ImportantItem>, now: Long): List<ImportantItem> =
    items.filter { it.expires == null || it.expires > now }.sortedWith(
        compareByDescending<ImportantItem> { it.due != null && it.due - now <= 86400000L }
            .thenByDescending { it.watched }
            .thenByDescending { it.due != null && it.due - now <= 48 * 3600000L }
            .thenByDescending { it.changedAt }
            .thenBy { it.due ?: Long.MAX_VALUE }.thenBy { it.id })

// 只保存版本指纹和时间。正文、课程和成绩详情始终从当前有权查看的来源读取。
internal fun eventChange(history: JSONObject, id: String, version: String, now: Long, seen: Boolean): Long {
    val old = history.optJSONObject(id)
    if (old?.optString("version") == version) return old.optLong("changed")
    val changed = if (old != null || seen) now else 0L
    history.put(id,JSONObject().put("version",version).put("changed",changed))
    return changed
}

internal suspend fun loadImportant(model: CampusModel, owner: String, records: Map<String,JSONObject>, local: (List<ImportantItem>,Set<String>) -> Unit): List<ImportantItem> {
    val app = model.getApplication<Application>()
    fun valid() = owner != GUEST && owner != previewOwner && model.reader == owner &&
        model.account?.canUse(owner,Instant.now().epochSecond) == true
    if (!valid()) return emptyList()
    val state = insightState(app,owner)
    val history = state.data.optJSONObject("eventVersions") ?: JSONObject()
    val before = history.toString()
    val now = System.currentTimeMillis()
    val day = LocalDateTime.now(beijing)
    val list = mutableListOf<ImportantItem>()
    val watches = state.watches
    val gradesHidden = app.getSharedPreferences("school-display",0).getBoolean(owner,false)
    if (model.academic) {
        val exams = records["exams"]?.rows("items")
        val grades = if (gradesHidden) null else records["scores"]?.rows("items")
        val weeks = model.weeks
        withContext(Dispatchers.Default) {
            for (row in exams.orEmpty()) {
                val reminder = examReminder(row)
                val entry = ExamEntry(row.getJSONObject("data"))
                val id = reminder.key
                val version = readOwner("exam-content",reminder.data().toString())
                val changed = eventChange(history,id,version,now,history.has("exams"))
                if (reminder.cancelled && changed == 0L || !reminder.cancelled && reminder.at == null) continue
                val watched = watches.any { it.source == CampusSource.EXAMS &&
                    (if (it.id.isBlank()) it.title == reminder.title else it.id == row.getString("scope")+":"+row.getString("key")) }
                val details = if (reminder.cancelled) "考试已取消" else
                    listOfNotNull(entry.raw,reminder.room.ifBlank { "考场待定" },reminder.seat.takeIf { it.isNotBlank() }?.let { "座位 $it" }).joinToString(" · ")
                list += ImportantItem(id,version,reminder.title + " · 考试",details,"考试安排",reminder.at,
                    reminder.end,entry.takeUnless { reminder.cancelled },changed,watched)
            }
            if (exams != null) history.put("exams",true)
            for (row in grades.orEmpty()) {
                val course = row.getJSONObject("data").optJSONObject("course") ?: continue
                val score = listOf("最终成绩","成绩","总成绩").firstNotNullOfOrNull { course.valueOfField(it) } ?: continue
                val name = course.valueOfField("课程名称") ?: continue
                val id = readOwner("scores",row.getString("scope")+":"+row.getString("key"))
                val version = row.get("revision").toString()
                val changed = eventChange(history,id,version,now,history.has("scores"))
                if (changed != 0L) list += ImportantItem(id,version,"$name · 成绩更新",
                    "点击查看本次成绩","查成绩",changedAt = changed,content = row.getString("scope")+" · "+score,
                    watched = watches.any { it.source == CampusSource.GRADES && it.title == name })
            }
            if (grades != null) history.put("scores",true)
            val dates = courseDates(weeks,day.toLocalDate())
            if (dates != null && weeks.isNotEmpty()) {
                val scope = readOwner("term",weeks.first().term)
                val grouped = dates.groupBy { it.getString("date") }
                val current = weeks.single { it.onDate(day.toLocalDate()) != null }
                for (week in weeks) for (i in 0..6) {
                    val date = day.toLocalDate().minusDays(day.dayOfWeek.value-1L)
                        .plusWeeks((week.number-current.number).toLong()).plusDays(i.toLong())
                    if (date < day.toLocalDate()) continue
                    val rows = grouped[date.toString()].orEmpty().sortedBy { it.getInt("slot") }
                    val id = readOwner("course","$scope:$date")
                    val version = readOwner("lessons",rows.map { it.toString() }.sorted().joinToString())
                    val changed = eventChange(history,id,version,now,false)
                    if (changed == 0L) continue
                    val detail = rows.joinToString("\n") {
                        val slot = it.getInt("slot")
                        "${it.getString("name")} · 第${slot*2-1}–${slot*2}节 ${it.optString("room")}"
                    }.ifBlank { "最新课表当天没有课程" }
                    list += ImportantItem(id,version,"$date 课表调整",detail,"课程表",
                        date.atStartOfDay(beijing).toInstant().toEpochMilli(),date.plusDays(1).atStartOfDay(beijing).toInstant().toEpochMilli(),
                        changedAt = changed,watched = watches.any { it.source == CampusSource.SCHEDULE && it.title in detail })
                }
            }
        }
    }
    if (!valid()) return emptyList()
    // 先固定本机事件的变更时间，避免勾选后网络请求中断导致重启时生成不同的键。
    val academicVersions = history.toString()
    val saved = if (before == academicVersions) state else
        insightState(app,owner) { it.data.put("eventVersions",history) }
    if (!valid()) return emptyList()
    local(list.toList(),saved.data.optJSONObject("eventHidden")?.keys()?.asSequence()?.toSet().orEmpty())
    try {
        val filter = FeedFilter("today","notice",activeOnly = true)
        val notices = linkedMapOf<String,Article>()
        var cursor: String? = null
        do {
            if (!valid()) return emptyList()
            val page = model.feed("articles?${filter.query(cursor)}&limit=100")
            page.items().map(::Article).associateByTo(notices) { it.id }
            cursor = page.optional("nextCursor")
        } while (cursor != null)
        val followed = watches.filter { it.source in setOf(CampusSource.NOTICES,CampusSource.LECTURES,CampusSource.JOBS) && it.id.isNotEmpty() }
        for (watch in followed) if (watch.id !in notices && valid()) {
            try { notices[watch.id] = Article(model.feed("articles/${watch.id}")) }
            catch (e: ApiError) { if (e.status != 404) throw e }
        }
        withContext(Dispatchers.Default) {
            for (a in notices.values) {
                val until = a.until?.let { Instant.parse(it).toEpochMilli() }
                val deadline = until?.takeUnless { "eventDate" in a.facts }
                val watched = followed.any { it.id == a.id }
                val id = readOwner("article",a.id)
                val changed = eventChange(history,id,a.revision.toString(),now,false)
                if (!(watched && changed > 0 || a.channel == "notice" && importantNotice(a.title,deadline,now))) continue
                val target = if (a.channel in setOf("job","internship","fair","startup")) "校招信息" else "校园资讯"
                list += ImportantItem(id,a.revision.toString(),a.title,a.preview().ifBlank { "${a.date} · ${a.publisher ?: target}" },
                    "$target:${a.id}",deadline,until,changedAt = if (changed > 0) changed else a.date.atStartOfDay(beijing).toInstant().toEpochMilli(),
                    watched = watched,campus = true)
            }
        }
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { /* 受限资讯核验失败时只展示独立的本机教务记录。 */ }
    if (!valid()) return emptyList()
    if (academicVersions != history.toString()) insightState(app,owner) { it.data.put("eventVersions",history) }
    return list
}
