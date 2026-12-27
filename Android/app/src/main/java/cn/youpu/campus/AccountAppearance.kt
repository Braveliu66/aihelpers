package cn.youpu.campus

import android.content.Context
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

internal class AccountAppearanceStore(context: Context, owner: String) {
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

    suspend fun save(value: AccountAppearance) {
        check(ready)
        val data = value.encode()
        file?.save(data)
        profile = value
    }
}
