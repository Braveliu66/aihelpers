package cn.youpu.campus

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// 不使用 data class，避免生成包含凭据的 toString。
class SchoolLogin(val student: String, val password: String, val deviceKey: String =
    ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) })

class SchoolVault(context: Context, scope: String = "hitwh") {
    private val data = EncryptedFile(context, scope)
    suspend fun save(login: SchoolLogin) = data.save(JSONObject().put("student", login.student)
        .put("password", login.password).put("key", login.deviceKey))
    suspend fun load(): SchoolLogin? = data.load()?.let {
        SchoolLogin(it.getString("student"), it.getString("password"), it.getString("key"))
    }
    suspend fun forget() = data.forget()
}

internal class EncryptedFile(context: Context, scope: String, private val cacheEntry: File? = null) {
    private val file = AtomicFile(cacheEntry ?: File(context.noBackupFilesDir, "$scope.login"))
    private val alias = "youpu.$scope.v1"
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key() = store().getKey(alias, null) as? SecretKey

    suspend fun save(data: JSONObject) = withContext(Dispatchers.IO) {
        write(data.toString().toByteArray())
    }

    suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        val secret = key() ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret)
        check(cipher.iv.size == 12)
        cacheEntry?.let { cipher.updateAAD(it.name.toByteArray()) }
        val encrypted = cipher.doFinal(bytes)
        val out = file.startWrite()
        try {
            out.write(cipher.iv)
            out.write(encrypted)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    suspend fun load(): JSONObject? = withContext(Dispatchers.IO) {
        read()?.let { JSONObject(it.decodeToString()) }
    }

    suspend fun read(): ByteArray? = withContext(Dispatchers.IO) {
        if (!file.baseFile.exists()) return@withContext null
        val bytes = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, requireNotNull(key()), GCMParameterSpec(128, bytes, 0, 12))
        cacheEntry?.let { cipher.updateAAD(it.name.toByteArray()) }
        cipher.doFinal(bytes,12,bytes.size-12)
    }

    suspend fun forget() = withContext(Dispatchers.IO) {
        file.delete()
        store().deleteEntry(alias)
    }
}
