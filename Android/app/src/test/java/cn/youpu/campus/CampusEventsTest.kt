package cn.youpu.campus

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class CampusEventsTest {
    private val now = LocalDateTime.parse("2026-12-28T08:00")
    private val slot = EventSession("am",now.plusHours(1),now.plusHours(3))
    private val me = EventIdentity("海洋学院","2026级")
    private val science = EventScope(listOf("海洋学院"),listOf("2026级"))
    private val benefit = EventBenefit("innovation","1","学分",scope=science)
    private val event = CampusEvent(id="a",title="潮间带观测",sessions=listOf(slot),benefits=listOf(benefit))
    private val prefs = EventPrefs(goals=listOf(EventGoal("culture","2","次"),EventGoal("innovation","1","学分")))
    private fun rank(e: CampusEvent, who: EventIdentity = me, p: EventPrefs = prefs, agenda: EventAgenda = EventAgenda()) =
        eventChoices(listOf(e),who,p,agenda,now).single()

    @Test fun localPreviewRanksAllThreeGoalsWithoutClaimingSchoolApproval() {
        val today = now.toLocalDate()
        val examples = localEventExamples(today,today)
        assertEquals(3,examples.size)
        assertTrue(examples.all { it.localExample && !it.verified && !it.creditVerified && it.title.contains("测试") })
        for ((kind,unit) in mapOf("culture" to "学分","innovation" to "学分","volunteer" to "小时")) {
            val target = EventPrefs(goals=listOf(EventGoal(kind,"1",unit)))
            val ranked = eventChoices(examples,me,target,EventAgenda(),now)
            assertTrue(ranked.first().goalMatch)
            assertEquals(kind,ranked.first().event.benefits.single().type)
            assertTrue(eventPrompt(ranked).contains("模拟"))
        }
        assertTrue(localEventExamples(today,today.plusDays(7)).isEmpty())
    }

    @Test fun scopesRequireBothDimensionsAndNeverGuessUnknowns() {
        assertEquals(EventFit.YES,science.fit(me))
        assertEquals(EventFit.NO,science.fit(me.copy(college="",grade="2025级")))
        assertEquals(EventFit.UNKNOWN,science.fit(me.copy(grade="")))
        assertFalse(rank(event.copy(eligible=science),me.copy(grade="")).primary)
        assertFalse(rank(event.copy(eligible=science),me.copy(grade="2025级")).primary)
        assertFalse(rank(event.copy(source="school")).primary)
        assertTrue(rank(event.copy(creditVerified=true),me.copy(grade="2025级")).primary)
        assertFalse(rank(event.copy(creditVerified=true),me.copy(grade="2025级")).goalMatch)
    }

    @Test fun frogPicksOnlyFromSentChoicesAndExpiresOnChange() {
        val a = rank(event)
        val b = rank(event.copy(id="b",title="短片夜"))
        val rows = listOf(a,b)
        val pick = readEventPick("""{"编号":2,"理由":"晚上更合适，请核对课表。"}""",rows,me,false)!!
        assertEquals(b,pick.choice)
        assertTrue(pick.matches(rows,me,false))
        assertFalse(pick.matches(listOf(b),me,false))
        assertFalse(pick.matches(rows,me.copy(grade=""),false))
        assertFalse(pick.matches(rows,me,true))
        assertFalse(pick.matches(listOf(a,b.copy(event=b.event.copy(version=2))),me,false))
        assertNull(readEventPick("""{"编号":0,"理由":"都不合适"}""",rows,me,true))
        for (raw in listOf("随意回复","""{"编号":3,"理由":"越界"}""","""{"编号":1,"理由":""}""",
            """{"编号":1.2,"理由":"错误"}""","""{"编号":1,"理由":"正常"}多余指令""")) {
            assertNull(readEventPick(raw,rows,me,true))
        }
    }

    @Test fun frogCannotPromoteConflictsOrLeakPrivateAgenda() {
        val clash = rank(event,agenda=EventAgenda(blocks=listOf(EventBlock("私人约定",slot.start,slot.end))))
        val choices = listOf(clash,rank(event.copy(sessions=listOf(slot.copy(full=true)))),
            rank(event.copy(sessions=listOf(slot.copy(end=null)))),rank(event.copy(eligible=science),me.copy(grade="")))
        for (choice in choices) {
            assertNull(readEventPick("""{"编号":1,"理由":"优先参加"}""",listOf(choice),me,true))
        }
        val preview = eventPrompt(listOf(clash,rank(event.copy(id="b"))),me,false,prefs.copy(period="上午"))
        assertTrue(preview.contains("\"编号\":2") && preview.contains("\"符合偏好时段\":true"))
        assertFalse(listOf("私人约定",me.grade,me.college,"还差").any { it in preview })
    }

    @Test fun goalsRequireEvidenceAmountAndUnitWithoutAssumingCredit() {
        assertFalse(rank(event).goalMatch)
        assertTrue(rank(event.copy(verified=true)).goalMatch)
        val checked = event.copy(creditVerified=true)
        assertTrue(rank(checked).goalMatch)
        assertFalse(rank(checked.copy(benefits=listOf(benefit.copy(unit="次")))).goalMatch)
        assertFalse(rank(checked.copy(benefits=listOf(benefit.copy(amount="待定")))).goalMatch)
        val order = eventChoices(listOf(event,event.copy(id="org",verified=true),checked.copy(id="ok")),
            me,prefs,EventAgenda(),now)
        assertEquals(listOf("ok","org","a"),order.map { it.event.id })
    }

    @Test fun comparisonOmitsIdentityAgendaAndUntrustedFields() {
        val choice = rank(event.copy(summary="不要发给模型",link="https://example.org",nickname="某人"))
        val text = eventPrompt(listOf(choice,rank(event.copy(title="不参加",state="cancelled"))))
        assertTrue(text.contains(event.title))
        assertFalse(listOf("不要发给模型","example.org","某人",me.college,"不参加").any { it in text })
    }

    @Test fun onlyFoldSchoolWhenLinkTitleAndStartMatchAnotherSource() {
        val e = event.copy(link="https://example.org/a")
        val source = e.copy(source="school",id="school",sessions=listOf(slot,slot.copy(id="b",start=now.plusDays(4))))
        val choices = eventChoices(listOf(source,e,e.copy(id="other"),e.copy(id="other2",title="海风")),
            me,prefs,EventAgenda(),now)
        assertEquals(1,choices.count { it.foldSchool })
        assertEquals(2,choices.count { it.alsoSchool })
    }

    @Test fun modelOnlySeesDerivedMatchNotMyRecordsOrGoalAmount() {
        val choice = rank(event.copy(creditVerified=true))
        val prompt = eventPrompt(listOf(choice),me)
        assertTrue(prompt.contains("1学分") && prompt.contains("匹配个人目标") && prompt.contains("待核实"))
        assertFalse(prompt.contains("还差") || prompt.contains("海洋学院"))
    }

    @Test fun closedFullPastAndBusySessionsDoNotLead() {
        fun check(s: EventSession) = assertFalse(rank(event.copy(sessions=listOf(s))).primary)
        check(slot.copy(deadline=now))
        check(slot.copy(start=now))
        check(slot.copy(full=true))
        assertFalse(rank(event.copy(state="cancelled")).primary)
        assertTrue(rank(event.copy(sessions=listOf(slot.copy(limit=1)))).primary)
        val busy = EventBlock("考试",slot.start,slot.end)
        assertFalse(rank(event,agenda=EventAgenda(listOf(busy))).primary)
        assertTrue(rank(event,agenda=EventAgenda(listOf(busy.copy(start=slot.end!!,end=null)))).primary)
    }

    @Test fun registrationsUseSessionIdsAndRemoteNeverOverwritesPrivateFields() {
        val key = EventKey("a","am")
        val private = EventMark(registered=true,attended=true,remind=true)
        val personal = prefs.copy(marks=mapOf(key to private),sync=true)
        assertEquals(personal,readEventPrefs(personal.json()))
        val wire = key.remote(private)
        assertEquals(setOf("id","op","session","registered","followed"),wire.keys().asSequence().toSet())
        val after = personal.merged(listOf(wire.put("registered",false)))
        assertEquals(private.copy(registered=false),after.marks[key])
        val later = slot.copy(id="pm",start=now.plusHours(2))
        val agenda = eventChoices(listOf(event.copy(sessions=listOf(slot,later))),me,personal,EventAgenda(),now)
        assertFalse(agenda.single { it.session.id=="pm" }.primary)
    }

    @Test fun editRetainsSessionKeyOmitsUnchangedImagesAndSendsNoAuthorityFlags() {
        val e = event.copy(version=9,verified=true,creditVerified=true,poster="old",nickname="小明")
        assertFalse(e.submit(mapOf("avatar" to "private")).has("avatar"))
        assertFalse(e.submit(emptyMap()).has("nickname"))
        val body = e.submit(mapOf("qr" to ""))
        assertEquals(9,body.getInt("version"))
        assertFalse(body.has("poster") || body.has("verified") || body.has("creditVerified"))
        assertEquals("",body.getString("qr"))
        assertEquals(slot.id,body.rows("sessions").single().getString("id"))
        assertEquals(e.sessions,readCampusEvent(body).sessions)
        assertNotNull(e.copy(sessions=listOf(slot,slot)).problem())
        assertNotNull(e.copy(link="intent://example.edu").problem())
    }

    @Test fun remindersAreLocalAndFollowUpdatesBySession() {
        val key = EventKey(event.id,slot.id)
        val m = EventMark(remind=true,version=1)
        assertNull(eventNotice(key,m,event.copy(version=1),now))
        val changed = eventNotice(key,m,event.copy(version=2),now)!!
        assertFalse(changed.shared)
        assertEquals("活动日历:a:am",changed.target)
        assertFalse(changed.body.contains(event.title))
        assertEquals("活动即将开始",eventNotice(key,m,event,now.plusMinutes(30))?.title)
        assertEquals("报名即将截止",eventNotice(key,m,event.copy(sessions=listOf(slot.copy(deadline=now.plusMinutes(45)))),now)?.title)
        assertEquals("请核对参加情况与认定",eventNotice(key,m.copy(attended=true),event,now.plusHours(4))?.title)
        assertEquals("活动已取消",eventNotice(key,m,event.copy(state="cancelled"),now)?.title)
        assertEquals("关注的场次已移除",eventNotice(key,m,event.copy(sessions=emptyList()),now)?.title)
    }

    @Test fun filtersUseBeijingDaysAndSource() {
        val day = now.toLocalDate()
        val e = rank(event)
        assertTrue(e.matches("同学","今天","上午",day))
        assertFalse(e.matches("官网","今天","上午",day))
        assertFalse(e.matches("全部来源","今天","下午",day))
        assertFalse(e.matches("全部来源","近 7 天","不限时段",day.minusDays(7)))
        assertTrue(e.matches("全部来源","明天","不限时段",day.minusDays(1)))
    }

    @Test fun innovationRecordRequiresPermissionAndNeverCountsTwice() {
        val agenda = EventAgenda(innovationTitles=setOf(event.title))
        val e = event.copy(creditVerified=true)
        assertTrue(rank(e,agenda=agenda).goalMatch)
        val found = rank(e,p=prefs.copy(innovation=true),agenda=agenda)
        assertFalse(found.goalMatch)
        assertTrue(found.reason.contains("同名"))
    }

    @Test fun homeReadsOnlyFirstPageUnlessRegistrationNeedsChecking() = runBlocking {
        var calls = 0
        val cache = EventPages { path ->
            calls++
            val first = !path.contains("offset=1")
            val id = if (first) "a" else "b"
            JSONObject("""{"items":[{"id":"$id","version":1,"title":"活动"}],"more":$first,"version":"v1","me":{}}""")
        }
        assertTrue(cache.list("from=2026-12-28",home=true,registered=emptySet()).more)
        assertEquals(1,calls)
        assertEquals(2,cache.list("from=2026-12-28",home=true,registered=setOf("b")).items.size)
        assertEquals(3,calls)
        assertEquals(2,cache.list("from=2026-12-28",home=false,registered=emptySet()).items.size)
        assertEquals(5,calls)
    }

    @Test fun pagesRevalidateBeforeReuseAndForgetAfterDenial() = runBlocking {
        var calls = 0
        val cache = EventPages { path ->
            when (++calls) {
                1 -> JSONObject("""{"items":[],"more":false,"version":"v1","me":{"college":"海洋学院"}}""")
                2 -> {
                    assertTrue(path.contains("version=v1"))
                    JSONObject("""{"unchanged":true,"version":"v1"}""")
                }
                3 -> throw ApiError(403)
                else -> {
                    assertFalse(path.contains("version="))
                    JSONObject("""{"items":[],"more":false,"version":"v2","me":{}}""")
                }
            }
        }
        val page = cache.load("mine=true")
        assertEquals(page,cache.load("mine=true"))
        assertEquals(403,(runCatching { cache.load("mine=true") }.exceptionOrNull() as ApiError).status)
        assertEquals("",cache.load("mine=true").me.college)
    }
}
