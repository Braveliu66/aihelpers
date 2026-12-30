package cn.youpu.campus

import android.app.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.IOException

internal const val OPEN_FRIENDS = "cn.youpu.campus.OPEN_FRIENDS"
internal val noticeTypes = linkedMapOf("match" to "本周匹配揭晓","mutual" to "双向认识成功","message" to "聊天消息",
    "invitation" to "活动邀约与确认","expiry" to "匹配确认即将到期")

internal fun friendError(e: Exception) = when ((e as? ApiError)?.status) {
    400, 422 -> "请检查填写的内容与选项。"
    401 -> "登录已过期，请重新登录。"
    403 -> "当前操作不可用，请核对教务身份、活动权限及双方关系。"
    404 -> "内容不存在或已失效。"
    409 -> "资料或操作状态已更新，请刷新后再试。"
    429 -> "请求过于频繁，请稍后再试。"
    503 -> "服务暂不可用，请稍后重试。"
    else -> if (e is IOException) "连接中断，请检查网络后重试。" else "未能完成操作，请检查资料或稍后重试。"
}

internal fun friendRetryDelay(error: Exception, visible: Boolean, attempt: Int): Long? {
    if (!visible) return null
    if (error is ApiError && error.status == 429) return 60_000L
    if (error !is IOException && !(error is ApiError && error.status >= 500)) return null
    return (4_000L shl attempt.coerceAtMost(4)).coerceAtMost(60_000L)
}

internal fun canPreviewFriend(status: JSONObject?, started: Long, generation: Long) =
    started == generation && status?.optBoolean("eligible")==true && !status.optBoolean("paused")

// 每轮只会互选成功一次，轮次是按日期排序的 yyyy-MM-dd。首次拉取作为基线。
internal fun congratulateMutual(status: JSONObject, lastRound: String?, visible: Boolean = true) =
    visible && lastRound != null && status.optBoolean("eligible") && !status.optBoolean("paused") &&
        status.field("resultState") == "matched" && status.field("resultRoundId") > lastRound

internal class FriendshipViewModel(val app: Application, val owner: String, private val live: LiveUpdates) : ViewModel() {
    val repo = FriendshipRepository(app,owner)
    val status = MutableStateFlow<JSONObject?>(null)
    val updates = MutableStateFlow(0)
    private var verifiedAt = 0L
    fun serverNow(): Long = (status.value?.optLong("serverTime") ?: 0L) +
        (android.os.SystemClock.elapsedRealtime() - verifiedAt)

    private fun applyStatus(value: JSONObject) {
        verifiedAt = android.os.SystemClock.elapsedRealtime()
        offline = null
        repo.snapshotAllowed = value.optBoolean("eligible") && !value.optBoolean("paused")
        status.value = value
        if (repo.snapshotAllowed && app.currentMessages(owner)) {
            val last = prefs.getString("mutualRound", null)
            val fresh = congratulateMutual(value,last,visible)
            if (last == null || fresh) {
                val round = if (value.field("resultState") == "matched") value.field("resultRoundId") else ""
                prefs.edit().putString("mutualRound",round).apply()
            }
            if (fresh && prefs.getBoolean("mutual",true))
                notice = "恭喜，匹配成功！你们都选择了对方。"
        }
    }
    private val manager = app.getSystemService(NotificationManager::class.java)
    val prefs = app.getSharedPreferences(friendshipFile(owner,"events"),Application.MODE_PRIVATE)
    private var cursor = prefs.getLong("cursor",0L)
    private val syncLock = Mutex()
    private val statusLock = Mutex()
    private var connection: Job? = null
    private var startup: Job? = null
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var notice by mutableStateOf<String?>(null)
    var offline by mutableStateOf<JSONObject?>(null)
    private var generation = 0L
    var visible = true
    var inThread: String? = null

    fun execute(task: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        viewModelScope.launch {
            try { task() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = friendError(e) }
            finally { busy = false }
        }
    }

    fun revokeAccess() = stopReceiving(recheck = false)

    private fun stopReceiving(recheck: Boolean) {
        val check = ++generation
        repo.snapshotAllowed = false
        startup?.cancel()
        connection?.cancel()
        status.value = if (recheck) null else friendJson("eligible" to false)
        offline = null
        clearNotices()
        viewModelScope.launch {
            try { repo.forgetSnapshot() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "已停止接收，清除本机缓存失败。" }
            // 暂停交友同样会返回 403，保留本人恢复交友的入口。
            if (recheck && visible && check == generation) try {
                val current = repo.request("status")
                if (check == generation) applyStatus(current)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* 下次进入时核实 */ }
        }
    }

    suspend fun ownSnapshot(): JSONObject? {
        val check = generation
        if (!canPreviewFriend(status.value,check,generation)) return null
        return repo.snapshot()?.takeIf { canPreviewFriend(status.value,check,generation) }
    }

    suspend fun refresh(showCache: Boolean = false, reuseRecent:Boolean = false) {
        val check=generation
        statusLock.withLock {
            if(check!=generation)return
            if(reuseRecent && status.value!=null && android.os.SystemClock.elapsedRealtime()-verifiedAt in 0..1_000L)return
            readStatus(check,showCache)
        }
    }

    private suspend fun readStatus(check:Long,showCache:Boolean) {
        val current = try { repo.request("status") }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (check == generation && e is ApiError && e.status in setOf(401,403)) {
                revokeAccess()
            } else if (showCache && check == generation && status.value != null &&
                (e is IOException || e is ApiError && e.status >= 500)) {
                val saved = ownSnapshot()
                if (saved != null && check == generation) {
                    status.value = null
                    offline = saved
                }
            }
            throw e
        }
        if (check != generation) return
        applyStatus(current)
        if (!current.optBoolean("eligible") || current.optBoolean("paused")) {
            generation++
            connection?.cancel()
            clearNotices()
            repo.forgetSnapshot()
            return
        }
        if (showCache) repo.cache("round",friendJson("id" to current.getString("roundId"),
            "registered" to current.optBoolean("registered")))
        if (check == generation && connection?.isActive != true && (current.optBoolean("registered") ||
                current.field("resultState") != "none" || current.optInt("unread") > 0)) {
            connection = viewModelScope.launch { listen() }
        }
    }

    private suspend fun retryForeground(request: suspend () -> Unit) {
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            try {
                request()
                return
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is ApiError && e.status in listOf(401,403)) {
                    stopReceiving(recheck = e.status == 403)
                    return
                }
                delay(friendRetryDelay(e,visible,attempt++) ?: return)
                if (!visible) return
            }
        }
    }

    fun resume() {
        val returning = !visible
        visible = true
        startup?.cancel()
        startup = viewModelScope.launch {
            val previous = connection
            retryForeground {
                // 后台可能刚收到互选事件，恢复前台时重新核对，避免跳过祝贺。
                refresh(reuseRecent=!returning)
                // 新订阅收到首个版本时会自行补查。
                if (previous?.isActive == true && previous === connection) sync(true)
            }
            // 仅在前台且共享连接断开时，为旧服务和长时间断线提供低频补查。
            live.online.collectLatest { connected ->
                if (!connected) while (isActive) {
                    delay(60_000L)
                    if (connection?.isActive == true) retryForeground { sync() }
                }
            }
        }
    }

    fun pause() {
        visible = false
        startup?.cancel()
    }

    private suspend fun sync(force: Boolean = false) = syncLock.withLock {
        val check = generation
        var more: Boolean
        do {
            val packet = repo.request("sync?after=$cursor")
            val events = packet.rows("events").filter { it.getLong("id") > cursor }
            repo.applyRecalls(events)
            if ((force && (status.value?.optInt("unread") ?: 0) > 0) || events.any { it.field("type") == "message" }) repo.receive()
            if (events.isNotEmpty()) {
                statusLock.withLock {
                    val current = repo.request("status")
                    if (check == generation) {
                        if (!current.optBoolean("eligible") || current.optBoolean("paused")) throw ApiError(403)
                        applyStatus(current)
                    }
                }
                if(check!=generation)return@withLock
                updates.value++
                friendMessages(app,owner,events,if (visible) inThread else null)
            }
            cursor = packet.getLong("cursor")
            prefs.edit().putLong("cursor",cursor).apply()
            more = packet.optBoolean("more")
        } while (more)
    }

    private suspend fun listen() {
        var first = true
        live.changes("friendship").collect {
            // 提示只负责唤醒，游标始终在消息保存、回执和权限复核成功后推进。
            retryForeground { sync(first) }
            first = false
        }
    }

    fun clearNotices() {
        noticeTypes.keys.indices.forEach { manager.cancel(owner,30 + it) }
        notice = null
    }

    fun enableNotice(type: String, on: Boolean) {
        prefs.edit().putBoolean(type,on).apply()
        if (!on) manager.cancel(owner,30 + noticeTypes.keys.indexOf(type))
    }

    suspend fun exit() {
        repo.request("profile","DELETE")
        generation++
        repo.snapshotAllowed = false
        startup?.cancel()
        connection?.cancelAndJoin()
        clearNotices()
        status.value = null
        offline = null
        repo.forgetSnapshot()
        repo.file("provider").forget()
    }
    override fun onCleared() {
        clearNotices()
        super.onCleared()
    }
}

@Composable
internal fun rememberFriendship(owner: String, live: LiveUpdates): FriendshipViewModel {
    val app = LocalContext.current.applicationContext as Application
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // 使用账号私有的 Store，切号立即释放视图、连接与提醒。
    val store = remember(owner,live) { ViewModelStore() }
    val vm = remember(store) {
        ViewModelProvider(store, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>) = FriendshipViewModel(app,owner,live) as T
        })[FriendshipViewModel::class.java]
    }
    DisposableEffect(store,lifecycle) {
        val observer = LifecycleEventObserver { _,event ->
            when (event) {
                Lifecycle.Event.ON_START -> vm.resume()
                Lifecycle.Event.ON_STOP -> vm.pause()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); store.clear() }
    }
    return vm
}
