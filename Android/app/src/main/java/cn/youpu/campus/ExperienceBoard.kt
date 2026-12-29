package cn.youpu.campus

import android.app.Application
import androidx.compose.runtime.*
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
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
    var orgId by mutableStateOf(initial?.optString("orgId").orEmpty())
    var title by mutableStateOf(initial?.optString("title").orEmpty())
    var body by mutableStateOf(initial?.optString("body").orEmpty())
    var topics by mutableStateOf(initial?.strings("categories").orEmpty().toSet())
    var colleges by mutableStateOf(initial?.strings("colleges").orEmpty().toSet())
    var photos by mutableStateOf(initial?.strings("photos").orEmpty())
    fun json() = JSONObject().put("op","submit").put("kind",kind).put("title",title.trim())
        .put("body",body.trim()).put("categories",JSONArray(topics)).put("colleges",JSONArray(colleges))
        .put("photos",JSONArray(photos)).apply {
            if (source == null && base != null) put("id",base.getString("id"))
            if (orgId.isNotBlank()) put("orgId", orgId)
        }
}

internal fun experienceRows(old: List<JSONObject>, fresh: List<JSONObject>): List<JSONObject> {
    val previous = old.associateBy { it.getString("id") }
    return fresh.map { next ->
        previous[next.getString("id")]?.takeIf { it.toString() == next.toString() } ?: next
    }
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
    var previewing by mutableStateOf(false)
        private set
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
            finally {
                if (previewing) {
                    if (current != null) current = null else items = emptyList()
                    previewing = false
                }
                busy = false
            }
        }
    }

    suspend fun load(append: Boolean = false) = coroutineScope {
        if (mine == "local") {
            items = store.local()
            more = false
            return@coroutineScope
        }
        val list = mine != "inbox" && mine != "menu"
        fun page(offset: Int) = if (mine.isEmpty()) filters[tab].path(offset) else "?mine=$mine&offset=$offset"
        if (!append) {
            if (list && items.isEmpty() && !denied) {
                val cached = store.preview(page(0))?.rows("items")
                if (cached != null) {
                    items = cached
                    previewing = true
                }
            }
            launch {
                val profile = store.get("/me")
                if (me.toString() != profile.toString()) me = profile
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
        }
        if (!list) return@coroutineScope
        val incoming = if (append) items.toMutableList() else mutableListOf<JSONObject>()
        do {
            val data = store.get(page(incoming.size))
            val rows = data.rows("items")
            incoming.addAll(rows)
            more = data.optBoolean("more") && rows.isNotEmpty()
        } while (!append && !previewing && more && incoming.size < items.size)
        items = experienceRows(items,incoming.distinctBy { it.getString("id") })
        previewing = false
    }
    fun show(section: String, next: Int = tab) = run {
        current = null
        if (mine != section || next != tab) items = emptyList()
        mine = section
        tab = next
        more = false
        load()
    }
    suspend fun readDetail(id: String, draft: Boolean = false, withProfile: Boolean = false) {
        current = store.preview(store.detailPath(id,draft))?.rows("items")?.firstOrNull { it.optString("id") == id }
        previewing = current != null
        if (withProfile) me = store.get("/me")
        val verified = store.detail(id,draft)
        if (current?.toString() != verified.toString()) current = verified
        previewing = false
    }
    fun open(p: JSONObject) = run {
        if (p.has("localStory")) current = p
        else readDetail(p.getString("id"),p.optString("state") != "published")
    }
    fun act(op: String, reply: String? = null, enabled: Boolean? = null, body: String = "", sent: () -> Unit = {}) = run {
        val p = current ?: return@run
        val id = p.getString("id")
        val result = store.post(JSONObject().put("op",op).put("id",id).put("reply",reply)
            .put("enabled",enabled).put("body",body))
        sent()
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
        val result = try {
            store.submit(d.json(),d.source)
        } catch (e: ApiError) {
            if (e.status != 403 || d.orgId.isBlank()) throw e
            message = "组织发布权限已变化，请核对组织认证或切回个人身份。"
            return@run
        }
        draft = null
        current = null
        mine = "posts"
        items = emptyList()
        load()
        message = if (result.optString("state") == "published") "已用组织身份发布" else "已提交审核"
    }
}
