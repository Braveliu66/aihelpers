package cn.youpu.campus

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal fun JSONArray.objects() = List(length()) { getJSONObject(it) }
internal fun JSONObject.rows(key: String) = optJSONArray(key)?.objects().orEmpty()
internal fun JSONObject.strings(key: String): List<String> =
    optJSONArray(key)?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()

internal class ExperienceStore(private val app: Application, private val owner: String) {
    private val session = DeviceSession(app)
    private val prefix = "experience-" + readOwner("archive", owner)
    private fun record(id: String) = EncryptedFile(app, "$prefix-${UUID.fromString(id)}")
    private fun photo(id: String) = EncryptedFile(app, "$prefix-p-${UUID.fromString(id)}")

    // SQLite 只索引随机标识。正文和完整回复树作为只读快照按账号加密，图片分文件保存。
    private suspend fun <T> index(block: (SQLiteDatabase) -> T) = withContext(Dispatchers.IO) {
        SQLiteDatabase.openOrCreateDatabase(File(app.noBackupFilesDir, "$prefix.db"), null).use { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS archive(source TEXT PRIMARY KEY, story TEXT)")
            db.execSQL("CREATE TABLE IF NOT EXISTS device(id TEXT PRIMARY KEY)")
            block(db)
        }
    }

    private suspend fun device() = index { db ->
        db.rawQuery("SELECT id FROM device LIMIT 1", null).use {
            if (it.moveToFirst()) it.getString(0) else UUID.randomUUID().toString().also { id ->
                db.execSQL("INSERT INTO device VALUES(?)", arrayOf(id))
            }
        }
    }

    suspend fun preview(path: String) = session.preview(owner, "experiences$path")
    suspend fun get(path: String = "") = session.request(owner, "experiences$path")
    suspend fun post(body: JSONObject) = session.request(owner, "experiences", "POST", body)
    fun detailPath(id: String, draft: Boolean) = "?id=$id" + if (draft) "&mine=draft" else ""
    suspend fun detail(id: String, draft: Boolean = false) =
        get(detailPath(id,draft)).rows("items").firstOrNull { it.optString("id") == id } ?: throw ApiError(404)
    suspend fun picture(id: String) = session.picture(owner, "experiences/photos/$id", false) {
        val jpeg = image(id, false)
        withContext(Dispatchers.Default) { decodeSharePhoto(jpeg, false) }
    }

    suspend fun image(id: String, local: Boolean) =
        (if (local) requireNotNull(photo(id).load()) else get("/photos/$id")).getString("jpeg")

    private suspend fun save(p: JSONObject) {
        val id = p.getString("id")
        val previous = record(id).load()
        val photos = p.strings("photos")
        for (pic in photos) {
            val file = photo(pic)
            if (file.load() == null) file.save(get("/photos/$pic"))
            check(!file.load()?.optString("jpeg").isNullOrBlank())
        }
        record(id).save(p)
        check(record(id).load()?.toString() == p.toString())
        index { it.execSQL("INSERT OR IGNORE INTO archive(source) VALUES(?)", arrayOf(id)) }
        for (old in previous?.strings("photos").orEmpty() - photos.toSet()) photo(old).forget()
    }

    suspend fun submit(draft: JSONObject, original: JSONObject?): JSONObject {
        if (original != null) {
            save(original)
            draft.put("device", device()).put("source", original.getString("id"))
                .put("revision", original.getLong("revision")).put("version", original.getString("version"))
        }
        return post(draft)
    }

    suspend fun reconcile(me: JSONObject): Boolean {
        val pending = index { db ->
            db.rawQuery("SELECT source FROM archive WHERE story IS NULL", null).use {
                buildSet { while (it.moveToNext()) add(it.getString(0)) }
            }
        }
        var changed = false
        for (a in me.rows("archives")) {
            val id = a.getString("source")
            if (id !in pending) continue
            val story = a.getString("story")
            if (!a.getBoolean("finished")) {
                if (a.getString("state") != "approved") continue
                val latest = detail(id)
                if (!latest.getBoolean("solved")) continue
                save(latest)
                val result = post(JSONObject().put("op","confirm").put("id",story).put("source",id)
                    .put("device",device()).put("revision",latest.getLong("revision")))
                if (!result.getBoolean("finished")) continue
            }
            index { it.execSQL("UPDATE archive SET story=? WHERE source=?", arrayOf(story,id)) }
            changed = true
        }
        return changed
    }

    suspend fun local() = index { db ->
        db.rawQuery("SELECT source,story FROM archive WHERE story IS NOT NULL ORDER BY rowid DESC", null).use {
            buildList { while (it.moveToNext()) add(it.getString(0) to it.getString(1)) }
        }
    }.mapNotNull { (id, story) -> record(id).load()?.put("localStory",story) }

    suspend fun delete(p: JSONObject) {
        val id = p.getString("id")
        for (pic in p.strings("photos")) photo(pic).forget()
        record(id).forget()
        index { it.execSQL("DELETE FROM archive WHERE source=?", arrayOf(id)) }
    }
}
