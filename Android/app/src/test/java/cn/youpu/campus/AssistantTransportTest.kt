package cn.youpu.campus

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Paths
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.*

class AssistantTransportTest {
    @Test fun loopbackChatChecksRequestAndNeverFollowsRedirect() {
        // 一次性证书只在该 JVM 测试中使用，不更改设备或应用的信任设置。
        val folder = Files.createTempDirectory("youpu-assistant-test")
        val file = folder.resolve("fixture.p12")
        val original = HttpsURLConnection.getDefaultSSLSocketFactory()
        val server = HttpsServer.create(InetSocketAddress("127.0.0.1",0),0)
        try {
            val keytool = Paths.get(System.getProperty("java.home"),"bin","keytool").toString()
            val process = ProcessBuilder(keytool,"-genkeypair","-alias","local","-keystore",file.toString(),
                "-storetype","PKCS12","-storepass","test-local","-dname","CN=localhost","-keyalg","EC",
                "-ext","SAN=IP:127.0.0.1","-validity","1").redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(output,0,process.waitFor())
            val pass = "test-local".toCharArray()
            val keys = KeyStore.getInstance("PKCS12").apply { Files.newInputStream(file).use { load(it,pass) } }
            val manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys,pass) }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }
            val ssl = SSLContext.getInstance("TLS").apply { init(manager.keyManagers,trust.trustManagers,null) }
            server.httpsConfigurator = HttpsConfigurator(ssl)
            HttpsURLConnection.setDefaultSSLSocketFactory(ssl.socketFactory)
            val count = AtomicInteger()
            val base = "https://127.0.0.1:" + server.address.port
            val firstVisible = CountDownLatch(1)
            val stopped = CountDownLatch(1)
            server.createContext("/") { request ->
                request.use {
                    count.incrementAndGet()
                    val data = JSONObject(it.requestBody.bufferedReader().readText())
                    if (it.requestURI.path == "/redirect/chat/completions") {
                        it.responseHeaders.set("Location",base + "/v1/chat/completions")
                        it.sendResponseHeaders(307,-1)
                    } else if (data.optBoolean("stream") && it.requestURI.path != "/v1/chat/completions") {
                        val path = it.requestURI.path
                        if (path.startsWith("/unsupported")) {
                            val error = """{"error":{"message":"This model does not support tools"}}""".toByteArray()
                            it.sendResponseHeaders(400,error.size.toLong())
                            it.responseBody.write(error)
                            return@use
                        }
                        it.responseHeaders.set("Content-Type","text/event-stream; charset=utf-8")
                        it.sendResponseHeaders(200,0)
                        fun event(value: String) {
                            request.responseBody.write("data: $value\r\n\r\n".toByteArray())
                            request.responseBody.flush()
                        }
                        if (path.startsWith("/grades")) {
                            if (data.has("tools")) {
                                event("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"g","type":"function","function":{"name":"get_grades","arguments":"{\"course\":\"数学\"}"}}]},"finish_reason":"tool_calls"}]}""")
                            } else {
                                val message = data.getJSONArray("messages").getJSONObject(3)
                                val sent = message.getString("content")
                                if (message.getString("tool_call_id") == "g" && "高等数学" in sent &&
                                    "86" in sent && "英语" !in sent && "92" !in sent)
                                    event("""{"choices":[{"delta":{"content":"高等数学 86 分"},"finish_reason":"stop"}]}""")
                            }
                            event("[DONE]")
                            return@use
                        }
                        event("""{"choices":[{"delta":{"reasoning_content":"不显示"}}]}""")
                        event("""{"choices":[{"delta":{"content":"第一段"}}]}""")
                        if (path.startsWith("/stop")) {
                            stopped.await(6,TimeUnit.SECONDS)
                        } else if (path.startsWith("/stream") && firstVisible.await(5,TimeUnit.SECONDS)) {
                            event("""{"choices":[{"delta":{"content":"第二段"},"finish_reason":"stop"}]}""")
                            event("""{"choices":[],"usage":{"total_tokens":9,"prompt_tokens":5,"completion_tokens":4}}""")
                            event("[DONE]")
                        }
                    } else if (it.requestMethod == "POST" && it.requestURI.path == "/v1/chat/completions" &&
                        it.requestHeaders.getFirst("Authorization") == "Bearer local-only" &&
                        data.getJSONArray("messages").getJSONObject(1).getString("content") == "测试提问") {
                        val response = """{"choices":[{"message":{"content":"本地模拟回复"}}]}""".toByteArray()
                        it.sendResponseHeaders(200,response.size.toLong())
                        it.responseBody.write(response)
                    } else it.sendResponseHeaders(401,-1)
                }
            }
            server.start()
            fun call(path: String, key: String = "local-only"): Answer = runBlocking {
                val service = AssistantConfig(base + path,"fixture",key)
                askModel(service,assistantBody(service,emptyList(),"测试提问",Thinking.AUTO,false))
            }
            assertEquals("本地模拟回复",call("/v1").text)
            assertThrows(ModelError::class.java) { call("/redirect") }
            assertThrows(ModelError::class.java) { call("/v1","wrong") }
            assertEquals(3,count.get())
            suspend fun stream(path: String, show: suspend (String) -> Unit): ModelReply {
                val service = AssistantConfig(base + path,"fixture","local-only")
                val body = assistantBody(service,emptyList(),"测试提问",Thinking.AUTO,false)
                if (path == "/unsupported") body.put("tools",org.json.JSONArray("""[{"type":"function"}]"""))
                return streamModel(service,body,show)
            }
            runBlocking {
                val received = mutableListOf<String>()
                val reply = stream("/stream") {
                    received.add(it)
                    firstVisible.countDown()
                }
                assertEquals("第一段",received.first())
                assertEquals("第一段第二段",received.last())
                assertEquals(Answer("第一段第二段",tokens=9,inputTokens=5,outputTokens=4),reply.answer)
                assertEquals("本地模拟回复",stream("/v1") {}.answer.text)
                val visible = CompletableDeferred<String>()
                val job = launch { stream("/stop") { visible.complete(it) } }
                try {
                    assertEquals("第一段",withTimeout(5000) { visible.await() })
                    delay(100) // 让客户端进入等待下一帧的阻塞读取。
                    withTimeout(2500) { job.cancelAndJoin() }
                } finally {
                    stopped.countDown()
                }
            }
            assertThrows(ModelError::class.java) { runBlocking { stream("/broken") {} } }
            assertThrows(ToolsUnsupported::class.java) { runBlocking { stream("/unsupported") {} } }
            assertEquals(8,count.get())
            runBlocking {
                val api = AssistantConfig(base + "/grades","fixture","local-only")
                val day = java.time.LocalDate.of(2026,12,26)
                val question = "我的数学成绩是多少？"
                val body = assistantBody(api,emptyList(),question,Thinking.AUTO,false)
                val data = JSONObject("""{"items":[{"data":{"course":{"课程名称":"大学英语","成绩":"92"}}},
                    {"data":{"course":{"课程名称":"高等数学","成绩":"86"}}}]}""")
                val visible = mutableListOf<String>()
                val response = chatWithTools(body,question,day,null,{ payload ->
                    streamModel(api,payload) { visible.add(it) }
                }) { query ->
                    assertEquals("数学",query.course)
                    academicAnswer(query.source,data,question,day.atStartOfDay(),false,query=query)
                }
                assertEquals(listOf("高等数学 86 分"),visible)
                assertEquals(visible.last(),response.answer.text)
                assertEquals(10,count.get())
            }
            // 奶蛙活动推荐走真实 HTTPS 客户端。仅本机回环模拟模型，选择本地排序的第二场。
            val day = java.time.LocalDate.of(2026,12,28)
            val me = EventIdentity("测试学院","2026级")
            val candidates = eventChoices(localEventExamples(day,day),me,EventPrefs(),EventAgenda(),day.atStartOfDay())
            val prompt = eventPrompt(candidates,me)
            server.createContext("/events/chat/completions") { request ->
                request.use {
                    count.incrementAndGet()
                    val data = JSONObject(it.requestBody.bufferedReader().readText())
                    val messages = data.getJSONArray("messages")
                    if (messages.length()!=2 || messages.getJSONObject(1).getString("content")!=prompt ||
                        me.college in prompt || me.grade in prompt || data.has("tools")) {
                        it.sendResponseHeaders(400,-1)
                    } else {
                        val answer = JSONObject.quote("""{"编号":2,"理由":"下午的工坊更合适，请核对课表。"}""")
                        val bytes = """{"choices":[{"message":{"content":$answer}}]}""".toByteArray()
                        it.sendResponseHeaders(200,bytes.size.toLong())
                        it.responseBody.write(bytes)
                    }
                }
            }
            val model = AssistantConfig(base + "/events","fixture","local-only")
            val reply = runBlocking { askModel(model,assistantBody(model,emptyList(),prompt,Thinking.AUTO,false)) }
            val pick = readEventPick(reply.text,candidates,me,false)!!
            assertEquals(candidates[1],pick.choice)
            assertTrue(pick.reason.contains("工坊"))
            assertEquals(11,count.get())
        } finally {
            server.stop(0)
            HttpsURLConnection.setDefaultSSLSocketFactory(original)
            Files.deleteIfExists(file)
            Files.deleteIfExists(folder)
        }
    }
}
