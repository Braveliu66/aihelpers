package cn.youpu.campus

import android.content.res.AssetManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

class ApiError(val status: Int) : Exception()

class CampusApi(private val assets: AssetManager) {
    private val host by lazy { assets.open("host.txt").bufferedReader().use { it.readText().trim() } }
    private val tls by lazy {
        val cert = assets.open("server.pem").use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("demo", cert)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }.socketFactory
    }

    private suspend fun request(path: String, body: JSONObject? = null, token: String? = null) =
        JSONObject(raw(path, body, token))

    private suspend fun raw(path: String, body: JSONObject? = null, token: String? = null,
                            method: String = if (body == null) "GET" else "POST") = withContext(Dispatchers.IO) {
        val connection = URL("https://$host:${BuildConfig.API_PORT}/api/v1/$path").openConnection() as HttpsURLConnection
        try {
            connection.sslSocketFactory = tls
            connection.connectTimeout = 5000
            connection.readTimeout = if (path == "friendship/portrait/generate") 60000 else 10000
            if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.requestMethod = method
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                val payload = body.toString().toByteArray()
                connection.setFixedLengthStreamingMode(payload.size)
                connection.outputStream.use { it.write(payload) }
            }
            if (connection.responseCode !in 200..299) throw ApiError(connection.responseCode)
            connection.inputStream.bufferedReader().use { it.readText() }.ifBlank { "{}" }
        } finally {
            connection.disconnect()
        }
    }

    internal suspend fun authenticated(path: String, method: String, body: JSONObject?, token: String) =
        JSONObject(raw(path, body, token, method))

    internal suspend fun schoolData(section: String, token: String): JSONObject {
        val raw = raw("school/$section", token = token)
        return schoolResponse(section, raw)
    }

    // 每个 data 帧只是增量提示。正文与游标统一走已鉴权的补查接口。
    internal fun friendEvents(after: Long, token: String) =
        (URL("https://$host:${BuildConfig.API_PORT}/api/v1/friendship/events?after=$after").openConnection() as HttpsURLConnection).apply {
            sslSocketFactory = tls
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 5000
            readTimeout = 45000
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
