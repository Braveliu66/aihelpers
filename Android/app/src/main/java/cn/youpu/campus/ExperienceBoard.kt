package cn.youpu.campus

import android.app.Application
import androidx.compose.runtime.*
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal val experienceTopics = listOf("选课学习","考试考证","竞赛科研","升学","实习就业","校园办事","校园生活","其他")

internal data class ExperienceFilter(val kind: String, val query: String = "", val scope: String = "",
    val categories: Set<String> = emptySet(), val sort: String = "", val status: String = "") {
    fun path(offset: Int): String {
        fun encode(s: String) = URLEncoder.encode(s, "UTF-8")
        return "?kind=$kind&offset=$offset&scope=$scope&sort=$sort&status=$status" +
            "&q=${encode(query.trim())}&categories=${encode(categories.joinToString(","))}"
    }
}

internal fun conversionLabel(owned: Boolean, solved: Boolean, state: String): String? = when {
    !owned || !solved -> null
    state == "approved" -> "保存最新讨论"
    state == "returned" -> "修改后重提"
    state == "pending" -> "查看审核进度"
    else -> "转为经验帖"
}

internal class ExperienceDraft(val kind: String, val base: JSONObject? = null, val source: JSONObject? = null) {
    private val initial = base ?: source
    var title by mutableStateOf(initial?.optString("title").orEmpty())
    var body by mutableStateOf(initial?.optString("body").orEmpty())
    var topics by mutableStateOf(initial?.strings("categories").orEmpty().toSet())
    var colleges by mutableStateOf(initial?.strings("colleges").orEmpty().toSet())
    var photos by mutableStateOf(initial?.strings("photos").orEmpty())
    fun json() = JSONObject().put("op","submit").put("kind",kind).put("title",title.trim())
        .put("body",body.trim()).put("categories",JSONArray(topics)).put("colleges",JSONArray(colleges))
        .put("photos",JSONArray(photos)).apply { if (source == null && base != null) put("id",base.getString("id")) }
}

internal class ExperienceBoard(app: Application, owner: String, private val scope: CoroutineScope) {
    val store = ExperienceStore(app, owner)
    val filters = mutableStateListOf(ExperienceFilter("story"),ExperienceFilter("help"))
    var tab by mutableIntStateOf(0)
    var mine by mutableStateOf("")
    var me by mutableStateOf(JSONObject())
    var items by mutableStateOf(listOf<JSONObject>())
    var more by mutableStateOf(false)
    var current by mutableStateOf<JSONObject?>(null)
    var draft by mutableStateOf<ExperienceDraft?>(null)
    var busy by mutableStateOf(false)
    var denied by mutableStateOf(false)
    var message by mutableStateOf("")
    var prompt by mutableStateOf(false)
    val colleges get() = me.rows("colleges").associate { it.getString("id") to it.getString("name") }
    val unread get() = me.rows("messages").count { !it.optBoolean("seen") }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: ApiError) {
                message = when (e.status) {
                    401,403 -> {
                        denied = true
                        items = emptyList()
                        current = null
                        draft = null
                        me = JSONObject()
                        "当前账号暂无有效本校身份。教务恢复后可在个人资料中核验。"
                    }
                    404 -> { current = null; items = emptyList(); "内容已移除或不可见，请刷新" }
                    409 -> "帖子已变化或正在审核，请返回刷新后重试"
                    else -> "操作未完成，请检查内容并重试"
                }
            } catch (_: Exception) { message = "未完成，请检查网络及本机存储后重试" }
            finally { busy = false }
        }
    }

    suspend fun load(append: Boolean = false) {
        if (mine == "local") {
            items = store.local()
            more = false
            return
        }
        if (!append) {
            me = store.get("/me")
            denied = false
            try {
                if (store.reconcile(me)) me = store.get("/me")
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                if (e.status == 401 || e.status == 403) throw e
                message = "转帖进度已变化，请刷新后确认"
            } catch (_: Exception) {
                message = "尚未确认最新讨论，请检查本机存储并刷新"
            }
        }
        if (mine == "inbox" || mine == "menu") return
        val offset = if (append) items.size else 0
        val path = if (mine.isEmpty()) filters[tab].path(offset) else "?mine=$mine&offset=$offset"
        val data = store.get(path)
        items = (if (append) items else emptyList()) + data.rows("items")
        more = data.optBoolean("more")
    }
    fun show(section: String, next: Int = tab) = run {
        current = null
        mine = section
        tab = next
        items = emptyList()
        more = false
        load()
    }
    fun open(p: JSONObject) = run {
        current = if (p.has("localStory")) p else store.detail(p.getString("id"),p.optString("state") != "published")
    }
    fun act(op: String, reply: String? = null, enabled: Boolean? = null, body: String = "") = run {
        val p = current ?: return@run
        val id = p.getString("id")
        val result = store.post(JSONObject().put("op",op).put("id",id).put("reply",reply)
            .put("enabled",enabled).put("body",body))
        if (op == "withdraw") { current = null; load() }
        else {
            current = store.detail(id)
            prompt = result.optBoolean("prompt")
            if (op == "report") message = "已提交举报"
        }
    }
    fun convert(p: JSONObject) = run {
        prompt = false
        val c = p.optJSONObject("conversion")
        when (c?.optString("state")) {
            "pending" -> message = "经验帖正在审核，原求助仍可查看"
            "approved" -> {
                current = null
                load()
                if (message.isEmpty()) message = if (me.rows("archives").any {
                    it.optString("source") == p.optString("id") && it.optBoolean("finished")
                }) "已转为经验，完整讨论保存在提交设备上" else "请在提交设备确认保存"
            }
            "returned" -> draft = ExperienceDraft("story",store.detail(c.getString("id"),true),p)
            else -> draft = ExperienceDraft("story",source=p)
        }
    }
    fun submit(d: ExperienceDraft) = run {
        store.submit(d.json(),d.source)
        draft = null
        current = null
        mine = "posts"
        items = emptyList()
        load()
        message = "已提交审核"
    }
}
