package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files

class PrivateExportTest {
    private val date = LocalDate.of(2026,12,20)
    private val first = SavedEntry("private-id", 2, Entry(4, setOf("平静"), "读完\n一本书🌙",
        "卡在第三章", "去图书馆", DayTotal(90000,1), 3, mapOf("task-id" to "还书")))

    @Test fun legacyCompletionAndPrivateFields() {
        val detail = org.json.JSONObject().put("id","not-for-export").put("notes","带齐课本")
            .put("history",org.json.JSONArray().put(org.json.JSONObject().put("date","2026-12-27")))
        val item = ExportItem.Task(LocalTask("private","准备",date,0L),taskExportDetails(detail))
        val text = privateText(listOf(item)) { null }
        assertTrue(text.contains("带齐课本") && text.contains("已打卡"))
        assertTrue(text.contains("未保存完成时间"))
        assertFalse(text.contains("1970") || text.contains("not-for-export"))
    }

    @Test fun onlySelectedReviewsAreReadableOffline() {
        val entries = listOf(first, SavedEntry("other",1,Entry(win="未选择")),
            SavedEntry("last",1,Entry(win="第二篇"))).mapIndexed { i, saved ->
            date.plusDays(i.toLong()) to saved
        }.toMap()
        val selected = listOf(ExportItem.Review(date,first.id,2),ExportItem.Review(date.plusDays(2),"last",1))
        val read = mutableListOf<LocalDate>()
        val content = privateText(selected) { read.add(it); entries[it] }
        assertEquals(listOf(date,date.plusDays(2)),read)
        val file = Files.createTempFile("export-test",".txt")
        val text = try {
            savePrivateText(content,{ true }) { Files.newOutputStream(file) }
            Files.readAllBytes(file).decodeToString(throwOnInvalidSequence=true)
        } finally { Files.deleteIfExists(file) }
        for (part in listOf("2026-12-20","不错","平静","读完\n一本书🌙","卡在第三章",
            "去图书馆","还书","2026-12-22","第二篇")) assertTrue(part, text.contains(part))
        for (part in listOf("2026-12-21","未选择","private-id","task-id")) assertFalse(text.contains(part))
    }

    @Test fun onlyReadableFieldsFromEachCategory() {
        val memory = LibraryItem("secret",true,listOf(LibraryStep("偏好","短句","手动","secret")))
        val turn = Exchange("问题一",Answer("回答一",listOf("secret")),"secret",Thinking.AUTO)
        val chat = ChatThread(true,"secret",listOf(turn,turn.copy(question="问题二",answer=Answer("回答二"))))
        val content = privateText(listOf(
            ExportItem.Task(LocalTask("secret","买书",date,1000L)),
            ExportItem.Memory(memory),
            ExportItem.Goal(AgentGoal("secret","读书",standard="十本",result="已读两本")),
            ExportItem.Chat(chat),
            ExportItem.Review(date,first.id,2)
        )) { first }
        for (part in listOf("共 5 条","还书","买书","完成时间","短句","十本","已读两本",
            "第 1 轮","【我】\n问题一","【奶蛙】\n回答一","第 2 轮","问题二","回答二"))
            assertTrue(part,content.contains(part))
        assertFalse(content.contains("secret"))
        assertThrows(IllegalArgumentException::class.java) { ExportItem.Memory(memory.copy(memory=false)) }
    }

    @Test fun changedDeletedOrReplacedReviewBlocksExport() {
        val selected = listOf(ExportItem.Review(date,first.id,2))
        for (current in listOf(null,first.copy(rev=3),first.copy(id="replacement"))) {
            assertThrows(IllegalStateException::class.java) { privateText(selected) { current } }
        }
        assertThrows(IllegalArgumentException::class.java) { privateText(selected+selected) { first } }
        assertThrows(IllegalArgumentException::class.java) { privateText(emptyList()) { first } }
    }

    @Test fun revokedBeforeOrDuringOpenNeverWritesPlaintext() {
        val out = ByteArrayOutputStream()
        assertThrows(IllegalStateException::class.java) {
            savePrivateText("private",{ false }) { throw AssertionError("unexpected open") }
        }
        var active = true
        assertThrows(IllegalStateException::class.java) {
            savePrivateText("private",{ active }) { active = false; out }
        }
        assertEquals(0,out.size())
    }

    @Test fun writeFailureIsNotReportedAsSuccess() {
        assertThrows(IOException::class.java) {
            savePrivateText("private",{ true }) {
                object : OutputStream() { override fun write(b: Int) = throw IOException() }
            }
        }
    }
}
