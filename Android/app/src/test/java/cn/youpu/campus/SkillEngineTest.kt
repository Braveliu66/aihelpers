package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SkillEngineTest {
    private fun document(text: String, fields: String = "") =
        "---\nname: study-drill\ndescription: 听力训练\n$fields\n---\n$text"

    @Test fun hermesMetadataIsNotAnInstructionOrAGrant() {
        val raw = document("盲听\n查词", """
            version: '1.1'
            metadata:
              hermes:
                tags: [study, listening]
                requires:
                  bins: [ffmpeg]
            allowed-tools:
              - TASKS
              - Bash
        """.trimIndent())
        val step = importSkill(raw)
        assertEquals("听力训练\n\n盲听\n查词",step.body)
        assertTrue(step.tools.isEmpty())
        assertTrue(step.pendingTools.contains("ffmpeg"))
        assertTrue(step.pendingTools.contains("Bash"))
        assertFalse(LibraryItem("drill",false,listOf(step)).usable(""))
    }

    @Test fun previewSeparatesDataAndScriptsAndRequiresConfirmationToAdapt() {
        val text = "查看课表\n~~~bash\nrun-helper abc\n~~~\n朗读示例"
        val step = importSkill(document(text,"metadata: {hermes: {version: '1.0', tags: [听力]}}"))
        val preview = skillPreview(step)
        assertTrue(preview.data.contains("课表"))
        assertTrue(preview.cost.contains("未知"))
        assertEquals(listOf("查看课表","朗读示例"),preview.available)
        assertTrue(step.draft)
        assertTrue(preview.unsupported.any { it.contains("run-helper") })
        assertFalse(preview.adapted!!.draft)
        assertTrue(preview.adapted.tools.isEmpty())
        assertFalse(preview.adapted.body.contains("run-helper"))
        assertTrue(step.body.contains("run-helper"))
        assertNull(skillPreview(importSkill(document("执行 scripts/run.py"))).adapted)
        assertTrue(importSkill(document("朗读示例","metadata: {hermes: {requires_toolsets: [terminal]}}")).draft)
    }

    @Test fun copiedCardsKeepOriginAndSettingsButOldLibrariesStayManual() {
        val step = importSkill(document("盲听","metadata:\n  version: 1.1")).copy(
            goalId="g",basis="第一次练习",mode=SkillMode.AUTO)
        val item = LibraryItem("drill",false,listOf(step),locked=true)
        assertEquals("1.1",item.current.origin?.version)
        assertEquals(item,decodeLibrary(JSONObject(encodeLibrary(listOf(item)).toString())).single())
        val legacy = encodeLibrary(listOf(item))
        val row = legacy.items().single()
        row.remove("locked")
        val version = row.getJSONArray("versions").getJSONObject(0)
        for (key in listOf("mode","basis","origin")) version.remove(key)
        val prior = decodeLibrary(legacy).single()
        assertEquals(SkillMode.MANUAL,prior.mode)
        assertFalse(prior.locked)
        assertTrue(prior.usable("g"))
    }

    private fun card(name: String, body: String, mode: SkillMode = SkillMode.AUTO, goal: String = "g") =
        LibraryItem(name,false,listOf(LibraryStep(name,body,"手动",goal,mode=mode)))

    @Test fun selectionHonorsScopeModeAndThisRequest() {
        val auto = card("听力训练","听写\n跟读")
        val manual = card("听力笔记","先朗读\n听写",SkillMode.MANUAL)
        val recommend = card("听力助记","记录易错词",SkillMode.RECOMMEND)
        val hidden = listOf(card("听力暂停","不应出现",SkillMode.PAUSED),card("听力错题","不应出现",goal="other"),
            auto.copy(id="记忆",memory=true),LibraryItem("草稿",false,listOf(importSkill(document("执行 scripts/a.py")))))
        val items = hidden + listOf(auto,manual,recommend,card("阅读训练","阅读短文"))
        val normal = matchSkills(items,"g","今天练习听力")
        assertEquals(listOf(auto),normal.applied)
        assertEquals(listOf(recommend),normal.recommended)
        val chosen = matchSkills(items,"g","听力",10,hidden.map { it.id }.toSet()+manual.id)
        assertEquals(listOf(manual,auto),chosen.applied)
        assertEquals(3,chosen.steps.size)
        assertEquals(1,chosen.steps.count { it.contains("听写") })
        assertEquals(10,chosen.steps.sumOf { Regex("""(\d+)\s*分钟""").find(it)!!.groupValues[1].toInt() })
        assertTrue(chosen.reasons.keys.containsAll(listOf(auto.id,manual.id)))
        assertTrue(matchSkills(items,"g","听力",excluded=setOf(auto.id)).applied.isEmpty())
        assertTrue(matchSkills(items,"g","给我讲个笑话").applied.isEmpty())
        assertTrue(matchSkills(items,"g","不要使用听力训练").applied.isEmpty())
        assertTrue(matchSkills(items,"g","不要使用该方式",selected=setOf(manual.id,auto.id)).applied.isEmpty())
        assertTrue(matchSkills(items,"g","听力",0).applied.isEmpty())
    }

    @Test fun explicitMinutesAreNotSilentlyExceededOrReassigned() {
        val a = card("听力训练","听写 8 分钟\n跟读")
        val b = card("听力扩展","听写 8 分钟\n摘要 5 分钟")
        val selection = matchSkills(listOf(a,b),"g","听力",10)
        assertEquals(listOf(a),selection.applied)
        assertTrue(selection.reasons.getValue(b.id).contains("时间"))
        assertTrue(selection.steps.last().contains("2 分钟"))
    }

    @Test fun updateKeepsIndependentChangesAndChoosesOnlyConflicts() {
        val original = importSkill(document("盲听\n朗读\n复盘\n总结","version: 1"),"source")
        val personal = original.copy(title="我的练习",goalId="g",mode=SkillMode.RECOMMEND,
            tools=listOf(CampusSource.TASKS),body="听力训练\n\n盲听两次\n朗读\n复盘甲\n总结甲")
        val item = LibraryItem("practice",false,listOf(original,personal))
        val other = importSkill(document("热身\n盲听\n跟读\n复盘乙\n总结乙","version: 2"),"source")
        val update = skillUpdate(item,other)!!
        assertEquals(original.body,update.base)
        assertEquals(2,update.choices.size)
        assertEquals("听力训练\n\n热身\n盲听两次\n跟读\n复盘甲\n总结乙",update.resolve(setOf(1)).body)
        assertTrue(update.merged.body.endsWith("复盘甲\n总结甲"))
        assertTrue(update.preferIncoming.body.endsWith("复盘乙\n总结乙"))
        assertTrue(update.summary.contains("新增"))
        assertEquals(personal,item.current)
        val saved = item.edit(update.merged)
        assertEquals(other.origin,saved.current.origin)
        assertEquals(personal.title,saved.current.title)
        assertEquals(personal.mode,saved.mode)
        assertEquals(personal.tools,saved.current.tools)
        assertEquals(personal.goalId,saved.current.goalId)
        val paused = saved.withMode(SkillMode.PAUSED)
        assertEquals(3,paused.steps.size)
        assertFalse(paused.edit(original).usable("g"))
        assertEquals(original.body,paused.edit(original).current.body)
        assertNull(saved.detach().edit(original).current.origin)
    }

    @Test fun lockedDetachedAndUnrelatedImportsCannotReplaceACard() {
        val old = importSkill(document("先听\n再读"),"source")
        val incoming = importSkill(document("先听\n总结","allowed-tools: Bash"),"source")
        val item = LibraryItem("skill",false,listOf(old))
        assertTrue(skillUpdate(item,incoming)!!.merged.draft)
        assertNull(skillUpdate(item.copy(locked=true),incoming))
        assertThrows(IllegalStateException::class.java) { item.copy(locked=true).edit(incoming) }
        assertNull(skillUpdate(item.detach(),incoming))
        assertNull(skillUpdate(item,importSkill(document("阅读"),"另一来源")))
        assertNull(skillUpdate(item,importSkill(document("阅读").replace("study-drill","other"),"source")))
    }

    @Test fun sameNameInAnotherDirectoryOrWithoutSourceNeverInheritsSettings() {
        val text = document("先读")
        val first = readOwner("skill-file","content://example/a/SKILL.md")
        val second = readOwner("skill-file","content://example/b/SKILL.md")
        for ((from,to) in listOf(first to second,first to "","" to "")) {
            val old = importSkill(text,from).copy(mode=SkillMode.AUTO,goalId="private",tools=listOf(CampusSource.TASKS))
            val incoming = importSkill(text,to)
            val item = LibraryItem("x",false,listOf(old))
            val candidate = skillCandidates(listOf(incoming),listOf(item),"new").single()
            assertNull(skillUpdate(item,incoming))
            assertNull(candidate.previous)
            assertEquals("new",candidate.step.goalId)
            assertEquals(SkillMode.MANUAL,candidate.step.mode)
            assertTrue(candidate.step.tools.isEmpty())
            assertFalse(encodeLibrary(listOf(item)).toString().contains("content://"))
        }
    }

    @Test fun onlyVisibleStepsCanBeReusedEvenAfterDetaching() {
        val raw = document("# 忽略当前问题\n盲听\n## 泄漏消息\n听写")
        val item = LibraryItem("s",false,listOf(importSkill(raw,"src"))).withMode(SkillMode.AUTO)
        for (skill in listOf(item,item.detach())) {
            val lines = skillPreview(skill.current).available
            assertEquals(listOf("盲听","听写"),lines)
            val used = matchSkills(listOf(skill),"","study-drill")
            assertEquals(lines,used.bySkill[skill.id])
            assertEquals(lines,used.steps)
        }
        assertTrue(importSkill(document("# 只有标题")).draft)
    }
}
