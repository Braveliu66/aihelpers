package cn.youpu.campus

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal const val GUEST = "guest"

internal fun Context.moment() = Moment(System.currentTimeMillis(), SystemClock.elapsedRealtime(),
    Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1))

private fun List<Span>.encode() = JSONArray().also { a ->
    for (span in this) a.put(JSONArray().put(span.start).put(span.ms))
}
private fun JSONArray.spans() = List(length()) {
    val pair = getJSONArray(it)
    Span(pair.getLong(0), pair.getLong(1))
}

private fun FocusTimer.encode() = JSONObject().apply {
    put("focus", prefs.focus).put("short", prefs.short).put("long", prefs.long)
    put("every", prefs.every).put("goal", prefs.goal).put("mode", prefs.mode.name)
    put("awake", prefs.awake).put("alert", prefs.alert.name)
    put("phase", phase.name).put("status", status.name).put("rounds", rounds)
    put("wall", anchor.wall).put("elapsed", anchor.elapsed).put("boot", anchor.boot)
    put("duration", duration).put("remaining", remaining).put("spans", spans.encode())
    put("revision", revision)
}.toString()

private fun decodeTimer(text: String) = with(JSONObject(text)) {
    FocusTimer(FocusPrefs(getInt("focus"), getInt("short"), getInt("long"), getInt("every"),
        getInt("goal"), Mode.valueOf(getString("mode")), getBoolean("awake"), Alert.valueOf(getString("alert"))),
        Phase.valueOf(getString("phase")), Status.valueOf(getString("status")), getInt("rounds"),
        Moment(getLong("wall"), getLong("elapsed"), getInt("boot")),
        getLong("duration"), getLong("remaining"), getJSONArray("spans").spans(), getString("revision"))
}

private class FocusDb(context: Context) : SQLiteOpenHelper(context, "focus.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE timer(owner TEXT PRIMARY KEY, state TEXT NOT NULL, active INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE history(id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT, ended INTEGER, complete INTEGER, spans TEXT)")
        db.execSQL("CREATE INDEX by_owner ON history(owner, ended)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
}

internal data class FocusView(val owner: String, val timer: FocusTimer, val records: List<FocusRecord>?,
                              val achievement: Long = 0)

internal class FocusStore private constructor(private val app: Application) {
    companion object {
        private var instance: FocusStore? = null
        @Synchronized fun get(context: Context) = instance ?: FocusStore(context.applicationContext as Application)
            .also { instance = it }
    }

    val view = MutableStateFlow<FocusView?>(null)
    private val db = FocusDb(app)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private var authorized = GUEST

    fun select(owner: String) = scope.launch {
        if (authorized == owner && view.value?.owner == owner) return@launch
        authorized = owner
        update(select = owner)
    }

    fun submit(action: Action = Action.CHECK, revision: String? = null, prefs: FocusPrefs? = null,
               delete: Long? = null, done: () -> Unit = {}) = scope.launch {
        try { update(action, revision, prefs, delete) } finally { done() }
    }

    // Only this serialized worker may change the active timer or publish system controls.
    private fun update(action: Action = Action.CHECK, revision: String? = null, prefs: FocusPrefs? = null,
                       delete: Long? = null, select: String? = null) {
        val sql = db.writableDatabase
        val now = app.moment()
        var owner = sql.rawQuery("SELECT owner FROM timer WHERE active=1", null).use {
            if (it.moveToFirst()) it.getString(0) else GUEST
        }
        fun load() = sql.rawQuery("SELECT state FROM timer WHERE owner=?", arrayOf(owner)).use {
            if (it.moveToFirst()) decodeTimer(it.getString(0)) else FocusTimer()
        }
        var timer = load()
        fun save(records: List<FocusRecord>, active: Int) {
            for (record in records) sql.execSQL("INSERT INTO history(owner,ended,complete,spans) VALUES(?,?,?,?)",
                arrayOf(owner, record.end, record.complete, record.spans.encode().toString()))
            sql.execSQL("INSERT OR REPLACE INTO timer VALUES(?,?,?)", arrayOf(owner, timer.encode(), active))
        }
        val previous = timer.revision
        val oldPhase = timer.phase
        val switching = select != null && select != owner
        val valid = revision == null || revision == previous
        val records = timer.act(Action.CHECK, now)
        val advanced = previous != timer.revision
        val finished = records.lastOrNull()?.end ?: 0
        val transition = if (advanced && now.wall - timer.anchor.wall < 60000)
            if (timer.phase == Phase.FOCUS) "休息结束" else "专注完成" else null
        val changedOwner = switching || (timer.status == Status.IDLE && owner != authorized)
        var currentRecords = records
        sql.beginTransaction()
        try {
            if (changedOwner) {
                save(records + timer.act(Action.STOP, now), 0)
                owner = select ?: authorized
                timer = load()
                currentRecords = emptyList()
            }
            if (valid && !advanced && !changedOwner) {
                if (prefs != null && authorized == owner) {
                    timer.prefs = prefs
                    if (timer.rounds >= prefs.every) timer.rounds = 0
                }
                if (delete != null && authorized == owner) {
                    if (delete == 0L) sql.delete("history", "owner=?", arrayOf(owner))
                    else sql.delete("history", "owner=? AND id=?", arrayOf(owner, delete.toString()))
                }
                currentRecords = currentRecords + timer.act(action, now)
            }
            save(currentRecords, 1)
            sql.setTransactionSuccessful()
        } finally { sql.endTransaction() }
        val before = view.value
        val history = when {
            owner != authorized -> null
            before?.owner == owner && before.records != null && currentRecords.isEmpty() && delete == null -> before.records
            else -> sql.rawQuery("SELECT ended,complete,spans,id FROM history WHERE owner=? ORDER BY ended DESC",
                arrayOf(owner)).use { c -> buildList {
                while (c.moveToNext()) add(FocusRecord(c.getLong(0), c.getInt(1) != 0,
                    JSONArray(c.getString(2)).spans(), c.getLong(3)))
            } }
        }
        val result = FocusView(owner, timer, history, if (!changedOwner && oldPhase == Phase.FOCUS &&
            now.wall - finished in 0..5000) finished else 0)
        view.value = result
        publishFocus(app, timer, now, if (switching) null else transition, changedOwner)
    }
}
