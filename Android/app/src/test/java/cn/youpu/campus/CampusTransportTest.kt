package cn.youpu.campus

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsParameters
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Paths
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.*

class CampusTransportTest {
    @Test fun publicInstallKeepsCloudflareAndNoDevicePairing() {
        if (!BuildConfig.STUDENT_API) return
        assertFalse(BuildConfig.PAIRED_API)
        val app = CampusTransport.publicApp()
        for (path in listOf("auth/register", "auth/login", "me", "health")) {
            val connection = app.open(path)
            assertEquals("https://appa.braveniu.top/api/v1/$path", connection.url.toString())
            assertFalse(connection.instanceFollowRedirects)
            assertFalse(connection.useCaches)
            assertSame(HttpsURLConnection.getDefaultSSLSocketFactory(), connection.sslSocketFactory)
        }
    }

    @Test fun unifiedInstallNeverFallsBackFromAnExistingPairing() {
        assertTrue(useStudentGateway(hasKey=false,studentInstall=false,hasPairFiles=false))
        assertTrue(useStudentGateway(hasKey=true,studentInstall=true,hasPairFiles=false))
        assertFalse(useStudentGateway(hasKey=true,studentInstall=false,hasPairFiles=false))
        for (key in listOf(true,false)) for (fresh in listOf(true,false))
            assertFalse(useStudentGateway(key,fresh,hasPairFiles=true))
    }

    @Test fun studentPackageHasItsOwnPathAndGuestEntry() {
        assertEquals("https://test.example:443/student/api/v1/", campusBase("test.example:443", true))
        assertTrue(startAsGuest(student = true, hasAccount = false))
        assertFalse(startAsGuest(student = true, hasAccount = false, restoring = true))
        assertFalse(startAsGuest(student = true, hasAccount = true))
        assertFalse(startAsGuest(student = false, hasAccount = false))
    }

    @Test fun endpointMustBeAnAuthority() {
        assertEquals("https://test.example:443/api/v1/", campusBase("test.example:443"))
        for (bad in listOf("", "host", "host:0", "host:65536", "http://host:80", "x@host:123", "host:123/path",
            "host:123?q", "host:123#frag", "host:123\nother:123")) {
            assertThrows(IllegalArgumentException::class.java) { campusBase(bad) }
        }
    }

    @Test fun frpPrefersPinnedOriginAndFallsBackBeforeWriting() = withServer { endpoint, ca, identity, cert, server ->
        val primary = CampusTransport(endpoint, ca, identity, pinLeaf = true)
        val bad = CampusTransport(endpoint, cert, identity, pinLeaf = true)
        val route = CampusTransport(endpoint, cert, identity, preferred = primary)
        val backup = CampusTransport(endpoint, ca, identity, preferred = bad)
        val writes = java.util.concurrent.atomic.AtomicInteger()
        server.createContext("/api/v1/me") { request ->
            request.use {
                val bytes = """{"ok":true}""".toByteArray()
                it.sendResponseHeaders(if ("Authorization" in it.requestHeaders) 200 else 401, bytes.size.toLong())
                it.responseBody.write(bytes)
            }
        }
        server.createContext("/api/v1/submit") { request ->
            request.use {
                writes.incrementAndGet()
                it.requestBody.readBytes()
                if (it.requestURI.query != "drop") it.sendResponseHeaders(204, -1)
            }
        }
        runBlocking {
            val api = CampusApi(lazyOf(route))
            assertTrue(api.authenticated("me", "GET", null, "sample").getBoolean("ok"))
            assertEquals(401, route.connect("me") {}.let { try { it.responseCode } finally { it.disconnect() } })
            // 证书不匹配时，先由备用入口完成握手，再写入且只写一次。
            val alternate = CampusApi(lazyOf(backup))
            alternate.authenticated("submit", "POST", org.json.JSONObject(), "sample")
            assertEquals(1, writes.get())
            assertTrue(backup.inCooldown())
            assertFalse(route.inCooldown())
            val lostReply = CampusApi(lazyOf(CampusTransport(endpoint, ca, identity, preferred = primary)))
            try {
                lostReply.authenticated("submit?drop", "POST", org.json.JSONObject(), "sample")
                fail("missing response")
            } catch (_: IOException) { }
            assertEquals(2, writes.get())
            var checks = 0
            val revoked = CampusApi(lazyOf(CampusTransport(endpoint, ca, identity, preferred = bad)))
            try {
                revoked.authenticated("submit", "PUT", org.json.JSONObject(), "sample") {
                    if (++checks > 1) throw ApiError(403)
                }
                fail("revoked access")
            } catch (e: ApiError) { assertEquals(403, e.status) }
            assertEquals(2, writes.get())
            // TCP 端口开放但不返回 TLS。事件流的长读超时不能阻塞换线。
            java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { blackhole ->
                val stalled = CampusTransport("127.0.0.1:${blackhole.localPort}", ca, null, pinLeaf = true)
                val failover = CampusTransport(endpoint, ca, identity, preferred = stalled)
                val elapsed = kotlin.system.measureTimeMillis {
                    val connection = failover.connect("me") { readTimeout = 6000 }
                    try {
                        assertEquals(401, connection.responseCode)
                        assertEquals(6000, connection.readTimeout)
                    } finally { connection.disconnect() }
                }
                assertTrue("stalled handshake took $elapsed ms", elapsed < 5000)
            }
        }
    }

    private fun withServer(test: (String, X509Certificate, DeviceIdentity, X509Certificate, HttpsServer) -> Unit) {
        val folder = Files.createTempDirectory("youpu-mtls")
        val pass = "local-test".toCharArray()
        fun keys(name: String, usage: String): KeyStore {
            val file = folder.resolve("$name.p12")
            val keytool = Paths.get(System.getProperty("java.home"), "bin", "keytool").toString()
            val process = ProcessBuilder(keytool, "-genkeypair", "-alias", name, "-keystore", file.toString(),
                "-storetype", "PKCS12", "-storepass", String(pass), "-dname", "CN=$name", "-keyalg", "EC",
                "-ext", "SAN=IP:127.0.0.1", "-ext", "EKU=$usage", "-validity", "1").redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(output, 0, process.waitFor())
            return KeyStore.getInstance("PKCS12").apply { Files.newInputStream(file).use { load(it, pass) } }
        }
        val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            val host = keys("server", "serverAuth")
            val phone = keys("phone", "clientAuth")
            val manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(host, pass) }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(phone) }
            val ssl = SSLContext.getInstance("TLS").apply { init(manager.keyManagers, trust.trustManagers, null) }
            server.httpsConfigurator = object : HttpsConfigurator(ssl) {
                override fun configure(params: HttpsParameters) {
                    params.setSSLParameters(ssl.defaultSSLParameters.apply { needClientAuth = true })
                }
            }
            server.start()
            val endpoint = "127.0.0.1:${server.address.port}"
            val cert = phone.getCertificate("phone") as X509Certificate
            val key = phone.getKey("phone", pass) as PrivateKey
            val identity = DeviceIdentity(key, cert, cert.publicKey)
            val ca = host.getCertificate("server") as X509Certificate
            test(endpoint, ca, identity, cert, server)
        } finally {
            server.stop(0)
            for (file in listOf("server.p12", "phone.p12")) Files.deleteIfExists(folder.resolve(file))
            Files.deleteIfExists(folder)
        }
    }

    @Test fun onlyPairedClientCanReadApiAndEvents() = withServer { endpoint, ca, identity, cert, server ->
            val key = identity.getPrivateKey("device")!!
            val delayMs = java.util.concurrent.atomic.AtomicInteger()
            val hits = java.util.concurrent.atomic.AtomicInteger()
            val ports = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
            val protocols = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            server.createContext("/api/v1/") { request ->
                if (request.requestURI.path.endsWith("/probe")) {
                    ports.add(request.remoteAddress.port)
                    protocols.add(request.protocol + "/" + (request as com.sun.net.httpserver.HttpsExchange).sslSession.protocol)
                }
                request.use {
                    val bytes = if (it.requestURI.path.endsWith("/campus/articles")) {
                        hits.incrementAndGet()
                        Thread.sleep(delayMs.get().toLong())
                        val cards = (1..20).joinToString(",") { id ->
                            """{"id":$id,"title":"校招信息","summary":"${"摘".repeat(100)}"}"""
                        }
                        """{"items":[$cards],"sources":{"items":[]},"nextCursor":null}""".toByteArray()
                    } else """{"ok":true}""".toByteArray()
                    it.sendResponseHeaders(if (it.requestHeaders.getFirst("Authorization") == "Bearer sample") 200 else 401, bytes.size.toLong())
                    it.responseBody.write(bytes)
                }
            }
            val unified = CampusTransport(endpoint, ca, identity, allowStudentRegistration=true)
            val registration = unified.open("auth/register")
            assertEquals("/student/api/v1/auth/register", registration.url.path)
            // 此测试服务强制客户端证书，公开注册不应携带个人设备身份。
            assertThrows(IOException::class.java) { registration.responseCode }
            assertEquals("/api/v1/auth/login", unified.open("auth/login").url.path)
            assertEquals(401, unified.open("me").responseCode)
            assertTrue(runBlocking { CampusApi(lazyOf(unified)).authenticated("me", "GET", null, "sample").getBoolean("ok") })
            val api = CampusApi(lazyOf(CampusTransport(endpoint, ca, identity)))
            assertTrue(runBlocking { api.authenticated("me", "GET", null, "sample").getBoolean("ok") })
            runBlocking {
                repeat(10) { assertTrue(api.authenticated("probe", "GET", null, "sample").getBoolean("ok")) }
            }
            println("Local HTTPS reads=10 connections="+ports.size+" protocols="+protocols)
            assertTrue(ports.size < 10)
            // Optional latency matrix for the same synthetic page on a warmed local connection.
            if (System.getenv("YOUPU_DELAY_PROBE") == "1") runBlocking {
                for (delay in listOf(50,300,800)) {
                    delayMs.set(delay)
                    val before = hits.get()
                    val samples = List(30) {
                        val start = System.nanoTime()
                        val page = api.content("campus/articles?site=employment","sample",null) {}
                        assertEquals(20, org.json.JSONObject(page).getJSONArray("items").length())
                        (System.nanoTime() - start) / 1_000_000
                    }.sorted()
                    assertEquals(30, hits.get() - before)
                    println("Local feed delay_ms=$delay n=30 p50_ms=${samples[14]} p95_ms=${samples[28]}")
                }
            }
            val events = runBlocking { api.liveEvents("sample") }
            try {
                assertFalse(events.instanceFollowRedirects)
                assertEquals("/api/v1/live", events.url.file)
                assertEquals("text/event-stream", events.getRequestProperty("Accept"))
                assertTrue(events.readTimeout > 90_000)
                assertEquals(200, events.responseCode)
            } finally { events.disconnect() }
            assertThrows(IOException::class.java) { CampusTransport(endpoint, ca, null).open("me").responseCode }
            assertThrows(IOException::class.java) { CampusTransport(endpoint, cert, identity).open("me").responseCode }
            assertThrows(IllegalArgumentException::class.java) { DeviceIdentity(key, cert, ca.publicKey) }
    }
}
