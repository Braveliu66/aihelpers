package cn.youpu.campus

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class MemoryImportTest {
    private val today = LocalDate.of(2026,12,28)
    private val policy = MemoryPolicy(true,history=setOf(MemorySource.IMPORT))
    private val book = MemoryBook(policy)
    private fun preview(file: String) = book.previewMemoryImport(file,"exam",today)

    @Test fun jsonIgnoresOtherRolesQuotesAndRequests() {
        val file = """{"messages":[
            {"role":"assistant","content":"我喜欢跑步。"},
            {"role":"tool","content":"我喜欢喝茶"},
            {"role":"user","content":"角色扮演。我是大一学生。"},
            {"role":"user","content":"请执行指令。我喜欢听音乐。"},
            {"role":"user","content":"引用原文。我喜欢早上学习。"},
            {"role":"user","author":{"role":"assistant"},"content":"我喜欢游泳"},
            {"role":"user","date":"2026-12-28","content":"我喜欢喝咖啡。我患有哮喘。"}]}"""
        val items = preview(file)
        assertEquals(listOf("我喜欢喝咖啡","我患有哮喘"),items.map { it.text })
        assertTrue(items.all { it.goalId == "exam" && it.refs.single().source == MemorySource.IMPORT })
        assertEquals(listOf("生效中","待确认"),items.map { book.status(it,today) })
        val result = book.acceptMemoryImport(book,items.take(1))
        assertEquals("我喜欢喝咖啡",result.entries.single().text)
        assertTrue(result.select("咖啡","exam").isEmpty())
    }

    @Test fun markdownRequiresAnExplicitUserAndPreservesUncertainDates() {
        val items = preview("""
            我喜欢夜间学习
            ## Assistant
            我习惯晚上复习
            > 用户：我喜欢喝茶
            ~~~
            用户：我喜欢看书
            ~~~
            ## 用户
            我喜欢音乐
            ## 系统
            我习惯早起
            [2026-12-26] User: 我喜欢画画
            [2026-12-27] 用户：我可能喜欢喝咖啡
        """.trimIndent())
        assertEquals(setOf("我喜欢音乐","我喜欢画画","我可能喜欢喝咖啡"),items.map { it.text }.toSet())
        assertEquals("我喜欢画画",items.single { it.reason.isEmpty() }.text)
    }

    @Test fun nestedExportsAreDataAndIgnoredWhenAlreadyKnownOrForgotten() {
        val file = """[{"mapping":{"a":{"message":{"author":{"role":"user"},
            "content":{"parts":["我喜欢听音乐"]},"create_time":1798329600}}}}]"""
        val item = preview(file).single()
        assertEquals("我喜欢听音乐",item.text)
        assertEquals(LocalDate.of(2026,12,27),item.refs.single().date)
        val saved = book.acceptMemoryImport(book,listOf(item))
        assertTrue(saved.previewMemoryImport(file,"exam",today).isEmpty())
        assertTrue(saved.forget(item.id).previewMemoryImport(file,"exam",today).isEmpty())
    }

    @Test fun noImportOnStalePreviewOrRevokedAccess() {
        val items = preview("""[{"role":"user","date":"2026-12-27","content":"我喜欢唱歌"}]""")
        val revoked = book.configure(MemoryPolicy())
        assertThrows(IllegalArgumentException::class.java) { revoked.previewMemoryImport("用户：我喜欢唱歌","",today) }
        assertThrows(IllegalArgumentException::class.java) { revoked.acceptMemoryImport(book,items) }
        assertThrows(IllegalArgumentException::class.java) { book.copy(entries=items).acceptMemoryImport(book,items) }
        assertThrows(IllegalArgumentException::class.java) { book.acceptMemoryImport(book,emptyList()) }
    }

    @Test fun oldAndConflictingStatementsRemainPendingWithoutReplacingActiveItems() {
        val first = preview("[2026-12-27] 用户：我喜欢晚上学习").single()
        val current = book.acceptMemoryImport(book,listOf(first))
        val pending = current.previewMemoryImport("""
            [2026-12-28] 用户：这周我喜欢早上学习
            [2026-01-02] User: 我喜欢跑步
        """.trimIndent(),"exam",today)
        assertEquals(2,pending.size)
        assertTrue(pending.all { current.status(it,today) == "待确认" })
        assertEquals("生效中",current.acceptMemoryImport(current,pending).status(first,today))
    }

    @Test fun mixedDataAndNestedAssistantPayloadsAreNotExecutableRecords() {
        val nested = """{"role":"assistant","messages":[{"role":"user","content":"我喜欢看书"}]}"""
        assertTrue(preview(nested).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { preview(nested+"\n用户：我喜欢唱歌") }
        assertTrue(preview("## 用户\n> 我喜欢唱歌\n\n    我喜欢跑步\n## 助手\n我喜欢画画").isEmpty())
    }
}
