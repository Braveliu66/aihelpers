package cn.youpu.campus

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.lang.ref.WeakReference
import java.time.LocalDate
import java.time.ZoneId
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

private class FocusDb(context: Context) : SQLiteOpenHelper(context, "focus.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE timer(owner TEXT PRIMARY KEY, state TEXT NOT NULL, active INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE history(id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT, ended INTEGER, complete INTEGER, spans TEXT)")
        db.execSQL("CREATE INDEX by_owner ON history(owner, ended)")
        onUpgrade(db, 1, 2)
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("CREATE TABLE contribution(record INTEGER,owner TEXT,day TEXT,ms INTEGER,rounds INTEGER,PRIMARY KEY(record,day))")
        db.execSQL("CREATE INDEX focus_day ON contribution(owner,day)")
        db.execSQL("CREATE TABLE indexed_zone(owner TEXT PRIMARY KEY,zone TEXT)")
        db.execSQL("CREATE TRIGGER clear_day AFTER DELETE ON history BEGIN DELETE FROM contribution WHERE record=old.id; END")
    }
}

internal data class FocusView(val owner: String, val timer: FocusTimer, val canSee: Boolean, val version: Long,
                              val achievement: Long = 0, val latest: FocusRecord? = null,
                              val journal: WeakReference<JournalSession>? = null)

internal class FocusStore private constructor(private val app: Application) {
    companion object {
        private var instance: FocusStore? = null
        @Synchronized fun get(context: Context) = instance ?: FocusStore(context.applicationContext as Application)
            .also { instance = it }
    }

    val view = MutableStateFlow<FocusView?>(null)
    private val db = FocusDb(app)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val worker = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + worker)
    private var version = 0L

    // 后台复核可能早于首页恢复，仅读取该账号的活动计时，不启动或切换计时器。
    suspend fun focusing(owner: String) = withContext(worker) {
        db.readableDatabase.rawQuery("SELECT state FROM timer WHERE owner=? AND active=1",arrayOf(owner)).use {
            if (!it.moveToFirst()) return@use false
            val timer = decodeTimer(it.getString(0))
            timer.phase == Phase.FOCUS && timer.running && timer.left(app.moment()) > 0
        }
    }

    private fun SQLiteDatabase.index(owner: String, record: FocusRecord, zone: ZoneId) {
        for ((day, total) in totals(listOf(record), zone)) {
            execSQL("INSERT INTO contribution VALUES(?,?,?,?,?)",
                arrayOf<Any>(record.id,owner,day.toString(),total.ms,total.count))
        }
    }

    private fun SQLiteDatabase.eachRecord(owner: String, block: (FocusRecord) -> Unit) {
        rawQuery("SELECT ended,complete,spans,id FROM history WHERE owner=? ORDER BY ended DESC",
            arrayOf(owner)).use { c ->
            while (c.moveToNext()) block(FocusRecord(c.getLong(0), c.getInt(1) != 0,
                JSONArray(c.getString(2)).spans(), c.getLong(3)))
        }
    }

    suspend fun history(owner: String) = withContext(worker) {
        buildList { if (owner == authorized) db.readableDatabase.eachRecord(owner) { add(it) } }
    }

    // 首次使用或系统时区改变后重建。平时仅写入新增记录，删除由触发器同步。
    suspend fun total(owner: String, date: LocalDate, zone: ZoneId): DayTotal? = withContext(worker) {
        if (owner != authorized) return@withContext null
        val sql = db.writableDatabase
        if (sql.indexedZone(owner) != zone.id) {
            sql.beginTransaction()
            try {
                sql.delete("contribution","owner=?",arrayOf(owner))
                sql.eachRecord(owner) { sql.index(owner,it,zone) }
                sql.execSQL("INSERT OR REPLACE INTO indexed_zone VALUES(?,?)",arrayOf(owner,zone.id))
                sql.setTransactionSuccessful()
            } finally { sql.endTransaction() }
        }
        sql.rawQuery("SELECT SUM(ms),SUM(rounds) FROM contribution WHERE owner=? AND day=?",
            arrayOf(owner,date.toString())).use { it.moveToFirst(); DayTotal(it.getLong(0),it.getInt(1)) }
    }

    private fun SQLiteDatabase.indexedZone(owner: String) =
        rawQuery("SELECT zone FROM indexed_zone WHERE owner=?",arrayOf(owner)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    private var authorized = GUEST
    private var journal: WeakReference<JournalSession>? = null

    fun select(owner: String, session: JournalSession? = null) = scope.launch {
        require(session == null || session.owner == owner)
        journal = session?.let { WeakReference(it) }
        if (authorized == owner && view.value?.owner == owner) {
            view.value = view.value?.copy(journal=journal)
            return@launch
        }
        authorized = owner
        update(select = owner)
    }

    fun dismissProgress(id: Long) = scope.launch {
        val current = view.value ?: return@launch
        if (current.latest?.id == id) view.value = current.copy(latest=null)
    }

    fun submit(action: Action = Action.CHECK, revision: String? = null, prefs: FocusPrefs? = null,
               delete: Long? = null, done: () -> Unit = {}) = scope.launch {
        try { update(action, revision, prefs, delete) } finally { done() }
    }

    // Only this serialized worker may change the active timer or publish system controls.
    private suspend fun update(action: Action = Action.CHECK, revision: String? = null, prefs: FocusPrefs? = null,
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
        var latest = view.value?.latest
        var deleted: Long? = null
        fun save(records: List<FocusRecord>, active: Int) {
            if (records.isNotEmpty()) {
                val zone = sql.indexedZone(owner)?.let { ZoneId.of(it) }
                sql.compileStatement("INSERT INTO history(owner,ended,complete,spans) VALUES(?,?,?,?)").use { stmt ->
                    for (record in records) {
                        stmt.bindString(1,owner)
                        stmt.bindLong(2,record.end)
                        stmt.bindLong(3,if (record.complete) 1L else 0L)
                        stmt.bindString(4,record.spans.encode().toString())
                        val id = stmt.executeInsert()
                        val saved = record.copy(id=id)
                        latest = saved
                        if (zone != null) sql.index(owner,saved,zone)
                    }
                }
            }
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
                    deleted = delete
                    if (delete == 0L || delete == latest?.id) latest = null
                }
                currentRecords = currentRecords + timer.act(action, now)
            }
            save(currentRecords, 1)
            sql.setTransactionSuccessful()
        } finally { sql.endTransaction() }
        if (currentRecords.isNotEmpty() || changedOwner || delete != null) version++
        val result = FocusView(owner, timer, owner == authorized, version, if (!changedOwner && oldPhase == Phase.FOCUS &&
            now.wall - finished in 0..5000) finished else 0,
            latest.takeUnless { changedOwner || timer.running && timer.phase == Phase.FOCUS },journal)
        view.value = result
        publishFocus(app, timer, now, if (switching) null else transition, changedOwner)
        val session = journal?.get()
        if (deleted != null && session?.owner == owner) {
            withContext(Dispatchers.Main.immediate) {
                session.attempt { session.read { clearFocusAllocation(deleted) } }
            }
        }
    }
}
