package cn.youpu.campus

import android.app.Application
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.SecureRandom

// 数据库锁不跨网络或文件提取。多个页面重建实例共享互斥锁，防止首次创建密钥和游标推进竞争。
private val libraryDbLock = Mutex()
private val librarySyncLock = Mutex()

internal class PersonalLibrary(context: Context, private val owner: String, private val canSync: Boolean) {
    private val app = context.applicationContext as Application
    private val files = LibraryFiles(app, owner)
    private val sessions by lazy { DeviceSession(app) }
    private var keys: ByteArray? = null

    private suspend fun <T> db(write: Boolean = false, block: KnowledgeStore.() -> T): T =
        withContext(Dispatchers.IO) {
            libraryDbLock.withLock {
                val secret = keys ?: EncryptedFile(app, "knowledge-$owner").let { vault ->
                    vault.read() ?: ByteArray(64).also { SecureRandom().nextBytes(it); vault.write(it) }
                }.also { keys = it }
                KnowledgeDb(app, owner).use { helper ->
                    val db = helper.writableDatabase
                    val store = KnowledgeStore(db, secret)
                    if (!write) return@withLock store.block()
                    db.beginTransaction()
                    try {
                        store.block().also { db.setTransactionSuccessful() }
                    } finally { db.endTransaction() }
                }
            }
        }

    suspend fun get(id: String) = db { get(id) }
    suspend fun status() = db { status() }
    suspend fun search(query: String, filter: String, limit: Int) = db { search(query, filter, limit) }
    suspend fun save(item: KnowledgeItem) = db(true) { save(item.checked()) }
    suspend fun keepCopy(item: KnowledgeItem) = db(true) { keepCopy(item.checked()) }
    suspend fun text(item: KnowledgeItem) = db { text(item.sha256) }
    suspend fun readPdf(item: KnowledgeItem, block: suspend (suspend (Int) -> android.graphics.Bitmap) -> Unit) =
        files.readPdf(item.sha256, block)
    suspend fun export(item: KnowledgeItem, uri: Uri) = files.export(item.sha256, uri)

    suspend fun importFile(uri: Uri) {
        val file = files.importUri(uri)
        db(true) { importFile(file) }
    }

    suspend fun configure(enabled: Boolean, originals: Boolean) {
        if (enabled && !canSync) throw LibraryProblem("请先登录再开启同步")
        db(true) { configure(enabled, originals) }
    }

    private suspend fun requireEnabled(): Long = db {
        if (!canSync || !status().enabled) throw LibraryProblem("请先开启目录同步")
        epoch()
    }

    // 刷新登录后再次发送请求时也要复核，防止关闭同步后重试旧请求。
    private suspend fun checkRun(run: Long) {
        currentCoroutineContext().ensureActive()
        if (db { epoch() } != run) throw LibraryProblem("同步设置已变更，已停止本轮同步")
    }

    suspend fun pair(): String = withContext(Dispatchers.IO) {
        val run = requireEnabled()
        sessions.libraryRequest(owner, "pair", "POST", null) { checkRun(run) }.getString("code")
    }

    suspend fun revoke() = withContext(Dispatchers.IO) {
        if (!canSync) throw LibraryProblem("请先登录")
        sessions.request(owner, "library/revoke", "POST")
        Unit
    }

    suspend fun download(item: KnowledgeItem) = withContext(Dispatchers.IO) {
        val run = requireEnabled()
        val file = sessions.libraryFile(owner, "${item.id}/file") { connection ->
            checkRun(run)
            if (connection.responseCode != 200) throw ApiError(connection.responseCode)
            connection.inputStream.use { files.receive(item.fileName, item.sha256, item.size, it) }
        }
        db(true) {
            if (epoch() == run && get(item.id)?.deleted == false) attach(file)
            else throw LibraryProblem("资料或同步设置已变化，请刷新")
        }
    }

    private suspend fun upload(item: KnowledgeItem, run: Long) =
        sessions.libraryFile(owner, "${item.id}/file?base=${item.revision}") { connection ->
            checkRun(run)
            connection.requestMethod = "PUT"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/octet-stream")
            connection.setFixedLengthStreamingMode(item.size)
            connection.outputStream.use { files.upload(item.sha256, it) }
            if (connection.responseCode != 200) throw ApiError(connection.responseCode)
            connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        }

    private suspend fun pull(run: Long) {
        do {
            val after = db { if (epoch() == run) cursor() else null } ?: return
            val page = sessions.libraryRequest(owner, "changes?after=$after", "GET", null) { checkRun(run) }
            val items = page.getJSONArray("items")
            db(true) {
                if (epoch() != run) return@db
                for (i in 0 until items.length()) merge(knowledgeItem(items.getJSONObject(i)))
                advance(page)
            }
        } while (page.getBoolean("more"))
    }

    suspend fun sync() = withContext(Dispatchers.IO) {
        librarySyncLock.withLock {
            val run = requireEnabled()
            pull(run)
            var sent = false
            var problem: ApiError? = null
            for (file in listOf(false, true)) {
                val state = db { status() }
                if (file && !state.originals) break
                var remaining = state.limitBytes - state.usedBytes
                var after = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val item = db {
                        if (epoch() == run) pending(file, after) else null
                    } ?: break
                    after = item.stamp
                    val cost = if (file && !db { uploaded(item.sha256) }) item.size else 0L
                    val reply = try {
                        if (cost > remaining) throw ApiError(507)
                        if (file) upload(item, run) else sessions.libraryRequest(owner, "items/${item.id}", "PUT", item.change()) {
                            checkRun(run)
                        }
                    } catch (e: ApiError) {
                        if (e.status !in setOf(400, 409, 413, 422, 507)) throw e
                        problem = e
                        continue
                    }
                    db(true) { merge(knowledgeItem(reply), item) }
                    remaining -= cost
                    sent = true
                }
            }
            if (sent || problem != null) pull(run)
            problem?.let { throw it }
            db(true) { if (epoch() == run) synced() }
        }
    }
}
