package cn.youpu.campus

import android.content.Context
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class LibraryRequest(val tab: String = "skills", val text: String = "", val goalId: String = "",
    val find: String = "", val change: String = "", val basis: String = "", val suggestedSteps: String = "")

// 只解析用户自己发出的指令。匹配结果仅打开预览，不会保存或调用工具。
internal fun libraryRequest(input: String): LibraryRequest? {
    val text = input.trim()
    fun after(prefix: String) = text.removePrefix(prefix).trimStart(' ', '：', ':', '，', ',')
    for (prefix in listOf("保存为学习方法","保存学习方法")) if (text.startsWith(prefix))
        return LibraryRequest(text=after(prefix),basis="本人在普通对话中提出保存")
    for (prefix in listOf("帮我记住","请记住","记住","保存记忆")) if (text.startsWith(prefix)) {
        val body = after(prefix)
        return if (body.startsWith("了吗") || body.startsWith("了没")) null else LibraryRequest("memory",body)
    }
    for (prefix in listOf("创建技能","新建技能","保存为技能","以后帮我","以后都这样")) {
        if (text.startsWith(prefix)) return LibraryRequest(text=after(prefix))
    }
    if (text.startsWith("修改技能")) {
        val parts = after("修改技能").split("改成","改为","：",":",limit=2)
        return LibraryRequest(find=parts.first().trim(),change=parts.getOrNull(1).orEmpty().trim())
    }
    for (prefix in listOf("使用技能","调用技能")) if (text.startsWith(prefix)) return LibraryRequest(find=after(prefix))
    for (prefix in listOf("搜索历史","搜索对话","查找历史")) if (text.startsWith(prefix)) return LibraryRequest("history",after(prefix))
    return when (text) {
        "技能","技能库","导入技能","我的技能" -> LibraryRequest()
        "继续学习","继续上次的学习","继续上次学习","我的记忆","我的学习方法","奶蛙对我的了解" -> LibraryRequest("memory")
        else -> null
    }
}

internal fun historyMatches(chats: List<ChatThread>, query: String): List<Pair<ChatThread,Exchange>> {
    val key = query.trim().ifBlank { return emptyList() }
    return chats.asSequence().filterNot { it.isolated }.flatMap { chat ->
        chat.turns.asReversed().asSequence().filter {
            !it.search && !it.forgotten && (it.question.contains(key,true) || it.answer.text.contains(key,true))
        }.map { chat to it }
    }.toList()
}

internal enum class SkillMode(val label: String) {
    AUTO("自动使用"), RECOMMEND("仅推荐"), MANUAL("手动调用"), PAUSED("暂停使用")
}

internal data class SkillOrigin(val name: String, val body: String, val version: String, val source: String)

internal data class LibraryStep(
    val title: String, val body: String, val source: String, val goalId: String = "",
    val tools: List<CampusSource> = emptyList(), val pendingTools: String = "",
    val mode: SkillMode = SkillMode.AUTO, val origin: SkillOrigin? = null, val basis: String = ""
) {
    val imported get() = origin != null || source == "导入 SKILL.md" || pendingTools.isNotBlank()
    private val preview by lazy { skillPreview(this) }
    val draft get() = imported && (preview.unsupported.isNotEmpty() || preview.available.isEmpty())
    fun practiceSteps() = if (imported) preview.available else body.lines().map { it.trim() }.filter(String::isNotBlank)
}

internal data class LibraryItem(
    val id: String, val memory: Boolean, val steps: List<LibraryStep>,
    val enabled: Boolean = steps.last().mode != SkillMode.PAUSED, val used: Long = 0, val locked: Boolean = false
) {
    val current get() = steps.last()
    val mode get() = if (enabled) current.mode else SkillMode.PAUSED
    fun usable(goal: String) = mode != SkillMode.PAUSED && (current.goalId.isEmpty() || current.goalId == goal) &&
        (memory || !current.draft)
    fun withMode(mode: SkillMode) = copy(steps=steps.dropLast(1)+current.copy(mode=mode),enabled=mode!=SkillMode.PAUSED)
    fun detach() = copy(steps=steps.dropLast(1)+current.copy(origin=null))
    fun restoreDraft(old: LibraryStep) = old.copy(mode=mode,goalId=current.goalId,
        tools=old.tools.filter { it in current.tools },origin=old.origin.takeIf { current.origin!=null })
    fun edit(next: LibraryStep): LibraryItem {
        check(!locked)
        if (memory) return copy(steps=listOf(next),used=0)
        val step = if (next in steps) restoreDraft(next) else next
        return copy(steps=steps+step,used=0,enabled=step.mode!=SkillMode.PAUSED)
    }
}

private fun builtInLibrary(): List<LibraryItem> {
    fun skill(name: String, method: String, vararg tools: CampusSource) =
        LibraryItem(name,false,listOf(LibraryStep(name,method,"内置",tools=tools.toList(),mode=SkillMode.RECOMMEND)))
    return listOf(
        skill("备考规划","核对考试日期及范围\n标出最薄弱的两章\n避开固定课程，把复习和模拟题分开安排",
            CampusSource.EXAMS,CampusSource.SCHEDULE,CampusSource.TASKS),
        skill("听力陪练","选一小段听力材料，先盲听\n写下听到的词，对照原文找出漏听的连读\n跟读两遍，再脱离原文复测"),
        skill("错题分析","先让我说出思路\n找出第一处错误，只给一个提示\n等我再试，再按需要给出完整解答"),
        skill("课程复习","选一门刚学的课\n合上讲义回忆三个知识点\n打开资料核对，再做一道变式题",CampusSource.SCHEDULE),
        skill("资料整理","核对资料主题和出处\n按概念、证据、疑问分组\n标注原始页码和仍需查证的内容"),
        skill("招聘筛选","选定岗位和地区\n逐条核对学历、专业与截止日期，缺失项标为待核实\n按优先级整理申请清单",CampusSource.JOBS),
        skill("每周复盘","回看本周目标和完成情况\n记录收获和实际障碍\n挑一件下周可以立即开始的事",CampusSource.TASKS),
        skill("空闲时间安排","检查课程和待办\n确定可用时长并留出路程\n选择一项能完成的练习或休息",CampusSource.SCHEDULE,CampusSource.TASKS)
    )
}

internal fun encodeLibrary(items: List<LibraryItem>) = JSONObject().put("items",JSONArray(items.map { item ->
    JSONObject().put("id",item.id).put("memory",item.memory).put("enabled",item.enabled).put("used",item.used)
        .put("locked",item.locked)
        .put("versions",JSONArray(item.steps.map { step ->
            JSONObject().put("title",step.title).put("body",step.body).put("source",step.source)
                .put("goal",step.goalId).put("tools",JSONArray(step.tools.map { it.name })).put("requested",step.pendingTools)
                .put("mode",step.mode.name).put("basis",step.basis)
                .put("origin",step.origin?.let { o -> JSONObject().put("name",o.name).put("body",o.body)
                    .put("version",o.version).put("source",o.source) })
        }))
}))

internal fun decodeLibrary(data: JSONObject) = data.items().map { row ->
    val steps = row.getJSONArray("versions").objects().map { version ->
        val tools = version.getJSONArray("tools")
        LibraryStep(version.getString("title"),version.getString("body"),version.getString("source"),
            version.getString("goal"),List(tools.length()) { CampusSource.valueOf(tools.getString(it)) },version.optString("requested"),
            SkillMode.entries.firstOrNull { it.name == version.optString("mode") } ?: SkillMode.MANUAL,
            version.optJSONObject("origin")?.let { o ->
                SkillOrigin(o.getString("name"),o.getString("body"),o.optString("version"),o.optString("source"))
            },version.optString("basis"))
    }
    require(steps.isNotEmpty())
    LibraryItem(row.getString("id"),row.getBoolean("memory"),steps,row.getBoolean("enabled"),row.getLong("used"),row.optBoolean("locked"))
}

internal class AgentLibrary(context: Context, owner: String) {
    val temporary = owner == GUEST || owner == previewOwner
    private val file = if (temporary) null else EncryptedFile(context,"agent-library-$owner")
    private val lock = Mutex()
    var items by mutableStateOf<List<LibraryItem>?>(null)
        private set
    var memory by mutableStateOf(MemoryBook())
        private set
    var error by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set

    suspend fun load() = update {
        items ?: run {
            val data = file?.load()
            val list = data?.let(::decodeLibrary) ?: builtInLibrary()
            memory = data?.optJSONObject("memoryBook")?.let(::decodeMemory) ?: MemoryBook()
            list
        }
    }

    private suspend fun save(list: List<LibraryItem>, book: MemoryBook) {
        file?.save(withContext(Dispatchers.Default) {
            encodeLibrary(list).put("memoryBook",encodeMemory(book))
        })
    }

    suspend fun changeMemory(transform: (MemoryBook) -> MemoryBook) = update {
        val list = requireNotNull(items)
        val next = AgentWork.run { withContext(Dispatchers.Default) { transform(memory) } }
        if (next != memory) {
            save(list,next)
            memory = next
        }
        list
    }

    suspend fun replaceBatch(changes: List<Pair<LibraryItem?,LibraryItem>>) = update {
        val list = requireNotNull(items).toMutableList()
        for ((old,next) in changes) {
            if (old == null) list.add(0,next)
            else {
                val index = list.indexOf(old)
                check(index >= 0 && old.id == next.id)
                list[index] = next
            }
        }
        require(list.distinctBy { it.id }.size == list.size)
        save(list,memory)
        list
    }

    suspend fun replace(previous: LibraryItem?, next: LibraryItem?) = update {
        val list = requireNotNull(items).toMutableList()
        if (previous == null) list.add(0,requireNotNull(next)) else {
            val index = list.indexOf(previous)
            check(index >= 0)
            if (next == null) list.removeAt(index) else list[index] = next
        }
        save(list,memory)
        list
    }

    private suspend fun update(block: suspend () -> List<LibraryItem>) = lock.withLock {
        error = ""
        busy = true
        try {
            items = block()
            true
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            error = "读写失败，请返回后重试。请检查本机空间和系统密钥。"
            false
        } finally { busy = false }
    }
}
