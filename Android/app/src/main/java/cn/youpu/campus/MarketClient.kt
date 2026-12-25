package cn.youpu.campus

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import java.util.UUID

private fun JSONObject.objects(key: String) = getJSONArray(key).let { rows ->
    List(rows.length()) { rows.getJSONObject(it) }
}

// 按服务端平台账号和会话分区，绑定后换登录方式仍可查看原聊天。正文不随账号资料备份。
private class MarketHistory(private val app: Application, private val account: String) {
    companion object { private val lock = Mutex() }

    private fun file(thread: String) = EncryptedFile(app, marketArchiveKey(account, thread))
    private val outbox = file("outbox")

    private suspend fun pending(): MarketSend? = outbox.load()?.let {
        check(it.getString("account") == account && it.has("clientId"))
        MarketSend(account, it)
    }

    suspend fun restore() = lock.withLock { pending() }

    suspend fun prepare(attempt: MarketSend) = lock.withLock {
        check(attempt.canResume(account))
        val previous = pending()
        if (previous == null) {
            outbox.save(attempt.body().put("account", account))
            check(pending() == attempt)
        } else check(previous == attempt)
    }

    suspend fun clear(attempt: MarketSend) = lock.withLock {
        if (pending() == attempt) outbox.forget()
    }

    private suspend fun stored(thread: String) = file(thread).load()?.objects("messages")?.map {
        MarketMessage(it, it.getBoolean("mine")).also { message -> check(message.thread == thread) }
    }.orEmpty()

    suspend fun load(thread: String) = lock.withLock { stored(thread) }

    suspend fun save(batch: List<MarketMessage>) = lock.withLock {
        batch.groupBy { it.thread }.mapValues { (thread, incoming) ->
            val original = stored(thread)
            val updated = mergeMarketMessages(original, incoming)
            if (updated != original) {
                file(thread).save(JSONObject().put("messages", JSONArray(updated.map { it.json() })))
                check(stored(thread) == updated)
            }
            updated
        }
    }
}

private fun marketError(e: Exception): String {
    if (e is CancellationException) throw e
    return when ((e as? ApiError)?.status) {
        400, 422 -> "请检查输入内容和图片。"
        401 -> "请重新登录有谱后进入集市。"
        403 -> "当前无法联系对方或没有操作权限。"
        404 -> "商品已删除或当前不可见。"
        409 -> "状态已更新，请刷新后重试。"
        413 -> "图片过大，请更换图片。"
        429 -> "操作过于频繁，请稍后重试。"
        503 -> "消息中转暂不可用，请稍后重试。"
        else -> if (e is IOException) "暂时无法连接，请检查网络。" else "集市同步失败，请稍后重试。"
    }
}

internal class MarketState(
    private val app: Application, private val owner: String?, private val jobs: CoroutineScope
) {
    private val sessions = DeviceSession(app)
    private val lock = Mutex()
    private var history: MarketHistory? = null
    private var pending by mutableStateOf<MarketSend?>(null)
    private var onRetried: (JSONObject) -> Unit = {}
    val canRetry get() = pending != null
    var me by mutableStateOf<MarketPerson?>(null)
        private set
    val showGender get() = me?.showGender == true
    var scope by mutableStateOf("")
        private set
    var items by mutableStateOf(emptyList<MarketItem>())
        private set
    var threads by mutableStateOf(emptyList<MarketThread>())
        private set
    var relations by mutableStateOf(emptyList<MarketRelation>())
        private set
    var messages by mutableStateOf(emptyMap<String, List<MarketMessage>>())
        private set
    var schoolsReady by mutableStateOf(false)
        private set
    var busy by mutableStateOf(true)
        private set
    private var actionError by mutableStateOf("")
    private var syncError by mutableStateOf("")
    val error get() = actionError.ifBlank { syncError }

    private suspend fun request(path: String, body: JSONObject? = null) = withContext(Dispatchers.IO) {
        sessions.request(owner?.takeUnless { it == previewOwner } ?: throw ApiError(401),
            "market/$path", if (body == null) "GET" else "POST", body)
    }

    suspend fun picture(id: String, full: Boolean, decode: suspend (ByteArray) -> android.graphics.Bitmap) =
        sessions.picture(requireNotNull(owner), "market/photo/$id", !full) { decode(photo(id)) }

    private suspend fun photo(id: String): ByteArray = withContext(Dispatchers.IO) {
        Base64.getDecoder().decode(request("photo/${UUID.fromString(id)}").getString("jpeg"))
    }

    private suspend fun list(area: String): List<MarketItem> = withContext(Dispatchers.IO) {
        request("items?scope=$area").items().map(::MarketItem)
    }

    suspend fun item(id: String): MarketItem? {
        items.firstOrNull { it.id == id }?.let { return it }
        if (me?.student == true && scope != "campus")
            list("campus").firstOrNull { it.id == id }?.let { return it }
        return if (scope == "city") null else list("city").firstOrNull { it.id == id }
    }

    private suspend fun save(batch: List<MarketMessage>) {
        val updated = withContext(Dispatchers.IO) { requireNotNull(history).save(batch) }
        messages = messages + updated
    }

    private suspend fun inbox() {
        val box = request("inbox")
        val person = MarketPerson(box.getJSONObject("me"))
        check(me == null || me?.id == person.id)
        val chats = box.objects("threads").map(::MarketThread)
        val rules = box.objects("relations").map(::MarketRelation)
        val archive = history ?: MarketHistory(app, person.id).also {
            pending = it.restore()
            if (pending != null) actionError = "有一条上次未确认的消息。重试将沿用原收件人和消息编号。"
            history = it
        }
        val missing = chats.map { it.id }.filterNot { messages.containsKey(it) }
        if (missing.isNotEmpty()) {
            val saved = withContext(Dispatchers.IO) { missing.associateWith { archive.load(it) } }
            messages = messages + saved
        }
        if (me?.student == true && !person.student) {
            items = emptyList()
            ContentCache.clear(app, requireNotNull(owner), "market")
        }
        me = person
        threads = chats
        relations = rules
        schoolsReady = box.getBoolean("schoolsReady")
        if (scope.isEmpty() || scope == "campus" && !person.student) {
            scope = if (person.student) "campus" else "city"
            items = emptyList()
        }
    }

    private suspend fun receive() {
        val pending = request("pending")
        if (pending.optBoolean("partial")) schoolsReady = false
        val incoming = pending.objects("messages").map { MarketMessage(it, false) }
        receiveMarketMessages(incoming, ::save) { saved ->
            request("action", JSONObject().put("op", "ack").put("ids", JSONArray(saved.map { it.id })))
        }
    }

    private fun failed(e: Exception): String {
        if (e is ApiError && e.status == 401) {
            me = null
            messages = emptyMap()
            threads = emptyList()
            relations = emptyList()
            items = emptyList()
            history = null
            pending = null
            onRetried = {}
            actionError = ""
        }
        return marketError(e)
    }

    private var retryListings = false

    private suspend fun reload(listings: Boolean) {
        val previous = scope
        try {
            inbox()
        } catch (e: Exception) {
            if (listings) retryListings = true
            syncError = failed(e)
            return
        }
        // 中转库暂不可用时，已授权的商品列表仍可查看。
        var issue = ""
        if (listings || retryListings || previous != scope) try {
            items = list(scope)
            retryListings = false
        } catch (e: Exception) {
            retryListings = true
            if (e is ApiError && e.status == 403) items = emptyList()
            issue = failed(e)
        }
        if (me != null) try {
            receive()
        } catch (e: Exception) {
            issue = failed(e)
        }
        syncError = issue
    }

    internal suspend fun poll() {
        if (owner == null || owner == previewOwner) {
            busy = false
            syncError = "请登录有谱后进入集市。"
            return
        }
        var round = 0
        while (currentCoroutineContext().isActive) {
            lock.withLock {
                val initial = round == 0
                try {
                    reload(round++ % 5 == 0)
                } finally {
                    if (initial) busy = false
                }
            }
            delay(5000)
        }
    }

    fun dismissError() {
        val attempt = pending
        if (attempt != null) {
            if (busy) return
            jobs.launch {
                lock.withLock {
                    try {
                        history?.clear(attempt)
                    } catch (e: Exception) {
                        actionError = failed(e)
                    }
                }
            }
        }
        pending = null
        onRetried = {}
        syncError = ""
        actionError = ""
    }

    fun retry() {
        pending?.takeIf { it.account == me?.id }?.let { action(it.body(), onRetried) }
    }

    fun refresh() {
        jobs.launch { lock.withLock { reload(true) } }
    }

    fun select(scope: String) {
        require(scope in setOf("campus", "city", "mine", "favorites"))
        jobs.launch {
            lock.withLock {
                if (scope != this@MarketState.scope) items = emptyList()
                this@MarketState.scope = scope
                reload(true)
            }
        }
    }

    fun action(body: JSONObject, success: (JSONObject) -> Unit = {}) {
        val op = body.getString("op")
        val attempt = if (op == "send" || op == "ask")
            MarketSend(me?.id ?: return, body) else null
        if (attempt != null && pending != null && attempt != pending) return
        if (op != "read") {
            if (busy) return
            busy = true
            if (pending == null) actionError = ""
        }
        jobs.launch {
            lock.withLock {
                try {
                    if (me == null) throw ApiError(401)
                    val response = if (attempt != null) send(attempt) else request("action", body)
                    if (attempt != null) {
                        pending = null
                        onRetried = {}
                        actionError = ""
                    }
                    reload(op !in setOf("send", "ask", "read", "finish", "report", "publish"))
                    if (me != null) success(response)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (op != "read") {
                        actionError = failed(e)
                        if (attempt != null && me?.id == attempt.account) {
                            if (e !is ApiError || e.status >= 500 || e.status == 429) {
                                pending = attempt
                                onRetried = success
                            } else {
                                pending = null
                                onRetried = {}
                                try { history?.clear(attempt) } catch (err: Exception) { actionError = failed(err) }
                            }
                        }
                    }
                } finally {
                    if (op != "read") busy = false
                }
            }
        }
    }

    // 发送方无法从接收方的中转件恢复正文，离开页面也要先保存已确认的发送结果。
    private suspend fun send(attempt: MarketSend) = withContext(NonCancellable) {
        val archive = requireNotNull(history)
        sendMarketMessage(attempt, archive::prepare, { message ->
            val response = request("action", message.body())
            if (response.has("id")) {
                save(listOf(MarketMessage(response.getString("id"), response.getString("thread"),
                    message.clientId, response.getLong("at"), message.text, true)))
            }
            response
        }, archive::clear)
    }
}

@Composable
internal fun rememberMarket(model: CampusModel): MarketState {
    val owner = model.account?.owner?.takeUnless { model.preview }
    val jobs = key(owner) { rememberCoroutineScope() }
    val state = remember(owner, jobs) { MarketState(model.getApplication(), owner, jobs) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { state.poll() }
    }
    return state
}
