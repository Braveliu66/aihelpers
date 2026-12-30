package cn.youpu.campus

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.UUID

internal class ErrandHub(
    private val scope: CoroutineScope,
    private val request: suspend (String, JSONObject?) -> JSONObject
) {
    var page by mutableStateOf("大厅")
    private var origin = "大厅"
    private var id = ""
    var category by mutableStateOf("全部")
    var mineTab by mutableStateOf("我发布的")
    var items by mutableStateOf<List<JSONObject>?>(null)
    var detail by mutableStateOf<JSONObject?>(null)
    var busy by mutableStateOf(false)
    var sending by mutableStateOf(false)
    var error by mutableStateOf("")
    var notice by mutableStateOf("")
    var chatTarget by mutableStateOf<String?>(null)
        private set
    val chat get() = chatTarget != null
    private var nonce = UUID.randomUUID().toString()
    private var draft by mutableStateOf("")
    var input: String
        get() = draft
        set(value) {
            if (draft != value) {
                draft = value
                nonce = UUID.randomUUID().toString()
            }
        }
    private var fetch: Job? = null
    private var submit: Job? = null

    private fun clearChat() {
        chatTarget = null
        input = ""
    }

    fun openChat(target: String?) {
        val current = detail ?: return
        if (sending || errandAssignments(current).none { it.id == target && "message" in it.actions }) return
        clearChat()
        chatTarget = target.orEmpty()
        detail = null
        load()
    }

    fun closeChat() {
        if (sending) return
        clearChat()
        detail = null
        load()
    }

    private fun canChat(job: JSONObject) = job.optBoolean("canMessage") && errandAssignments(job).any {
        it.id.orEmpty() == chatTarget.orEmpty() && "message" in it.actions
    }

    fun lock() {
        fetch?.cancel()
        submit?.cancel()
        busy = false
        sending = false
        items = null
        detail = null
        clearChat()
        if (page == "发布委托") page = "大厅"
    }

    fun open(next: String, key: String = "") {
        if (sending) return
        fetch?.cancel()
        busy = false
        if (page == "大厅" || page == "我的") origin = page
        page = next
        id = key
        detail = null
        items = null
        clearChat()
        error = ""
        notice = ""
        if (page != "发布委托") load()
    }

    fun back() = open(if (page == "我的") "大厅" else origin)

    private fun failed(e: Exception, writing: Boolean) {
        if (e is CancellationException) throw e
        val status = (e as? ApiError)?.status
        if (status in listOf(401, 403, 404)) lock()
        else if (status != 400 || !writing) {
            detail = null
            items = null
        }
        error = when (status) {
            401 -> "登录已过期，请重新登录"
            403 -> "请确认本校教务身份和当前任务权限"
            404 -> if (page == "详情") "委托已不可见或服务暂未开放" else "任务委托暂未开放"
            400 -> "请检查填写内容、隐私信息、金额和接单截止时间"
            409 -> "任务状态已变化，请刷新核对后再操作"
            429 -> "操作过于频繁，请稍后重试"
            else -> when {
                !writing -> "读取失败，请检查网络后刷新"
                page == "发布委托" -> "未收到提交结果，原样重试可避免重复发布"
                else -> "未收到提交结果，请先刷新核对，系统不会自动重发"
            }
        }
    }

    fun load(silent: Boolean = false) {
        if (sending || page == "发布委托" || (silent && fetch?.isActive == true)) return
        fetch?.cancel()
        busy = !silent
        error = ""
        val path = when (page) {
            "详情" -> "errands?id=$id" + if (chatTarget.isNullOrEmpty()) "" else "&target=$chatTarget"
            "我的" -> "errands?scope=mine"
            else -> "errands?scope=hall"
        }
        fetch = scope.launch {
            try {
                val result = request(path, null)
                ensureActive()
                if (page == "详情") {
                    if (!canChat(result)) clearChat()
                    if (!chat) result.remove("messages")
                    detail = result
                } else items = result.rows("items")
            } catch (e: Exception) {
                ensureActive()
                failed(e, false)
            } finally {
                if (isActive) busy = false
            }
        }
    }

    fun sendMessage() {
        val job = detail ?: return
        if (input.isBlank() || !canChat(job)) return
        val body = JSONObject().put("op", "message").put("body", input.trim()).put("nonce", nonce)
        if (!chatTarget.isNullOrEmpty()) body.put("target", chatTarget)
        send(body) {
            input = ""
        }
    }

    fun send(body: JSONObject, success: () -> Unit = {}) {
        if (sending) return
        fetch?.cancel()
        busy = false
        sending = true
        error = ""
        notice = ""
        val op = body.getString("op")
        if (op != "create") body.put("id", id)
        submit = scope.launch {
            try {
                val result = request("errands", body)
                ensureActive()
                sending = false
                success()
                if (op == "create") {
                    origin = "我的"
                    mineTab = "我发布的"
                    open("详情", result.getString("id"))
                } else {
                    if (op != "message" && op != "report") {
                        detail = null
                        clearChat()
                    }
                    load()
                }
                notice = when (op) {
                    "create" -> "已提交审核，通过后会在大厅展示"
                    "report" -> "举报已提交"
                    else -> ""
                }
            } catch (e: Exception) {
                ensureActive()
                failed(e, true)
            } finally {
                if (isActive) sending = false
            }
        }
    }
}
