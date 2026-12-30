package cn.youpu.campus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.roundToInt

internal data class LibraryFile(val name: String, val size: Long, val hash: String, val text: String, val pages: Int)

private const val CHUNK = 1024 * 1024
private val fileLock = Mutex()
private fun MessageDigest.hexDigest() = digest().joinToString("") { "%02x".format(it) }

internal fun validLibraryFileName(name: String) = name.isNotBlank() && name != "." && name != ".." &&
    name.codePointCount(0, name.length) <= 255 && name.none { it == '/' || it == '\\' || it == '\u0000' }

internal fun copyLibraryFile(input: InputStream, output: OutputStream, expectedHash: String? = null,
                             size: Long? = null): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        total += count
        if (total > 32L * CHUNK) throw LibraryProblem("单个文件不能超过 32 MiB")
        output.write(buffer, 0, count)
        digest.update(buffer, 0, count)
    }
    if (total == 0L) throw LibraryProblem("不能导入空文件")
    val hash = digest.hexDigest()
    if ((size != null && size != total) || (expectedHash != null && expectedHash != hash))
        throw LibraryProblem("原件校验失败，请重新下载")
    return hash
}

internal class LibraryFiles(context: Context, owner: String) {
    private val app = context.applicationContext
    private val proof = owner.startsWith("growth-")
    private val scope = "library-files-$owner"
    private val directory = File(app.noBackupFilesDir, scope)

    suspend fun importUri(uri: Uri): LibraryFile = withContext(Dispatchers.IO) {
        if (uri.scheme != "content") throw LibraryProblem("请通过文件选择器选择文件")
        val resolver = app.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }?.substringAfterLast('/')?.substringAfterLast('\\')?.trim()?.ifBlank { null } ?: "未命名文件"
        resolver.openInputStream(uri)?.use { store(name, null, null, it) }
            ?: throw LibraryProblem("无法读取文件，请重新选择")
    }

    suspend fun receive(name: String, expectedHash: String, size: Long, input: InputStream): LibraryFile =
        withContext(Dispatchers.IO) { store(name, expectedHash, size, input) }

    // 打开后先解除目录项再写入。进程退出时明文随最后一个描述符关闭而释放。
    private suspend fun <T> temporary(block: suspend (RandomAccessFile) -> T): T {
        val file = File.createTempFile("library", null, app.cacheDir)
        return RandomAccessFile(file, "rw").use {
            check(file.delete())
            block(it)
        }
    }

    private fun RandomAccessFile.output() = ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(fd))
    private fun RandomAccessFile.input(): InputStream {
        seek(0)
        return ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd))
    }

    private suspend fun store(name: String, expectedHash: String?, size: Long?, input: InputStream) =
        temporary { file ->
            if (!validLibraryFileName(name)) throw LibraryProblem("文件名无效，请改名后重试，最多 255 字")
            val hash = file.output().use { copyLibraryFile(input, it, expectedHash, size) }
            fileLock.withLock {
                val target = File(directory, hash)
                if (!target.isDirectory) file.input().use { encrypt(hash, it) }
            }
            val (text, pages) = if (proof) "" to 0 else if (name.endsWith(".pdf", true)) pdfText(file)
                else file.input().use { extractLibraryText(name, it) } to 0
            LibraryFile(name, file.length(), hash, text, pages)
        }

    // 密文文件名被 EncryptedFile 作为 AAD 认证。所有分块落盘后才发布整个目录。
    private suspend fun encrypt(hash: String, input: InputStream) {
        val stage = File(directory, "incoming")
        if (stage.exists()) stage.listFiles()?.forEach { check(it.delete()) }
        check(stage.isDirectory || stage.mkdirs())
        try {
            val buffer = ByteArray(CHUNK)
            var index = 0
            while (true) {
                val count = input.readChunk(buffer)
                if (count == 0) break
                val part = File(stage, "$hash-$index")
                EncryptedFile(app, scope, part).write(if (count == CHUNK) buffer else buffer.copyOf(count))
                index++
            }
            check(stage.renameTo(File(directory, hash)))
        } finally {
            if (stage.exists()) {
                stage.listFiles()?.forEach { it.delete() }
                stage.delete()
            }
        }
    }

    suspend fun removeProof(hash: String) = withContext(Dispatchers.IO) {
        require(proof && hash.matches(Regex("[a-f0-9]{64}")))
        fileLock.withLock {
            val dir = File(directory,hash)
            dir.listFiles()?.forEach { check(it.delete()) }
            check(!dir.exists() || dir.delete())
        }
    }

    suspend fun upload(hash: String, output: OutputStream): Unit = withContext(Dispatchers.IO) {
        require(hash.matches(Regex("[a-f0-9]{64}")))
        val dir = File(directory, hash)
        val digest = MessageDigest.getInstance("SHA-256")
        var index = 0
        while (true) {
            val part = File(dir, "$hash-$index")
            val bytes = EncryptedFile(app, scope, part).read() ?: break
            digest.update(bytes)
            output.write(bytes)
            index++
        }
        if (digest.hexDigest() != hash) throw LibraryProblem("本机原件不完整，请重新导入")
    }

    suspend fun export(hash: String, uri: Uri): Unit = withContext(Dispatchers.IO) {
        if (uri.scheme != "content") throw LibraryProblem("请通过文件选择器选择保存位置")
        app.contentResolver.openOutputStream(uri, "wt")?.use { upload(hash, it) }
            ?: throw LibraryProblem("无法写入，请重新选择保存位置")
    }

    private inline fun <T> pdf(file: RandomAccessFile, block: (PdfRenderer) -> T): T {
        file.seek(0)
        return ParcelFileDescriptor.dup(file.fd).use { PdfRenderer(it).use(block) }
    }

    private suspend fun pdfText(file: RandomAccessFile): Pair<String, Int> {
        var pages = 0
        val text = StringBuilder()
        try {
            pdf(file) { document ->
                pages = document.pageCount
                if (Build.VERSION.SDK_INT >= 35) {
                    for (i in 0 until minOf(500, pages)) {
                        currentCoroutineContext().ensureActive()
                        if (text.length >= LIBRARY_TEXT_LIMIT) break
                        if (i > 0) text.append('\u000c')
                        document.openPage(i).use { page ->
                            for (part in page.textContents) {
                                val remaining = LIBRARY_TEXT_LIMIT - text.length
                                if (remaining <= 0) break
                                text.append(part.text.take(remaining).replace('\u000c', ' '))
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            // 加密或不兼容的 PDF 仍可保存及导出。
        }
        return text.toString() to pages
    }

    suspend fun readPdf(hash: String, block: suspend (suspend (Int) -> Bitmap) -> Unit) = withContext(Dispatchers.IO) {
        temporary { file ->
            file.output().use { upload(hash, it) }
            pdf(file) { document ->
                // 旧版 PdfRenderer 同时只能打开一页。整个阅读期间共用同一个匿名文件。
                val pages = Mutex()
                block { page ->
                    withContext(Dispatchers.IO) { pages.withLock { renderPage(document, page) } }
                }
            }
        }
    }

    private fun renderPage(document: PdfRenderer, page: Int): Bitmap {
        require(page in 1..document.pageCount)
        return document.openPage(page - 1).use { source ->
            val scale = 1800.0 / maxOf(source.width, source.height)
            val width = (source.width * scale).roundToInt().coerceAtLeast(1)
            val height = (source.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.WHITE)
                source.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
    }
}
