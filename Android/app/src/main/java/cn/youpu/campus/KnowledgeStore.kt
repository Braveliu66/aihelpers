package cn.youpu.campus

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal class KnowledgeDb(context: Context, owner: String) :
    SQLiteOpenHelper(context, "knowledge-$owner.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE entry (
            stamp INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT UNIQUE NOT NULL, kind TEXT NOT NULL,
            deleted INTEGER NOT NULL, favorite INTEGER NOT NULL, conflict INTEGER NOT NULL,
            dirty INTEGER NOT NULL, file TEXT, link TEXT, cloud INTEGER NOT NULL, body BLOB NOT NULL,
            ref TEXT UNIQUE NOT NULL, attempted INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE INDEX recent ON entry(deleted,stamp DESC)")
        db.execSQL("CREATE INDEX pending ON entry(dirty,stamp)")
        db.execSQL("CREATE INDEX original ON entry(file)")
        db.execSQL("CREATE INDEX bookmark ON entry(link)")
        db.execSQL("CREATE TABLE attachment(file TEXT PRIMARY KEY, pages INTEGER NOT NULL, body BLOB NOT NULL)")
        db.execSQL("CREATE VIRTUAL TABLE terms USING fts4(ref,words)")
        db.execSQL("""CREATE TABLE sync(enabled INTEGER, originals INTEGER, cursor INTEGER,
            used INTEGER, quota INTEGER, synced INTEGER, epoch INTEGER)""")
        db.execSQL("INSERT INTO sync VALUES(0,0,0,0,0,0,0)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unknown library schema")
}

// 密钥材料在 AndroidKeyStore 保护的账号文件中。SQLite 中只索引带密钥的摘要，命中后在本机核对原文。
internal class KnowledgeStore(private val db: SQLiteDatabase, keys: ByteArray) {
    private val key = SecretKeySpec(keys, 0, 32, "AES")
    private val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(keys, 32, 32, "HmacSHA256")) }

    private fun token(value: String): String {
        val bytes = mac.doFinal(value.toByteArray())
        var n = 0L
        for (i in 0..7) n = (n shl 8) or (bytes[i].toLong() and 255)
        return java.lang.Long.toUnsignedString(n, 36)
    }

    private fun seal(ref: String, text: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == 12)
        cipher.updateAAD(ref.toByteArray())
        return cipher.iv + cipher.doFinal(text.toByteArray())
    }

    private fun open(ref: String, bytes: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(ref.toByteArray())
        return cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
    }

    private fun index(ref: String, text: String) {
        db.execSQL("DELETE FROM terms WHERE ref MATCH ?", arrayOf(ref))
        // 长正文分段，交界重复 8 个字符，覆盖下方候选查询的前缀。
        db.compileStatement("INSERT INTO terms(ref,words) VALUES(?,?)").use { insert ->
            insert.bindString(1, ref)
            for (at in text.indices step 8192) {
                val chunk = text.substring(at, minOf(text.length, at + 8200))
                val words = grams(chunk).toSet().joinToString(" ") { token(it) }
                insert.bindString(2, words)
                insert.executeInsert()
            }
        }
    }

    private fun fileRef(hash: String) = "f" + token(hash)
    private fun itemRef(id: String) = "i" + id.replace("-", "")

    fun attach(file: LibraryFile) {
        val ref = fileRef(file.hash)
        db.execSQL("INSERT OR REPLACE INTO attachment VALUES(?,?,?)",
            arrayOf(ref, file.pages, seal(ref, file.text)))
        index(ref, file.text)
    }

    fun importFile(file: LibraryFile) {
        val existing = db.rawQuery("$select WHERE e.file=? AND e.deleted=0 LIMIT 1",
            arrayOf(fileRef(file.hash))).use { if (it.moveToFirst()) it.item() else null }
        if (existing?.local == true) throw LibraryProblem("资料已在知识库里，可直接搜索打开")
        if (existing == null) save(KnowledgeItem(kind = "file", title = file.name.take(200),
            fileName = file.name, size = file.size, sha256 = file.hash).checked())
        attach(file)
    }

    fun text(hash: String): String {
        val ref = fileRef(hash)
        return db.rawQuery("SELECT body FROM attachment WHERE file=?", arrayOf(ref)).use {
            if (it.moveToFirst()) open(ref, it.getBlob(0)) else ""
        }
    }

    private fun encode(item: KnowledgeItem) = seal(item.id, item.change().put("id", item.id)
        .put("revision", item.revision).put("hasFile", item.hasFile).toString())

    private val select = """SELECT e.id,e.body,e.stamp,e.conflict,a.pages,e.dirty
        FROM entry e LEFT JOIN attachment a ON e.file=a.file"""
    private fun Cursor.item() = knowledgeItem(JSONObject(open(getString(0), getBlob(1))))
        .copy(stamp = getLong(2), conflict = getInt(3) != 0, local = !isNull(4), pages = getInt(4))

    fun get(id: String): KnowledgeItem? = db.rawQuery("$select WHERE e.id=?", arrayOf(id)).use {
        if (it.moveToFirst()) it.item() else null
    }

    fun search(query: String, filter: String, limit: Int): List<KnowledgeItem> {
        val terms = searchTerms(query)
        val where = when (filter) {
            "trash" -> "e.deleted=1"
            "favorite" -> "e.deleted=0 AND e.favorite=1"
            "conflict" -> "e.deleted=0 AND e.conflict=1"
            "file", "link", "note" -> "e.deleted=0 AND e.kind='$filter'"
            else -> "e.deleted=0"
        }
        val args = mutableListOf<String>()
        // 用最长关键词在倒排索引中选出候选，标题、标签、正文可以分别命中不同词。
        val candidates = terms.maxByOrNull { it.length }?.let { term ->
            val prefix = term.take(8)
            val words = if (prefix.length == 1) listOf(prefix) else prefix.windowed(2)
            args.add(words.distinct().joinToString(" ") { token(it) })
            """AND e.id IN (WITH hits AS (SELECT ref FROM terms WHERE words MATCH ?)
                SELECT id FROM entry WHERE file IN hits
                UNION ALL SELECT id FROM entry WHERE ref IN hits)"""
        }.orEmpty()
        val sql = "$select WHERE $where $candidates ORDER BY e.stamp DESC" +
            if (terms.isEmpty()) " LIMIT ${limit.coerceAtLeast(1)}" else ""
        val result = mutableListOf<KnowledgeItem>()
        db.rawQuery(sql, args.toTypedArray()).use { rows ->
            while (result.size < limit && rows.moveToNext()) {
                val item = rows.item()
                val match = item.match(terms, "") ?: if (item.local) item.match(terms, text(item.sha256)) else null
                if (match != null) result.add(match.copy(note = match.note.take(180)))
            }
        }
        return result
    }

    private fun put(item: KnowledgeItem, dirty: Boolean, attempted: Boolean = false) {
        val file = item.sha256.takeIf { it.isNotEmpty() }?.let(::fileRef)
        val link = item.url.takeIf { it.isNotEmpty() }?.let(::token)
        val ref = itemRef(item.id)
        db.execSQL("""INSERT OR REPLACE INTO entry(id,kind,deleted,favorite,conflict,dirty,file,link,cloud,body,ref,attempted)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""", arrayOf(item.id, item.kind, item.deleted, item.favorite,
            item.conflict, dirty, file, link, item.hasFile, encode(item), ref, attempted))
        index(ref, item.searchable())
    }

    fun save(item: KnowledgeItem) {
        val previous = get(item.id)
        if ((previous?.stamp ?: 0) != item.stamp) throw LibraryStale()
        val file = item.sha256.takeIf { it.isNotEmpty() }?.let(::fileRef)
        val link = item.url.takeIf { it.isNotEmpty() }?.let(::token)
        if (!item.deleted && !item.conflict && (file != null || link != null) &&
            (previous == null || previous.url != item.url || previous.sha256 != item.sha256)) {
            val column = if (file != null) "file" else "link"
            val duplicate = db.rawQuery("SELECT 1 FROM entry WHERE $column=? AND id<>? AND deleted=0 LIMIT 1",
                arrayOf(file ?: requireNotNull(link), item.id)).use { it.moveToFirst() }
            if (duplicate) throw LibraryProblem("资料已在知识库里，可直接搜索打开")
        }
        val updated = item.copy(revision = previous?.revision ?: 0, hasFile = previous?.hasFile ?: false,
            conflict = item.conflict && (item.deleted || previous?.deleted == true))
        val attempted = previous != null && db.rawQuery("SELECT attempted FROM entry WHERE id=?", arrayOf(item.id))
            .use { it.moveToFirst() && it.getInt(0) != 0 }
        put(updated, !updated.conflict && (!updated.deleted || updated.revision > 0 || attempted), attempted)
    }

    fun keepCopy(mine: KnowledgeItem) {
        val prefix = if (mine.deleted) "待确认删除 · " else "冲突副本 · "
        put(mine.copy(id = UUID.randomUUID().toString(), title = (prefix + mine.title).take(200),
            revision = 0, conflict = true, deleted = false, hasFile = false), false)
    }

    fun merge(remote: KnowledgeItem, sent: KnowledgeItem? = null) {
        db.rawQuery("$select WHERE e.id=?", arrayOf(remote.id)).use { row ->
            if (row.moveToFirst()) {
                val mine = row.item()
                if (remote.revision <= mine.revision) return
                val dirty = row.getInt(5) != 0
                if ((sent != null && !sent.needsCopy(remote)) || !mine.needsCopy(remote) ||
                    (dirty && mine.deleted && mine.revision == 0L && !mine.copy(deleted = false).needsCopy(remote))) {
                    // 网络请求返回前又编辑过，只推进已确认的版本，下一次继续发新修改。
                    db.execSQL("UPDATE entry SET dirty=?,cloud=?,body=? WHERE id=?", arrayOf(
                        dirty && mine.needsCopy(remote), remote.hasFile, encode(mine.copy(
                            revision = remote.revision, hasFile = remote.hasFile)), mine.id))
                    return
                }
                if (dirty) keepCopy(mine)
            }
        }
        put(remote, false)
    }

    fun pending(file: Boolean, after: Long = 0): KnowledgeItem? {
        val condition = if (file) "e.cloud=0 AND a.file IS NOT NULL AND e.deleted=0 AND e.dirty=0"
            else "e.dirty=1"
        val next = db.rawQuery("$select WHERE e.conflict=0 AND e.stamp>? AND $condition ORDER BY e.stamp LIMIT 1",
            arrayOf(after.toString())).use {
            if (it.moveToFirst()) it.item() else null
        }
        // 首次写入可能已到达服务器。响应丢失时也必须传播随后发生的本机删除。
        if (next?.revision == 0L) db.execSQL("UPDATE entry SET attempted=1 WHERE id=?", arrayOf(next.id))
        return next
    }

    fun uploaded(hash: String) = db.rawQuery("SELECT 1 FROM entry WHERE file=? AND cloud=1 LIMIT 1",
        arrayOf(fileRef(hash))).use { it.moveToFirst() }

    fun status() = db.rawQuery("""SELECT enabled, originals, used, quota, synced,
        (SELECT count(*) FROM entry e WHERE conflict=0 AND (dirty=1 OR
            (originals=1 AND cloud=0 AND deleted=0 AND e.file IN (SELECT file FROM attachment)))),
        (SELECT count(*) FROM entry WHERE conflict=1 AND deleted=0) FROM sync""", null).use {
        it.moveToFirst()
        LibraryStatus(it.getInt(0) != 0, it.getInt(1) != 0, it.getInt(5), it.getLong(2),
            it.getLong(3), it.getLong(4), it.getInt(6))
    }

    fun configure(enabled: Boolean, originals: Boolean) {
        db.execSQL("UPDATE sync SET enabled=?, originals=?, epoch=epoch+1", arrayOf(enabled, enabled && originals))
    }

    fun epoch() = db.compileStatement("SELECT epoch FROM sync").use { it.simpleQueryForLong() }
    fun cursor() = db.compileStatement("SELECT cursor FROM sync").use { it.simpleQueryForLong() }
    fun advance(page: JSONObject) {
        db.execSQL("UPDATE sync SET cursor=?, used=?, quota=?",
            arrayOf(page.getLong("next"), page.getLong("usedBytes"), page.getLong("limitBytes")))
    }
    fun synced() = db.execSQL("UPDATE sync SET synced=?", arrayOf(System.currentTimeMillis()))
}
