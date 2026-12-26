package cn.youpu.campus

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.net.URI
import java.util.UUID

internal class LibraryProblem(message: String) : Exception(message)
internal class LibraryStale : Exception()
internal fun libraryError(e: Exception): String = when (e) {
    is CancellationException -> throw e
    is LibraryStale -> "资料已经更新，请重新打开后编辑"
    is LibraryProblem -> e.message.orEmpty()
    is ApiError -> when (e.status) {
        400, 415 -> "资料格式不符合服务器要求，请检查后重试"
        401, 403 -> "登录已失效，请重新登录"
        404 -> "未找到原件或服务器尚未支持个人知识库"
        409 -> "另一台设备刚刚修改了资料，请重新同步核对"
        413 -> "文件超过 32 MiB 上限"
        429 -> "操作频繁，请稍后再配对"
        507 -> "云端空间已满，原件仍在本机。可关闭原件上传继续同步目录"
        else -> "暂时无法同步，请稍后重试"
    }
    is java.io.IOException -> "无法读取文件或连接服务器，请检查网络和文件权限"
    is android.database.sqlite.SQLiteFullException -> "本机存储空间不足，未能保存"
    else -> "操作未完成，请重试"
}

internal data class LibraryStatus(
    val enabled: Boolean = false, val originals: Boolean = false, val pending: Int = 0,
    val usedBytes: Long = 0, val limitBytes: Long = 0, val lastSync: Long = 0, val conflicts: Int = 0
)

internal data class KnowledgeItem(
    val id: String = UUID.randomUUID().toString(), val kind: String = "note", val title: String = "",
    val url: String = "", val note: String = "", val tags: String = "", val favorite: Boolean = false,
    val fileName: String = "", val size: Long = 0, val sha256: String = "", val deleted: Boolean = false,
    val revision: Long = 0, val hasFile: Boolean = false, val local: Boolean = false,
    val snippet: String = "", val page: Int = 0, val pages: Int = 0, val conflict: Boolean = false,
    val stamp: Long = 0
) {
    fun checked(): KnowledgeItem {
        if (listOf(title, note, tags, url).any { '\u0000' in it }) throw LibraryProblem("请移除无效字符")
        if (title.isBlank() || title.length > 200 || tags.length > 300 || note.length > 32000)
            throw LibraryProblem("请填写标题，标题不超过 200 字，标签 300 字，笔记 32000 字")
        if (kind == "link") {
            val uri = runCatching { URI(url) }.getOrNull()
            if (url.length > 2048 || uri?.host.isNullOrBlank() || uri?.userInfo != null || (uri?.port ?: -1) > 65535 ||
                uri?.scheme?.lowercase() !in setOf("http", "https"))
                throw LibraryProblem("请使用完整的 http 或 https 链接，不含账号密码")
        }
        return this
    }

    fun change(): JSONObject = JSONObject().put("base", revision).put("title", title).put("kind", kind)
        .put("url", url).put("note", note).put("tags", tags).put("favorite", favorite)
        .put("fileName", fileName).put("size", size).put("sha256", sha256).put("deleted", deleted)

    fun needsCopy(remote: KnowledgeItem) = remote.revision > revision &&
        change().put("base", remote.revision).toString() != remote.change().toString()

    fun searchable() = "$title\n$tags\n$fileName\n$url\n$note"

    fun match(terms: List<String>, text: String): KnowledgeItem? {
        val meta = searchable()
        var first = Int.MAX_VALUE
        for (term in terms) {
            if (meta.contains(term, ignoreCase = true)) continue
            val at = text.indexOf(term, ignoreCase = true)
            if (at < 0) return null
            first = minOf(first, at)
        }
        if (first == Int.MAX_VALUE) {
            val at = terms.firstNotNullOfOrNull { t -> note.indexOf(t, ignoreCase = true).takeIf { it >= 0 } } ?: 0
            return copy(snippet = excerpt(note, at))
        }
        val page = 1 + text.subSequence(0, first).count { it == '\u000c' }
        return copy(page = page, snippet = excerpt(text, first))
    }
}

private fun excerpt(text: String, at: Int): String = text.substring(maxOf(0, at - 32), minOf(text.length, at + 84))
    .replace('\n', ' ').replace('\u000c', ' ').trim()

internal fun knowledgeItem(j: JSONObject) = KnowledgeItem(
    id = UUID.fromString(j.getString("id")).toString(), kind = j.getString("kind"), title = j.getString("title"),
    url = j.getString("url"), note = j.getString("note"), tags = j.getString("tags"), favorite = j.getBoolean("favorite"),
    fileName = j.getString("fileName"), size = j.getLong("size"), sha256 = j.getString("sha256"),
    deleted = j.getBoolean("deleted"), revision = j.getLong("revision"), hasFile = j.getBoolean("hasFile")
)

internal fun searchTerms(input: String) = input.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.distinct()

// 单字也能查，长词先用相邻字对筛候选，再用原文复核顺序和完整性。
internal fun grams(input: String) = sequence {
    val text = input.lowercase()
    for (i in text.indices) {
        yield(text.substring(i, i + 1))
        if (i + 1 < text.length) yield(text.substring(i, i + 2))
    }
}
