package cn.youpu.campus

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.time.LocalDate

// 随 CampusModel 保留编辑中内容，切换身份释放连接与草稿。
internal class JournalSession(context: Context, val owner: String, private val signedIn: () -> Boolean) {
    private val db = JournalStore(context, owner)
    val library by lazy { AgentLibrary(context.applicationContext,owner) }
    val ledger by lazy { ModelLedger(context.applicationContext,owner) }
    val taskSync by lazy { TaskSync(context.applicationContext as android.app.Application, this) }
    fun syncedTasks() { version++ }
    fun syncSettings(enabled: Boolean, files: Boolean) {
        scope.launch { taskSync.configure(enabled, files) }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val worker = Dispatchers.IO.limitedParallelism(1)
    val focus = FocusStore.get(context)
    var version by mutableIntStateOf(0)
        private set
    var writing by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var draft by mutableStateOf<Draft?>(null)
    var permissions by mutableStateOf(Permissions())
    var permissionReady by mutableStateOf(false)
    @Volatile private var closed = false
    val canExport get() = !closed && owner != GUEST && signedIn()
    private var loading: Job? = null

    init { loadSettings() }

    fun loadSettings() {
        scope.launch { attempt {
            permissions = read { purge(); permissions() }
            permissionReady = true
        } }
    }

    fun close() {
        closed = true
        scope.cancel()
        draft = null
        CoroutineScope(worker).launch { db.close() }
    }

    suspend fun <T> read(block: JournalStore.() -> T): T = withContext(worker) {
        ensureActive()
        check(!closed)
        db.block()
    }

    suspend fun review(context: Context, favoredGoal: String? = null) = withContext(worker) {
        check(!closed)
        db.rollingReview(context,java.time.LocalDateTime.now(),library=library,favoredGoal=favoredGoal)
    }

    fun accepted(context: Context, suggestion: GoalSuggestion, operation: String) {
        scope.launch { attempt {
            read { rememberChoice(suggestion,operation) }
            recheckCompanionRisks(context,owner)
        } }
    }

    suspend fun attempt(action: suspend () -> Unit) {
        try { action() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            error = when (e) {
                is JournalConflict -> "当天已有复盘或内容已更新，请先查看原记录。"
                is SQLiteConstraintException -> "记录已存在，请检查原记录或回收站。"
                else -> "本机读写失败，请检查存储空间后重试。"
            }
        }
    }

    fun <T> write(block: JournalStore.() -> T, success: (T) -> Unit = {}) {
        if (writing || closed) return
        writing = true
        scope.launch {
            try { attempt {
                val result = read(block)
                version++
                success(result)
            } } finally { writing = false }
        }
    }

    fun authorize(value: Permissions) = write({ allow(value) }) { permissions = value }

    fun entryChanged(day: LocalDate, before: SavedEntry?, after: SavedEntry?) {
        scope.launch {
            if (!library.load()) return@launch
            val ok = library.changeMemory { it.entryChanged(day,before,after) }
            if (!ok) error = "复盘已更新，长期记忆未能同步，请重新打开奶蛙核对。"
        }
    }

    fun edit(day: LocalDate) {
        loading?.cancel()
        draft = null
        loading = scope.launch { attempt {
            val saved = read { entry(day) }
            draft = Draft(day,saved,saved?.entry ?: Entry())
        } }
    }
}

internal data class Draft(val day: LocalDate, val saved: SavedEntry?, val content: Entry) {
    val dirty get() = content != (saved?.entry ?: Entry())
}

@Composable
internal fun JournalErrors(session: JournalSession) {
    session.error?.let {
        AlertDialog(onDismissRequest = { session.error = null }, text = { Text(it) },
            confirmButton = { TextButton({ session.error = null
                if (!session.permissionReady) session.loadSettings()
            }) { Text("知道了") } })
    }
}
