package cn.youpu.network

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.*

internal const val PUBLIC_ORIGIN = "https://appa.braveniu.top"
private const val FRP_ENDPOINT = "tcp.sealosbja.site:41405"
private const val FRP_TIMEOUT_MS = 1800

// Android 先连 TCP，再用分层 TLS 套接字握手。限制握手等待，不缩短事件流或文件的读超时。
private class FrpSockets(private val tls: SSLSocketFactory) : SSLSocketFactory() {
    override fun createSocket(plain: Socket, host: String, port: Int, close: Boolean): Socket {
        val socket = tls.createSocket(plain, host, port, close) as SSLSocket
        val timeout = socket.soTimeout
        socket.soTimeout = FRP_TIMEOUT_MS
        socket.addHandshakeCompletedListener {
            try {
                if (socket.soTimeout == FRP_TIMEOUT_MS) socket.soTimeout = timeout
            } catch (_: java.net.SocketException) { /* 请求已取消 */ }
        }
        return socket
    }

    override fun getDefaultCipherSuites() = tls.defaultCipherSuites
    override fun getSupportedCipherSuites() = tls.supportedCipherSuites
    override fun createSocket(host: String, port: Int) = tls.createSocket(host, port)
    override fun createSocket(host: InetAddress, port: Int) = tls.createSocket(host, port)
    override fun createSocket(host: String, port: Int, local: InetAddress, bind: Int) = tls.createSocket(host, port, local, bind)
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, bind: Int) = tls.createSocket(host, port, local, bind)
}

// 两个 APK 独立建连，复用线路规则和公开叶证书，不持有账号、配对码或业务令牌。
internal class ApiRoute(private val base: String, authority: X509Certificate?, identity: KeyManager? = null,
                        pinLeaf: Boolean = false, private val preferred: ApiRoute? = null) {
    private val tls: SSLSocketFactory? = authority?.let {
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("server", authority)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        SSLContext.getInstance("TLS").apply {
            init(identity?.let { arrayOf<KeyManager>(it) }, trust.trustManagers, null)
        }.socketFactory.let { if (pinLeaf) FrpSockets(it) else it }
    }

    // FRP 仅透传 TCP。仅此地址允许 appa 内部域名，必须同时匹配 APK 内置的完整公开叶证书。
    private val verifier = if (!pinLeaf) null else {
        val leaf = requireNotNull(authority)
        val gateway = URI(base).host
        HostnameVerifier { host, session ->
            host == gateway && session.peerCertificates.firstOrNull() == leaf &&
                try { leaf.checkValidity(); true } catch (_: java.security.cert.CertificateException) { false }
        }
    }
    @Volatile private var retryAt: Long? = null
    internal fun inCooldown() = retryAt?.let { it - System.nanoTime() > 0L } == true

    // prepare 只配置请求，写正文必须等选定线路。GET 等到有响应头再交出连接，HTTP 错误原样交给业务。
    suspend fun connect(path: String, prepare: suspend HttpsURLConnection.() -> Unit): HttpsURLConnection {
        if (preferred == null) return open(path).apply { prepare() }
        suspend fun attempt(route: ApiRoute): HttpsURLConnection {
            val connection = route.open(path)
            try {
                connection.prepare()
                currentCoroutineContext().ensureActive()
                if (route === preferred) connection.connectTimeout = FRP_TIMEOUT_MS
                connection.connect()
                currentCoroutineContext().ensureActive()
                if (connection.requestMethod == "GET") connection.responseCode
                return connection
            } catch (e: Exception) {
                connection.disconnect()
                throw e
            }
        }
        if (!inCooldown()) {
            try {
                return attempt(preferred).also { selected("FRP") }
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                retryAt = System.nanoTime() + 30_000_000_000L
            }
        }
        return attempt(this).also { selected("Cloudflare") }
    }

    @Volatile private var lastRoute: String? = null
    private fun selected(route: String) {
        if (base == "$PUBLIC_ORIGIN/api/v1/" && lastRoute != route) {
            lastRoute = route
            android.util.Log.i("CampusRoute", route)
        }
    }

    fun open(path: String) = (URL(base + path).openConnection() as HttpsURLConnection).apply {
        tls?.let { sslSocketFactory = it }
        verifier?.let { hostnameVerifier = it }
        instanceFollowRedirects = false
        useCaches = false
        connectTimeout = 5000
        readTimeout = 10000
    }

    companion object {
        fun publicApp(): ApiRoute {
            val leaf = requireNotNull(ApiRoute::class.java.getResourceAsStream("/frp_origin.cer")).use {
                CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
            }
            val primary = ApiRoute("https://$FRP_ENDPOINT/api/v1/", leaf, pinLeaf = true)
            return ApiRoute("$PUBLIC_ORIGIN/api/v1/", null, preferred = primary)
        }
    }
}
