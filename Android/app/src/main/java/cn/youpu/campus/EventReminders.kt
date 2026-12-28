package cn.youpu.campus

import android.app.Application
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDateTime
import java.util.UUID

private val eventFileLock = Mutex()

internal class EventFile(app: Application,owner: String) {
    private val file = EncryptedFile(app,"event-prefs-$owner")
    suspend fun load() = eventFileLock.withLock { readEventPrefs(file.load()) }
    suspend fun save(prefs: EventPrefs) = eventFileLock.withLock { file.save(prefs.json()) }
}

internal fun eventNotice(key: EventKey,m: EventMark,e: CampusEvent,now: LocalDateTime): AppMessage? {
    if (!m.watched) return null
    val slot = e.sessions.find { it.id==key.session }
    val state = when {
        e.state=="cancelled" -> "活动已取消"
        slot==null -> "关注的场次已移除"
        m.remind && slot.start>now && slot.start<=now.plusMinutes(30) -> "活动即将开始"
        m.remind && !m.registered && !slot.full && slot.deadline!=null &&
            slot.deadline>now && slot.deadline<=now.plusHours(1) -> "报名即将截止"
        m.remind && e.benefits.isNotEmpty() && slot.end!=null &&
            now>=slot.end && now<slot.end.plusDays(1) -> "请核对参加情况与认定"
        m.version!=0 && e.version!=m.version -> "活动信息已更新"
        else -> return null
    }
    // 只保留变更类别。消息中心和锁屏均不复制活动内容，点开后重新核对可见范围。
    val id = readOwner("event","${e.id}/${key.session}/${e.version}/$state")
    return AppMessage("event:$id","event",state,"打开活动日历核对场次与安排","活动日历:${e.id}:${key.session}")
}

// 沿用已有消息定时任务和免打扰策略。没有关注、报名或提醒的账号不会触发网络请求。
internal suspend fun checkEventReminders(app: Application,owner: String) {
    if (!app.currentMessages(owner)) return
    val file = EventFile(app,owner)
    val now = LocalDateTime.now(beijing)
    val watched = file.load().marks.filterValues { mark ->
        mark.watched && (mark.start.isEmpty() || LocalDateTime.parse(mark.start)>now.minusDays(2))
    }
    if (watched.isEmpty()) return
    val session = DeviceSession(app)
    for ((id,marks) in watched.entries.groupBy { it.key.id }) {
        val event = try {
            session.request(owner,"$EVENT_PATH?id=${UUID.fromString(id)}").rows("items").singleOrNull()?.let(::readCampusEvent)
        } catch (e: ApiError) {
            when (e.status) { 404 -> null; 403 -> return; else -> throw e }
        } ?: continue
        val active = file.load().marks
        val alerts = marks.mapNotNull { (key,m) -> if (active[key]==m) eventNotice(key,m,event,now) else null }
        postMessages(app,owner,alerts)
    }
}
