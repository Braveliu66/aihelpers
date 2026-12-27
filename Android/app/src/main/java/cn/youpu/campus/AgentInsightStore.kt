package cn.youpu.campus

import android.content.Context
import android.app.NotificationManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

private val insightLock = Mutex()
internal val insightPermissions = androidx.compose.runtime.mutableIntStateOf(0)
internal val adviceReady = MutableSharedFlow<String>(extraBufferCapacity = 1)
internal const val INSIGHT_NOTIFICATION = 342
internal fun cancelInsightNotice(context: Context, owner: String) =
    context.getSystemService(NotificationManager::class.java).cancel(owner,INSIGHT_NOTIFICATION)

internal class InsightState(val data: JSONObject = JSONObject()) {
    val enabled get() = CampusSource.entries.filter { data.optBoolean(it.name) }
    val watches get() = data.optJSONArray("watches")?.objects().orEmpty().map {
        InsightWatch(CampusSource.valueOf(it.getString("source")),it.getString("id"),it.getString("title"))
    }
    val revision get() = data.optLong("permission")
    val notify get() = data.optBoolean("alert")
    fun setStrong(value: Boolean) {
        data.put("alert",value).put("permission",revision + 1)
    }
    fun accepts(fact: InsightFact) = fact.source in enabled || watches.any { it.matches(fact) }
    fun include(source: CampusSource) = source in enabled || watches.any { it.source == source }
    fun toggle(watch: InsightWatch) {
        val list = watches
        data.put("watches",JSONArray((if (watch in list) list - watch else list + watch).map { it.encode() }))
        reset(watch.source)
    }
    fun allow(source: CampusSource, allow: Boolean) {
        data.put(source.name,allow)
        if (!allow) data.put("watches",JSONArray(watches.filter { it.source != source }.map { it.encode() }))
        reset(source)
    }
    private fun reset(source: CampusSource) {
        // 撤回后废弃跨类别推导。不要因为开启其他来源，丢掉原有考试的对照日期。
        data.put("permission",revision + 1)
        listOf("candidate","advice","warnings","feed-${source.name}","observed-${source.name}").forEach(data::remove)
        data.optJSONObject("history")?.let { h ->
            h.keys().asSequence().filter { it.startsWith("${source.name}:") }.toList().forEach(h::remove)
        }
    }
    fun dismiss(key: String) {
        if (candidate()?.key == key) select(null)
        data.put("dismissed",(data.optJSONObject("dismissed") ?: JSONObject()).put(key,true))
    }
    fun ignored(key: String) = data.optJSONObject("dismissed")?.has(key) == true
    fun select(value: InsightCandidate?) {
        if (value?.key != candidate()?.key || value == null) data.remove("advice")
        if (value == null) data.remove("candidate") else data.put("candidate",
            JSONObject().put("key",value.key).put("source",value.source.name).put("text",value.text)
                .put("expires",value.expires?.toString()).put("day",LocalDate.now(beijing).toString()))
    }
    fun candidate(): InsightCandidate? {
        val c = data.optJSONObject("candidate") ?: return null
        if (c.optString("day") != LocalDate.now(beijing).toString()) return null
        val source = CampusSource.valueOf(c.getString("source"))
        if (!include(source) || ignored(c.getString("key"))) return null
        val expires = c.optString("expires").takeIf { it.isNotBlank() }?.let(Instant::parse)
        if (expires != null && expires <= Instant.now()) return null
        return InsightCandidate(c.getString("key"),source,c.getString("text"),expires)
    }
}

internal suspend fun insightState(context: Context, owner: String,
    edit: ((InsightState)->Unit)? = null): InsightState = insightLock.withLock {
    if (owner == GUEST || owner == previewOwner) return InsightState()
    val preferences = context.getSharedPreferences("active-session",Context.MODE_PRIVATE)
    require(preferences.getString("owner",null) == owner)
    val vault = EncryptedFile(context,"insights-$owner")
    val state = InsightState(vault.load() ?: JSONObject())
    require(preferences.getString("owner",null) == owner)
    if (edit != null) {
        val revision = state.revision
        val enabled = state.enabled
        val watches = state.watches
        edit(state)
        vault.save(state.data)
        if (state.revision != revision) {
            insightPermissions.intValue++
            val sources = setOf(CampusSource.TASKS,CampusSource.SCHEDULE,CampusSource.EXAMS)
            val revoked = (enabled - state.enabled).any { it in sources } ||
                (watches - state.watches).any { it.source in sources }
            withContext(NonCancellable + Dispatchers.IO) {
                JournalStore(context,owner).use { db ->
                    val lost = enabled.toSet() - state.enabled.toSet()
                    db.reviseStudyAccess(revision,state.revision,revoked)
                    if (CampusSource.TASKS in lost) db.updateReviewSettings("execution",false)
                    if (lost.isNotEmpty()) AgentTaskStore(db).revoke(lost)
                }
            }
        }
    }
    state
}

internal suspend fun insightCandidate(context: Context, owner: String): InsightCandidate? {
    if (context.getSharedPreferences("active-session",Context.MODE_PRIVATE).getString("owner",null) != owner) return null
    val state = insightState(context,owner)
    val candidate = state.candidate() ?: return null
    if (candidate.source in listOf(CampusSource.GRADES, CampusSource.GPA) &&
        context.getSharedPreferences("school-display",0).getBoolean(owner,false)) return null
    return candidate.takeIf { !state.data.has("advice") }
}

internal suspend fun storeInsightAdvice(context: Context, owner: String, key: String, text: String) {
    if (text.isBlank()) return
    val saved = insightState(context,owner) {
        if (it.candidate()?.key == key && !it.data.has("advice")) it.data.put("advice",text.take(1500))
    }
    if (saved.candidate()?.key == key && saved.data.has("advice")) adviceReady.tryEmit(owner)
}

internal fun InsightState.compare(facts: List<InsightFact>, tasks: List<LocalTask>, goals: List<String>,
                                  today: LocalDate, timed: List<TimedPlan> = emptyList(),
                                  now: Instant = Instant.now()): List<InsightNote> {
    val history = data.optJSONObject("history") ?: JSONObject()
    val allowed = enabled
    val watched = watches
    val observed = facts.filter { fact -> fact.expires?.isAfter(now) != false &&
        (fact.source in allowed || watched.any { it.matches(fact) }) }
    val usePlans = CampusSource.TASKS in allowed
    val active = observed.map { it.ref }.toSet()
    val duplicates = facts.filter { it.source == CampusSource.EXAMS }
        .groupingBy { it.id.substringBeforeLast("#") }.eachCount()
    val notes = observed.mapNotNull { fact ->
        val old = history.optJSONObject(fact.ref)
        val same = old?.optString("key") == fact.key
        val ambiguous = (duplicates[fact.id.substringBeforeLast("#")] ?: 0) > 1
        val prior = if (ambiguous || old?.optBoolean("ambiguous") == true) null
            else old?.optString(if (same) "prior" else "day")?.takeIf(String::isNotEmpty)?.let(LocalDate::parse)
        val changed = if (same) old?.optBoolean("changed") == true else old != null ||
            fact.source in listOf(CampusSource.EXAMS,CampusSource.GRADES,CampusSource.GPA) &&
                data.optBoolean("observed-${fact.source.name}")
        val slots = fact.occupied.joinToString()
        val moved = if (same) old?.optBoolean("moved") == true
            else changed && !old?.optString("slots").isNullOrBlank() && old?.optString("slots") != slots
        history.put(fact.ref,JSONObject().put("key",fact.key).put("day",fact.day?.toString())
            .put("slots",slots).put("moved",moved)
            .put("prior",prior?.toString()).put("changed",changed).put("ambiguous",ambiguous)
            .put("last",today.toString()))
        if (ignored(fact.key)) return@mapNotNull null
        val note = assessFact(fact,prior,if (usePlans) tasks else emptyList(),
            if (usePlans) goals else emptyList(),today,watched.any { it.matches(fact) },changed)
        val examStart = if (fact.source == CampusSource.EXAMS) fact.occupied.firstOrNull()?.first else null
        if (note?.risk == true && examStart != null) {
            if (examStart <= now.toEpochMilli()) return@mapNotNull null
            return@mapNotNull note.copy(fact=fact.copy(expires=Instant.ofEpochMilli(examStart)))
        }
        if (!usePlans || note?.risk == true || ambiguous) note
        else overlapRisk(fact,moved,timed,now) ?: note
    }
    // 来源缺失不表示撤回，仅在过期后清理旧摘要。
    val cutoff = today.minusDays(30).toString()
    history.keys().asSequence().toList().filter { it !in active && history.getJSONObject(it).optString("last") < cutoff }
        .forEach(history::remove)
    data.put("history",history)
    val occupied = observed.flatMap { it.occupied }.sortedBy { it.first }
    val gaps = if (usePlans) timed.mapNotNull { it.gap(now,occupied) }.filterNot { ignored(it.fact.key) } else emptyList()
    return (gaps + notes).distinctBy { it.fact.ref }.sortedByDescending { it.rank }
}
