package cn.youpu.campus

import android.app.Application
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import java.io.IOException
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLException

private const val LOCAL_ACADEMICS = "暂时无法联网，正在显示本机保存的教务资料。"

internal fun loginProgress(step: String) = when (step) {
    "browser" -> "正在启动教务浏览器"
    "homepage" -> "正在校区官网查找数据库 VPN"
    "vpn" -> "正在等待统一认证页面打开"
    "form" -> "正在检查校方登录框"
    "submitted" -> "正在等待校方验证结果"
    else -> "正在连接教务服务"
}

internal fun schoolLoginFailure(reason: String): String? = when (reason) {
    "login_form_unavailable" -> "校方登录页异常，已清除本次登录的 Cookie，请重新登录。"
    "cookie_clear_failed" -> "未能清除本次登录的 Cookie，已停止验证。请检查电脑上的教务浏览器后重新登录。"
    "browser_closed" -> "校方登录窗口已关闭，请重新登录。"
    "login_page_timeout" -> "数据库 VPN 未能打开统一认证页，请稍后重新登录。"
    "login_controls_timeout" -> "认证页已打开，但未找到可用的登录控件，请重新登录。"
    "school_proxy_error" -> "电脑浏览器的代理连接失败，请检查代理后重新登录。"
    "school_network_timeout" -> "电脑连接校方网站超时，请稍后重新登录。"
    "school_tls_error" -> "校方网站的安全连接异常，已停止登录。请确认连接安全后重新登录。"
    "school_dns_error" -> "电脑无法解析校方域名，请检查网络后重新登录。"
    else -> null
}

class CampusModel(app: Application) : AndroidViewModel(app) {
    private val api = CampusApi(app)
    private val vault = SchoolVault(app)
    private var pending: SchoolLogin? = null
    private var submitted = false
    private var restoreOnStart = true
    internal var restoring by mutableStateOf(false)
        private set
    private val sessions = DeviceSession(app)
    private var assistant: AssistantSession? = null
    internal val academics = AcademicStore(app, sessions) { owner ->
        if (reader == owner) assistant?.discard(academicSources)
    }
    internal var academicRevision by mutableIntStateOf(0)
        private set
    private var preload: Job? = null
    private var preparedDay: String? = null
    var account by mutableStateOf<Account?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var lastCheck by mutableStateOf<String?>(null)
        private set
    private var expiry: Job? = null
    private fun scheduleFile(owner: String) = EncryptedFile(getApplication(), "weeks-$owner")
    var queuePosition by mutableIntStateOf(0)
        private set
    private var job: Job? = null
    private var schoolToken: String? = null
    private var checkingSchool = false
    private var schoolReader: String? = null
    var preview by mutableStateOf(BuildConfig.HITWH_PREVIEW)
        private set
    init {
        AgentWork.configure(app)
        if (preview) sessions.select(previewOwner)
    }

    fun leavePreview() {
        restoreOnStart = false
        logout()
    }

    val academic get() = account?.schoolLogin == true
    internal suspend fun canReadAcademic(owner: String): Boolean {
        val session = sessions.restore() ?: return false
        return session.schoolLogin && session.canUse(owner,Instant.now().epochSecond) && academic && reader == owner
    }
    internal val reader: String?
        get() = if (preview) previewOwner else account?.owner
    internal val live by derivedStateOf {
        reader?.takeUnless { preview }?.let { LiveUpdates(it) }
    }
    internal val readStore = ReadStore(app)

    internal var campusDenied by mutableStateOf(false)

    internal suspend fun feedPreview(path: String): org.json.JSONObject? {
        val owner = reader ?: return null
        if (campusDenied || preview) return null
        return sessions.preview(owner, "campus/$path")
    }

    internal suspend fun feed(path: String): org.json.JSONObject {
        val owner = reader ?: throw ApiError(401)
        try {
            return sessions.request(owner, "campus/$path")
        } catch (e: ApiError) {
            if (e.status == 403 && reader == owner) {
                campusDenied = true
                assistant?.discard(campusFeedSources)
            }
            throw e
        }
    }

    override fun onCleared() {
        closeJournal()
        readStore.close()
        super.onCleared()
    }
    var loginStep by mutableStateOf("")
        private set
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
    private val initialSections = linkedMapOf(
        "profile" to "个人资料", "schedule" to "本学期课表", "exams" to "考试安排",
        "gpa" to "学分绩", "scores" to "历史成绩", "progress" to "学习进度",
        "cet" to "四六级", "innovation" to "创新学分"
    )
    var collecting by mutableStateOf<String?>(null)
        private set
    internal val localAcademics get() = collectionNotice == LOCAL_ACADEMICS
    var collectionNotice by mutableStateOf<String?>(null)
        private set

    private var journal: JournalSession? = null

    internal fun assistant(session: JournalSession): AssistantSession {
        check(session === journal)
        return assistant ?: AssistantSession(getApplication(),session).also { assistant = it }
    }

    internal fun journal(owner: String): JournalSession {
        journal?.takeIf { it.owner == owner }?.let { return it }
        closeJournal()
        return JournalSession(getApplication(), owner) {
            !preview && account?.canUse(owner,Instant.now().epochSecond) == true
        }.also { journal = it }
    }

    internal fun closeJournal() {
        assistant?.close()
        assistant = null
        journal?.close()
        journal = null
    }

    // 旧版本设备会话尚未绑定已核验的课表身份，用户主动补验后再换取新会话。
    private var needsSchoolExchange = false

    private fun clearSchool(keepSchedule: Boolean = false) {
        queuePosition = 0
        loginStep = ""
        schoolReader = null
        pending = null
        submitted = false
        schoolToken = null
        stage = if (keepSchedule) "schedule_failed" else ""
        if (!keepSchedule) {
            weeks = emptyList()
            currentWeek = 0
        }
        hint = ""
        codeRejected = false
        collecting = null
        collectionNotice = null
    }

    private fun run(block: suspend () -> Unit) {
        if (busy) return
        // 用户主动操作优先于尚未完成的启动核对。
        job?.cancel()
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
                    if ((e.status == 401 || e.status == 403) && !academic) clearSchool()
                    error = when (e.status) {
                        401, 403 -> "教务授权已结束，请重新验证教务身份。"
                        409 -> "已有验证正在进行，请稍后再试。"
                        429 -> "操作过于频繁，请稍后再试。"
                        503 -> "教务服务已暂停或尚未开启，请稍后再试。"
                        else -> "校方验证未完成，请返回后重试。"
                    }
                    return@launch
                }
                error = when (e.status) {
                    400 -> "用户名需 3–32 位，密码需 8–128 位。"
                    401 -> if (account == null) "用户名或密码错误" else {
                        logout()
                        "问小懂登录已过期，请重新登录。"
                    }
                    409 -> "用户名已存在，换一个或直接登录。"
                    429 -> "请求过于频繁，请稍后重试。"
                    503 -> "服务暂不可用，请检查电脑上的服务配置。"
                    else -> "服务暂时异常，请稍后重试。"
                }
            } catch (_: SSLException) {
                error = if (BuildConfig.PAIRED_API) "无法验证连接，请核对服务证书与本机配对状态。"
                    else "无法验证服务证书，请核对调试包与电脑服务。"
            } catch (_: IOException) {
                error = "连接失败，请检查手机连接和电脑服务。"
            } catch (_: Exception) {
                error = "无法读取服务返回的资料。"
            } finally {
                if (isActive && checkingSchool && error != null) {
                    collecting = null
                    if (stage == "login" && schoolToken == null) { pending = null; stage = "failed" }
                }
                restoring = false
                if (isActive) busy = false
            }
        }
    }

    fun visibility(visible: Boolean) {
        if (preview || !visible) return
        val current = account
        if (current != null && current.expiresAt <= Instant.now().epochSecond) {
            logout()
            error = "问小懂登录已满一年，请重新登录。"
            return
        }
        if (busy || job?.isActive == true) return
        if (restoreOnStart) {
            restoreOnStart = false
            restoring = true
            run {
                val saved = sessions.restore() ?: return@run
                activate(saved)
                if (saved.expiresAt <= Instant.now().epochSecond) {
                    logout()
                    error = "问小懂登录已满一年，请重新登录。"
                    return@run
                }
                // 有效本机会话已可操作。后续仅后台校验，沿用原来的撤权和过期处理。
                busy = false
                restoring = false
                try {
                    if (saved.schoolLogin) loadSavedSchedule(saved)
                    loadProfile(saved)
                } catch (e: IOException) {
                    if (e is SSLException || saved.schoolLogin && weeks.isEmpty()) throw e
                    if (saved.schoolLogin) collectionNotice = LOCAL_ACADEMICS
                }
            }
        } else if (current != null && stage.isEmpty() && (current.schoolLogin || lastCheck == null)) {
            run {
                busy = false
                if (current.schoolLogin) loadSavedSchedule(current)
                loadProfile(current)
            }
        } else if (current != null && stage == "ready") {
            prepareAcademic(current.owner)
        }
    }

    private fun prepareAcademic(owner: String, refreshed: String? = null) {
        if (!academic || reader != owner || needsSchoolExchange) return
        val day = academicDay()
        if (refreshed == null && (preload?.isActive == true || day == preparedDay)) return
        preload?.cancel()
        preload = viewModelScope.launch {
            try {
                academics.prepare(owner, refreshed)
                if (collectionNotice == LOCAL_ACADEMICS) collectionNotice = null
                if (refreshed == null || refreshed == "all") preparedDay = day
            } catch (e: CancellationException) { throw e }
            catch (e: ApiError) {
                if (reader == owner && e.status == 401) logout()
            } catch (_: Exception) { /* 断网时继续使用已保存的副本。 */ }
            finally { if (isActive && reader == owner) academicRevision++ }
        }
    }

    private suspend fun displaySchedule(owner: String, data: JSONObject, week: Int = 0): Boolean {
        val rows = data.getJSONArray("weeks")
        if (rows.length() == 0) return false
        val term = rows.getJSONObject(0).getString("scope")
        val parsed = withContext(Dispatchers.Default) { parseWeeks(rows.toString(), term) }
        if (reader != owner || !academic) return false
        val today = LocalDate.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ofPattern("MM/dd"))
        currentWeek = savedWeek(parsed, today, if (week > 0) week else data.optInt("week"))
        weeks = parsed
        return true
    }

    private suspend fun loadSavedSchedule(session: Account, week: Int = 0, local: Boolean = true) {
        val owner = session.owner
        val file = scheduleFile(owner)
        var version = ""
        if (local) {
            try {
                val saved = file.load()
                if (saved != null && saved.optString("owner") == owner && displaySchedule(owner, saved)) {
                    stage = "ready"
                    version = saved.optString("version")
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* 损坏的副本由服务器恢复 */ }
        }
        val suffix = if (version.matches(Regex("[a-f0-9]{64}"))) "?version=$version" else ""
        val data = try {
            sessions.request(owner, "school/schedule/snapshot$suffix")
        } catch (e: ApiError) {
            if (reader == owner && e.status in listOf(401,403)) {
                clearSchool()
                if (e.status == 403) {
                    file.forget()
                    academics.clear(owner)
                    ContentCache.clear(getApplication(), owner)
                    needsSchoolExchange = true
                    stage = "schedule_failed"
                    error = "当前课表访问已失效，请重新验证教务身份。"
                    return
                }
            }
            throw e
        }
        if (reader != owner || !academic) return
        if (!data.isNull("weeks")) {
            if (!displaySchedule(owner, data, week.takeIf { it > 0 } ?: currentWeek)) {
                if (weeks.isEmpty()) stage = "schedule_failed"
                collectionNotice = "暂无新的完整周课表，可手动同步。"
                return
            }
            try {
                file.save(data.put("owner", owner).put("week", currentWeek))
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { collectionNotice = "本机课表保存失败，当前仍可查看。" }
        }
        if (reader == owner && weeks.isNotEmpty()) stage = "ready"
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
        if (academic && weeks.isNotEmpty() && account?.matchesSchool(login.student) == true) {
            submitted = false
            collecting = null
            collectionNotice = null
            schoolToken = null
        } else clearSchool()
        schoolReader = readOwner("school", login.student)
        pending = login
        stage = "login"
        schoolToken = api.startSchool(login)
        poll()
    }

    fun refreshSchedule() = refreshSection("schedule")

    internal fun refreshSection(section: String) = run {
        checkingSchool = true
        val current = account ?: return@run
        require(academic && section in initialSections)
        if (section == "schedule" && (stage != "ready" || weeks.isEmpty())) {
            restoreSchool()
            return@run
        }
        val login = requireNotNull(vault.load())
        require(current.matchesSchool(login.student))
        val next = sessions.request(current.owner, "school/$section/refresh", "POST",
            JSONObject().put("deviceKey", login.deviceKey)).getString("token")
        if (reader != current.owner) return@run
        schoolToken = next
        submitted = false
        pending = login
        collectionNotice = null
        stage = "login"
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
        var received = false
        while (true) {
            val state = api.schoolState(token)
            if (schoolToken != token) return
            if (stage == "queued") collecting = null
            stage = state.getString("state")
            loginStep = state.optString("step")
            queuePosition = state.optInt("position", 0)
            hint = state.optString("hint")
            codeRejected = state.optString("reason") == "code_rejected"
            if (stage == "failed" || stage == "schedule_failed") {
                schoolLoginFailure(state.optString("reason"))?.let { message ->
                    // 结束本次票据。首次登录回到表单，手动刷新失败时保留账号和课表。
                    clearSchool(keepSchedule = academic)
                    error = message
                    return
                }
            }
            if ((account == null || needsSchoolExchange) && canExchange(stage, state.optBoolean("identityVerified"))) {
                val login = requireNotNull(pending)
                val previous = if (needsSchoolExchange) sessions.restore() else null
                if (previous != null) require(previous.matchesSchool(login.student))
                val session = api.exchange(token, requireNotNull(schoolReader))
                require(session.matchesSchool(login.student))
                vault.save(login)
                sessions.save(session)
                activate(session)
                needsSchoolExchange = false
                if (previous != null) viewModelScope.launch { runCatching { api.logout(previous) } }
            }
            if (stage in listOf("ready", "schedule_failed", "failed")) pending = null
            if (stage == "failed") collecting = null
            when (stage) {
                "queued" -> {
                    collecting = "排队中，第 ${queuePosition} 位"
                    delay(3000)
                }
                "password" -> {
                    val login = pending
                    if (login == null || submitted) {
                        error = "本次密码已提交，请返回后重试。"
                        return
                    }
                    submitted = true
                    api.password(token,login.password)
                }
                "portal" -> {
                    if (state.optBoolean("identityVerified")) collecting = "本周课表"
                    delay(800)
                }
                "schedule_failed" -> {
                    collecting = null
                    if (state.optString("reason") == "identity_mismatch") clearSchool()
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
                        "school_paused" -> "学校服务暂不可用，已暂停同步并通知管理员。"
                        "queue_full" -> "教务排队人数已满，请稍后再试。"
                        "queue_timeout" -> "排队已超时，请稍后重试。"
                        "school_busy" -> "教务窗口正在使用，请稍后再试。"
                        "no_schedule" -> "此教务身份尚未采集课表。"
                        "week_changed" -> "本周课表有变化，需先重新核对。"
                        "home_tab_timeout", "home_timeout", "home_failed", "check_home" ->
                            "校区官网未能正常打开，尚未提交密码。"
                        "check_vpn_entry", "no_visible_vpn", "vpn_position_failed" ->
                            "官网的数据库 VPN 入口不可用，尚未提交密码。"
                        "portal_callback_404" -> "认证后返回学校门户时出现 404，已停止登录。"
                        "school_http_404" -> "学校页面返回 404，已停止登录。"
                        "school_browser_error" -> "浏览器未能打开学校页面，已停止登录。"
                        "login_unconfirmed" -> "校方尚未确认登录，已停止本次验证。"
                        "timeout" -> "本次验证已超时，请重新登录。"
                        else -> "未完成校方验证，请返回登录后重试。"
                    }
                    return
                }
                "ready" -> {
                    if (state.optString("section") in initialSections.keys - "schedule") {
                        account?.let { prepareAcademic(it.owner, state.getString("section")) }
                        collecting = null
                        collectionNotice = when {
                            state.isNull("warning") -> null
                            state.optString("warning") == "term_not_open" -> "部分学期尚未开放，已保留核实结果。"
                            else -> "本次未能完整更新，保留上次核实结果。"
                        }
                        return
                    }
                    val week = requireNotNull(weekNumber(state.getString("week")))
                    val section = initialSections[state.optString("collecting")]
                    if (!received || section == null) {
                        val current = account ?: return
                        loadSavedSchedule(current, week, local = false)
                        if (schoolToken != token || reader != current.owner) return
                        received = true
                    }
                    collecting = section
                    collectionNotice = when {
                        state.isNull("warning") -> null
                        state.optString("warning") == "term_not_open" -> "部分学期尚未开放，已保留核实结果。"
                        state.optString("warning") == "verification" -> "校方要求重新验证，已暂停同步。"
                        else -> "部分栏目未能更新，保留上次核实结果。"
                    }
                    if (section == null) {
                        account?.let { prepareAcademic(it.owner, if (state.optString("section") == "schedule") "schedule" else "all") }
                        return
                    }
                    delay(1200)
                }
                else -> delay(800)
            }
        }
    }

    fun leaveSchool() {
        val token = schoolToken
        job?.cancel()
        if (academic && weeks.isNotEmpty()) {
            schoolToken = null
            collecting = null
            pending = null
            stage = "schedule_failed"
        } else clearSchool()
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
                error = "问小懂登录已满一年，请重新登录。"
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
        prepareAcademic(session.owner)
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
        preload?.cancel()
        preparedDay = null
        sessions.select(null)
        cancelMessages(getApplication(), owner)
        cancelDaily(getApplication(), owner)
        cancelAdvice(getApplication(), owner)
        cancelInsightNotice(getApplication(), owner)
        FocusStore.get(getApplication()).select(GUEST)
        preview = false
        val previous = job
        previous?.cancel()
        expiry?.cancel()
        clearSchool()
        account = null
        campusDenied = false
        needsSchoolExchange = false
        closeJournal()
        lastCheck = null
        error = null
        busy = true
        viewModelScope.launch {
            previous?.join()
            try {
                val current = sessions.remove(owner)
                val device = if (school) runCatching { vault.load() }.getOrNull()?.deviceKey else null
                // 只移除登录凭据。按身份隔离的加密副本留给同一教务账号下次登录。
                if (school) vault.forget()
                if (token != null) launch { runCatching { api.closeSchool(token) } }
                if (current != null && runCatching { api.logout(current, device) }.isFailure && school) {
                    error = "已退出本机，未能确认服务器已清除教务登录状态。"
                }
            } catch (_: Exception) {
                error = "请检查手机本地登录资料是否已清除。"
            } finally {
                busy = false
            }
        }
    }
}
