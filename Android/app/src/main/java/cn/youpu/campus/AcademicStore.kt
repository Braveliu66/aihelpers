package cn.youpu.campus

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

internal val schoolTitles = linkedMapOf(
    "hub" to "教务个人数据", "profile" to "个人信息", "schedule" to "课程表",
    "exams" to "考试安排", "rooms" to "空闲教室", "scores" to "查成绩",
    "gpa" to "学分绩", "progress" to "学习进度", "cet" to "四六级",
    "innovation" to "创新学分"
)

internal fun academicDay(now: Instant = Instant.now()) =
    now.atZone(ZoneId.of("Asia/Shanghai")).minusHours(5).toLocalDate().toString()

internal fun savedAcademic(data: JSONObject?, active: String?, owner: String, section: String): JSONObject? =
    data?.takeIf { active == owner && it.optString("owner") == owner }?.optJSONObject(section)

internal fun roomsForWeek(batch: JSONObject, week: Int): JSONArray {
    val result = JSONArray()
    val rows = batch.getJSONArray("rooms")
    for (i in 0 until rows.length()) {
        val room = rows.getJSONObject(i)
        if (room.optInt("week") == week) result.put(room)
    }
    return result
}

internal fun schoolResponse(section: String, raw: String): JSONObject {
    val result = JSONObject()
    if (section.substringBefore('?') == "rooms") {
        if (raw.trim() == "null") return result
        val batch = JSONObject(raw)
        val rooms = batch.getJSONArray("rooms")
        if (section == "rooms") {
            val range = batch.getInt("first_week")..batch.getInt("last_week")
            require(range.first in 1..53 && range.last in range.first..53)
            require(rooms.objects().map { it.getInt("week") }.toSet() == range.toSet())
        }
        result.put("batch", batch)
    } else {
        val rows = JSONArray(raw)
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            if (section != "jobs") row.getJSONObject("data")
        }
        result.put("items", rows)
    }
    return result
}

// 推送仅标记本人栏目待核实，按需读取有谱缓存，不自动刷新学校。
internal class AcademicChanges {
    private var account: String? = null
    private val checked = mutableSetOf<String>()
    var revision by mutableIntStateOf(0)
        private set

    fun invalidate(owner: String) {
        account = owner
        checked.clear()
        revision++
    }

    fun pending(owner: String, section: String) =
        owner == account && section != "rooms" && section !in checked

    fun saved(owner: String, section: String, started: Int) {
        if (account == owner && revision == started) checked.add(section)
    }
}

// 空教室整批独立加密，切换个人栏目无需反复解密整学期教室表。
internal class AcademicStore(private val app: Application, private val sessions: DeviceSession) {
    val changes = AcademicChanges()
    private val lock = Mutex()
    private val downloads = Mutex()
    private val columns = listOf("rooms", "exams", "scores", "gpa", "profile", "progress", "cet", "innovation", "jobs")
    private fun file(owner: String, section: String) =
        EncryptedFile(app, if (section == "rooms") "rooms-$owner" else "academic-$owner")
    private fun activeOwner() =
        app.getSharedPreferences("active-session", Application.MODE_PRIVATE).getString("owner", null)

    suspend fun clear(owner: String) = lock.withLock {
        file(owner, "jobs").forget()
        file(owner, "rooms").forget()
    }

    private suspend fun read(owner: String, section: String) = try {
        file(owner, section).load()?.takeIf { it.optString("owner") == owner }
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (_: Exception) { null }

    suspend fun cached(owner: String, section: String) = lock.withLock {
        if (activeOwner() != owner) return@withLock null
        savedAcademic(read(owner, section), activeOwner(), owner, section)
    }

    suspend fun fetch(owner: String, section: String, force: Boolean = false, preload: Boolean = false): JSONObject = downloads.withLock {
        require(section in columns)
        val started = changes.revision
        val previous = cached(owner, section)
        if (!force && (preload || !changes.pending(owner, section)) && previous?.optString("savedDay") == academicDay())
            return@withLock previous
        try {
            val data = withContext(Dispatchers.IO) { sessions.schoolData(owner, section) }
            if (section == "rooms" && data.isNull("batch") && previous?.has("batch") == true)
                throw org.json.JSONException("missing room snapshot")
            data.put("savedDay", academicDay())
            lock.withLock {
                if (activeOwner() == owner) {
                    val current = if (section == "rooms") null else read(owner, section)
                    if (section == "gpa") withContext(Dispatchers.Default) {
                        mergeGpaHistory(current?.optJSONObject(section),data)
                    }
                    val saved = (current ?: JSONObject().put("owner", owner)).put(section, data)
                    try {
                        file(owner, section).save(saved)
                        changes.saved(owner, section, started)
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { data.put("cacheFailed", true) }
                }
            }
            data
        } catch (e: ApiError) {
            if (e.status == 403) clear(owner)
            throw e
        }
    }

    // 只从有谱读库。首次上线即预存未打开的栏目，单项同步后只补该项及任务状态。
    suspend fun prepare(owner: String, refreshed: String? = null) {
        val targets = when (refreshed) {
            null, "all" -> columns
            "schedule" -> listOf("jobs")
            else -> listOf(refreshed, "jobs")
        }
        var failure: Exception? = null
        for (section in targets) {
            if (activeOwner() != owner) return
            try {
                if (fetch(owner, section, force = refreshed != null, preload = true).optBoolean("cacheFailed"))
                    failure = java.io.IOException("cache write failed")
            } catch (e: ApiError) {
                if (e.status in listOf(401, 403, 429)) throw e
                failure = e
            } catch (e: org.json.JSONException) { failure = e }
            catch (e: IllegalArgumentException) { failure = e }
        }
        failure?.let { throw it }
    }
}
