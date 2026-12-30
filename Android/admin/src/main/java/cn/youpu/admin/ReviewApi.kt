package cn.youpu.admin

import cn.youpu.network.ApiRoute
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import org.json.JSONObject
import java.io.IOException
import javax.net.ssl.HttpsURLConnection

internal class ResponseError(val status: Int) : IOException()

private val reviewRoute by lazy { ApiRoute.publicApp() }

private suspend fun connection(route: ApiRoute, path: String, token: String, bodySize: Int? = null) =
    route.connect("moderation/$path") {
        connectTimeout = 10_000
        readTimeout = if (path == "stream") 45_000 else 20_000
        setRequestProperty("X-Youpu-Review-Kinds", "errand")
        if (path == "stream") setRequestProperty("Accept", "text/event-stream")
        if (token.isNotEmpty()) setRequestProperty("Authorization", "Bearer $token")
        if (bodySize != null) {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setFixedLengthStreamingMode(bodySize)
        }
    }

private fun HttpsURLConnection.body() = run {
    val status = responseCode
    if (status != 200) {
        errorStream?.close()
        throw ResponseError(status)
    }
    inputStream.bufferedReader(Charsets.UTF_8)
}

internal suspend fun request(path: String, token: String = "", data: JSONObject? = null, route: ApiRoute? = null) =
    withContext(Dispatchers.IO) {
        val bytes = data?.toString()?.toByteArray()
        val http = connection(route ?: reviewRoute, path, token, bytes?.size)
        try {
            if (bytes != null) http.outputStream.use { it.write(bytes) }
            http.body().use { JSONObject(it.readText()) }
        } finally { http.disconnect() }
    }

internal fun updates(token: String, route: ApiRoute? = null) = callbackFlow {
    val http = connection(route ?: reviewRoute, "stream", token)
    launch(Dispatchers.IO) {
        try {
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
