package cn.youpu.campus

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.json.JSONObject

internal class SharePage(tab: String = "", mine: String = "") {
    var filter by mutableStateOf(ShareFilter(tab, mine = mine))
    var grid by mutableStateOf(LazyStaggeredGridState())
    var rows by mutableStateOf(emptyList<SharePost>())
    var offset = 0
    var previewing by mutableStateOf(false)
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
        previewing = false
        more = true
        error = null
    }

    fun remove(id: String) {
        if (rows.none { it.id == id }) return
        rows = rows.filterNot { it.id == id }
        offset = (offset - 1).coerceAtLeast(0)
    }
}

private fun message(e: Exception): String {
    if (e is CancellationException) throw e
    return when ((e as? ApiError)?.status) {
        400, 422 -> "请检查分享内容、图片或筛选条件"
        403 -> "发布身份已失效，请核对当前组织权限"
        404 -> "分享已删除或不可见"
        413 -> "图片过大，请更换后重试"
        429 -> "操作太频繁，请稍后重试"
        else -> "操作未完成，请检查网络后重试"
    }
}

internal class ShareBoard(app: Application, private val owner: String, private val scope: CoroutineScope) {
    private val session = DeviceSession(app)
    private val pages = shareTabs.keys.associateWith { SharePage(tab = it) } +
        shareMine.keys.associateWith { SharePage(mine = it) }
    var tab by mutableStateOf("goods")
    var mine by mutableStateOf("")
    val page get() = pages.getValue(mine.ifEmpty { tab })
    var denied by mutableStateOf<String?>(null)
    var selected by mutableStateOf<String?>(null)
    var post by mutableStateOf<SharePost?>(null)
    var draft by mutableStateOf<ShareDraft?>(null)
    var previewing by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    private suspend fun request(path: String, method: String = "GET", body: JSONObject? = null): JSONObject {
        try {
            return withContext(Dispatchers.IO) { session.request(owner, path, method, body) }
        } catch (e: ApiError) {
            if (e.status == 403 && body?.has("orgId") == true) throw e
            if (e.status == 401 || e.status == 403) {
                denied = if (e.status == 403) "好物分享仅限本校同学，请先关联学校身份。" else "请重新登录问小懂。"
                pages.values.forEach { it.reset() }
                post = null
                draft = null
            } else if (e.status == 404 && path.startsWith("shares/") && !path.startsWith("shares/photos/")) {
                forget(path.substringAfter('/').substringBefore('/'))
            }
            throw e
        }
    }

    suspend fun photo(id: String, thumb: Boolean): Bitmap {
        suspend fun decode(): Bitmap {
            val jpeg = if (id.length > 36) id else request("shares/photos/$id").getString("jpeg")
            return withContext(Dispatchers.Default) { decodeSharePhoto(jpeg, thumb) }
        }
        return if (id.length > 36) decode() else session.picture(owner, "shares/photos/$id", thumb) { decode() }
    }

    fun fetch(p: SharePage, refresh: Boolean = false) {
        if ((!p.more && !refresh) || p.job?.isActive == true) return
        // 返回列表只复核当前可见页。已加载页留在对应位置，继续向下滚动再取下一页。
        val offset = if (refresh) (p.grid.firstVisibleItemIndex.coerceAtMost((p.offset - 1).coerceAtLeast(0)) / 20) * 20 else p.offset
        val path = p.filter.path(offset)
        p.error = null
        p.job = scope.launch {
            try {
                if (offset == 0) {
                    val cached = session.preview(owner,path)
                    if (cached == null) p.rows = emptyList()
                    else if (p.rows.isEmpty()) p.rows = cached.rows("items").map(::SharePost)
                    p.previewing = cached != null
                }
                val previous = p.rows.associateBy { it.id }
                val result = request(path)
                val incoming = result.rows("items").map { row ->
                    val next = SharePost(row)
                    previous[next.id]?.takeIf { it.same(next) } ?: next
                }
                val more = result.getBoolean("hasMore") && incoming.isNotEmpty()
                val tail = if (refresh && more) p.rows.drop(offset + incoming.size) else emptyList()
                val ids = incoming.mapTo(hashSetOf()) { it.id }
                p.rows = (p.rows.take(offset).filterNot { it.id in ids } + incoming + tail).distinctBy { it.id }
                if (tail.isEmpty()) {
                    p.offset = offset + incoming.size
                    p.more = more
                }
            } catch (e: Exception) {
                if (isActive && (p.previewing || e is ApiError && e.status == 404)) {
                    p.rows = emptyList()
                    p.offset = 0
                }
                p.error = message(e)
            } finally {
                if (isActive) {
                    p.previewing = false
                    p.job = null
                }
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
        if (selected == id && post?.same(item) != true) post = item
        pages.values.forEach { p ->
            val removed = (p.filter.mine == "likes" && !item.liked) || (p.filter.mine == "favorites" && !item.favorited)
            if (removed) p.remove(id)
            else if (p.rows.any { it.id == id }) p.rows = p.rows.map { if (it.id == id && !it.same(item)) item else it }
            else if (p.filter.mine.isNotEmpty() && (p.filter.mine != "posts" || item.owned)) p.reset()
        }
    }

    fun open(id: String) = run {
        selected = id
        post = null
        try {
            post = session.preview(owner,"shares/$id")?.let(::SharePost)
            previewing = post != null
            read(id)
        } catch (e: Exception) {
            post = null
            throw e
        } finally { previewing = false }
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
