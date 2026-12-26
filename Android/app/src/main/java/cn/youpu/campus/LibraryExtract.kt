package cn.youpu.campus

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.StringReader
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

internal const val LIBRARY_TEXT_LIMIT = 256 * 1024
private const val MAX_XML = 8 * 1024 * 1024
private val slide = Regex("ppt/slides/slide([0-9]+)\\.xml")

// 解析失败不影响原件保存。文档中的外链、脚本及嵌入对象不参与索引。
internal fun extractLibraryText(name: String, input: InputStream): String = try {
    when (val ext = name.substringAfterLast('.', "").lowercase()) {
        "docx", "pptx" -> officeText(input, ext == "docx")
        "txt", "md", "markdown", "csv", "tsv", "json", "log", "kt", "py", "java", "cpp", "c" -> {
            val bytes = ByteArray(LIBRARY_TEXT_LIMIT * 4)
            val count = input.readChunk(bytes)
            val text = if (count >= 2 && (bytes[0] == (-1).toByte() && bytes[1] == (-2).toByte() ||
                        bytes[0] == (-2).toByte() && bytes[1] == (-1).toByte())) {
                String(bytes, 0, count, Charsets.UTF_16)
            } else {
                val utf = String(bytes, 0, count, Charsets.UTF_8).removePrefix("\uFEFF")
                if ('\uFFFD' in utf.take(LIBRARY_TEXT_LIMIT)) String(bytes, 0, count, charset("GB18030")) else utf
            }
            text.take(LIBRARY_TEXT_LIMIT).replace('\u0000', ' ')
        }
        else -> ""
    }
} catch (_: Exception) { "" }

internal fun InputStream.readChunk(bytes: ByteArray): Int {
    var count = 0
    while (count < bytes.size) {
        val n = read(bytes, count, bytes.size - count)
        if (n < 0) break
        count += n
    }
    return count
}

private fun officeText(input: InputStream, word: Boolean): String {
    val pages = sortedMapOf<Int, String>()
    val buffer = ByteArray(16 * 1024)
    var inflated = 0
    var entries = 0
    var remaining = LIBRARY_TEXT_LIMIT
    ZipInputStream(input.buffered()).use { zip ->
        while (remaining > 0) {
            val name = zip.nextEntry?.name ?: break
            require(++entries <= 2048)
            val page = if (word) 1.takeIf { name == "word/document.xml" }
                else slide.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()
            val xml = if (page != null) ByteArrayOutputStream() else null
            // 即使是不采纳的压缩项，也按实际读出的字节计入解压上限。
            while (true) {
                val n = zip.read(buffer)
                if (n < 0) break
                inflated += n
                require(inflated <= 32 * 1024 * 1024)
                if (xml != null) {
                    require(xml.size() + n <= MAX_XML)
                    xml.write(buffer, 0, n)
                }
            }
            if (page != null) {
                val text = documentText(xml!!.toString("UTF-8"), remaining)
                pages[page] = text
                remaining -= text.length + 1
                if (word) break
            }
        }
    }
    return pages.values.joinToString("\u000c").take(LIBRARY_TEXT_LIMIT)
}

private fun documentText(xml: String, limit: Int): String {
    // 固定字符流，拒绝 DTD，防止实体展开及外部读取。
    require("<!DOCTYPE" !in xml && "<!ENTITY" !in xml)
    val text = StringBuilder()
    val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
    parser.parse(InputSource(StringReader(xml.removePrefix("\uFEFF"))), object : DefaultHandler() {
        private var reading = false
        override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))
        override fun startElement(uri: String?, local: String, name: String?, attrs: Attributes?) {
            reading = local == "t"
            if (local == "br" && text.length < limit) text.append('\n')
        }
        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (reading) text.append(ch, start, minOf(length, limit - text.length))
        }
        override fun endElement(uri: String?, local: String, name: String?) {
            reading = false
            if (local == "p" && text.length < limit) text.append('\n')
        }
    })
    return text.toString().trim()
}
