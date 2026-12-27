package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

private val unknownDay = LocalDate.ofEpochDay(0)
internal fun LocalDate.importDateLabel() = if (this == unknownDay) "日期不明" else toString()
private val authors = setOf("user","human","you","用户","本人","我")
private val speaker = Regex("""^(?:#{1,6}\s+)?(?:\[(\d{4}-\d{2}-\d{2})]\s*)?([^:：\s]{1,24})\s*(?:[:：]\s*(.*))?$""")

private fun importDay(value: Any?) = runCatching {
    when (value) {
        is Number -> {
            val time = value.toLong()
            val instant = if (time > 100000000000L) Instant.ofEpochMilli(time) else Instant.ofEpochSecond(time)
            instant.atOffset(ZoneOffset.ofHours(8)).toLocalDate()
        }
        is String -> LocalDate.parse(value.take(10))
        else -> unknownDay
    }
}.getOrDefault(unknownDay)

private fun readMarkdown(file: String, add: (String,LocalDate) -> Unit) {
    val body = StringBuilder()
    var day = unknownDay
    var user = false
    var fence = ""
    fun flush() {
        if (user && body.isNotBlank()) add(body.toString(),day)
        body.clear()
        user = false
    }
    for (raw in file.lineSequence()) {
        val line = raw.trim()
        if (fence.isNotEmpty()) {
            if (line.startsWith(fence)) fence = ""
            continue
        }
        if (line.startsWith("```") || line.startsWith("~~~")) {
            flush()
            fence = line.take(3)
            continue
        }
        if (line.startsWith('>') || raw.startsWith("    ") || raw.startsWith('\t')) {
            flush()
            continue
        }
        val match = speaker.matchEntire(line)
        if (line.startsWith('#') || match != null && (':' in line || '：' in line)) {
            flush()
            if (match == null || match.groupValues[2].lowercase() !in authors) continue
            day = importDay(match.groupValues[1])
            user = true
            body.appendLine(match.groupValues[3])
        } else if (user) body.appendLine(line)
    }
    flush()
}

private fun readMessages(file: String, add: (String,LocalDate) -> Unit) {
    fun message(row: JSONObject) {
        val roles = listOfNotNull(row.opt("role"),row.optJSONObject("author")?.opt("role"))
        if (roles.isEmpty() || roles.any { it !is String || it.lowercase() !in authors }) return
        val content = row.opt("content")
        val text = when (content) {
            is String -> content
            is JSONObject -> {
                val parts = content.optJSONArray("parts") ?: return
                List(parts.length()) { parts.opt(it) as? String ?: return }.joinToString("\n")
            }
            else -> return
        }
        add(text,importDay(row.opt("date") ?: row.opt("created_at") ?: row.opt("create_time") ?: row.opt("timestamp")))
    }
    fun conversation(row: JSONObject) {
        val messages = row.optJSONArray("messages")
        val mapping = row.optJSONObject("mapping")
        when {
            row.has("role") || row.has("author") -> message(row)
            messages != null -> for (i in 0 until messages.length()) messages.optJSONObject(i)?.let(::message)
            mapping != null -> for (key in mapping.keys()) mapping.optJSONObject(key)?.optJSONObject("message")?.let(::message)
        }
    }
    val reader = JSONTokener(file)
    when (val root = reader.nextValue()) {
        is JSONObject -> conversation(root)
        is JSONArray -> for (i in 0 until root.length()) root.optJSONObject(i)?.let(::conversation)
        else -> throw IllegalArgumentException()
    }
    require(reader.nextClean() == '\u0000')
}

internal fun MemoryBook.previewMemoryImport(file: String, goal: String, today: LocalDate): List<MemoryEntry> {
    require(policy.permits(MemorySource.IMPORT,true))
    val raw = file.removePrefix("\uFEFF").trim()
    require(raw.isNotEmpty() && '\u0000' !in raw)
    val rows = mutableListOf<MemoryEvidence>()
    fun add(text: String, day: LocalDate) {
        val value = text.trim()
        if (value.isEmpty() || "```" in value || "~~~" in value) return
        val id = UUID.nameUUIDFromBytes("$day\n$value".toByteArray()).toString()
        rows += MemoryEvidence(id,MemorySource.IMPORT,value,goal,day)
    }
    val datedSpeaker = speaker.matchEntire(raw.lineSequence().first())?.groups?.get(1) != null
    if (raw.startsWith('{') || raw.startsWith('[') && !datedSpeaker) readMessages(raw,::add)
    else readMarkdown(raw,::add)
    // 只保留 learn 产生的新增候选。预览不改动现有记忆，也不保留原始消息。
    return learn(rows,history=true,today=today).entries.drop(entries.size)
}

internal fun MemoryBook.acceptMemoryImport(expected: MemoryBook, selected: List<MemoryEntry>): MemoryBook {
    require(this == expected && policy.permits(MemorySource.IMPORT,true) && selected.isNotEmpty())
    require(selected.all { item -> item.refs.isNotEmpty() && item.refs.all { it.source == MemorySource.IMPORT && it.history } &&
        item.facts.none { it in forgotten } })
    return copy(entries=entries+selected)
}
