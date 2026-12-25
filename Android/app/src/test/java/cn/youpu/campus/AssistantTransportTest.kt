package cn.youpu.campus

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Paths
import java.security.KeyStore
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
            server.createContext("/") { request ->
                request.use {
                    count.incrementAndGet()
                    val data = JSONObject(it.requestBody.bufferedReader().readText())
                    if (it.requestURI.path == "/redirect/chat/completions") {
                        it.responseHeaders.set("Location",base + "/v1/chat/completions")
                        it.sendResponseHeaders(307,-1)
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
        } finally {
            server.stop(0)
            HttpsURLConnection.setDefaultSSLSocketFactory(original)
            Files.deleteIfExists(file)
            Files.deleteIfExists(folder)
        }
    }
}
