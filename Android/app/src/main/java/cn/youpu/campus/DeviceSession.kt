package cn.youpu.campus

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

// 活动凭证不使用 data class，避免日志包含令牌。年度截止时间由服务端决定。
class Account(
    val token: String, val username: String, val refreshToken: String, val expiresAt: Long,
    val schoolLogin: Boolean, val owner: String = readOwner("account", username)
) {
    fun canUse(expectedOwner: String, now: Long) = owner == expectedOwner && now < expiresAt
    fun matchesSchool(student: String) = schoolLogin && owner == readOwner("school", student)

    fun rotated(next: Account): Account {
        require(next.username == username && next.schoolLogin == schoolLogin && next.expiresAt == expiresAt)
        return Account(next.token, username, next.refreshToken, expiresAt, schoolLogin, owner)
    }

    fun json() = JSONObject().put("token", token).put("username", username).put("refreshToken", refreshToken)
        .put("expiresAt", expiresAt).put("schoolLogin", schoolLogin).put("owner", owner)

    companion object {
        fun parse(j: JSONObject, owner: String = readOwner("account", j.getString("username"))) =
            Account(j.getString("token"), j.getString("username"), j.getString("refreshToken"),
                j.getLong("expiresAt"), j.getBoolean("schoolLogin"), owner)
    }
}

internal fun requireCampusBinding(status: JSONObject) {
    if (status.opt("bound") != true) throw ApiError(403)
}

internal fun canExchange(stage: String, verified: Boolean) =
    stage == "ready" || (verified && (stage == "schedule_failed" || stage == "portal"))

internal val previewOwner = readOwner("preview", "hitwh")

// WorkManager 与界面共用同一把锁。只有刷新请求串行，普通读取不持锁。
internal class DeviceSession(private val app: Application) {
    private val api = CampusApi(app)
    private val active = app.getSharedPreferences("active-session", Application.MODE_PRIVATE)
    private fun vault(owner: String) = EncryptedFile(app, if (owner == previewOwner) "preview-session" else "app-session")

    companion object {
        private val lock = Mutex()
        private var watching = false

        @Synchronized internal fun connected(app: Application): Boolean {
            val manager = app.getSystemService(ConnectivityManager::class.java) ?: return false
            if (!watching) {
                manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                    override fun onLost(network: Network) = ContentCache.resetSession()
                    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                            ContentCache.resetSession()
                    }
                })
                watching = true
            }
            return manager.getNetworkCapabilities(manager.activeNetwork)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }
    }

    fun select(owner: String?) {
        ContentCache.resetSession()
        photos.reset()
        active.edit().putString("owner", owner).apply()
    }

    suspend fun save(account: Account) = lock.withLock {
        vault(account.owner).save(account.json())
        select(account.owner)
    }

    suspend fun restore(): Account? = lock.withLock {
        val owner = active.getString("owner", null) ?: return null
        if (owner == previewOwner) return null
        val stored = vault(owner).load() ?: return null
        Account.parse(stored, stored.getString("owner")).takeIf { it.owner == owner }
    }

    suspend fun remove(owner: String): Account? = lock.withLock {
        photos.reset()
        ContentCache.clear(app, owner)
        val file = vault(owner)
        val previous = try { file.load() } finally { file.forget() }
        previous?.let { Account.parse(it, it.getString("owner")) }?.takeIf { it.owner == owner }
    }

    // 预览只用独立随机普通账号，不打开教务凭据。
    private suspend fun preview(): Account {
        check(BuildConfig.HITWH_PREVIEW)
        val credentials = SchoolVault(app, "campus-preview")
        val saved = credentials.load()
        val login = saved ?: SchoolLogin("hitwh_" + UUID.randomUUID().toString().take(18), UUID.randomUUID().toString())
        val account = api.enter(login.student, login.password, saved == null)
        if (saved == null) credentials.save(login)
        return Account(account.token, account.username, account.refreshToken, account.expiresAt, false, previewOwner)
    }

    private fun assertActive(owner: String) {
        if (active.getString("owner", null) != owner ||
            (owner == previewOwner && !BuildConfig.HITWH_PREVIEW)) throw ApiError(401)
    }

    private suspend fun session(owner: String, rejected: String? = null): Account = lock.withLock {
        assertActive(owner)
        val file = vault(owner)
        val current = file.load()?.let { Account.parse(it, it.getString("owner")) }
        val valid = current?.takeIf { it.canUse(owner, Instant.now().epochSecond) }
        if (valid != null && valid.token != rejected) return valid
        // 密钥轮换后必须落盘，页面关闭不应中断保存。
        withContext(NonCancellable) {
            val next = if (valid == null) {
                if (owner != previewOwner) throw ApiError(401)
                preview()
            } else try {
                valid.rotated(api.renew(valid.refreshToken))
            } catch (e: ApiError) {
                if (e.status != 401) throw e
                file.forget()
                if (owner != previewOwner) throw e
                preview()
            }
            file.save(next.json())
            assertActive(owner)
            next
        }
    }

    private val photos = PhotoAccess()
    private suspend fun cacheScope() = withContext(kotlinx.coroutines.Dispatchers.IO) { api.cacheScope }
    private val checks = mutableMapOf<String, CompletableDeferred<Unit>>()

    // Only overlapping calls for this token share a check. Never reuse a completed grant.
    private suspend fun verifyCampus(token: String) {
        val mine = CompletableDeferred<Unit>()
        val prior = synchronized(checks) { checks.putIfAbsent(token, mine) }
        if (prior != null) return prior.await()
        try {
            requireCampusBinding(api.authenticated("school/profile/verification", "GET", null, token))
            mine.complete(Unit)
        } catch (e: Throwable) {
            mine.completeExceptionally(e)
            throw e
        } finally {
            synchronized(checks) { checks.remove(token) }
        }
    }

    suspend fun picture(owner: String, path: String, thumb: Boolean,
                        decode: suspend () -> android.graphics.Bitmap): android.graphics.Bitmap {
        assertActive(owner)
        val result = if (photos.allows(owner, path)) ContentCache.bitmap(owner, cacheScope(), path, thumb, decode) else decode()
        assertActive(owner)
        return result
    }

    suspend fun visit(owner: String, path: String) {
        assertActive(owner)
        ContentCache.visit(app, owner, cacheScope(), path)
    }

    suspend fun preview(owner: String, path: String): JSONObject? {
        if (owner == previewOwner || active.getString("owner", null) != owner) return null
        return try {
            if (!connected(app)) {
                ContentCache.resetSession()
                return null
            }
            if (restore()?.canUse(owner, Instant.now().epochSecond) != true) return null
            ContentCache.preview(app, owner, cacheScope(), path)
                ?.takeIf { active.getString("owner", null) == owner && connected(app) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    suspend fun request(owner: String, path: String, method: String = "GET", body: JSONObject? = null): JSONObject {
        val module = contentModule(path)
        val image = photos.allows(owner, path)
        try {
            if (method != "GET" || (module == null && !image)) {
                val result = authorized(owner) { api.authenticated(path, method, body, it) }
                if (method != "GET") {
                    photos.reset()
                    val changed = path.substringBefore('/')
                    if (changed in setOf("shares","experiences","ai-daily","market") && body?.optString("op") != "ack")
                        ContentCache.changed(changed)
                }
                return result
            }
            assertActive(owner)
            val result = ContentCache.read(app, owner, cacheScope(), path, image) { cached, received ->
                authorized(owner) { token ->
                    // 兼容仍对普通会话开放校园栏目的旧服务。只查绑定，不发起在读核验。
                    if (module == "campus") verifyCampus(token)
                    api.content(path, token, cached, received)
                }
            }
            assertActive(owner)
            if (!image) photos.remember(owner, path, result)
            return result
        } catch (e: java.io.IOException) {
            ContentCache.resetSession()
            throw e
        } catch (e: ApiError) {
            if (e.status == 401 || e.status == 403 || e.status == 404) {
                ContentCache.resetSession()
                photos.reset()
                if (e.status == 401) ContentCache.clear(app, owner)
                else if (module != null || image) ContentCache.clear(app, owner, path.substringBefore('?').substringBefore('/'))
            }
            throw e
        }
    }

    suspend fun eventPhoto(owner: String, id: String) = authorized(owner) { token ->
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            val connection = CampusTransport.load(app).open("campus/events/photos/${UUID.fromString(id)}")
            try {
                connection.setRequestProperty("Authorization", "Bearer $token")
                if (connection.responseCode != 200) throw ApiError(connection.responseCode)
                require(connection.contentType?.substringBefore(';') == "image/jpeg")
                val bytes = java.io.ByteArrayOutputStream()
                connection.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        require(bytes.size() + n <= 1024 * 1024)
                        bytes.write(buffer,0,n)
                    }
                }
                bytes.toByteArray()
            } finally {
                connection.disconnect()
            }
        }
    }

    suspend fun schoolData(owner: String, section: String) =
        authorized(owner) { token ->
            readSchoolSnapshot(section) {
                assertActive(owner)
                api.schoolData(section,token)
            }
        }

    suspend fun libraryRequest(owner: String, path: String, method: String, body: JSONObject?,
                               checkAccess: suspend () -> Unit) = authorized(owner) { token ->
        checkAccess()
        api.authenticated("library/$path", method, body, token)
    }

    suspend fun <T> libraryFile(owner: String, path: String, transfer: suspend (javax.net.ssl.HttpsURLConnection) -> T) =
        authorized(owner) { token ->
            val connection = CampusTransport.load(app).open("library/items/$path")
            try {
                connection.readTimeout = 60_000
                connection.setRequestProperty("Authorization", "Bearer $token")
                transfer(connection)
            } finally {
                connection.disconnect()
            }
        }

    private suspend fun <T> authorized(owner: String, send: suspend (String) -> T): T {
        val before = session(owner)
        val response = try {
            send(before.token)
        } catch (e: ApiError) {
            if (e.status != 401) throw e
            send(session(owner, before.token).token)
        }
        assertActive(owner)
        return response
    }

    suspend fun liveEvents(owner: String) = authorized(owner) { token ->
        val connection = api.liveEvents(token)
        try {
            if (connection.responseCode != 200) throw ApiError(connection.responseCode)
            if (connection.contentType?.substringBefore(';') != "text/event-stream")
                throw java.io.IOException("unexpected event stream")
            assertActive(owner)
            connection
        } catch (e: Exception) {
            connection.disconnect()
            throw e
        }
    }
}

internal suspend fun dailyRequest(
    app: Application, owner: String, path: String, method: String = "GET", body: JSONObject? = null
): JSONObject {
    require(path.startsWith("ai-daily/") && !path.contains(".."))
    return DeviceSession(app).request(owner, path, method, body)
}
