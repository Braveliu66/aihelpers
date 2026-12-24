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

class Account(val token: String, val username: String)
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

    private suspend fun raw(path: String, body: JSONObject? = null, token: String? = null) = withContext(Dispatchers.IO) {
        val connection = URL("https://$host:18765/api/v1/$path").openConnection() as HttpsURLConnection
        try {
            connection.sslSocketFactory = tls
            connection.connectTimeout = 5000
            connection.readTimeout = 10000
            if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                val payload = body.toString().toByteArray()
                connection.setFixedLengthStreamingMode(payload.size)
                connection.outputStream.use { it.write(payload) }
            }
            if (connection.responseCode != 200) throw ApiError(connection.responseCode)
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    internal suspend fun feed(path: String, token: String) = withContext(Dispatchers.IO) {
        request("campus/$path", token = token)
    }

    suspend fun startSchool(login: SchoolLogin): String =
        request("school/login", JSONObject().put("student", login.student).put("deviceKey", login.deviceKey)).getString("token")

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
        return Account(result.getString("token"), result.getString("username"))
    }

    suspend fun profile(account: Account) {
        val me = request("me", token = account.token)
        check(me.getString("username") == account.username)
    }

    suspend fun logout(account: Account) {
        request("auth/logout", JSONObject(), account.token)
    }
}
