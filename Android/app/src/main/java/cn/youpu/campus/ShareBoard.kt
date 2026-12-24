package cn.youpu.campus

import android.app.Application
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.json.JSONObject

internal class SharePage(tab: String = "", mine: String = "") {
    var filter by mutableStateOf(ShareFilter(tab, mine = mine))
    var grid by mutableStateOf(LazyStaggeredGridState())
    var rows by mutableStateOf(emptyList<SharePost>())
    var offset = 0
    var more by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var job by mutableStateOf<Job?>(null)

    fun reset(next: ShareFilter = filter) {
        job?.cancel()
        job = null
        filter = next
        grid = LazyStaggeredGridState()
        rows = emptyList()
        offset = 0
        more = true
        error = null
    }

    fun remove(id: String) {
        if (rows.none { it.id == id }) return
        rows = rows.filterNot { it.id == id }
        offset--
    }
}

private fun message(e: Exception): String {
    if (e is CancellationException) throw e
    return when ((e as? ApiError)?.status) {
        400, 422 -> "请检查分享内容、图片或筛选条件"
        404 -> "分享已删除或不可见"
        413 -> "图片过大，请更换后重试"
        429 -> "操作太频繁，请稍后重试"
        else -> "操作未完成，请检查网络后重试"
    }
}

internal class ShareBoard(app: Application, private val owner: String, private val scope: CoroutineScope) {
    private val session = DeviceSession(app)
    private val thumbnails = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val pages = shareTabs.keys.associateWith { SharePage(tab = it) } +
        shareMine.keys.associateWith { SharePage(mine = it) }
    var tab by mutableStateOf("goods")
    var mine by mutableStateOf("")
    val page get() = pages.getValue(mine.ifEmpty { tab })
    var denied by mutableStateOf<String?>(null)
    var selected by mutableStateOf<String?>(null)
    var post by mutableStateOf<SharePost?>(null)
    var draft by mutableStateOf<ShareDraft?>(null)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    private suspend fun request(path: String, method: String = "GET", body: JSONObject? = null): JSONObject {
        try {
            return withContext(Dispatchers.IO) { session.request(owner, path, method, body) }
        } catch (e: ApiError) {
            if (e.status == 401 || e.status == 403) {
                denied = if (e.status == 403) "好物分享仅限本校同学，请先关联学校身份。" else "请重新登录有谱。"
                thumbnails.evictAll()
                pages.values.forEach { it.reset() }
                post = null
                draft = null
            } else if (e.status == 404 && path.startsWith("shares/") && path.count { it == '/' } == 1) {
                forget(path.substringAfter('/'))
            }
            throw e
        }
    }

    suspend fun photo(id: String, thumb: Boolean): Bitmap {
        val upload = id.length > 36
        if (!upload && thumb) thumbnails.get(id)?.let { return it }
        val jpeg = if (upload) id else request("shares/photos/$id").getString("jpeg")
        val bitmap = withContext(Dispatchers.Default) { decodeSharePhoto(jpeg, thumb) }
        if (!upload && thumb) thumbnails.put(id, bitmap)
        return bitmap
    }

    fun fetch(p: SharePage) {
        if (!p.more || p.job?.isActive == true) return
        p.error = null
        p.job = scope.launch {
            try {
                val result = request(p.filter.path(p.offset))
                val items = result.getJSONArray("items")
                val incoming = List(items.length()) { SharePost(items.getJSONObject(it)) }
                p.rows = (p.rows + incoming).distinctBy { it.id }
                p.offset += incoming.size
                p.more = result.getBoolean("hasMore") && incoming.isNotEmpty()
            } catch (e: Exception) {
                p.error = message(e)
            } finally {
                if (isActive) p.job = null
            }
        }
    }

    private fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                error = message(e)
            } finally {
                busy = false
            }
        }
    }

    private suspend fun read(id: String) {
        val item = SharePost(request("shares/$id"))
        if (selected == id) post = item
        pages.values.forEach { p ->
            val removed = (p.filter.mine == "likes" && !item.liked) || (p.filter.mine == "favorites" && !item.favorited)
            if (removed) p.remove(id)
            else if (p.rows.any { it.id == id }) p.rows = p.rows.map { if (it.id == id) item else it }
            else if (p.filter.mine.isNotEmpty() && (p.filter.mine != "posts" || item.owned)) p.reset()
        }
    }

    fun open(id: String) = run {
        selected = id
        post = null
        read(id)
    }

    fun react(item: SharePost, like: Boolean) = run {
        val action = if (like) "like" else "favorite"
        val enabled = if (like) !item.liked else !item.favorited
        request("shares/${item.id}/$action", "PUT", JSONObject().put("enabled", enabled))
        read(item.id)
    }

    fun respond(id: String, report: Boolean, body: String, reply: String?, done: () -> Unit) = run {
        val path = if (report) "reports" else "comments"
        request("shares/$id/$path", "POST", JSONObject().put("body", body.trim()).put("replyTo", reply))
        done()
        if (!report) read(id)
    }

    fun publish(value: ShareDraft) = run {
        val current = post
        val body = withContext(Dispatchers.Default) { value.json() }
        val result = if (current == null) request("shares", "POST", body)
            else request("shares/${current.id}", "PUT", body)
        val id = result.getString("id")
        draft = null
        post = null
        selected = id
        if (current == null) tab = value.tab
        pages.values.filter { it.filter.mine.isNotEmpty() || it.filter.tab == value.tab || it.filter.tab == current?.draft?.tab }
            .forEach { it.reset() }
        read(id)
    }

    fun delete(id: String) = run {
        request("shares/$id", "DELETE")
        forget(id)
    }

    private fun forget(id: String) {
        pages.values.forEach { it.remove(id) }
        if (selected == id) {
            post = null
            selected = null
            draft = null
        }
    }
}
