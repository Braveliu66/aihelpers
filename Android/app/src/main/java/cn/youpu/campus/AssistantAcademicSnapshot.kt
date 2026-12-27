package cn.youpu.campus

import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.delay
import org.json.JSONObject

// 配对网关断开时 Android 可能以 SSLHandshakeException 包装 EOFException。
private fun IOException.transientConnection(): Boolean {
    val chain = generateSequence<Throwable>(this) { it.cause }.take(8).toList()
    return chain.none { it is CertificateException || it is SSLPeerUnverifiedException } &&
        chain.any { it is EOFException || it is SocketException || it is SocketTimeoutException }
}

// 仅用于已有教务快照的只读 GET，不重复刷新令牌、同步学校、模型请求或写操作。
internal suspend fun <T> readSchoolSnapshot(section: String, read: suspend () -> T): T {
    try {
        return read()
    } catch (e: IOException) {
        if (section !in setOf("scores","gpa","rooms","exams") || !e.transientConnection()) throw e
        delay(350)
        return read()
    }
}

internal data class AssistantAcademicSnapshot(val data: JSONObject, val notice: String = "")

private val refreshTerms = Regex("刷新|重新核实|重新查询|最新|刚出|有更新")

internal fun requestsAcademicRefresh(text: String) = refreshTerms.containsMatchIn(text)

internal suspend fun academicSnapshot(
    saved: JSONObject?, question: String, pending: Boolean, fetch: suspend () -> JSONObject
): AssistantAcademicSnapshot {
    val history = "累计历史" in question || ("累计" in question && wantsGpaTrend(question))
    val local = saved?.takeIf { (it.optJSONArray("items")?.length() ?: 0) > 0 ||
        (it.optJSONObject("batch")?.optJSONArray("rooms")?.length() ?: 0) > 0 ||
        (history && (it.optJSONArray("savedCumulative")?.length() ?: 0) > 0) }
    val stale = "本机记录，未核实最新变化"
    if (local != null && !requestsAcademicRefresh(question)) {
        return AssistantAcademicSnapshot(local,if (shouldReadAcademic(local,pending)) stale else "本机记录")
    }
    return try {
        AssistantAcademicSnapshot(fetch())
    } catch (e: IOException) {
        if (local == null || !e.transientConnection()) throw e
        AssistantAcademicSnapshot(local,"连接中断，使用$stale")
    }
}
