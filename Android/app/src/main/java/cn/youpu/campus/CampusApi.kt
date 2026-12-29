package cn.youpu.campus

import android.app.Application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

class ApiError(val status: Int) : Exception()

class CampusApi internal constructor(transport: Lazy<CampusTransport>) {
    constructor(app: Application) : this(lazy { CampusTransport.load(app) })
    private val transport by transport
    internal val cacheScope get() = transport.cacheScope

    private suspend fun request(path: String, body: JSONObject? = null, token: String? = null) =
        JSONObject(raw(path, body, token))

    private suspend fun raw(path: String, body: JSONObject? = null, token: String? = null,
                            method: String = if (body == null) "GET" else "POST",
                            cached: ContentPage? = null, received: (String) -> Unit = {},
                            checkAccess: suspend () -> Unit = {}) = withContext(Dispatchers.IO) {
        val payload = body?.toString()?.toByteArray()
        val connection = transport.connect(path) {
            checkAccess()
            readTimeout = if (path == "friendship/portrait/generate") 60000 else 10000
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
            cached?.let { setRequestProperty("If-None-Match", it.tag) }
            requestMethod = method
            if (payload != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setFixedLengthStreamingMode(payload.size)
            }
        }
        try {
            if (method != "GET") checkAccess()
            if (payload != null) connection.outputStream.use { it.write(payload) }
            if (connection.responseCode == 304 && cached != null) {
                if (path == "friendship/status") {
                    val now = connection.getHeaderField("X-Youpu-Time")?.toLongOrNull() ?: throw ApiError(502)
                    return@withContext JSONObject(cached.body).put("serverTime", now).toString()
                }
                return@withContext cached.body
            }
            if (connection.responseCode !in 200..299) throw ApiError(connection.responseCode)
            connection.getHeaderField("ETag")?.let(received)
            connection.inputStream.bufferedReader().use { it.readText() }.ifBlank { "{}" }
        } finally {
            connection.disconnect()
        }
    }

    internal suspend fun content(path: String, token: String, cached: ContentPage?, received: (String) -> Unit): String {
        suspend fun read() = raw(path, token = token, cached = cached, received = received)
        return try { read() } catch (error: java.io.IOException) {
            if (error !is java.net.SocketException && error !is java.io.EOFException) throw error
            kotlinx.coroutines.delay(180)
            read()
        }
    }

    internal suspend fun authenticated(path: String, method: String, body: JSONObject?, token: String,
                                       checkAccess: suspend () -> Unit = {}) =
        JSONObject(raw(path, body, token, method, checkAccess = checkAccess))

    internal suspend fun schoolData(section: String, token: String): JSONObject {
        val raw = raw("school/$section", token = token)
        return schoolResponse(section, raw)
    }

    // 每个 data 帧只是增量提示。正文与游标统一走已鉴权的补查接口。
    internal suspend fun liveEvents(token: String) =
        transport.connect("live") {
            // 服务端每 45 秒发一次空闲心跳，允许丢一次心跳。
            readTimeout = 105_000
            setRequestProperty("Accept", "text/event-stream")
            setRequestProperty("Authorization", "Bearer $token")
        }

    suspend fun startSchool(login: SchoolLogin): String =
        request("school/login", JSONObject().put("student", login.student).put("deviceKey", login.deviceKey)).getString("token")

    suspend fun refreshSchedule(token: String, login: SchoolLogin): String =
        request("school/schedule/refresh", JSONObject().put("deviceKey", login.deviceKey), token).getString("token")

    suspend fun password(token: String, password: String) {
        request("school/login/verify", JSONObject().put("action","password").put("password",password), token)
    }

    suspend fun schoolState(token: String) = request("school/login", token = token)

    suspend fun verify(token: String, action: String, code: String?) {
        request("school/login/verify", JSONObject().put("action", action).put("code", code), token)
    }

    suspend fun weeks(token: String, term: String) = withContext(Dispatchers.Default) {
        parseWeeks(raw("school/schedule", token = token), term)
    }

    suspend fun closeSchool(token: String) {
        request("auth/logout", JSONObject(), token)
    }

    suspend fun enter(username: String, password: String, register: Boolean): Account {
        val result = request(if (register) "auth/register" else "auth/login",
            JSONObject().put("username", username.trim()).put("password", password))
        return Account.parse(result)
    }

    suspend fun renew(refreshToken: String) = Account.parse(
        request("auth/refresh", JSONObject().put("refreshToken", refreshToken)))

    suspend fun exchange(token: String, owner: String) =
        Account.parse(request("auth/school-session", JSONObject(), token), owner)

    suspend fun logout(account: Account, deviceKey: String? = null) {
        // 升级前签发的会话没有保存浏览器配置编号，仅向原服务提供设备证明。
        val body = JSONObject()
        if (account.schoolLogin && deviceKey != null) body.put("deviceKey", deviceKey)
        request("auth/logout", body, account.refreshToken)
    }
}
