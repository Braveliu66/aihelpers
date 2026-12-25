package cn.youpu.campus

import android.app.Application
import android.graphics.Bitmap
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Base64

internal data class ContentPage(val tag: String, val body: String) {
    fun encode() = "$tag\n$body".toByteArray()

    companion object {
        fun decode(bytes: ByteArray): ContentPage {
            val raw = bytes.decodeToString()
            val tag = raw.substringBefore('\n')
            require(tag.startsWith('"') && tag.endsWith('"'))
            val body = raw.substringAfter('\n')
            JSONObject(body)
            return ContentPage(tag, body)
        }
    }
}

internal fun contentModule(path: String): String? {
    val route = path.substringBefore('?')
    return when {
        route == "market/items" -> "market"
        route == "shares" || route.matches(Regex("shares/[^/]+")) -> "shares"
        route == "experiences" || route == "experiences/me" -> "experiences"
        route.startsWith("campus/") -> "campus"
        else -> null
    }
}

internal data class ContentSize(val images: Long, val pages: Long) {
    val total get() = images + pages
}

internal class ContentFiles(private val root: File, private val limit: Long = 300L * 1024 * 1024) {
    fun entry(owner: String, path: String, image: Boolean): File {
        val module = path.substringBefore('?').substringBefore('/')
        val name = readOwner("content", path) + if (image) ".jpg" else ".page"
        return File(root, "${readOwner("content", owner)}/$module/$name")
    }

    private fun files() = root.walkTopDown().filter { it.isFile }.toList()

    fun size(): ContentSize {
        val (images, pages) = files().partition { it.extension == "jpg" }
        return ContentSize(images.sumOf { it.length() }, pages.sumOf { it.length() })
    }

    fun trim() {
        val entries = files()
        var excess = entries.sumOf { it.length() } - limit
        if (excess <= 0) return
        for (file in entries.sortedBy { it.lastModified() }) {
            val bytes = file.length()
            if (file.delete()) excess -= bytes
            if (excess <= 0) break
        }
    }

    fun clear(owner: String?, module: String?) {
        val target = if (owner == null) root else File(root, readOwner("content", owner))
        (if (module == null) target else File(target, module)).deleteRecursively()
    }
}

// Only a successful current-session list/detail can authorize an immutable photo.
// The grant is never persisted, including across process restarts.
internal class PhotoAccess {
    private val grants = mutableMapOf<String, Set<String>>()

    @Synchronized fun remember(path: String, result: JSONObject) {
        val module = contentModule(path) ?: return
        if (module == "campus") return
        val items = if (result.has("items")) result.rows("items") else listOf(result)
        grants[path] = buildSet {
            for (row in items) {
                if (module == "market") {
                    if (row.optBoolean("photo")) add("market/photo/" + row.getString("id"))
                } else row.strings("photos").forEach { add("$module/photos/$it") }
            }
        }
    }

    @Synchronized fun allows(path: String) = grants.values.any { path in it }
    @Synchronized fun reset() = grants.clear()
}

internal object ContentCache {
    private val disk = Mutex()
    private val requests = Array(64) { Mutex() }
    private val pages = object : LruCache<String, ContentPage>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ContentPage) = value.body.length * 2 + 128
    }
    private val pictures = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    @Volatile private var generation = 0L
    private fun files(app: Application) = ContentFiles(File(app.cacheDir, "content-v1"))

    suspend fun size(app: Application) = withContext(Dispatchers.IO) { disk.withLock { files(app).size() } }

    suspend fun clear(app: Application, owner: String? = null, module: String? = null) =
        withContext(Dispatchers.IO) {
            disk.withLock {
                generation++
                pages.evictAll()
                pictures.evictAll()
                files(app).clear(owner, module)
            }
        }

    private suspend fun <T> optional(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null // Eviction, key loss and ENOSPC must not prevent a network read.
    }

    suspend fun read(app: Application, owner: String, path: String, image: Boolean,
                     fetch: suspend (ContentPage?, (String) -> Unit) -> String): JSONObject = withContext(Dispatchers.IO) {
        val files = files(app)
        val file = files.entry(owner, path, image)
        val key = file.path
        val epoch = generation
        val encrypted = EncryptedFile(app, "content-" + readOwner("content", owner), file)
        requests[key.hashCode() and 63].withLock {
            val cached = disk.withLock {
                optional {
                    file.setLastModified(System.currentTimeMillis())
                    if (image) {
                        encrypted.read()?.let {
                            require(it.isNotEmpty())
                            ContentPage("", Base64.getEncoder().encodeToString(it))
                        }
                    } else pages.get(key) ?: encrypted.read()?.let(ContentPage::decode)?.also { pages.put(key, it) }
                }
            }
            if (image && cached != null) return@withLock JSONObject().put("jpeg", cached.body)
            var tag: String? = null
            val body = fetch(cached) { tag = it }
            val result = JSONObject(body)
            if (image || tag != null) disk.withLock {
                if (epoch == generation) optional {
                    val data = if (image) Base64.getDecoder().decode(result.getString("jpeg"))
                    else ContentPage(requireNotNull(tag), body).also { pages.put(key, it) }.encode()
                    file.parentFile?.mkdirs()
                    encrypted.write(data)
                    files.trim()
                }
            }
            result
        }
    }

    suspend fun bitmap(owner: String, path: String, thumb: Boolean, decode: suspend () -> Bitmap): Bitmap {
        val key = "$owner:$path:$thumb"
        val epoch = generation
        pictures.get(key)?.let { return it }
        val bitmap = decode()
        disk.withLock { if (generation == epoch) pictures.put(key, bitmap) }
        return bitmap
    }
}
