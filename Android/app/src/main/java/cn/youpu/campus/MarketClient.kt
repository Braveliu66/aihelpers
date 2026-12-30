package cn.youpu.campus

import android.app.Application
import android.app.NotificationManager
import android.os.SystemClock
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

internal fun MarketThread.alertId(): String? =
    if (visible && state != "closed" && unread > 0 && lastId.isNotBlank()) "market:$id:$lastId" else null

internal const val OPEN_MARKET = "cn.youpu.campus.OPEN_MARKET"
private const val MARKET_CHANNEL = "market"
private const val MARKET_NOTICE = 41

private fun NotificationManager.marketAllowed() = areNotificationsEnabled() &&
    getNotificationChannel(MARKET_CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

// 只在业务变化后核对目录，正文的收取与确认仍由集市页负责。
@Composable
internal fun MarketNotices(model: CampusModel, owner: String, inMarket: Boolean) {
    val live = model.live ?: return
    val app = model.getApplication<Application>()
    val manager = app.getSystemService(NotificationManager::class.java)
    val viewing by rememberUpdatedState(inMarket)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(owner) { manager.cancel(owner, MARKET_NOTICE) }
    LaunchedEffect(owner, live, lifecycle) {
        val session = DeviceSession(app)
        // 目录变化（含预留/售出）与新消息共用一次核对，重连本身不发提醒。
        val prefs = MessagePrefs(app, owner)
        fun revision() = live.revision("market", includeReady = false)
        fun visible() = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        var cursor = revision()
        while (isActive) {
            snapshotFlow { revision() }.first { it != cursor }
            delay(250)
            cursor = revision()
            if (visible() && viewing) continue
            if (!visible() && (!live.connected || !prefs.enabled("market") || !manager.marketAllowed())) continue
            safelyMessage(owner) {
                val threads = withContext(Dispatchers.IO) {
                    session.request(owner, "market/inbox").objects("threads").map(::MarketThread)
                }
                if (model.reader == owner) marketMessages(app, owner, threads, quiet = visible() && viewing)
            }
        }
    }
}

// 按服务端平台账号和会话分区，绑定后换登录方式仍可查看原聊天。正文不随账号资料备份。
private class MarketHistory(private val app: Application, private val account: String) {
    companion object { private val lock = Mutex() }

    private fun file(thread: String) = EncryptedFile(app, marketArchiveKey(account, thread))
    private val outbox = file("outbox")
    private fun imagePath(message: MarketMessage) = java.io.File(app.noBackupFilesDir,
        "${marketArchiveKey(account,message.thread)}-${UUID.fromString(message.id)}.jpg.enc")
    private fun image(message: MarketMessage) =
        EncryptedFile(app,marketArchiveKey(account,message.thread),imagePath(message))

    suspend fun photo(message: MarketMessage) = image(message).read()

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

    suspend fun save(batch: List<MarketMessage>, photos: Map<String,String>) = lock.withLock {
        batch.groupBy { it.thread }.mapValues { (thread, incoming) ->
            val original = stored(thread)
            val updated = mergeMarketMessages(original, incoming)
            val removed = updated.filter { it.recalled }.mapTo(hashSetOf()) { it.id }
            for (message in incoming) {
                if (message.id in removed) {
                    // 每张图与会话共用密钥，禁止调用 forget() 删除整段会话的密钥。
                    val path = imagePath(message)
                    android.util.AtomicFile(path).delete()
                    check(!path.exists())
                } else if (message.hasPhoto) {
                    val bytes = Base64.getDecoder().decode(photos.getValue(message.id))
                    val target = image(message)
                    target.write(bytes)
                    check(bytes.contentEquals(target.read()))
                }
            }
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
        401 -> "请重新登录问小懂后进入集市。"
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
    val app: Application, val owner: String?, private val jobs: CoroutineScope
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
    private val lastScope = app.getSharedPreferences("market-scope",0)
    var previewing by mutableStateOf(false)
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

    private suspend fun showPreview(area: String) {
        val account = owner ?: return
        if (items.isNotEmpty()) return
        val cached = sessions.preview(account,"market/items?scope=$area") ?: return
        val rows = runCatching { cached.items().map(::MarketItem) }.getOrNull() ?: return
        if (scope.isNotEmpty() && scope != area) return
        items = rows
        scope = area
        previewing = true
    }

    suspend fun item(id: String): MarketItem? {
        items.firstOrNull { it.id == id }?.let { return it }
        if (me == null || previewing) return null
        if (me?.student == true && scope != "campus")
            list("campus").firstOrNull { it.id == id }?.let { return it }
        return if (scope == "city") null else list("city").firstOrNull { it.id == id }
    }

    suspend fun chatPhoto(message: MarketMessage) = history?.photo(message)

    private suspend fun save(batch: List<MarketMessage>, photos: Map<String,String>) {
        val updated = withContext(Dispatchers.IO) { requireNotNull(history).save(batch,photos) }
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
        val previous = threads.associateBy { it.id }
        for (chat in chats) if (chat.recallVersion > 0 &&
            (previous[chat.id]?.recallVersion != chat.recallVersion || chat.id !in messages)) {
            // 先收回旧页，补查失败时也不能露出已知过期的缩略图和正文。
            messages = messages - chat.id
            if (previous[chat.id] == null) {
                val local = withContext(Dispatchers.IO) { archive.load(chat.id) }
                if (local.count { it.recalled } == chat.recallVersion) {
                    messages = messages + (chat.id to local)
                    continue
                }
            }
            val markers = request("recalls?thread=${UUID.fromString(chat.id)}").recallMarkers(chat.id)
            save(markers, emptyMap())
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
        if (owner != null) safelyMessage(owner) {
            val target = activeChat?.takeIf { it.first == owner }?.second
            marketMessages(app, owner, chats, quiet = target == null && previous.isEmpty())
        }
        relations = rules
        schoolsReady = box.getBoolean("schoolsReady")
        if (scope.isEmpty() || scope in listOf("campus","mine") && !person.student) {
            previewing = false
            scope = if (person.student) "campus" else "city"
            items = emptyList()
        }
    }

    private suspend fun receive() {
        // 离线积压超过单页时，上一批落盘并确认后再取下一批。
        do {
            val pending = request("pending?images=true")
            if (pending.optBoolean("partial")) schoolsReady = false
            val rows = pending.objects("messages")
            val incoming = rows.map { MarketMessage(it, false) }
            val photos = rows.filter { it.has("photo") }.associate { it.getString("id") to it.getString("photo") }
            receiveMarketMessages(incoming, { save(it,photos) }) { saved ->
                request("action", JSONObject().put("op", "ack").put("ids", JSONArray(saved.map { it.id })))
            }
        } while (incoming.size == 100 || (incoming.isNotEmpty() && pending.optBoolean("more")))
    }

    private fun failed(e: Exception): String {
        if (previewing || e is ApiError && e.status in listOf(401,403,404)) {
            items = emptyList()
            previewing = false
        }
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

    private suspend fun reload(listings: Boolean) = coroutineScope {
        val previous = scope
        val rules = relations
        val before = threads
        // The listing independently verifies access. An unavailable inbox must not block it.
        val load = listings || retryListings
        val area = previous.ifEmpty { owner?.let { lastScope.getString(it,null) } ?: "campus" }
        suspend fun show(area: String): String {
            return try {
                owner?.let { sessions.visit(it,"market/items?scope=$area") }
                val result = list(area)
                if (scope.isEmpty() || scope == area) {
                    scope = area
                    items = result
                    previewing = false
                    owner?.let { lastScope.edit().putString(it,area).apply() }
                    retryListings = false
                }
                ""
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                retryListings = true
                failed(e)
            }
        }
        val first = if (load) async { show(area) } else null
        var issue = ""
        try {
            inbox()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (e is ApiError && e.status in listOf(401,403)) first?.cancelAndJoin()
            syncError = failed(e)
            return@coroutineScope
        }
        if (first != null) issue = first.await()
        if (load && area != scope || !load && (previous != scope || rules != relations ||
            marketListingChanged(before, threads))) issue = show(scope)
        if (me != null) try {
            receive()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { issue = failed(e) }
        syncError = issue
    }

    internal suspend fun observe(live: LiveUpdates?) {
        if (owner == null || owner == previewOwner) {
            busy = false
            syncError = "请登录问小懂后进入集市。"
            return
        }
        if (scope.isEmpty()) lock.withLock {
            lastScope.getString(owner,null)?.let { showPreview(it) }
        }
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
                if (scope != this@MarketState.scope) {
                    items = emptyList()
                    previewing = false
                    this@MarketState.scope = scope
                    showPreview(scope)
                }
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
                    if (op == "recall") {
                        val thread = body.getString("thread")
                        messages[thread]?.find { it.id == body.getString("id") }?.let {
                            save(listOf(it.asRecalled()), emptyMap())
                        }
                    }
                    reload(op !in setOf("send", "ask", "read", "finish", "report", "publish","recall"))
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
                val id = response.getString("id")
                val photo = message.photo
                val row = MarketMessage(id, response.getString("thread"), message.clientId, response.getLong("at"),
                    if (photo == null) message.text else "[图片]", true, photo != null, isRequest = message.op == "ask")
                save(listOf(if (response.optBoolean("recalled")) row.asRecalled() else row),
                    if (photo == null) emptyMap() else mapOf(id to photo))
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
