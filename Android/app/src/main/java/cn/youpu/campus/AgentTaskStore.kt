package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

private val processId = UUID.randomUUID().toString()

internal enum class RefreshCause { LOCAL_CHANGE, SCHEDULED, MANUAL }

internal enum class Assignment(val title: String, val source: CampusSource) {
    CONTEST("竞赛报名", CampusSource.NOTICES),
    JOB("实习与招聘", CampusSource.JOBS),
    TALK("校园讲座", CampusSource.LECTURES),
    STUDY("学习跟进", CampusSource.TASKS),
    MATERIAL("资料整理", CampusSource.TASKS),
    BRIEF("每日简报", CampusSource.TASKS)
}

internal enum class WorkStatus(val text: String) {
    CREATED("已创建"), RUNNING("执行中"), WAITING("等待变化"), DECIDE("等你查看"),
    PAUSED("已暂停"), VERIFY("待核实"), COMPLETE("已完成"), CANCELLED("已取消")
}

internal data class TaskFinding(val id: String, val version: String, val title: String, val detail: String,
                                val expires: Long = 0, val mismatch: Boolean = false) {
    fun encode() = JSONObject().put("id",id).put("version",version).put("title",title)
        .put("detail",detail).put("expires",expires).put("mismatch",mismatch)
}

internal data class AgentTask(
    val id: String, val kind: Assignment, val keyword: String, val comparePlans: Boolean,
    val until: Instant, val status: WorkStatus = WorkStatus.CREATED, val version: Long = 0,
    val started: Long = 0, val checked: Long = 0, val matches: List<TaskFinding> = emptyList(),
    val seen: Set<String> = emptySet(), val problem: String = "", val process: String = "",
    val audience: String = "", val checkedSession: String = ""
) {
    val sources get() = if (comparePlans) setOf(kind.source,CampusSource.TASKS) else setOf(kind.source)
    val ended get() = status == WorkStatus.CANCELLED || status == WorkStatus.COMPLETE
    val unread get() = status == WorkStatus.DECIDE && matches.any { !it.mismatch && it.version !in seen }
    fun permitted(enabled: Collection<CampusSource>) = enabled.containsAll(sources)
    fun canShowMatches(denied: Boolean, session: String = campusSession) =
        kind.source == CampusSource.TASKS || (!denied && checkedSession == session && checkedSession.isNotBlank())
    fun shouldRefresh(cause: RefreshCause, now: Instant): Boolean {
        if (ended || status == WorkStatus.PAUSED || status == WorkStatus.VERIFY) return false
        if (status == WorkStatus.RUNNING) return process != processId || now.epochSecond - started !in 0L..599L
        return when (cause) {
            RefreshCause.LOCAL_CHANGE -> kind.source == CampusSource.TASKS
            RefreshCause.SCHEDULED -> now.epochSecond - checked !in 0L..899L
            RefreshCause.MANUAL -> true
        }
    }

    // 每次认领、暂停、续期均改变版本。迟到的请求无权覆盖用户的新决定。
    fun begin(now: Instant, enabled: Collection<CampusSource>): AgentTask? {
        if (!permitted(enabled) || until <= now || ended || status in setOf(WorkStatus.PAUSED, WorkStatus.VERIFY)) return null
        if (status == WorkStatus.RUNNING && process == processId && now.epochSecond - started in 0L..599L) return null
        return copy(status=WorkStatus.RUNNING,started=now.epochSecond,version=version+1,process=processId)
    }
    fun owns(run: AgentTask) = id == run.id && version == run.version && status == WorkStatus.RUNNING
    fun pause() = copy(status=WorkStatus.PAUSED,version=version+1)
    fun cancel() = copy(status=WorkStatus.CANCELLED,version=version+1,matches=emptyList(),seen=emptySet(),problem="")
    fun acknowledge() = copy(status=WorkStatus.WAITING,version=version+1,
        seen=(seen+matches.map { it.version }).toList().takeLast(128).toSet())
    fun resume(now: Instant) = copy(status=WorkStatus.CREATED,version=version+1,problem="",
        until=if (until <= now) now.plus(30,ChronoUnit.DAYS) else until)
    fun withoutPlanCheck() = copy(comparePlans=false,
        status=if (status == WorkStatus.PAUSED) status else WorkStatus.CREATED,version=version+1,
        matches=emptyList(),seen=emptySet(),problem="")
    fun failed(denied: Boolean) = if (denied) pause().copy(matches=emptyList(),seen=emptySet(),checked=0,
        problem="来源访问已被拒绝，委托已暂停，请重新核对权限。")
    else copy(version=version+1,status=WorkStatus.WAITING,problem="本次未能核实，保留上次结果，稍后再查")

    fun encode() = JSONObject().put("id",id).put("kind",kind.name).put("keyword",keyword).put("plans",comparePlans)
        .put("until",until.toString()).put("status",status.name).put("version",version).put("started",started)
        .put("checked",checked).put("matches",JSONArray(matches.map { it.encode() })).put("seen",JSONArray(seen))
        .put("problem",problem).put("process",process).put("audience",audience).put("checkedSession",checkedSession)
    companion object {
        fun create(kind: Assignment, keyword: String, comparePlans: Boolean, now: Instant, days: Long = 30) =
            AgentTask(UUID.randomUUID().toString(),kind,keyword.trim().take(60),
                comparePlans && kind.source != CampusSource.TASKS,now.plus(days,ChronoUnit.DAYS))
        fun decode(json: JSONObject): AgentTask = with(json) {
            val seen = getJSONArray("seen")
            AgentTask(getString("id"),Assignment.valueOf(getString("kind")),getString("keyword"),getBoolean("plans"),
                Instant.parse(getString("until")),WorkStatus.valueOf(getString("status")),getLong("version"),
                getLong("started"),getLong("checked"),getJSONArray("matches").objects().map {
                    TaskFinding(it.getString("id"),it.getString("version"),it.getString("title"),it.getString("detail"),
                        it.optLong("expires"),it.optBoolean("mismatch"))
                },(0 until seen.length()).map { seen.getString(it) }.toSet(),optString("problem"),optString("process"),
                optString("audience"),optString("checkedSession"))
        }
    }
}

// 复用 JournalStore 的账号级加密与事务，委托不进入待办同步、导出或模型上下文。
internal class AgentTaskStore(private val db: JournalStore) {
    private val prefix = "delegation/"
    fun list() = db.planningRecords(prefix).values.map(AgentTask::decode).sortedByDescending { it.unread }

    fun current(run: AgentTask) = run.until > Instant.now() &&
        db.planning(prefix+run.id)?.let(AgentTask::decode)?.owns(run) == true

    fun create(task: AgentTask) = db.atomic {
        val existing = list().firstOrNull { !it.ended && it.kind == task.kind &&
            it.keyword == task.keyword && it.comparePlans == task.comparePlans && it.audience == task.audience }
        if (existing == null) db.putPlanning(prefix+task.id,task.encode())
        existing ?: task
    }

    fun replace(old: AgentTask, next: AgentTask?): Boolean = db.atomic {
        val key = prefix+old.id
        val stored = db.planning(key)?.let(AgentTask::decode) ?: return@atomic false
        if (stored.version != old.version || stored.status != old.status) return@atomic false
        if (next == null || next.ended) db.clearAssignmentStudy(old.id)
        if (next == null) db.clearPlanning(key) else {
            require(next.id == old.id && next.version > old.version)
            db.putPlanning(key,next.encode())
        }
        true
    }

    fun revoke(sources: Set<CampusSource>) = db.atomic {
        for (task in list()) if (task.sources.any { it in sources }) {
            db.clearAssignmentStudy(task.id)
            db.putPlanning(prefix+task.id,task.copy(version=task.version+1,
                status=if (task.ended) task.status else WorkStatus.PAUSED,
                matches=emptyList(),seen=emptySet(),checked=0,problem="来源授权已变更，请重新核对").encode())
        }
    }
}
