package cn.youpu.campus

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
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

internal fun marketCheckDelay(connected: Boolean, failures: Int, relayUnavailable: Boolean = false): Long = when {
    failures > 0 -> (5_000L shl (failures - 1).coerceAtMost(5)).coerceAtMost(120_000L)
    connected -> 60_000L
    else -> 15_000L
}.coerceAtLeast(if (relayUnavailable) 60_000L else 0L)

internal fun marketListingChanged(before: List<MarketThread>, after: List<MarketThread>): Boolean {
    val previous = before.associateBy { it.id }
    return after.any { row ->
        val old = previous[row.id] ?: return@any false
        old.ended != row.ended || old.reserved != row.reserved ||
            old.reservedHere != row.reservedHere || old.blocked != row.blocked
    }
}

internal class MarketNoticesSeen {
    private var previous = emptySet<String>()

    fun update(threads: List<MarketThread>): Boolean {
        val fresh = threads.any {
            it.visible && it.state != "closed" && it.unread > 0 && it.lastId.isNotEmpty() && it.lastId !in previous
        }
        previous = threads.mapTo(mutableSetOf()) { it.lastId }
        return fresh
    }
}

internal const val OPEN_MARKET = "cn.youpu.campus.OPEN_MARKET"
private const val MARKET_CHANNEL = "market"
private const val MARKET_NOTICE = 41

private fun NotificationManager.marketAllowed() = areNotificationsEnabled() &&
    getNotificationChannel(MARKET_CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

private fun NotificationManager.showMarketNotice(app: Application, owner: String) {
    createNotificationChannel(NotificationChannel(MARKET_CHANNEL, "闲置集市", NotificationManager.IMPORTANCE_DEFAULT))
    val intent = Intent(app, MainActivity::class.java).setAction(OPEN_MARKET).putExtra("marketOwner", owner)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    val tap = PendingIntent.getActivity(app, MARKET_NOTICE, intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val notice = Notification.Builder(app, MARKET_CHANNEL).setSmallIcon(R.drawable.ic_bell)
        .setContentTitle("闲置集市有新消息").setContentIntent(tap).setAutoCancel(true)
        .setVisibility(Notification.VISIBILITY_PRIVATE).build()
    try { notify(owner, MARKET_NOTICE, notice) } catch (_: SecurityException) { }
}

// 只在业务变化后核对目录，正文的收取与确认仍由集市页负责。
@Composable
internal fun MarketNotices(model: CampusModel, owner: String, inMarket: Boolean) {
    val seen = remember(owner) { MarketNoticesSeen() }
    val live = model.live ?: return
    val app = model.getApplication<Application>()
    val manager = app.getSystemService(NotificationManager::class.java)
    val viewing by rememberUpdatedState(inMarket)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(owner) {
        onDispose { manager.cancel(owner, MARKET_NOTICE) }
    }
    if (inMarket) LaunchedEffect(owner, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            manager.cancel(owner, MARKET_NOTICE)
        }
    }
    LaunchedEffect(owner, live, lifecycle) {
        val session = DeviceSession(app)
        // 仅新消息唤醒，重连、预留与关系变化不为历史未读再发通知。
        fun revision() = live.revision("market_message", includeReady = false)
        fun visible() = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        var cursor = revision()
        while (isActive) {
            snapshotFlow { revision() }.first { it != cursor }
            delay(250)
            cursor = revision()
            if (visible() && viewing) continue
            if (!visible() && (!live.connected || !manager.marketAllowed())) continue
            val threads = try {
                withContext(Dispatchers.IO) {
                    session.request(owner, "market/inbox").objects("threads").map(::MarketThread)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { continue }
            if (model.reader != owner || !seen.update(threads)) continue
            if (visible()) {
                if (!viewing) Toast.makeText(app, "闲置集市有新消息", Toast.LENGTH_SHORT).show()
            } else if (live.connected && manager.marketAllowed()) manager.showMarketNotice(app, owner)
        }
    }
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
        // 离线积压超过单页时，上一批落盘并确认后再取下一批。
        do {
            val pending = request("pending")
            if (pending.optBoolean("partial")) schoolsReady = false
            val incoming = pending.objects("messages").map { MarketMessage(it, false) }
            receiveMarketMessages(incoming, ::save) { saved ->
                request("action", JSONObject().put("op", "ack").put("ids", JSONArray(saved.map { it.id })))
            }
        } while (incoming.size == 100)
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
        val rules = relations
        val before = threads
        try {
            inbox()
        } catch (e: Exception) {
            if (listings) retryListings = true
            syncError = failed(e)
            return
        }
        // 中转库暂不可用时，已授权的商品列表仍可查看。
        var issue = ""
        if (listings || retryListings || previous != scope || rules != relations ||
            marketListingChanged(before, threads)) try {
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

    internal suspend fun observe(live: LiveUpdates?) {
        if (owner == null || owner == previewOwner) {
            busy = false
            syncError = "请登录有谱后进入集市。"
            return
        }
        // 回到前台时等一次短握手，首屏加载同时完成 ready 补查。旧服务或弱网不长等。
        if (live != null && !live.connected) withTimeoutOrNull(350L) { live.online.first { it } }
        var nextList = 0L
        var failures = 0
        while (currentCoroutineContext().isActive) {
            val revision = live?.revision("market")
            lock.withLock {
                val initial = nextList == 0L
                try {
                    val now = SystemClock.elapsedRealtime()
                    val refresh = now >= nextList
                    reload(refresh)
                    if (refresh) nextList = now + 60_000L
                    failures = if (syncError.isEmpty() && schoolsReady) 0 else failures + 1
                } finally {
                    if (initial) busy = false
                }
            }
            // 合并突发消息，查询进行中收到的变化也会补查。旧服务无推送时保留低频同步。
            val wait = marketCheckDelay(live?.connected == true, failures, me != null && !schoolsReady)
            if (live == null) delay(wait)
            else if (withTimeoutOrNull(wait) {
                snapshotFlow { live.revision("market") }.first { it != revision }
            } != null) delay(250)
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
    val live = model.live
    LaunchedEffect(state, lifecycle, live) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { state.observe(live) }
    }
    return state
}
