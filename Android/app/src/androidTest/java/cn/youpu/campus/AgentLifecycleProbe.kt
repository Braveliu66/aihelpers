package cn.youpu.campus

import android.app.Activity
import android.app.Instrumentation
import android.os.Build
import android.os.Bundle
import org.json.JSONObject
import java.security.KeyStore
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

// 只由测试 APK 启动。模拟器上使用真实 SQLite 和 AndroidKeyStore，不读取或切换当前会话。
class AgentLifecycleProbe : Instrumentation() {
    private var teamPreview = false
    private var teamRole: String? = null
    override fun onCreate(arguments: Bundle?) {
        teamPreview = arguments?.getString("teams") == "preview"
        teamRole = arguments?.getString("teams")?.takeIf { it=="captain" || it=="member" }
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = runCatching {
            check(BuildConfig.DEBUG && Build.HARDWARE in setOf("goldfish","ranchu") &&
                (Build.FINGERPRINT.contains("sdk_gphone") || Build.PRODUCT.startsWith("sdk_")))
            if (teamPreview) return@runCatching previewTeams()
            teamRole?.let { return@runCatching verifyTeamDevices(it) }
            isolatedOwner { first ->
                isolatedOwner { second ->
                    assignments(first,second)
                    weekly(first)
                    JournalStore(targetContext,second).use {
                        check(it.taskDocs().isEmpty() && it.planReceipts().isEmpty())
                        check(AgentTaskStore(it).list().single().status == WorkStatus.CREATED)
                    }
                }
            }
        }
        val error = result.exceptionOrNull()
        val line = error?.stackTrace?.firstOrNull { it.fileName == "AgentLifecycleProbe.kt" }?.lineNumber
        val message = if (teamRole!=null && error==null) "TEAM_DEVICE_OK" else if (error == null && teamPreview) "TEAMS_PREVIEW_OK" else if (error == null) "AGENT_LIFECYCLE_OK claims cancellation revocation isolation partial rollback undo cleanup"
            else "AGENT_LIFECYCLE_FAILED ${error.javaClass.simpleName} at line $line"
        finish(if (error == null) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString(REPORT_KEY_STREAMRESULT,"\n$message\n") })
    }

    private fun isolatedOwner(block: (String) -> Unit) {
        val owner = "probe-${UUID.randomUUID()}"
        val name = "journal-$owner.db"
        val alias = "youpu.journal.$owner.v1"
        val file = targetContext.getDatabasePath(name)
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        check(!file.exists() && !keys.containsAlias(alias))
        try {
            block(owner)
            check(file.isFile && keys.containsAlias(alias))
        } finally {
            try {
                if (file.exists()) check(targetContext.deleteDatabase(name))
            } finally {
                if (keys.containsAlias(alias)) keys.deleteEntry(alias)
            }
            check(!file.exists() && !keys.containsAlias(alias))
        }
    }

    private fun assignments(first: String, second: String) {
        val now = Instant.now()
        val created = AgentTask.create(Assignment.STUDY,"模拟复习",false,now)
        val run = checkNotNull(created.begin(now,created.sources))
        JournalStore(targetContext,first).use {
            val store = AgentTaskStore(it)
            check(store.create(created) == created)
            check(store.create(created.copy(id=UUID.randomUUID().toString())) == created)
            check(store.replace(created,run))
        }
        JournalStore(targetContext,second).use {
            val store = AgentTaskStore(it)
            check(store.list().isEmpty() && !store.current(run))
            store.create(created) // 同一个委托 ID，在另一账号中保持未认领。
        }
        val result = run.copy(status=WorkStatus.DECIDE,version=run.version+1,
            matches=listOf(TaskFinding("example","v1","模拟复习","模拟结果")))
        JournalStore(targetContext,first).use {
            val store = AgentTaskStore(it)
            val saved = store.list().single()
            check(saved == run && store.current(run))
            check(saved.begin(now.plusSeconds(1),created.sources) == null && !store.replace(created,run))
            check(store.replace(saved,saved.cancel()) && !store.replace(run,result))
            val next = store.create(created.copy(id=UUID.randomUUID().toString()))
            val claim = checkNotNull(next.begin(now,next.sources))
            check(store.replace(next,claim) && store.replace(claim,result.copy(id=next.id)))
        }
        JournalStore(targetContext,first).use {
            val store = AgentTaskStore(it)
            val visible = store.list().single { it.unread }
            val claim = checkNotNull(visible.begin(now,visible.sources))
            check(store.replace(visible,claim))
            store.revoke(setOf(CampusSource.TASKS))
            check(!store.current(claim) && !store.replace(claim,claim.failed(false)))
        }
        JournalStore(targetContext,first).use {
            val tasks = AgentTaskStore(it).list()
            check(tasks.single { task -> task.id == created.id }.status == WorkStatus.CANCELLED)
            check(tasks.single { task -> task.id != created.id }.status == WorkStatus.PAUSED)
            check(tasks.all { task -> task.matches.isEmpty() && task.seen.isEmpty() })
        }
    }

    private fun weekly(owner: String) {
        val today = LocalDate.now(beijing)
        val monday = today.plusDays(8L-today.dayOfWeek.value)
        val settings = JSONObject().put("from",18).put("until",21).put("rest",0)
        fun JournalStore.trial() = unifiedPlan(agentGoals(),taskDocs(),linksFor(),emptyList(),
            monday.atTime(8,0),settings,permission=1L,
            undoVersion=planning(WEEKLY_UNDO_VERSION)?.optString("id").orEmpty())
        val operation = JournalStore(targetContext,owner).use { db ->
            db.updateReviewSettings("execution",true)
            val goals = listOf(AgentGoal("a","代数"),AgentGoal("b","写作"))
            goals.forEach { db.saveGoal(null,it) }
            db.saveDocs(goals.map {
                JSONObject().put("id",it.id).put("goal",it.id).put("title",it.title+"练习")
                    .put("minutes",45).put("date",monday.toString()).put("done",false)
            })
            val draft = db.trial().draft
            check(draft.items.size == 2 && draft.selected.isEmpty())
            val chosen = draft.copy(selected=setOf("a"))
            db.putPlanning(CURRENT_STUDY,chosen.record(chosen.proposalOrigins()))
            chosen.operation()
        }
        val receipt = JournalStore(targetContext,owner).use { db ->
            val draft = db.savedStudyDrafts(db.taskDocs(),1L).single()
            check(draft.operation() == operation && draft.chosen.single().existing?.id == "a")
            // 第二次来源复核失败时，时段、回执和反馈须一同回滚。
            var checks = 0
            val failure = runCatching { db.applyPlan(operation,draft.chosen,{ ++checks == 1 }) }.exceptionOrNull()
            check(failure is JournalConflict && checks == 2 && !db.handledStudyOperation(operation))
            check(db.taskDocs().none { it.has("start") } && db.planFeedback(monday,false).records.isEmpty())
            db.atomic {
                check(db.applyPlan(operation,draft.chosen,{ true },expectedExtras=draft.expectedExtras,
                    proposed=draft.chosen,proposedCount=draft.items.size,origins=draft.proposalOrigins()))
                db.adoptStudyDraft(draft.key,draft.selected)
            }
            db.planReceipts().single()
        }
        JournalStore(targetContext,owner).use { db ->
            check(db.planReceipts().single() == receipt && receipt.changes.single().after.id == "a")
            check(db.taskDocs().single { it.has("start") }.itemId == "a")
            val left = db.savedStudyDrafts(db.taskDocs(),1L).single()
            check(left.items.single().existing?.id == "b" && left.selected.isEmpty())
            check(db.planFeedback(monday,false).records.single().choice == "部分采纳")
            check(!db.applyPlan(operation,left.items,{ true }))
            db.undoPlan(receipt,checkNotNull(db.previewUndo(receipt)))
        }
        JournalStore(targetContext,owner).use { db ->
            check(db.planReceipts().isEmpty() && db.previewUndo(receipt) == null)
            check(db.handledStudyOperation(operation) && db.taskDocs().none { it.has("start") })
            check(db.planFeedback(monday,false).records.single().choice == "已撤销")
            val retry = db.trial().draft.copy(selected=setOf("a"))
            check(!db.applyPlan(operation,retry.chosen,{ true }) && retry.operation() != operation)
            db.reviseStudyAccess(1L,2L,true)
            db.updateReviewSettings("execution",false)
            check(db.planningRecords(STUDY_DRAFTS).isEmpty() && db.planningRecords("plan-feedback/").isEmpty())
        }
    }
}
