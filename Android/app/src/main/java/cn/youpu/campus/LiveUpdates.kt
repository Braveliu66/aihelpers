package cn.youpu.campus

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import kotlin.random.Random

internal fun liveRetry(attempt: Int, status: Int?): Long? = when (status) {
    401, 403, 404 -> null
    429 -> 60_000L
    else -> minOf(60_000L, 2_000L shl attempt.coerceIn(0, 5))
}

// 每个账号只有一个事件流。按主题合并唤醒，消息正文和已读状态由各自模块处理。
internal class LiveUpdates(val owner: String) {
    private val topics = listOf("market", "market_message", "friendship", "academic", "experience", "daily", "campus", "notices", "message-states", "tasks", "teams")
        .associateWith { mutableIntStateOf(0) }
    private var ready by mutableIntStateOf(0)
    private val active = MutableStateFlow(false)
    val online = active.asStateFlow()
    var connected by mutableStateOf(false)
        private set

    fun revision(topic: String, includeReady: Boolean = true) =
        topics.getValue(topic).intValue + if (includeReady) ready else 0

    fun changes(topic: String) = snapshotFlow { revision(topic) }

    internal fun accept(topic: String) {
        if (topic == "daily") ContentCache.changed("ai-daily")
        if (topic == "campus") ContentCache.changed("campus")
        if (topic == "ready") ready++ else topics[topic]?.let { it.intValue++ }
        if (topic == "market_message") topics.getValue("market").intValue++
    }

    private fun events(session: DeviceSession) = callbackFlow {
        val connection = session.liveEvents(owner)
        val reader = launch {
            try {
                connection.inputStream.bufferedReader().use { input ->
                    while (isActive) {
                        val line = input.readLine() ?: break
                        if (line.startsWith("data:")) send(line.substring(5).trim())
                    }
                }
                close()
            } catch (e: Exception) { close(e) }
        }
        awaitClose {
            reader.cancel()
            connection.disconnect()
        }
    }.flowOn(Dispatchers.IO)

    suspend fun listen(session: DeviceSession, visible: () -> Boolean) {
        var attempt = 0
        while (currentCoroutineContext().isActive && visible()) {
            var status: Int? = null
            val start = SystemClock.elapsedRealtime()
            try {
                events(session).collect { topic ->
                    if (topic == "ready") {
                        connected = true
                        active.value = true
                    }
                    accept(topic)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: ApiError) {
                status = e.status
                if (status == 401 || status == 403) ContentCache.resetSession()
            }
            catch (_: Exception) { /* 网络中断后由各模块保留原有数据。 */ }
            finally {
                connected = false
                active.value = false
            }
            if (!visible()) return
            if (SystemClock.elapsedRealtime() - start >= 60_000L) attempt = 0
            val wait = liveRetry(attempt++, status) ?: return
            delay(wait + Random.nextLong(wait / 5))
        }
    }
}

@Composable
internal fun ObserveLiveConnection(live: LiveUpdates) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val app = LocalContext.current.applicationContext as Application
    LaunchedEffect(live, lifecycle) {
        val session = DeviceSession(app)
        var job: Job? = null
        lifecycle.currentStateFlow.map { it.isAtLeast(Lifecycle.State.STARTED) }
            .distinctUntilChanged().collectLatest { visible ->
                if (visible) {
                    if (job?.isActive != true) job = this@LaunchedEffect.launch {
                        live.listen(session) { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
                    }
                } else {
                    // 短暂切换应用沿用连接。后台不新建连接，不启动保活服务。
                    if (live.connected) delay(120_000L)
                    job?.cancelAndJoin()
                }
            }
    }
}

@Composable
internal fun OnLiveUpdate(live: LiveUpdates?, topic: String, action: suspend () -> Unit) {
    if (live == null) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latest by rememberUpdatedState(action)
    LaunchedEffect(live, lifecycle, topic) {
        var handled = live.revision(topic)
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                live.changes(topic).first { it != handled }
                delay(350)
                val next = live.revision(topic)
                latest()
                handled = next
            }
        }
    }
}
