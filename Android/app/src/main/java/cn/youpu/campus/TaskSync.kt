package cn.youpu.campus

import android.app.Application
import android.util.Base64
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

private fun JSONObject.table(name: String): JSONObject =
    optJSONObject(name) ?: JSONObject().also { put(name, it) }

// Keep the previous documents for three-way merges, but not their server revision.
// Revisions start at 1, so zero also marks items not seen yet in the paged snapshot.
internal fun beginTaskRecheck(state: JSONObject) {
    state.put("after", 0L).put("rechecking", true)
    state.remove("uploaded")
    val base = state.table("base")
    base.keys().forEach {
        val entry = base.getJSONObject(it)
        if (entry.getLong("rev") > 0) entry.put("priorRev", entry.getLong("rev"))
        entry.put("rev", 0L)
    }
}

// Confirmed versions, conflicts and cursor are persisted with the document changes.
// Edits made during a network request are read again inside the DB worker.
internal fun mergeTaskPage(state: JSONObject, local: List<JSONObject>, page: List<JSONObject>,
                           more: Boolean = false, reset: Boolean = false): List<JSONObject> {
    if (reset) beginTaskRecheck(state)
    val base = state.table("base")
    val conflicts = state.table("conflicts")
    val current = local.associateBy { it.getString("id") }
    val changes = mutableListOf<JSONObject>()
    for (entry in page) {
        val remote = entry.getJSONObject("doc")
        val id = remote.getString("id")
        val before = base.optJSONObject(id)
        if (entry.getLong("rev") <= (before?.getLong("rev") ?: 0L)) continue
        val here = current[id]
        val merged = when {
            here == null || taskSame(here, remote) -> remote
            conflicts.has(id) -> null
            here.optBoolean("purged") && before?.optJSONObject("doc")?.optBoolean("purged") == true -> null
            // A restored backup can carry an older value for an already confirmed item.
            (before?.optLong("priorRev") ?: 0L) > entry.getLong("rev") && taskSame(here, before?.optJSONObject("doc")) -> null
            taskSame(here, before?.optJSONObject("doc")) -> remote
            else -> taskCombine(before?.optJSONObject("doc"), here, remote)
        }
        base.put(id, entry)
        if (merged == null) conflicts.put(id, remote) else {
            conflicts.remove(id)
            if (!taskSame(here, merged)) changes += merged
        }
    }
    if (!more && state.optBoolean("rechecking")) {
        // A missing ID is eligible for upload only after all pages, including tombstones.
        base.keys().asSequence().filter { base.getJSONObject(it).getLong("rev") == 0L }
            .toList().forEach { base.remove(it) }
        state.remove("rechecking")
    }
    val candidate = current.toMutableMap()
    changes.forEach { candidate[it.getString("id")] = it }
    if (!taskCycle(candidate.values.toList())) return changes

    // Independently legal graph edits can form a cycle when brought together.
    // Keep the cloud version for review rather than wedging the entire page.
    val accepted = current.toMutableMap()
    return changes.mapNotNull { doc ->
        val id = doc.getString("id")
        accepted[id] = doc
        if (!taskCycle(accepted.values.toList())) doc else {
            conflicts.put(id, base.getJSONObject(id).getJSONObject("doc"))
            val prior = current[id]
            val safe = prior ?: JSONObject(doc.toString()).apply { remove("parents"); remove("folder") }
            accepted[id] = safe
            safe.takeIf { prior == null }
        }
    }
}

internal fun taskQueue(state: JSONObject, docs: List<JSONObject>): List<JSONObject> {
    val base = state.table("base")
    val conflicts = state.table("conflicts")
    return docs.filter { doc ->
        val id = doc.getString("id")
        val previous = base.optJSONObject(id)?.getJSONObject("doc")
        !conflicts.has(id) && !(doc.optBoolean("purged") && previous == null) && !taskSame(doc, previous)
    }
}

private const val chunkBytes = 512 * 1024
private fun taskHash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it) }

internal data class TaskConflict(val id: String, val local: JSONObject, val remote: JSONObject)
internal data class TaskSyncStatus(
    val enabled: Boolean = false,
    val files: Boolean = false,
    val pending: Int = 0,
    val last: Long = 0,
    val conflicts: List<TaskConflict> = emptyList(),
    val revoking: Boolean = false
)

private fun syncProblem(e: Exception) = if (e is JournalConflict) "合并会产生循环，请先调整先后关系。" else when ((e as? ApiError)?.status) {
    401 -> "账号登录已失效，请重新登录。"
    403 -> "未获同步授权，请关闭后重新开启。"
    404, 503 -> "当前服务暂未提供待办同步。"
    409 -> "另一台设备也有修改，正在重新核对。"
    413 -> "待办内容过大，请拆分后重试。"
    422 -> "待办关系存在循环，请解除循环后重试。"
    507 -> "云端待办附件已满，请清理空间后重试。"
    else -> "同步未完成，本机修改已保留。请检查网络与存储空间后重试。"
}

internal class TaskSync(private val app: Application, private val journal: JournalSession) {
    private val gate = Mutex()
    private val transfers = Mutex()
    private val client by lazy { DeviceSession(app) }
    private val triggers = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var stopped = false
    @Volatile private var stopFiles = false
    var status by mutableStateOf(TaskSyncStatus())
        private set
    var problem by mutableStateOf("")
        private set
    var fileProblem by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var preview by mutableStateOf("")
        private set
    val available get() = journal.canExport && journal.owner != previewOwner

    fun refresh() { triggers.trySend(Unit) }

    private suspend fun request(state: JSONObject, path: String, body: JSONObject = JSONObject()): JSONObject {
        currentCoroutineContext().ensureActive()
        if (!available) throw ApiError(401)
        if (!path.startsWith("sync/") && (stopped || !state.optBoolean("enabled"))) throw ApiError(403)
        if (path == "attachments" && (stopFiles || !state.optBoolean("files"))) throw ApiError(403)
        val result = client.request(journal.owner, "tasks/"+path, "POST", body.put("device",state.getString("device")))
        if (!available) throw ApiError(401)
        return result
    }

    private suspend fun updateStatus(state: JSONObject) {
        if (!state.optBoolean("enabled")) {
            status = TaskSyncStatus(revoking = state.optBoolean("settingsPending"))
            return
        }
        status = journal.read {
            val docs = syncDocs()
            val local = docs.associateBy { it.getString("id") }
            val conflicts = state.table("conflicts")
            TaskSyncStatus(state.optBoolean("enabled"),state.optBoolean("files"),
                taskQueue(state, docs).size,state.optLong("last"),
                conflicts.keys().asSequence().mapNotNull { id ->
                    local[id]?.let { TaskConflict(id, it, conflicts.getJSONObject(id)) }
                }.toList(), state.optBoolean("settingsPending"))
        }
    }

    private suspend fun run(action: suspend (JSONObject) -> Unit) = gate.withLock {
        if (!available) return@withLock
        busy = true
        try {
            val state = journal.read { taskSyncState() }
            if (!state.has("device")) state.put("device", UUID.randomUUID().toString())
            problem = ""
            try { action(state) } finally { updateStatus(state) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { problem = syncProblem(e) }
        finally { busy = false }
    }

    suspend fun showPreview() = run { state ->
        journal.read { saveTaskSyncState(state) }
        val cloud = request(state, "sync/preview")
        val docs = journal.read { taskDocs() }.filter { it.optString("kind") != "folder" }
        val files = docs.flatMap { it.rows("attachments") }.distinctBy { it.getString("hash") }
        preview = "本机 ${docs.size} 项，附件 ${files.size} 份（${libraryBytes(files.sumOf { it.getLong("size") })}）\n" +
            "云端 ${cloud.getInt("tasks")} 项，附件 ${cloud.getInt("attachments")} 份（已用 ${libraryBytes(cloud.getLong("used"))}）\n\n" +
            "合并已有和今后的待办、描述、文件夹、先后关系、完成与删除记录、附件信息。按编号匹配，同名事项保留。服务器加密存储，处理时可读取。原件另行授权。"
    }
    fun dismissPreview() { preview = "" }

    private suspend fun settings(state: JSONObject) {
        request(state, "sync/settings", JSONObject().put("enabled",state.optBoolean("enabled"))
            .put("files",state.optBoolean("files")))
        state.remove("settingsPending")
        journal.read { saveTaskSyncState(state) }
    }

    suspend fun configure(enabled: Boolean, files: Boolean) {
        stopped = !enabled
        stopFiles = !files
        fileProblem = ""
        dismissPreview()
        run { state ->
            if (enabled && !state.optBoolean("enabled")) beginTaskRecheck(state)
            state.put("enabled",enabled).put("files",enabled && files).put("settingsPending",true)
            journal.read { saveTaskSyncState(state) }
            settings(state)
            if (enabled) refresh()
        }
    }

    suspend fun resolve(conflict: TaskConflict, useCloud: Boolean) = run { state ->
        val remote = state.table("conflicts").optJSONObject(conflict.id) ?: return@run
        if (!taskSame(remote, conflict.remote)) throw ApiError(409)
        journal.read {
            val here = syncDocs().find { it.getString("id") == conflict.id }
            if (!taskSame(here,conflict.local)) throw ApiError(409)
            val docs = when {
                useCloud -> listOf(remote)
                remote.optBoolean("purged") -> listOf(remote,JSONObject(conflict.local.toString()).put("id",UUID.randomUUID().toString()))
                else -> emptyList()
            }
            state.table("conflicts").remove(conflict.id)
            if (useCloud && conflict.local.optBoolean("purged")) restoreTaskConflict(remote,state)
            else applyTaskSync(docs,state)
        }
        journal.syncedTasks()
        refresh()
    }

    private suspend fun pull(state: JSONObject) {
        do {
            val page = request(state,"changes",JSONObject().put("after",state.optLong("after")))
            val entries = page.rows("items")
            if (entries.isNotEmpty() || state.optLong("after") != page.getLong("next") || state.optBoolean("rechecking")) {
                val changed = journal.read {
                    val docs = mergeTaskPage(state, syncDocs(), entries, page.getBoolean("more"), page.optBoolean("reset"))
                    state.put("after",page.getLong("next"))
                    applyTaskSync(docs,state)
                    docs.isNotEmpty()
                }
                if (changed) journal.syncedTasks()
            }
        } while (page.optBoolean("more"))
    }

    private suspend fun push(state: JSONObject) {
        val pending = journal.read { taskQueue(state,syncDocs()) }
        suspend fun submit(doc: JSONObject) {
            val id = doc.getString("id")
            val base = state.table("base")
            val rev = base.optJSONObject(id)?.getLong("rev") ?: 0L
            // A lost acknowledgement is recovered by pulling first, or by replaying the same operation.
            val op = UUID.nameUUIDFromBytes("${state.getString("device")}:$rev:$doc".toByteArray())
            val reply = request(state,"mutations",JSONObject().put("base",rev).put("doc",doc).put("operation",op.toString()))
            base.put(id,JSONObject().put("doc",doc).put("rev",reply.getLong("rev")))
            journal.read { saveTaskSyncState(state) }
        }
        for (doc in pending.sortedBy { (it.optJSONArray("parents")?.length() ?: 0) + if (it.has("folder")) 1 else 0 }) {
            val before = state.table("base").optJSONObject(doc.getString("id"))?.getJSONObject("doc")
            try {
                // The phone may have deleted and emptied the bin before reconnecting.
                if (doc.optBoolean("purged") && before != null && before.optLong("removed") == 0L) {
                    submit(JSONObject(before.toString()).put("removed",System.currentTimeMillis()))
                }
                submit(doc)
            } catch (e: ApiError) {
                if (e.status !in setOf(409,413,422)) throw e
                problem = syncProblem(e)
            }
        }
    }

    private suspend fun upload(state: JSONObject,hash: String,bytes: ByteArray) {
        require(bytes.size <= 32 * 1024 * 1024 && taskHash(bytes) == hash)
        var offset = 0
        do {
            val length = minOf(chunkBytes,bytes.size - offset)
            val body = JSONObject().put("hash",hash).put("part",offset / chunkBytes)
                .put("last",offset + length == bytes.size)
                .put("data", Base64.encodeToString(bytes,offset,length,Base64.NO_WRAP))
            if (request(state,"attachments",body).getBoolean("ready")) return
            offset += length
        } while (offset < bytes.size)
        throw ApiError(409)
    }

    private suspend fun uploadFiles() {
        val state = journal.read { taskSyncState() }
        if (!state.optBoolean("enabled") || !state.optBoolean("files") || state.optBoolean("settingsPending")) return
        val pending = journal.read { pendingTaskUploads(state,taskDocs()) }
        var failed = ""
        for ((hash, rev) in pending) {
            if (stopped || stopFiles) return
            try {
                transfers.withLock {
                    val data = journal.read { loadAttachment(hash) } ?: return@withLock
                    withContext(Dispatchers.IO) { upload(state,hash,data) }
                    // Never write the stale snapshot used to schedule a long transfer.
                    gate.withLock {
                        journal.read {
                            val latest = taskSyncState()
                            latest.table("uploaded").put(hash,rev)
                            saveTaskSyncState(latest)
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failed = "待办已保存，附件待重试。"+syncProblem(e) }
        }
        if (!stopFiles) fileProblem = failed
    }

    suspend fun file(file: JSONObject): ByteArray = withContext(Dispatchers.IO) {
        val hash = file.getString("hash")
        journal.read { loadAttachment(hash) }?.let { return@withContext it }
        transfers.withLock {
            val state = journal.read { taskSyncState() }
            val size = file.getInt("size")
            require(size in 0..32*1024*1024)
            val bytes = ByteArray(size)
            var offset = 0
            do {
                val body = JSONObject().put("hash",hash).put("part",offset / chunkBytes)
                val result = request(state,"attachments",body)
                if (!result.getBoolean("ready")) throw ApiError(404)
                val part = Base64.decode(result.getString("data"),Base64.DEFAULT)
                require(part.size == minOf(chunkBytes,size-offset))
                part.copyInto(bytes,offset)
                offset += part.size
            } while (offset < size)
            require(taskHash(bytes) == hash && available && !stopped && !stopFiles)
            journal.read {
                check(taskDocs().any { task -> task.rows("attachments").any { it.optString("hash") == hash } })
                saveAttachment(hash,bytes)
            }
            bytes
        }
    }

    private suspend fun sync() = run { state ->
        if (state.optBoolean("settingsPending")) settings(state)
        if (!state.optBoolean("enabled") || stopped) return@run
        pull(state)
        push(state)
        if (problem.isEmpty()) {
            state.put("last",System.currentTimeMillis())
            journal.read {
                val uploaded = state.table("uploaded")
                if (uploaded.length() > 0) {
                    val used = taskDocs().flatMap { it.rows("attachments") }.map { it.getString("hash") }.toSet()
                    uploaded.keys().asSequence().toList().filterNot { it in used }.forEach { uploaded.remove(it) }
                }
                saveTaskSyncState(state)
            }
        }
    }

    suspend fun observe(live: LiveUpdates?) = coroutineScope {
        launch { snapshotFlow { journal.version to live?.revision("tasks") }.collect { refresh() } }
        val originals = Channel<Unit>(Channel.CONFLATED)
        launch {
            for (ignored in originals) {
                try { uploadFiles() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { fileProblem = syncProblem(e) }
            }
        }
        while (isActive) {
            if (status.enabled || status.revoking) {
                withTimeoutOrNull(if (live?.connected == true && problem.isEmpty()) 60_000L else 7_000L) { triggers.receive() }
            } else triggers.receive()
            delay(250)
            sync()
            if (status.enabled && status.files && !status.revoking && problem.isEmpty()) originals.trySend(Unit)
        }
    }
}

// A blob is retained only while referenced. Anchor its acknowledgement to the oldest
// unchanged cloud reference, even if a remove + reattach arrived as one newer document.
internal fun pendingTaskUploads(state: JSONObject, docs: List<JSONObject>): Map<String, Long> {
    val base = state.table("base")
    val conflicts = state.table("conflicts")
    val uploaded = state.table("uploaded")
    val references = mutableMapOf<String, Long>()
    for (doc in docs) {
        val id = doc.getString("id")
        if (conflicts.has(id)) continue
        val entry = base.optJSONObject(id) ?: continue
        val rev = entry.getLong("rev")
        if (rev <= 0) continue
        val files = doc.rows("attachments")
        if (files.isEmpty()) continue
        val confirmed = entry.getJSONObject("doc").rows("attachments").map { it.getString("hash") }.toSet()
        for (file in files) {
            val hash = file.getString("hash")
            if (hash in confirmed) references[hash] = minOf(references[hash] ?: rev,rev)
        }
    }
    return references.filter { (hash, rev) -> uploaded.optLong(hash) != rev }
}

@Composable
internal fun ObserveTaskSync(journal: JournalSession, live: LiveUpdates?) {
    if (journal.owner == GUEST || journal.owner == previewOwner) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(journal,live,lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { journal.taskSync.observe(live) }
    }
}
