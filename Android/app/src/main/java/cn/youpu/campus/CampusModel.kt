package cn.youpu.campus

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLException

class CampusModel(app: Application) : AndroidViewModel(app) {
    private val api = CampusApi(app.assets)
    private val vault = SchoolVault(app)
    private var pending: SchoolLogin? = null
    private var submitted = false
    private var foreground = false
    private var restoreOnStart = true
    var account by mutableStateOf<Account?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var lastCheck by mutableStateOf<String?>(null)
        private set
    private var expiry: Job? = null
    private var job: Job? = null
    private var schoolToken: String? = null
    private var schoolReader: String? = null
    var preview by mutableStateOf(BuildConfig.HITWH_PREVIEW)
        private set
    private val previewVault = SchoolVault(app, "campus-preview")
    private val previewLock = Mutex()
    private var previewAccount: Account? = null

    // 调试包用设备独立的普通账号读公开信息，不授予教务身份。
    private suspend fun previewSession(expired: Account? = null): Account = previewLock.withLock {
        previewAccount?.takeIf { it !== expired } ?: kotlin.run {
            val saved = previewVault.load()
            val login = saved ?: SchoolLogin("hitwh_" + java.util.UUID.randomUUID().toString().take(18),
                java.util.UUID.randomUUID().toString())
            val result = api.enter(login.student, login.password, saved == null)
            if (saved == null) previewVault.save(login)
            if (!preview) throw CancellationException()
            previewAccount = result
            result
        }
    }

    fun leavePreview() {
        preview = false
        restoreOnStart = false
        val old = previewAccount
        previewAccount = null
        if (old != null) viewModelScope.launch { runCatching { api.logout(old) } }
    }

    internal val reader: String?
        get() = if (preview) readOwner("preview", "hitwh") else account?.let { readOwner("account", it.username) } ?: schoolReader
    internal val readStore = ReadStore(app)

    internal suspend fun feed(path: String): org.json.JSONObject {
        if (preview) {
            val session = previewSession()
            return try { api.feed(path, session.token) } catch (e: ApiError) {
                if (e.status != 401 || !preview) throw e
                api.feed(path, previewSession(session).token)
            }
        }
        val token = account?.token ?: schoolToken?.takeIf { stage == "ready" } ?: throw ApiError(401)
        val data = api.feed(path, token)
        if (token != (account?.token ?: schoolToken)) throw CancellationException()
        return data
    }

    override fun onCleared() {
        readStore.close()
        super.onCleared()
    }
    var stage by mutableStateOf("")
        private set
    var hint by mutableStateOf("")
        private set
    var codeRejected by mutableStateOf(false)
        private set
    var weeks by mutableStateOf<List<Week>>(emptyList())
        private set
    var currentWeek by mutableIntStateOf(0)
        private set
    private var term = ""

    // 临时待办不落盘，不跨账号保留。
    val tasks = androidx.compose.runtime.mutableStateListOf<Pair<String, Boolean>>()

    private fun clear() {
        schoolReader = null
        tasks.clear()
        pending = null
        submitted = false
        schoolToken = null
        stage = ""
        weeks = emptyList()
        currentWeek = 0
        hint = ""
        codeRejected = false
        term = ""
        account = null
        lastCheck = null
        expiry?.cancel()
        expiry = null
    }

    private fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        job = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                if (stage.isNotEmpty()) {
                    if (e.status == 401 || e.status == 403 || schoolToken == null) clear()
                    error = when (e.status) {
                        401, 403 -> "教务授权已结束，请重新登录。"
                        409 -> "已有验证正在进行，请稍后再试。"
                        429 -> "操作过于频繁，请稍后再试。"
                        503 -> "本机尚未开启 USB 教务联调。"
                        else -> "校方验证未完成，请返回后重试。"
                    }
                    return@launch
                }
                error = when (e.status) {
                    400 -> "用户名需 3–32 位，密码需 8–128 位。"
                    401 -> if (account == null) "用户名或密码错误" else {
                        clear()
                        "登录已过期，请重新登录。"
                    }
                    409 -> "用户名已存在，换一个或直接登录。"
                    429 -> "请求过于频繁，请稍后重试。"
                    503 -> "服务暂不可用，请检查电脑上的服务配置。"
                    else -> "服务暂时异常，请稍后重试。"
                }
            } catch (_: SSLException) {
                error = "无法验证服务证书，请核对调试包与电脑服务。"
            } catch (_: IOException) {
                error = "连接失败，请检查手机连接和电脑服务。"
            } catch (_: Exception) {
                error = "无法读取服务返回的资料。"
            } finally {
                if (isActive && stage == "login" && schoolToken == null) clear()
                if (isActive) busy = false
            }
        }
    }

    fun visibility(visible: Boolean) {
        foreground = visible
        if (!preview && visible && restoreOnStart && !busy) {
            restoreOnStart = false
            restore()
        }
    }

    fun restore() = run {
        val login = try { vault.load() } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            error = "无法解锁手机保存的教务账号，请重新登录。"
            return@run
        }
        if (login != null) start(login)
    }

    fun schoolLogin(student: String, password: String) = run {
        start(SchoolLogin(student.trim(), password))
    }

    private suspend fun start(login: SchoolLogin) {
        schoolToken = null
        submitted = false
        schoolReader = readOwner("school", login.student)
        pending = login
        stage = "login"
        schoolToken = api.startSchool(login)
        poll()
    }

    fun advance(action: String? = null, code: String? = null) = run {
        val token = schoolToken ?: return@run
        if (action != null) api.verify(token, action, code)
        try { poll() } catch (e: ApiError) {
            if (e.status != 401 || weeks.isEmpty()) throw e
            clear()
            val login = vault.load() ?: throw e
            start(login)
        }
    }

    private suspend fun poll() {
        val token = schoolToken ?: return
        while (true) {
            val state = api.schoolState(token)
            if (schoolToken != token) return
            stage = state.getString("state")
            hint = state.optString("hint")
            codeRejected = state.optString("reason") == "code_rejected"
            if (stage in listOf("choose", "portal", "schedule_failed", "ready")) {
                pending?.let { login ->
                    try { vault.save(login) } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = "本机未能保存登录资料，下次需重新输入。" }
                    pending = null
                }
            }
            when (stage) {
                "password" -> {
                    val login = pending
                    if (login == null || submitted) {
                        error = "本次密码已提交，请返回后重试。"
                        return
                    }
                    submitted = true
                    api.password(token,login.password)
                }
                "schedule_failed" -> {
                    error = when (state.optString("reason")) {
                        "no_schedule" -> "当前账号还没有已采集的课表。"
                        "week_changed" -> "本周课表有变化，需先重新核对。"
                        "identity_mismatch" -> "教务身份不一致，未显示个人数据。"
                        else -> "暂时无法加载课表，请稍后重试。"
                    }
                    return
                }
                "choose", "selected", "code" -> return
                "failed" -> {
                    pending = null
                    error = when (state.optString("reason")) {
                        "school_busy" -> "教务窗口正在使用，请稍后再试。"
                        "no_schedule" -> "此教务身份尚未采集课表。"
                        "week_changed" -> "本周课表有变化，需先重新核对。"
                        "portal_callback_404" -> "认证后返回学校门户时出现 404，已停止登录。"
                        "school_http_404" -> "学校页面返回 404，已停止登录。"
                        "school_browser_error" -> "浏览器未能打开学校页面，已停止登录。"
                        "login_page_timeout", "login_controls_timeout" -> "未能识别校方认证页面，未提交密码。"
                        "login_unconfirmed" -> "校方尚未确认登录，已停止本次验证。"
                        "timeout" -> "本次验证已超时，请重新登录。"
                        else -> "未完成校方验证，请返回登录后重试。"
                    }
                    return
                }
                "ready" -> {
                    term = state.getString("term")
                    currentWeek = requireNotNull(weekNumber(state.getString("week")))
                    if (expiry == null) {
                        val deadline = SystemClock.elapsedRealtime() + 900000L
                        expiry = viewModelScope.launch {
                            while (SystemClock.elapsedRealtime() < deadline) delay(1000)
                            while (busy) delay(250)
                            clear()
                            restoreOnStart = true
                            if (foreground) visibility(true)
                        }
                    }
                    val result = api.weeks(token, term)
                    require(result.any { it.number == currentWeek })
                    if (schoolToken == token) weeks = result
                    return
                }
                else -> delay(800)
            }
        }
    }

    fun leaveSchool() {
        val token = schoolToken
        val previous = job
        previous?.cancel()
        clear()
        restoreOnStart = false
        busy = true
        error = null
        viewModelScope.launch {
            previous?.join()
            try { vault.forget() } catch (_: Exception) { error = "请检查手机本地登录资料是否已清除。" }
            finally { busy = false }
        }
        if (token != null) viewModelScope.launch { try { api.closeSchool(token) } catch (_: Exception) {} }
    }

    fun enter(name: String, password: String, register: Boolean) = run {
        val session = api.enter(name, password, register)
        account = session
        val deadline = SystemClock.elapsedRealtime() + 900000L
        expiry = viewModelScope.launch {
            while (SystemClock.elapsedRealtime() < deadline) delay(1000)
            job?.cancel()
            clear()
            error = "登录已过期，请重新登录。"
        }
        loadProfile(session)
    }

    private suspend fun loadProfile(session: Account) {
        api.profile(session)
        lastCheck = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
    }

    fun refresh() = run { account?.let { loadProfile(it) } }
    fun logout() = run {
        val session = account ?: return@run
        try { api.logout(session) } finally { clear() }
    }
}
