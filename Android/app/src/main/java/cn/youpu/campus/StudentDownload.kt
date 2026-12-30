package cn.youpu.campus

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

private const val SERVER = "https://wenxiaodong.braveniu.top/android/"
private const val STUDENT = "cn.youpu.campus.student"
private const val SIGNER = "a496cb315ee5660ac53d3ea0d3436cdf6e777e80f04953fd22ba6ca52baf8883"

internal data class StudentRelease(val version: String, val code: Int, val size: Long, val sha256: String, val notes: String) {
    init {
        require(version.matches(Regex("""[0-9]{1,6}\.[0-9]{1,6}(?:\.[0-9]{1,6})?""")))
        require(code > 0 && size in 1..268435456L && sha256.matches(Regex("[a-f0-9]{64}")))
    }
    val fileName get() = "WenXiaoDong-$version.apk"
    fun shouldNotify(current: Int, dismissed: Int) = code > current && code != dismissed
}

internal fun studentRelease(text: String): StudentRelease {
    val row = JSONObject(text)
    require(row.getString("package") == STUDENT)
    val code = row.getLong("versionCode")
    require(code in 1..Int.MAX_VALUE.toLong())
    return StudentRelease(row.getString("version"),code.toInt(),row.getLong("size"),
        row.getString("sha256"),row.optString("notes","").trim().take(1200))
}

// 固定同站路径，不使用校园登录态，不接受重定向或清单下发的 URL。
private inline fun <T> readPublicFile(name: String, block: (InputStream) -> T): T {
    val connection = URL(SERVER + name).openConnection() as HttpsURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 8000
        connection.readTimeout = 20000
        connection.setRequestProperty("Accept-Encoding","identity")
        check(connection.responseCode == 200)
        return connection.inputStream.use(block)
    } finally { connection.disconnect() }
}

internal suspend fun fetchStudentRelease(): String = withContext(Dispatchers.IO) {
    readPublicFile("latest.json") { input ->
        val bytes = ByteArray(16385)
        var offset = 0
        while (offset < bytes.size) {
            val n = input.read(bytes,offset,bytes.size-offset)
            if (n < 0) break
            offset += n
        }
        require(offset < bytes.size)
        bytes.decodeToString(0,offset)
    }
}

private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

internal fun StudentRelease.copyVerified(input: InputStream, output: OutputStream, progress: (Int) -> Unit) {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    var total = 0L
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        total += n
        require(total <= size)
        digest.update(buffer,0,n)
        output.write(buffer,0,n)
        progress((total*100/size).toInt())
    }
    require(total == size && digest.digest().hex() == sha256)
}

@Suppress("DEPRECATION")
private fun StudentRelease.verifyPackage(context: Context, apk: File) {
    val modern = Build.VERSION.SDK_INT >= 28
    val info = requireNotNull(context.packageManager.getPackageArchiveInfo(apk.path,
        if (modern) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES))
    val versionCode = if (modern) info.longVersionCode else info.versionCode.toLong()
    val signers = if (modern) info.signingInfo?.apkContentsSigners else info.signatures
    val certificate = requireNotNull(signers?.singleOrNull()).toByteArray()
    require(info.packageName == STUDENT && info.versionName == version && versionCode == code.toLong())
    require(MessageDigest.getInstance("SHA-256").digest(certificate).hex() == SIGNER)
}

internal suspend fun StudentRelease.download(context: Context, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
    val job = currentCoroutineContext()
    val directory = File(context.cacheDir,"student-update").apply { mkdirs() }
    val target = File(directory,fileName)
    val temp = File.createTempFile("transfer-",".apk",context.cacheDir)
    try {
        readPublicFile(fileName) { input ->
            temp.outputStream().use { output ->
                copyVerified(input,output) { job.ensureActive(); progress(it) }
            }
        }
        job.ensureActive()
        verifyPackage(context,temp)
        job.ensureActive()
        check(temp.renameTo(target))
        directory.listFiles()?.filter { it != target && it.extension == "apk" }?.forEach { it.delete() }
        FileProvider.getUriForFile(context,context.packageName+".updates",target)
    } finally { temp.delete() }
}
