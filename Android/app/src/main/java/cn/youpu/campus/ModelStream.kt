package cn.youpu.campus

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.BufferedReader

internal data class ModelCall(val id: String, val name: String, val arguments: String)
internal data class ModelReply(val answer: Answer, val calls: List<ModelCall>, val reasoning: String = "")

private class PartialCall {
    val id = StringBuilder()
    val name = StringBuilder()
    val arguments = StringBuilder()
}

private fun JSONObject.stringPart(key: String) = (opt(key) as? String).orEmpty()

internal class ModelChunks(private val search: Boolean) {
    private val content = StringBuilder()
    private val reasoning = StringBuilder()
    private val calls = sortedMapOf<Int,PartialCall>()
    private var usage: JSONObject? = null
    private val citations = linkedSetOf<String>()
    private var searched = false
    private var reason = ""
    val length get() = content.length
    fun text() = content.toString()

    fun add(chunk: JSONObject) {
        if (!chunk.isNull("error")) throw ModelError("模型服务中断，未取得完整回复。")
        usage = chunk.optJSONObject("usage") ?: usage
        val choice = chunk.optJSONArray("choices")?.optJSONObject(0) ?: return
        if (choice.optInt("index",0) != 0) return
        reason = choice.stringPart("finish_reason").ifEmpty { reason }
        val delta = choice.optJSONObject("delta") ?: choice.optJSONObject("message") ?: return
        content.append(delta.stringPart("content"))
        reasoning.append(delta.stringPart("reasoning_content"))
        val functions = delta.optJSONArray("tool_calls")
        if (functions != null) for (i in 0 until functions.length()) {
            val item = functions.getJSONObject(i)
            val index = item.optInt("index",i)
            if (index !in 0..15 || item.optString("type","function") != "function")
                throw ModelError("模型返回了无效的工具请求。")
            val call = calls.getOrPut(index) { PartialCall() }
            call.id.append(item.stringPart("id"))
            item.optJSONObject("function")?.let {
                call.name.append(it.stringPart("name"))
                call.arguments.append(it.stringPart("arguments"))
            }
        }
        if (search) {
            val server = delta.optJSONArray("server_tool_calls")
            if (server != null) for (i in 0 until server.length())
                if (server.optJSONObject(i)?.optString("status") == "completed") searched = true
            val annotations = delta.optJSONArray("annotations")
            if (annotations != null) for (i in 0 until annotations.length()) {
                val item = annotations.optJSONObject(i) ?: continue
                val url = item.optJSONObject("url_citation")?.optString("url").orEmpty()
                if (citations.size < 12 && item.optString("type") == "url_citation" && publicLink(url)) citations.add(url)
            }
        }
    }

    fun finish(): ModelReply {
        when (reason) {
            "length" -> throw ModelError("回答被截断，请缩短问题。")
            "", "stop", "tool_calls" -> Unit
            else -> throw ModelError("模型未正常完成回复。")
        }
        if (reason == "tool_calls" && calls.isEmpty()) throw ModelError("模型没有提供完整的工具请求。")
        val requests = calls.values.map {
            if (it.id.isBlank() || it.name.isBlank() || it.arguments.isBlank()) throw ModelError("工具请求不完整。")
            ModelCall(it.id.toString(),it.name.toString(),it.arguments.toString())
        }
        if (requests.isEmpty() && content.isBlank()) throw ModelError("模型未返回文字，请检查模型和接口设置。")
        val answer = Answer(text().trim(),if (searched) citations.toList() else emptyList(),
            usage?.optInt("total_tokens") ?: 0,usage?.optInt("prompt_tokens") ?: 0,usage?.optInt("completion_tokens") ?: 0)
        return ModelReply(answer,requests,if (requests.isEmpty()) "" else reasoning.toString())
    }
}

internal suspend fun readModelReply(reader: BufferedReader, search: Boolean,
    show: suspend (String) -> Unit): ModelReply {
    val chunks = ModelChunks(search)
    val data = StringBuilder()
    var lastUpdate = 0L
    var visible = 0
    var first = true
    while (true) {
        currentCoroutineContext().ensureActive()
        val line = reader.readLine()?.removePrefix("\uFEFF")
        if (line == null) {
            if (chunks.length > visible) show(chunks.text())
            throw ModelError("回复中途断开，可能已计费，未自动重发。")
        }
        // 部分兼容接口忽略 stream 参数，直接返回完整 JSON。
        if (first && line.trimStart().startsWith("{")) {
            chunks.add(JSONObject(line + "\n" + reader.readText()))
            break
        }
        if (line.isNotBlank()) first = false
        if (line.startsWith("data:")) {
            val value = line.substring(5).trimStart()
            if (data.isEmpty() && value.trimEnd() == "[DONE]") break
            if (data.isNotEmpty()) data.append('\n')
            data.append(value)
        }
        if (line.isNotEmpty() || data.isEmpty()) continue
        chunks.add(JSONObject(data.toString()))
        data.setLength(0)
        val now = System.nanoTime()
        if (chunks.length > visible && (visible == 0 || now - lastUpdate >= 32_000_000L)) {
            show(chunks.text())
            visible = chunks.length
            lastUpdate = now
        }
    }
    if (chunks.length > visible) show(chunks.text())
    return chunks.finish()
}
