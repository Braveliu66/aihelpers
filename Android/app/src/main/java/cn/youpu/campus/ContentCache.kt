package cn.youpu.campus

import android.app.Application
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.Base64
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal const val CACHE_MB = 500
internal const val CACHE_BYTES = CACHE_MB * 1024L * 1024L
private const val DAY = 86_400_000L
internal fun expiresAt(path: String, created: Long): Long = created + when (path.substringBefore('?')) {
    "campus/sources" -> 5_000L
    "school/rooms", "ai-daily/latest", "ai-daily/subscription", "ai-daily/favorites" -> DAY
    else -> 7 * DAY
}

private fun renews(path: String, image: Boolean) = image ||
    path.substringBefore('?') in setOf("shares","experiences","market/items","campus/articles","campus/job-options") ||
    path.startsWith("campus/articles/") || path.startsWith("shares/")

// A caller owns only its wait. The last departing waiter cancels an unfinished fetch.
internal class InFlightReads {
    private class Flight(val work: Deferred<ContentPage>, var waiters: Int = 0)
    private val active = mutableMapOf<String, Flight>()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    suspend fun get(key: String, fetch: suspend () -> ContentPage): ContentPage {
        val flight = synchronized(active) {
            val current = active[key]?.takeUnless { it.work.isCompleted }
                ?: Flight(scope.async(start = CoroutineStart.LAZY) { fetch() }).also { active[key] = it }
            current.waiters++
            current
        }
        try {
            return flight.work.await()
        } finally {
            synchronized(active) {
                if (--flight.waiters == 0) {
                    active.remove(key, flight)
                    flight.work.cancel()
                }
            }
        }
    }
}

internal fun memoryOnly(path: String) = path.startsWith("teams?") || path.startsWith("friendship/") ||
    path.startsWith("market/inbox") || path.startsWith("notices") || path.startsWith("message-states")

internal data class ContentPage(val tag: String, val body: String, val created: Long = System.currentTimeMillis()) {
    fun valid(path: String, now: Long) = now >= created && now < expiresAt(path, created)
    fun use(path: String, now: Long, visible: Boolean, image: Boolean = false): ContentPage =
        if (visible && renews(path, image) && valid(path, now)) copy(created = now) else this
    fun encode() = "$created\n$tag\n$body".toByteArray()

    // Store original JPEG bytes, without Base64 overhead or re-encoding.
    fun jpeg(): ByteArray {
        val bytes = Base64.getDecoder().decode(JSONObject(body).getString("jpeg"))
        require(bytes.isNotEmpty())
        return ByteBuffer.allocate(bytes.size + 8).putLong(created).put(bytes).array()
    }

    companion object {
        fun fromJpeg(bytes: ByteArray): ContentPage {
            require(bytes.size > 8)
            val created = ByteBuffer.wrap(bytes).long
            val jpeg = Base64.getEncoder().encodeToString(bytes.copyOfRange(8, bytes.size))
            return ContentPage("", JSONObject().put("jpeg", jpeg).toString(), created)
        }

        fun decode(bytes: ByteArray): ContentPage {
            val encoded = bytes.decodeToString()
            val created = encoded.substringBefore('\n').toLong()
            val raw = encoded.substringAfter('\n')
            val tag = raw.substringBefore('\n')
            require(tag.removePrefix("W/").startsWith('"') && tag.endsWith('"'))
            val body = raw.substringAfter('\n')
            JSONObject(body)
            return ContentPage(tag, body, created)
        }
    }
}

internal fun contentModule(path: String): String? {
    val route = path.substringBefore('?')
    return when {
        route == "market/items" || route == "market/inbox" -> "market"
        path.startsWith("teams?kind=") || path.startsWith("teams?view=home") -> "teams"
        route == "shares" || route.matches(Regex("shares/[^/]+")) -> "shares"
        route == "experiences" || route == "experiences/me" -> "experiences"
        // 活动范围与身份须由活动接口逐次核对，仅使用其条件版本，不走资讯的离线预览。
        route == "campus/events" || route.startsWith("campus/events/") -> null
        route.startsWith("campus/") -> "campus"
        route in setOf("notices","message-states") -> route
        route in setOf("ai-daily/latest","ai-daily/subscription","ai-daily/favorites") -> "ai-daily"
        route.startsWith("friendship/") && (route.substringAfter('/') in setOf(
            "status","profile","activities","answers","portrait","questions","history",
            "relationships","conversations","blocks","reports"
        ) || route.matches(Regex("friendship/rounds/[^/]+/(result|registration|candidates)"))) -> "friendship"
        else -> null
    }
}

internal data class ContentSize(val images: Long, val pages: Long) {
    val total get() = images + pages
}

internal class ContentFiles(private val root: File, private val limit: Long = CACHE_BYTES) {
    fun entry(owner: String, path: String, image: Boolean, service: String = ""): File {
        val module = path.substringBefore('?').substringBefore('/')
        val name = readOwner("content", "$service:$path") + if (image) ".jpg" else ".page"
        return File(root, "${readOwner("content", owner)}/$module/$name")
    }

    private fun files() = root.walkTopDown().filter { it.isFile }.toList()

    fun modules() = files().groupBy { it.parentFile!!.name }.mapValues { (_, list) -> list.sumOf { it.length() } }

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
        require(module == null || module.matches(Regex("[a-z-]+")))
        if (owner == null && module != null) {
            root.listFiles()?.forEach { File(it, module).deleteRecursively() }
            return
        }
        val target = if (owner == null) root else File(root, readOwner("content", owner))
        (if (module == null) target else File(target, module)).deleteRecursively()
    }
}

// Only a successful current-session list/detail can authorize an immutable photo.
// The grant is never persisted, including across process restarts.
internal class PhotoAccess {
    private var owner: String? = null
    private val grants = mutableMapOf<String, Set<String>>()

    @Synchronized fun remember(account: String, path: String, result: JSONObject) {
        val module = contentModule(path) ?: return
        if (module !in setOf("shares","experiences","market") || path.startsWith("market/inbox")) return
        if (account != owner) {
            grants.clear()
            owner = account
        }
        val items = if (result.has("items")) result.rows("items") else listOf(result)
        grants[path] = buildSet {
            for (row in items) {
                if (module == "market") {
                    if (row.optBoolean("photo")) add("market/photo/" + row.getString("id"))
                } else row.strings("photos").forEach { add("$module/photos/$it") }
            }
        }
    }

    @Synchronized fun allows(account: String, path: String) = account == owner && grants.values.any { path in it }
    @Synchronized fun reset() = grants.clear()
}

// A disk hit or a background fetch alone never grants a preview. The weak reference
// must still point at the exact response held by the normal bounded memory cache.
internal class SessionPages {
    private class Visit(val module: String, var page: java.lang.ref.WeakReference<ContentPage>? = null)
    private val visits = object : LinkedHashMap<String, Visit>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Visit>) = size > 128
    }
    @Volatile var epoch = 0L
        private set
    // 委托的核实标记不跨进程、账号、断网或校园内容变更复用。
    var campusSession by mutableStateOf(UUID.randomUUID().toString())
        private set

    private var sessionId = 0L
    private val versions = mutableMapOf<String, Long>()
    @Synchronized fun version(module: String) = versions[module] ?: sessionId

    @Synchronized fun reset() {
        sessionId = ++epoch
        versions.clear()
        campusSession = UUID.randomUUID().toString()
        visits.clear()
    }

    @Synchronized fun changed(module: String) {
        versions[module] = ++epoch
        if (module == "campus") campusSession = UUID.randomUUID().toString()
        visits.values.filter { it.module == module }.forEach { it.page = null }
    }

    @Synchronized fun visit(key: String, path: String, page: ContentPage?, now: Long): String? {
        val route = path.substringBefore('?')
        if (route !in setOf("campus/articles","campus/sources","campus/job-options","market/items",
                "shares","experiences","experiences/me","ai-daily/latest","ai-daily/favorites") &&
            !route.matches(Regex("(campus/articles|shares)/[^/]+"))) return null
        val visit = visits.getOrPut(key) { Visit(route.substringBefore('/')) }
        return page?.takeIf {
            // 过北京零点时可能有文章离开滚动窗口，先复核再展示。
            visit.page?.get() === it && it.valid(path, now) && (!route.startsWith("campus/") ||
                (it.created + 28_800_000L) / DAY == (now + 28_800_000L) / DAY)
        }?.body
    }

    @Synchronized fun visited(key: String) = visits.containsKey(key)

    @Synchronized fun checked(key: String, expected: Long, page: ContentPage) {
        if (epoch == expected) visits[key]?.page = java.lang.ref.WeakReference(page)
    }
}

private val session = SessionPages()
internal val campusSession get() = session.campusSession

internal object ContentCache {
    fun resetSession() = session.reset()
    fun changed(module: String) = session.changed(module)

    suspend fun visit(app: Application, owner: String, service: String, path: String) = withContext(Dispatchers.IO) {
        val key = files(app).entry(owner,path,false,service).path
        session.visit(key,path,null,System.currentTimeMillis())
        Unit
    }

    suspend fun preview(app: Application, owner: String, service: String, path: String) = withContext(Dispatchers.IO) {
        val key = files(app).entry(owner,path,false,service).path
        val epoch = session.epoch
        val body = session.visit(key,path,pages.get(key),System.currentTimeMillis())
        body?.let { JSONObject(it) }?.takeIf { epoch == session.epoch }
    }

    private val disk = Mutex()
    private val requests = InFlightReads()
    private val pages = object : LruCache<String, ContentPage>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ContentPage) = value.body.length * 2 + 128
    }
    // Propagate the original JPEG timestamp through the caller's suspend decoder.
    private class ImageRead(val path: String) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<ImageRead>
        var created: Long? = null
    }
    private data class Picture(val value: Bitmap, val created: Long)
    private val pictures = object : LruCache<String, Picture>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Picture) = value.value.allocationByteCount
    }
    @Volatile private var generation = 0L
    private fun files(app: Application): ContentFiles {
        // Version 1 did not record the absolute expiry or service. Only browser cache lived here.
        val legacy = File(app.cacheDir, "content-v1")
        if (legacy.exists()) legacy.deleteRecursively()
        return ContentFiles(File(app.cacheDir, "content-v2"))
    }

    suspend fun size(app: Application) = withContext(Dispatchers.IO) { disk.withLock { files(app).size() } }

    suspend fun modules(app: Application) = withContext(Dispatchers.IO) { disk.withLock { files(app).modules() } }

    suspend fun clear(app: Application, owner: String? = null, module: String? = null) =
        withContext(Dispatchers.IO) {
            disk.withLock {
                resetSession()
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

    suspend fun read(app: Application, owner: String, service: String, path: String, image: Boolean,
                     fetch: suspend (ContentPage?, (String) -> Unit) -> String): JSONObject = withContext(Dispatchers.IO) {
        val files = files(app)
        val file = files.entry(owner, path, image, service)
        val volatile = memoryOnly(path) || owner == previewOwner
        val key = file.path
        val epoch = generation
        val visit = session.epoch
        val module = path.substringBefore('?').substringBefore('/')
        val version = session.version(module)
        val encrypted = EncryptedFile(app, "content-" + readOwner("content", owner), file)
        val visible = image || session.visited(key)
        val result = requests.get("$epoch:$version:$key") {
            val cached = disk.withLock {
                optional {
                    val page = pages.get(key) ?: if (volatile) null else encrypted.read()?.let {
                        val stored = if (image) ContentPage.fromJpeg(it) else ContentPage.decode(it)
                        if (renews(path, image)) stored.copy(created = maxOf(stored.created, file.lastModified()))
                        else stored
                    }
                    if (page != null && !page.valid(path, System.currentTimeMillis())) {
                        pages.remove(key)
                        if (!volatile) file.delete()
                        null
                    } else page
                }
            }
            var tag: String? = null
            val body = if (image && cached != null) cached.body
                else fetch(cached?.takeIf { it.tag.isNotEmpty() }) { tag = it }
            val hit = cached != null && tag == null && body == cached.body
            val now = System.currentTimeMillis()
            if (!hit) JSONObject(body) // reject malformed responses before persistence
            val page = if (hit) {
                cached.use(path, now, visible, image)
            } else ContentPage(tag.orEmpty(), body, now)
            disk.withLock {
                if (epoch == generation && version == session.version(module)) optional {
                    if (!image) {
                        pages.put(key, page)
                        session.checked(key, visit, page)
                    }
                    if (!volatile && hit && visible && renews(path, image)) file.setLastModified(now)
                    if (!volatile && !hit && (image || tag != null)) {
                        file.parentFile?.mkdirs()
                        encrypted.write(if (image) page.jpeg() else page.encode())
                        files.trim()
                    }
                }
            }
            page
        }
        if (epoch != generation || version != session.version(module))
            throw CancellationException("内容或会话已变化")
        if (image) coroutineContext[ImageRead]?.takeIf { it.path == path }?.created = result.created
        JSONObject(result.body)
    }

    suspend fun bitmap(owner: String, service: String, path: String, thumb: Boolean, decode: suspend () -> Bitmap): Bitmap {
        val key = "$service:$owner:$path:$thumb"
        val epoch = generation
        val now = System.currentTimeMillis()
        pictures.get(key)?.takeIf { now >= it.created && now < expiresAt(path, it.created) }?.let {
            pictures.put(key, Picture(it.value, now))
            return it.value
        }
        val read = ImageRead(path)
        val bitmap = withContext(read) { decode() }
        read.created?.let { created ->
            disk.withLock { if (generation == epoch) pictures.put(key, Picture(bitmap, created)) }
        }
        return bitmap
    }
}
