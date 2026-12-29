package cn.youpu.admin

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal class ResponseError(val status: Int) : IOException()

private fun connection(path: String, token: String) =
    (URL("https://appa.braveniu.top/api/v1/moderation/$path").openConnection() as HttpsURLConnection).apply {
        useCaches = false
        instanceFollowRedirects = false
        connectTimeout = 10_000
        readTimeout = if (path == "stream") 45_000 else 20_000
        if (token.isNotEmpty()) setRequestProperty("Authorization", "Bearer $token")
    }

private fun HttpsURLConnection.body() = run {
    val status = responseCode
    if (status != 200) {
        errorStream?.close()
        throw ResponseError(status)
    }
    inputStream.bufferedReader(Charsets.UTF_8)
}

internal suspend fun request(path: String, token: String = "", data: JSONObject? = null) =
    withContext(Dispatchers.IO) {
        val http = connection(path,token)
        try {
            if (data != null) {
                val bytes = data.toString().toByteArray()
                http.requestMethod = "POST"
                http.doOutput = true
                http.setRequestProperty("Content-Type", "application/json")
                http.setFixedLengthStreamingMode(bytes.size)
                http.outputStream.use { it.write(bytes) }
            }
            http.body().use { JSONObject(it.readText()) }
        } finally { http.disconnect() }
    }

internal fun updates(token: String) = callbackFlow {
    val http = connection("stream", token)
    launch(Dispatchers.IO) {
        try {
            http.setRequestProperty("Accept", "text/event-stream")
            http.body().use { reader ->
                while (isActive) {
                    val line = reader.readLine() ?: throw IOException()
                    if (line.startsWith("data:")) send(JSONObject(line.substring(5).trimStart()))
                }
            }
        } catch (e: Exception) { close(e) }
    }
    awaitClose { http.disconnect() }
}.flowOn(Dispatchers.IO)
