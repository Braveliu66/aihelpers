package cn.youpu.campus

import android.content.Context
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal fun archiveName(value: String) = value.map {
    if (it.isISOControl() || it in "\\/:*?\"<>|") '_' else it
}.joinToString("").trim(' ','.').take(200).ifBlank { "原件" }

internal suspend fun JournalSession.writeArchive(context: Context, selected: List<ExportItem>,
    valid: () -> Boolean, open: () -> OutputStream): Int {
    require(selected.isNotEmpty() && selected.distinctBy { it.kind to it.id }.size == selected.size)
    check(valid())
    val missing = mutableListOf<String>()
    val entries = JSONArray()
    ZipOutputStream(open().buffered()).use { zip ->
        fun text(path: String, body: String) {
            check(valid())
            zip.putNextEntry(ZipEntry(path))
            zip.write(body.toByteArray())
            zip.closeEntry()
        }
        for ((i,item) in selected.withIndex()) {
            check(valid())
            val dir = item.kind.label + "/" + (i+1)
            val body = read { privateText(listOf(item)) { entry(it) } }
            text("$dir.md","# " + item.label + "\n\n" + body)
            val originals = when (item) {
                is ExportItem.Task -> item.files
                is ExportItem.Growth -> listOf(OriginalFile(item.record.proof,item.record.hash))
                is ExportItem.Document -> listOf(OriginalFile(item.doc.fileName,item.doc.sha256))
                else -> emptyList()
            }.filter { it.hash.isNotEmpty() }
            val paths = JSONArray()
            for ((j,file) in originals.withIndex()) {
                val path = dir + "/原件-" + (j+1) + "-" + archiveName(file.name)
                val bytes = if (item is ExportItem.Task) read { loadAttachment(file.hash) } else null
                val source = when (item) {
                    is ExportItem.Growth -> item.record.files(context,owner)
                    is ExportItem.Document -> LibraryFiles(context,owner)
                    else -> null
                }
                // 逐块核对本机原件后才创建条目，避免把缺失的附件写成空文件。
                try {
                    if (source != null) source.upload(file.hash,object : OutputStream() {
                        override fun write(b: Int) = Unit
                        override fun write(b: ByteArray, off: Int, len: Int) = Unit
                    }) else checkNotNull(bytes)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { missing.add(path); continue }
                check(valid())
                zip.putNextEntry(ZipEntry(path))
                if (source != null) source.upload(file.hash,zip) else zip.write(requireNotNull(bytes))
                zip.closeEntry()
                paths.put(path)
            }
            entries.put(JSONObject().put("path","$dir.md").put("originals",paths))
        }
        text("说明.md","# 问小懂个人资料\n\n未加密的本机备份。未取得原件 " + missing.size + " 份。\n\n" + missing.joinToString("\n"))
        text("manifest.json",JSONObject().put("version",1).put("created",Instant.now().toString())
            .put("entries",entries).put("missing",JSONArray(missing)).toString(2))
        check(valid())
    }
    return missing.size
}
