package cn.youpu.campus

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import java.io.IOException
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLException

class CampusModel(app: Application) : AndroidViewModel(app) {
    private val api = CampusApi(app.assets)
    private val vault = SchoolVault(app)
    private var pending: SchoolLogin? = null
    private var submitted = false
    private var restoreOnStart = true
    private val sessions = DeviceSession(app)
    var account by mutableStateOf<Account?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var lastCheck by mutableStateOf<String?>(null)
        private set
    private var expiry: Job? = null
    private var schoolExpiry: Job? = null
    private var schoolDeadline = 0L
    private var job: Job? = null
    private var schoolToken: String? = null
    private var checkingSchool = false
    private var schoolReader: String? = null
    var preview by mutableStateOf(BuildConfig.HITWH_PREVIEW)
        private set
    init {
        if (preview) sessions.select(previewOwner)
    }

    fun leavePreview() {
        restoreOnStart = false
        logout()
    }

    val academic get() = account?.schoolLogin == true
    internal val reader: String?
        get() = if (preview) previewOwner else account?.owner
    internal val readStore = ReadStore(app)

    internal suspend fun feed(path: String) =
        sessions.request(reader ?: throw ApiError(401), "campus/$path")

    override fun onCleared() {
        closeJournal()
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

    private var journal: JournalSession? = null
    private var assistant: AssistantSession? = null

    internal fun assistant(session: JournalSession): AssistantSession {
        check(session === journal)
        return assistant ?: AssistantSession(getApplication(),session).also { assistant = it }
    }

    internal fun journal(owner: String): JournalSession {
        journal?.takeIf { it.owner == owner }?.let { return it }
        closeJournal()
        return JournalSession(getApplication(), owner).also { journal = it }
    }

    internal fun closeJournal() {
        assistant?.close()
        assistant = null
        journal?.close()
        journal = null
    }

    private fun clearSchool() {
        schoolExpiry?.cancel()
        schoolExpiry = null
        schoolDeadline = 0L
        schoolReader = null
        pending = null
        submitted = false
        schoolToken = null
        stage = ""
        weeks = emptyList()
        currentWeek = 0
        hint = ""
        codeRejected = false
        term = ""
    }

    private fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        checkingSchool = false
        job = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                if (checkingSchool) {
                    if (e.status == 401 || e.status == 403 || schoolToken == null) clearSchool()
                    error = when (e.status) {
                        401, 403 -> "教务授权已结束，请重新验证教务身份。"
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
                        logout()
                        "有谱登录已过期，请重新登录。"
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
                if (isActive && checkingSchool && error != null) {
                    weeks = emptyList()
                    if (stage == "login" && schoolToken == null) clearSchool()
                }
                if (isActive) busy = false
            }
        }
    }

    fun visibility(visible: Boolean) {
        if (preview || !visible) return
        val current = account
        if (current != null && current.expiresAt <= Instant.now().epochSecond) {
            logout()
            error = "有谱登录已满一年，请重新登录。"
            return
        }
        if (busy) return
        if (schoolDeadline != 0L && SystemClock.elapsedRealtime() >= schoolDeadline) clearSchool()
        if (restoreOnStart) {
            restoreOnStart = false
            run {
                val saved = sessions.restore() ?: return@run
                activate(saved)
                if (saved.expiresAt <= Instant.now().epochSecond) {
                    logout()
                    error = "有谱登录已满一年，请重新登录。"
                    return@run
                }
                loadProfile(saved)
                if (saved.schoolLogin) restoreSchool()
            }
        } else if (current != null && stage.isEmpty()) {
            run {
                loadProfile(current)
                if (current.schoolLogin) restoreSchool()
            }
        }
    }

    private suspend fun restoreSchool() {
        checkingSchool = true
        val login = vault.load()
        if (login == null || account?.matchesSchool(login.student) != true) {
            error = "无法恢复教务登录资料，请重新验证教务身份。"
            return
        }
        start(login)
    }

    fun schoolLogin(student: String, password: String) = run {
        start(SchoolLogin(student.trim(), password))
    }

    private suspend fun start(login: SchoolLogin) {
        checkingSchool = true
        clearSchool()
        schoolReader = readOwner("school", login.student)
        pending = login
        stage = "login"
        schoolToken = api.startSchool(login)
        poll()
    }

    fun advance(action: String? = null, code: String? = null) = run {
        checkingSchool = true
        val token = schoolToken
        if (academic && (token == null || stage in listOf("failed", "schedule_failed"))) {
            restoreSchool()
            return@run
        }
        if (token == null) return@run
        if (action != null) api.verify(token, action, code)
        poll()
    }

    private suspend fun poll() {
        val token = schoolToken ?: return
        while (true) {
            val state = api.schoolState(token)
            if (schoolToken != token) return
            stage = state.getString("state")
            hint = state.optString("hint")
            codeRejected = state.optString("reason") == "code_rejected"
            if (account == null && canExchange(stage, state.optBoolean("identityVerified"))) {
                val login = requireNotNull(pending)
                val session = api.exchange(token, requireNotNull(schoolReader))
                require(session.matchesSchool(login.student))
                vault.save(login)
                sessions.save(session)
                activate(session)
            }
            if (stage in listOf("ready", "schedule_failed", "failed")) pending = null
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
                    if (schoolExpiry == null) {
                        schoolDeadline = SystemClock.elapsedRealtime() + 900000L
                        schoolExpiry = viewModelScope.launch {
                            delay(900000L)
                            if (schoolToken == token) clearSchool()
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
        job?.cancel()
        clearSchool()
        busy = false
        error = if (academic) "教务验证已取消，其他功能可继续使用。" else null
        if (token != null) viewModelScope.launch { runCatching { api.closeSchool(token) } }
    }

    private fun activate(session: Account) {
        account = session
        expiry?.cancel()
        expiry = viewModelScope.launch {
            val remaining = session.expiresAt * 1000L - System.currentTimeMillis()
            if (remaining <= 0) return@launch
            delay(remaining)
            if (account === session) {
                logout()
                error = "有谱登录已满一年，请重新登录。"
            }
        }
    }

    fun enter(name: String, password: String, register: Boolean) = run {
        val session = api.enter(name, password, register)
        sessions.save(session)
        activate(session)
        loadProfile(session)
    }

    private suspend fun loadProfile(session: Account) {
        val me = sessions.request(session.owner, "me")
        check(me.getString("username") == session.username)
        lastCheck = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
    }

    fun refresh() = run { account?.let { loadProfile(it) } }

    // 仅定位已有的专属浏览器会话。补验不调用登录、密码提交或课表同步。
    internal suspend fun verificationSession(owner: String): Pair<String, String>? {
        if (reader != owner || !academic) return null
        val login = vault.load() ?: return null
        if (reader != owner || account?.matchesSchool(login.student) != true) return null
        return login.student to login.deviceKey
    }

    fun logout() {
        val owner = reader ?: return leaveSchool()
        val token = schoolToken
        val school = academic
        sessions.select(null)
        cancelDaily(getApplication(), owner)
        FocusStore.get(getApplication()).select(GUEST)
        preview = false
        val previous = job
        previous?.cancel()
        expiry?.cancel()
        clearSchool()
        account = null
        closeJournal()
        lastCheck = null
        error = null
        busy = true
        viewModelScope.launch {
            previous?.join()
            try {
                val current = sessions.remove(owner)
                if (school) vault.forget()
                if (token != null) launch { runCatching { api.closeSchool(token) } }
                if (current != null) launch { runCatching { api.logout(current) } }
            } catch (_: Exception) {
                error = "请检查手机本地登录资料是否已清除。"
            } finally {
                busy = false
            }
        }
    }
}
