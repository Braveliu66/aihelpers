package cn.youpu.admin

import cn.youpu.network.ApiRoute
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Paths
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentLinkedQueue
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

class ReviewApiTest {
    @Test fun publicRouteLoadsTheBundledCertificateAndKeepsCloudflare() {
        val http = ApiRoute.publicApp().open("moderation/queue")
        assertEquals("https://appa.braveniu.top/api/v1/moderation/queue", http.url.toString())
        assertFalse(http.instanceFollowRedirects)
        assertFalse(http.useCaches)
    }

    @Test fun moderationUsesFrpAndFailsOverWithoutReplayingDecisions() {
        val file = Files.createTempDirectory("review-tls").resolve("origin.p12")
        val pass = "local-test".toCharArray()
        val primary = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val backup = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            val tool = Paths.get(System.getProperty("java.home"), "bin", "keytool").toString()
            val gen = ProcessBuilder(tool, "-genkeypair", "-alias", "origin", "-keystore", file.toString(),
                "-storetype", "PKCS12", "-storepass", String(pass), "-dname", "CN=appa", "-keyalg", "EC",
                "-ext", "SAN=IP:127.0.0.1", "-ext", "EKU=serverAuth", "-validity", "1").redirectErrorStream(true).start()
            assertEquals(gen.inputStream.bufferedReader().readText(), 0, gen.waitFor())
            val store = KeyStore.getInstance("PKCS12").apply { Files.newInputStream(file).use { load(it, pass) } }
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, pass) }
            val ssl = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
            val leaf = store.getCertificate("origin") as X509Certificate
            val seen = ConcurrentLinkedQueue<String>()
            fun start(server: HttpsServer, name: String): String {
                server.httpsConfigurator = HttpsConfigurator(ssl)
                server.createContext("/api/v1/moderation/") { req ->
                    req.use {
                        val action = it.requestURI.path.substringAfterLast('/')
                        seen.add("$name ${it.requestMethod} $action")
                        it.requestBody.readBytes()
                        if (action == "decision") return@use // 已收到提交，但中途断开。
                        val status = when {
                            it.requestHeaders.getFirst("X-Youpu-Review-Kinds") != "errand" -> 400
                            it.requestHeaders.getFirst("Authorization") != "Bearer test" -> 401
                            else -> 200
                        }
                        val bytes = (if (action == "stream" && it.requestHeaders.getFirst("Accept") == "text/event-stream")
                            "data: {\"reset\":true}\n\n" else """{"items":[]}""").toByteArray()
                        it.sendResponseHeaders(status, bytes.size.toLong())
                        it.responseBody.write(bytes)
                    }
                }
                server.start()
                return "https://127.0.0.1:${server.address.port}/api/v1/"
            }
            val frp = ApiRoute(start(primary, "frp"), leaf, pinLeaf = true)
            val cf = start(backup, "cf")
            val route = ApiRoute(cf, leaf, preferred = frp)
            runBlocking {
                assertTrue(updates("test", route).first().getBoolean("reset"))
                try {
                    request("queue", "revoked", route = route)
                    fail("401 must reach the revocation handler")
                } catch (e: ResponseError) { assertEquals(401, e.status) }
                try {
                    request("decision", "test", JSONObject(), route)
                    fail("missing response")
                } catch (_: IOException) {}
                primary.stop(0)
                request("results", "test", route = route)
                assertTrue(route.inCooldown())
                assertTrue(updates("test", route).first().getBoolean("reset"))
                request("detail", "test", JSONObject(), route)
            }
            assertEquals(listOf("frp GET stream", "frp GET queue", "frp POST decision",
                "cf GET results", "cf GET stream", "cf POST detail"), seen.toList())
        } finally {
            primary.stop(0)
            backup.stop(0)
            Files.deleteIfExists(file)
            Files.deleteIfExists(file.parent)
        }
    }
}
