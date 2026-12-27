package cn.youpu.campus

import android.app.Application
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.InputStream
import java.net.Socket
import java.net.URI
import java.net.URL
import java.security.*
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.*

internal fun campusBase(endpoint: String, student: Boolean = false): String {
    val uri = URI.create("https://$endpoint")
    require(uri.host != null && uri.port in 1..65535 && "${uri.host}:${uri.port}" == endpoint)
    return "https://$endpoint" + if (student) "/student/api/v1/" else "/api/v1/"
}

// 保留 AndroidKeyStore 私钥句柄。只把电脑签发的公钥证书交给 TLS。
internal class DeviceIdentity(private val key: PrivateKey, private val cert: X509Certificate, expected: PublicKey) :
    X509ExtendedKeyManager() {
    init {
        require(cert.publicKey.encoded.contentEquals(expected.encoded) && cert.basicConstraints < 0)
        require(cert.extendedKeyUsage?.contains("1.3.6.1.5.5.7.3.2") == true)
        cert.checkValidity()
    }
    override fun getPrivateKey(alias: String) = key.takeIf { alias == "device" }
    override fun getCertificateChain(alias: String) = arrayOf(cert).takeIf { alias == "device" }
    override fun getClientAliases(type: String, issuers: Array<out Principal>?) =
        arrayOf("device").takeIf { type == "EC" }
    override fun chooseClientAlias(types: Array<out String>, issuers: Array<out Principal>?, socket: Socket?) =
        "device".takeIf { "EC" in types }
    override fun chooseEngineClientAlias(types: Array<out String>, issuers: Array<out Principal>?, engine: SSLEngine?) =
        chooseClientAlias(types, issuers, null)
    override fun getServerAliases(type: String, issuers: Array<out Principal>?) = null
    override fun chooseServerAlias(type: String, issuers: Array<out Principal>?, socket: Socket?) = null
}

// 统一包只在全新安装或原本就使用学生入口时走公开通道。旧配对残缺也须先修复。
internal fun useStudentGateway(hasKey: Boolean, studentInstall: Boolean, hasPairFiles: Boolean) =
    !hasPairFiles && (studentInstall || !hasKey)

internal class CampusTransport(endpoint: String, authority: X509Certificate, identity: DeviceIdentity?,
                               student: Boolean = false, allowStudentRegistration: Boolean = false) {
    val cacheScope = readOwner("endpoint", endpoint)
    private val base = campusBase(endpoint, student)
    // 注册仅在学生路由开放。沿用同一服务与 CA，单独建立无设备证书的连接。
    private val registration = if (allowStudentRegistration) lazy {
        CampusTransport(endpoint,authority,null,student=true)
    } else null
    private val tls: SSLSocketFactory
    init {
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("server", authority)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        tls = SSLContext.getInstance("TLS").apply {
            init(identity?.let { arrayOf<KeyManager>(it) }, trust.trustManagers, null)
        }.socketFactory
    }

    fun open(path: String): HttpsURLConnection = if (path == "auth/register" && registration != null)
        registration.value.open(path)
    else (URL(base + path).openConnection() as HttpsURLConnection).apply {
        sslSocketFactory = tls
        instanceFollowRedirects = false
        useCaches = false
        connectTimeout = 5000
        readTimeout = 10000
    }

    companion object {
        private const val ALIAS = "campus-device-tls"
        private var current: CampusTransport? = null

        @Synchronized
        fun load(app: Application): CampusTransport =
            current ?: create(app).also { current = it }

        private fun InputStream.certificate() = use {
            CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
        }

        private fun studentTransport(app: Application): CampusTransport {
            val endpoint = app.assets.open("endpoint.txt").bufferedReader().use { it.readText().trim() }
            return CampusTransport(endpoint, app.assets.open("ca.pem").certificate(), null, student = true)
        }

        private fun create(app: Application): CampusTransport {
            if (!BuildConfig.PAIRED_API) {
                if (BuildConfig.STUDENT_API) return studentTransport(app)
                val host = app.assets.open("host.txt").bufferedReader().use { it.readText().trim() }
                return CampusTransport("$host:${BuildConfig.API_PORT}", app.assets.open("server.pem").certificate(), null)
            }
            val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val dir = app.noBackupFilesDir
            val hasKey = keys.containsAlias(ALIAS)
            val studentInstall = dir.resolve("student-install")
            val student = BuildConfig.STUDENT_API && useStudentGateway(hasKey,studentInstall.exists(),
                listOf("client.pem","endpoint.txt","ca.pem").any { dir.resolve(it).exists() })
            if (student && !studentInstall.exists()) studentInstall.createNewFile()
            if (!student && studentInstall.exists()) check(studentInstall.delete())
            if (!hasKey) {
                val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    // Conscrypt 已计算握手摘要，使用 NONEwithECDSA 请求密钥签名。
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
                    .build()
                KeyPairGenerator.getInstance("EC", "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair()
            }
            val publicKey = keys.getCertificate(ALIAS).publicKey
            val exported = dir.resolve("device.der")
            if (!exported.exists() || !exported.readBytes().contentEquals(publicKey.encoded)) {
                exported.writeBytes(publicKey.encoded)
            }
            if (student) return studentTransport(app)
            val client = dir.resolve("client.pem").inputStream().certificate()
            val identity = DeviceIdentity(keys.getKey(ALIAS, null) as PrivateKey, client, publicKey)
            return CampusTransport(dir.resolve("endpoint.txt").readText().trim(),
                dir.resolve("ca.pem").inputStream().certificate(), identity,
                allowStudentRegistration=BuildConfig.STUDENT_API)
        }
    }
}
