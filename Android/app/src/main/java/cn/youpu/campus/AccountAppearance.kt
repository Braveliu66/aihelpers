package cn.youpu.campus

import android.app.Application
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal data class AccountAppearance(val nickname: String = "", val avatar: String = "") {
    fun validated(): AccountAppearance {
        require(validAccountNickname(nickname))
        require(avatar.isEmpty() || friendPhotoPayload(avatar)?.startsWith("/9j/") == true)
        return this
    }

    fun encode() = validated().let { JSONObject().put("nickname",it.nickname).put("avatar",it.avatar) }
    override fun toString() = "AccountAppearance"
}

internal fun validAccountNickname(value: String) =
    value.length <= 20 && value.none { it.isISOControl() || it in '\u2028'..'\u202e' || it in '\u2066'..'\u2069' }

internal fun readAppearance(data: JSONObject?): AccountAppearance {
    if (data == null) return AccountAppearance()
    return AccountAppearance(data.getString("nickname"),data.getString("avatar")).validated()
}

internal fun appearanceFile(owner: String) =
    if (owner == GUEST || owner == previewOwner) null else "account-appearance-$owner"

// 仅共享本人设置的字段。登录名和教务身份只在账号卡片上兜底。
internal val LocalAccountAppearance = compositionLocalOf { AccountAppearance() }

internal class PublicProfile(
    val approved: AccountAppearance,
    val editor: AccountAppearance,
    val version: String?,
    val status: String,
    val reason: String
) {
    fun submission(value: AccountAppearance) = JSONObject().apply {
        put("nickname",value.nickname)
        put("version", version ?: JSONObject.NULL)
        if (value.avatar != approved.avatar) put("avatar",value.avatar)
    }
}

internal fun publicProfile(data: JSONObject, local: AccountAppearance): PublicProfile {
    val approved = readAppearance(data)
    val draft = data.optJSONObject("draft")
    val latest = draft ?: data
    val version = if (latest.isNull("version")) null else latest.getString("version")
    val editor = when {
        draft != null -> readAppearance(draft)
        version == null -> local
        else -> approved
    }
    return PublicProfile(approved, editor, version, draft?.optString("state").orEmpty(),
        draft?.optString("reason").orEmpty())
}

internal val LocalPublisher = compositionLocalOf<AccountAppearanceStore?> { null }

internal class AccountAppearanceStore(context: Application, private val owner: String) {
    private val session = DeviceSession(context)
    private val lock = Mutex()
    private val thumbnails = android.util.LruCache<String,String>(64)
    var remote by mutableStateOf<PublicProfile?>(null)
        private set
    var offline by mutableStateOf(false)
        private set
    var organizations by mutableStateOf(emptyMap<String,String>())
        private set
    private val endpoint = "me/appearance"
    private val file = appearanceFile(owner)?.let { EncryptedFile(context,it) }
    var profile by mutableStateOf(AccountAppearance())
        private set
    var ready by mutableStateOf(file == null)
        private set
    var failed by mutableStateOf(false)
        private set

    suspend fun load() {
        failed = false
        try {
            profile = readAppearance(file?.load())
            ready = true
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }

    private suspend fun update(data: JSONObject) {
        val next = publicProfile(data,profile)
        remote = next
        offline = false
        // 本机旧资料在用户确认前只作草稿，不覆盖，也不自动上传。
        if (next.version != null && profile != next.approved) {
            file?.save(next.approved.encode())
            profile = next.approved
        }
    }

    suspend fun refresh() = lock.withLock {
        if (file == null || !ready) return@withLock
        try {
            update(session.request(owner,endpoint))
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { offline = true }
    }

    suspend fun save(value: AccountAppearance) = lock.withLock {
        check(ready)
        value.validated()
        if (file == null) {
            profile = value
        } else {
            val previous = checkNotNull(remote)
            val result = session.request(owner,endpoint,"PUT",previous.submission(value))
            update(result)
        }
    }

    suspend fun avatar(version: String): String {
        if (file == null || version.isBlank()) return ""
        thumbnails[version]?.let { return it }
        val id = java.util.UUID.fromString(version)
        val data = session.request(owner, "avatars/$id")
        val image = "data:image/jpeg;base64," + data.getString("jpeg")
        thumbnails.put(version,image)
        return image
    }

    suspend fun publishers() {
        if (file == null) return
        try {
            organizations = session.request(owner,"campus/events/organizations?options=true").rows("items")
                .associate { it.getString("id") to it.getString("name") }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { organizations = emptyMap() }
    }
}
