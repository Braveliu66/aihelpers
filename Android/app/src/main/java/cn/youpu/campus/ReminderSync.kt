package cn.youpu.campus

import android.app.Application
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

private val remoteChecks = Mutex()

private suspend fun checkCampus(app: Application, owner: String, session: DeviceSession) {
    val file = EncryptedFile(app,"article-versions-$owner")
    val old = file.load()
    val articles = session.request(owner,"campus/article-versions?activeOnly=true").items()
    val versions = JSONObject()
    val posts = mutableListOf<AppMessage>()
    val changes = if(old==null) emptyList() else articles.filter { old.optInt(it.getString("id")) < it.getInt("revision") }
    val titles=changes.chunked(100).flatMap { batch ->
        try {
            session.request(owner,"campus/article-titles","POST",
                JSONObject().put("ids",JSONArray(batch.map { it.getString("id") }))).items()
        } catch(e:ApiError) { if(e.status==404) emptyList() else throw e }
    }.associate { (it.getString("id") to it.getInt("revision")) to it.getString("title") }
    for (article in articles) {
        val id = article.getString("id")
        val version = article.getInt("revision")
        versions.put(id,version)
        if (old == null || old.optInt(id) >= version) continue
        val channel = article.valueOfField("channel")
            ?: session.request(owner,"campus/articles/$id").getString("channel")
        val label = channels[channel] ?: continue
        val target = if (channel in setOf("job","internship","startup","fair")) "校招信息" else "校园资讯"
        val title = if (old.has(id)) "内容更新" else "新增资讯"
        posts += AppMessage("article:$id:$version",channel,label,titles[id to version]?.let { "$title · $it" } ?: "$title，点击查看详情","$target:$id")
    }
    if (!app.currentMessages(owner)) return
    if (old == null || old.toString() != versions.toString()) {
        if (old != null) {
            val obsolete = old.keys().asSequence().filter { old.optInt(it) != versions.optInt(it) }
                .map { "article:$it:${old.getInt(it)}" }.toList()
            removeMessages(app,owner,obsolete)
        }
        postMessages(app,owner,posts)
        file.save(versions)
    }
}

private suspend fun checkAcademic(app: Application, owner: String, session: DeviceSession) {
    val file = EncryptedFile(app,"reminders-$owner")
    val data = file.load() ?: JSONObject()
    val stamps = data.optJSONObject("jobs") ?: JSONObject()
    val jobs = session.schoolData(owner,"jobs").items().distinctBy { it.getString("section") }
        .associateBy { it.getString("section") }
    val messages = mutableListOf<AppMessage>()
    val now = System.currentTimeMillis()
    val day = LocalDate.now(beijing)
    var changed = false
    // 常态只查有谱任务状态。部分失败不删除旧快照，未开放的相邻补考不影响已确认的本学期记录。
    for (section in listOf("scores","gpa","exams","schedule")) {
        val job = jobs[section]
        val status = job?.getString("state")
        val stamp = if (job == null) "baseline" else "${job.getLong("id")}:${job.getString("updatedAt")}"
        if (stamps.optString(section) == stamp || stamps.optString(section) == "$stamp:$day") continue
        if (status in listOf("running","queued","cancelled") || status == "partial" && job?.isNull("reason") == true) continue
        if (status == "failed" || status == "verification") {
            val label = if (status == "verification") "请重新验证教务身份" else "稍后可以重试，已保留上次记录。"
            messages += AppMessage("sync:$stamp","sync","${schoolTitles[section]}暂未同步",label,"教务个人数据")
            if (stamps.has(section)) {
                stamps.put(section,stamp)
                changed = true
                continue
            }
        }
        when (section) {
            "scores","gpa" -> gradeUpdates(section,session.schoolData(owner,section).items(),data)?.let(messages::add)
            "exams" -> messages += examUpdates(session.schoolData(owner,section).items(),data,now,status == "done")
            "schedule" -> {
                val result = session.request(owner,"school/schedule/snapshot")
                val rows = result.optJSONArray("weeks")
                if (rows != null && rows.length() > 0) {
                    val weeks = parseWeeks(rows.toString(),rows.getJSONObject(0).getString("scope"))
                    val current = courseDates(weeks,day)
                    if (current == null) {
                        // 假期或周次尚未开放，次日再校验日期，不随每轮同步重取整学期。
                        stamps.put(section,"$stamp:$day")
                        changed = true
                        continue
                    }
                    val previous = data.rows("courses")
                    val valid = current.map { it.toString() }.toSet()
                    if (data.has("courses") && (previous.map { it.toString() }.toSet() != valid)) {
                        messages += AppMessage("course:"+result.getString("version"),"course","课程安排有变化",
                            "上课时间、节次或教室有调整，请核对最新课表。","课程表")
                    }
                    data.put("courses",JSONArray(current))
                }
            }
        }
        stamps.put(section,stamp)
        changed = true
    }
    if (!changed || !app.currentMessages(owner)) return
    data.put("jobs",stamps)
    if (data.has("summary")) {
        val summary = firstExams(data.rows("exams"),data.rows("metadata"),now)
        if (summary == null) {
            removeMessage(app,owner,"exam-initial")
            data.remove("summary")
        } else if (summary != data.optString("summary")) {
            postMessages(app,owner,listOf(AppMessage("exam-initial","exam","近期考试安排",summary,"考试安排",important=true)),quiet=true)
            data.put("summary",summary)
        }
    }
    postMessages(app,owner,messages)
    file.save(data)
}

internal suspend fun checkReminders(app: Application, owner: String, topics: Set<String>) = withContext(Dispatchers.IO) {
    if (!app.currentMessages(owner)) return@withContext
    if ("local" in topics && "academic" !in topics) refreshAlarms(app,owner)
    if ("academic" !in topics && "campus" !in topics) return@withContext
    remoteChecks.withLock {
        val session = DeviceSession(app)
        val account = session.restore() ?: return@withLock
        if (!account.canUse(owner,Instant.now().epochSecond)) return@withLock
        if (account.expiresAt - Instant.now().epochSecond <= 7*86400) {
            postMessage(app,owner,AppMessage("expiry:"+account.expiresAt,"account","登录即将到期","请在七天内重新登录，以便继续接收消息。",""))
        }
        val prefs = MessagePrefs(app,owner).data
        suspend fun binding(bound:Boolean) {
            if (prefs.contains("bound") && prefs.getBoolean("bound",false) != bound) {
                val title = if (bound) "校园访问权限已恢复" else "校园访问权限已变化，请检查绑定"
                postMessage(app,owner,AppMessage("binding:"+System.currentTimeMillis(),"account",title,"请在我的页面核对账号状态。",""))
            }
            prefs.edit().putBoolean("bound",bound).apply()
        }
        var failure: Exception? = null
        for (topic in topics) {
            try {
                when (topic) {
                    "academic" -> if (account.schoolLogin) checkAcademic(app,owner,session)
                    "campus" -> { checkCampus(app,owner,session); binding(true) }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: ApiError) {
                if (e.status == 401) throw e
                if (e.status == 403) {
                    val school = topic == "academic"
                    if (!school) binding(false)
                    val key = if (school) "reminders" else "article-versions"
                    EncryptedFile(app,"$key-$owner").forget()
                    editInbox(app,owner) { items ->
                        items.filterNot { if (school) it.type in setOf("course","grade","exam") else it.type in channels }
                    }
                } else failure = e
            } catch (e: Exception) { failure = e }
            if (topic == "academic") refreshAlarms(app,owner)
        }
        failure?.let { throw it }
    }
}
