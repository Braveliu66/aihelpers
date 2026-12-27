package cn.youpu.campus

import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LongMemoryTest {
    private val day = LocalDate.of(2026,12,27)
    private val chat = MemorySource.CHAT
    private val journal = MemorySource.JOURNAL
    private val policy = MemoryPolicy(true,history=setOf(journal),ongoing=setOf(chat),model=true)
    private val empty = MemoryBook(policy)
    private val first = MemoryEvidence("1",chat,"我喜欢晚上学习。今天去了食堂。","g",day)
    private val diary = first.copy(source=journal,text="我喜欢晚上学习")
    private fun MemoryBook.add(vararg rows: MemoryEvidence,history: Boolean=false) =
        learn(rows.toList(),history,day)
    private fun MemoryBook.study(whenDay: LocalDate=day) = select("学习怎么安排","g",today=whenDay)
    private fun MemoryBook.saveLoad() = decodeMemory(JSONObject(encodeMemory(this).toString()))

    @Test fun consentScopeAndRelevanceAreCheckedBeforeUse() {
        assertEquals(MemoryBook(),MemoryBook().add(first))
        assertEquals(empty,empty.add(first,history=true).add(diary).add(first.copy(source=MemorySource.MOOD)))
        val local = empty.configure(policy.copy(model=false)).add(first)
        assertTrue(local.study().isEmpty())
        assertEquals("我喜欢晚上学习",local.select("学习","g",today=day,localOnly=true).single().text)
        val book = local.configure(policy)
        assertTrue(book.select("学习",today=day).isEmpty())
        assertTrue(book.select("学习","another",today=day).isEmpty())
        assertTrue(book.select("天气","g",today=day).isEmpty())
        assertTrue(book.select("学习","g",setOf(book.study().single().id),today=day).isEmpty())
        assertFalse(encodeMemory(book).toString().contains("食堂"))
    }

    @Test fun onlyPlainSelfReportsBecomeUsable() {
        val rows = listOf("我喜欢在图书馆学习","我习惯早上复习","我是大二学生",
            "我患有哮喘","我可能喜欢读书","我喜欢学习时记录病情","我喜欢喝茶吗？",
            "昨晚我复习了英语","朋友说我喜欢画画","角色扮演：我是大三学生","我喜欢把密码设为123456")
        val book = empty.learn(rows.mapIndexed { index, text -> first.copy(id="$index",text=text) } +
            first.copy(id="inference",text="我喜欢唱歌",inferred=true),today=day)
        val active = book.entries.filter { book.status(it,day)=="生效中" }
        assertEquals(rows.take(3).toSet(),active.map { it.text }.toSet())
        assertEquals(3,active.map { it.kind }.distinct().size)
        val pending = book.entries.filter { book.status(it,day)=="待确认" }
        assertEquals(rows.slice(3..5).toSet()+"我喜欢唱歌",pending.map { it.text }.toSet())
        assertFalse(encodeMemory(book).toString().contains("123456"))
    }

    @Test fun deletionKeepsOnlyIndependentOrStillSupportedContent() {
        val all = empty.add(first).add(diary,history=true)
        assertEquals(2,all.study().single().refs.size)
        val pruned = all.pruneSources(chat,emptySet())
        val entry = pruned.study().single()
        assertEquals(journal,entry.refs.single().source)
        assertEquals(empty,pruned.removeSource(journal,diary.id))
        val saved = pruned.confirm(entry.id,"我喜欢上午学习","other",null,day)
            .removeSource(journal,diary.id).configure(policy.copy(history=emptySet()))
        assertTrue(saved.study().isEmpty())
        assertTrue(saved.select("学习","other",today=day).single().independent)
        assertTrue(saved.entries.single().refs.isEmpty())
    }

    @Test fun reauthorizingDoesNotSilentlyRestorePreviousEvidence() {
        val all = empty.add(first).add(diary,history=true)
        val revoked = all.configure(policy.copy(history=emptySet()))
        assertEquals(chat,revoked.study().single().refs.single().source)
        val single = revoked.removeSource(chat,first.id)
        assertFalse(single.canConfirm(single.entries.single()))
        val again = single.saveLoad().configure(policy).add(diary,history=true)
        assertTrue(again.study().isEmpty())
        val entry = again.entries.single()
        assertTrue(again.canResume(entry,day))
        assertEquals(1,again.resume(entry.id,day).study().size)
        assertTrue(all.configure(MemoryPolicy()).configure(policy).study().isEmpty())
        assertTrue(all.pause(entry.id).add(first).study().isEmpty())
    }

    @Test fun reviewingTheSameSourceThroughAnotherGrantStillRequiresRestoringIt() {
        val old = empty.add(first)
        val history = old.configure(policy.copy(ongoing=emptySet(),history=setOf(chat))).add(first,history=true)
        val item = history.entries.single()
        assertTrue(history.study().isEmpty())
        assertTrue(history.canResume(item,day))
        val restored = history.resume(item.id,day).study().single()
        assertTrue(restored.refs.single().history)
        assertFalse(restored.independent)
    }

    @Test fun temporaryReplacementExpiresWithoutRevivingOldPreference() {
        val old = empty.add(first)
        val next = first.copy(id="2",text="本学期我改为早上学习")
        val uncertain = old.add(next)
        assertEquals(1,uncertain.entries.count { it.reason.isNotEmpty() })
        assertEquals(old.study(),uncertain.study())
        val until = day.plusWeeks(3)
        val current = old.add(next.copy(until=until)).saveLoad()
        assertEquals(2,current.entries.size)
        assertTrue(current.study(until).single().text.contains("早上"))
        assertTrue(current.study(until.plusDays(1)).isEmpty())
        assertTrue(current.review("学习","g",until.plusDays(1)).isNotEmpty())
        assertTrue(old.add(first.copy(id="3",text="这周我喜欢早上学习")).study(day.plusDays(1)).isEmpty())
    }

    @Test fun conflictsWaitForExplicitResolution() {
        val old = empty.add(first)
        val book = old.add(first.copy(id="2",text="我喜欢早上学习"))
        val pending = book.entries.single { it.reason.isNotBlank() }
        assertEquals(old.study(),book.study())
        assertFalse(book.canResume(pending,day))
        assertTrue(book.select("学习","g",important=true,today=day).isEmpty())
        assertEquals(pending.text,book.confirm(pending.id,pending.text,"g",null,day).study().single().text)
    }

    @Test fun importsNeverOverrideLocalInformationEvenWithDeadlines() {
        val granted = policy.copy(history=setOf(MemorySource.IMPORT))
        val old = empty.configure(granted).add(first)
        val remote = diary.copy(source=MemorySource.IMPORT,text="本周我喜欢早上学习")
        val older = remote.copy(id="past",text="我喜欢喝茶",date=day.minusDays(90))
        val book = old.add(remote,older,history=true)
        assertEquals(old.study(),book.study())
        assertEquals(2,book.entries.count { it.reason.isNotEmpty() })
        assertEquals(book,book.add(remote,older,history=true))
    }

    @Test fun ordinaryEquivalentSourcesCanStillBeUsedAfterRevokingOne() {
        val book = empty.add(first).add(diary.copy(text="我偏好晚上学习"),history=true)
        assertEquals(1,book.entries.size)
        val available = book.configure(policy.copy(ongoing=emptySet())).study().single()
        assertEquals(journal,available.refs.single().source)
        val opposite = empty.add(first).add(diary.copy(text="我不喜欢晚上学习"),history=true)
        assertEquals(1,opposite.entries.count { it.reason == "信息冲突" })
    }

    @Test fun onlyOldHabitsNeedReviewForImportantPlans() {
        val book = empty.add(first,first.copy(id="2",text="我习惯在图书馆学习"))
        val later = day.plusYears(1)
        assertEquals(2,book.study(later).size)
        assertTrue(book.select("学习","g",important=true,today=later).single().text.contains("晚上"))
        assertTrue(book.review("学习","g",later).single().text.contains("图书馆"))
        assertEquals(2,book.learn(listOf(first.copy(id="3",text="我习惯在图书馆学习",date=later)),today=later)
            .select("学习","g",important=true,today=later).size)
    }

    @Test fun unspecifiedGoalOnlyBecomesGeneralWithExplicitConsent() {
        val local = empty.add(first.copy(goalId=""))
        val item = local.entries.single()
        assertTrue(local.study().isEmpty())
        assertTrue(local.confirm(item.id,item.text,"",null,day).study().isEmpty())
        val general = local.confirm(item.id,item.text,"",null,day,general=true).saveLoad()
        assertTrue(general.study().single().independent)
        assertTrue(general.entries.single().general)
    }

    @Test fun revisedEvidenceRetainsOnlyWholeMatchingSentences() {
        val item = empty.add(first).entries.single()
        assertTrue(item.supportsEvidence("我偏好晚上学习。天气很好。"))
        assertFalse(item.supportsEvidence("我喜欢晚上学习吗？"))
        assertFalse(item.supportsEvidence("我不喜欢晚上学习。"))
        assertFalse(item.supportsEvidence("我没有说过我喜欢晚上学习。"))
        assertFalse(item.supportsEvidence("“我喜欢晚上学习”"))
        val row = first.copy(text="我喜欢晚上学习。今天去了食堂。")
        assertEquals("我喜欢晚上学习",row.onlyNewText(listOf("我喜欢晚上学习吗？","今天去了食堂")).text)
        assertTrue(row.onlyNewText(listOf(first.text)).text.isEmpty())
    }

    @Test fun aScopedExceptionNeverOverridesOtherGoalsOrFallsBackOnExpiry() {
        val local = empty.add(first.copy(goalId=""))
        val item = local.entries.single()
        val general = local.confirm(item.id,item.text,"",null,day,general=true)
        val scoped = general.add(first.copy(id="2",text="本周改为早上学习"))
        assertTrue(scoped.study().single().text.contains("早上"))
        assertTrue(scoped.select("学习","other",today=day).single().text.contains("晚上"))
        assertTrue(scoped.study(day.plusDays(1)).isEmpty())
    }

    @Test fun aCommonPronounDoesNotMakeSensitiveBackgroundRelevant() {
        val pending = empty.add(first.copy(text="我的家庭有困难"))
        val item = pending.entries.single()
        val book = pending.confirm(item.id,item.text,"g",null,day)
        assertTrue(book.select("我的学习计划","g",today=day).isEmpty())
        assertEquals(item.text,book.select("我的家庭情况","g",today=day).single().text)
    }

    @Test fun unknownDatesAndSensitiveOrInferredRecordsNeedReviewAfterReload() {
        val initial = empty.configure(policy.copy(history=MemorySource.entries.toSet()))
        val book = initial.add(first.copy(date=LocalDate.ofEpochDay(0)),
            first.copy(source=MemorySource.MOOD,text="当日心情 · 开心",inferred=true),
            first.copy(source=MemorySource.IMPORT,text="我喜欢喝茶",inferred=true),history=true)
        assertEquals(3,book.entries.size)
        assertEquals(book,book.saveLoad())
        assertTrue(book.entries.all { book.status(it,day) == "待确认" })
        assertTrue(book.study().isEmpty())
    }

    @Test fun historicalChangesDoNotReplaceNewerEvidence() {
        val active = empty.add(first)
        val old = active.add(diary.copy(date=day.minusWeeks(2),text="我喜欢早上学习",until=day.plusDays(2)),history=true)
        assertEquals(active.study(),old.study())
        val paused = active.pause(active.entries.single().id)
        assertTrue(paused.add(first.copy(id="other")).study().isEmpty())
    }

    @Test fun anEditedMemoryCannotComeBackWithEitherSummary() {
        val old = empty.add(first)
        val id = old.entries.single().id
        val corrected = first.copy(id="edited",text="我喜欢下午学习")
        val edited = old.confirm(id,corrected.text,"g",null,day)
        assertEquals(edited,edited.add(first))
        assertTrue(edited.forget(id).saveLoad().add(first,corrected).entries.isEmpty())
    }

    @Test fun forgetSurvivesReloadAndSkipsOnlyRelatedFragmentsAcrossGoals() {
        val another = first.copy(id="2",goalId="h",text="我偏好晚上学习。我喜欢听音乐。")
        val old = empty.add(first,another)
        val entry = old.study().single()
        assertEquals(2,old.related(entry.id).size)
        val forgotten = old.forget(entry.id)
        assertFalse(encodeMemory(forgotten).toString().contains("晚上"))
        val book = forgotten.saveLoad().add(first,another,first.copy(id="reimport"))
        assertEquals(forgotten,book)
        assertEquals("我喜欢听音乐",book.entries.single().text)
        val restored = book.configure(policy.copy(history=setOf(journal,MemorySource.IMPORT)))
        assertEquals(restored,restored.add(diary,diary.copy(id="external",source=MemorySource.IMPORT,
            text="我偏好晚上学习"),history=true))
    }
}
