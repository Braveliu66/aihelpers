package cn.youpu.campus

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.time.*
import java.util.UUID

internal class EventBoard(val model: CampusModel,val journal: JournalSession) {
    val owner = journal.owner
    val guest = owner==GUEST
    val app = model.getApplication<Application>()
    private val sessions = DeviceSession(app)
    private val file = if (guest) null else EventFile(app,owner)
    private val pages = EventPages { path -> sessions.request(owner,path) }
    private val lock = Mutex()
    var prefs by mutableStateOf(EventPrefs())
        private set
    var page by mutableStateOf<EventPage?>(null)
        private set
    var agenda by mutableStateOf(EventAgenda())
        private set
    var error by mutableStateOf("")
    var info by mutableStateOf("")
    var busy by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var retry by mutableIntStateOf(0)
    var tab by mutableIntStateOf(0)
    var mine by mutableIntStateOf(0)
    var date by mutableStateOf(LocalDate.now(beijing))
    var selection by mutableStateOf<EventKey?>(null)
    var choices by mutableStateOf(emptyList<EventChoice>())
    var generation by mutableIntStateOf(0)
        private set
    val publications get() = tab==2 && mine==3

    private fun fail(e: Exception) {
        if (e is CancellationException) throw e
        val code = (e as? ApiError)?.status
        if (code in setOf(401,403,404)) clear()
        error = when (code) {
            400 -> "请检查内容、时间和链接后重试"
            401 -> "登录已失效，请重新登录"
            403 -> "请核对本校身份与活动权限"
            404 -> "活动已下架或无查看权限"
            409 -> "版本有变化，请刷新后再操作"
            413 -> "图片过大，请选择较小的图片"
            429 -> "操作频繁，请稍后重试"
            else -> "未完成核对，请检查网络或本机存储后重试"
        }
    }

    fun clear() {
        generation++
        page = null
        choices = emptyList()
        agenda = EventAgenda()
    }

    suspend fun load(query: String,history: Boolean,target: String?,hidden: Boolean,home: Boolean) = lock.withLock {
        loading = true
        error = ""
        clear()
        try {
            if (guest) {
                page = sampleEvents(LocalDate.now(beijing))
                return@withLock
            }
            val saved = requireNotNull(file).load()
            val data = withContext(Dispatchers.IO) {
                val personal = if (saved.sync) saved.merged(sessions.request(owner,"$EVENT_PATH/marks").rows("items")) else saved
                val registered = personal.marks.filterValues { it.registered }.keys.mapTo(hashSetOf()) { it.id }
                val base = pages.list(query,home,registered)
                val extras = buildSet {
                    if (history) addAll(personal.marks.keys.map { it.id })
                    target?.let { add(it.substringBefore(':')) }
                } - base.items.mapTo(hashSetOf()) { it.id }
                val extra = extras.flatMap { id ->
                    try {
                        pages.load("id=${UUID.fromString(id)}").items
                    } catch (e: ApiError) {
                        if (e.status!=404) throw e
                        emptyList()
                    }
                }
                val page = base.copy(items=base.items+extra)
                // 在本机首次看到网页同步来的标记时，记录本次可见版本，用于后续场次变更提醒。
                val byId = page.items.associateBy { it.id }
                val anchored = if (query=="mine=true") personal else personal.copy(marks=personal.marks.mapValues { (key,m) ->
                    val event = byId[key.id]
                    val session = event?.sessions?.find { it.id==key.session }
                    if (m.version==0 && event!=null && session!=null) m.copy(version=event.version,start=session.start.toString()) else m
                })
                if (anchored!=saved) file.save(anchored)
                anchored to page
            }
            check(journal.canExport)
            prefs = data.first
            agenda = eventAgenda(model,journal,prefs,hidden)
            check(journal.canExport)
            page = data.second
        } catch (e: Exception) { fail(e) }
        finally { loading = false }
    }

    suspend fun photo(id: String) = sessions.eventPhoto(owner,id)

    suspend fun verifyCandidates(choices: List<EventChoice>) = lock.withLock {
        check(!guest && journal.canExport && page!=null)
        val me = page!!.me
        for (e in choices.map { it.event }.distinctBy { it.id }) {
            val fresh = pages.load("id=${UUID.fromString(e.id)}")
            if (fresh.me!=me || fresh.items.singleOrNull()!=e) throw ApiError(409)
        }
    }

    private suspend fun post(body: JSONObject) = sessions.request(owner,EVENT_PATH,"POST",body)

    private suspend fun change(action: suspend () -> Unit) {
        if (busy || loading || guest || !journal.canExport) return
        busy = true
        error = ""
        info = ""
        try { lock.withLock { action() } }
        catch (e: Exception) { fail(e) }
        finally { busy = false }
    }

    suspend fun configure(updated: EventPrefs,done: () -> Unit) = change {
        var next = updated.copy(marks=prefs.marks)
        if (next.sync && !prefs.sync) {
            val rows = sessions.request(owner,"$EVENT_PATH/marks").rows("items")
            val remote = next.merged(rows)
            next = next.merged(rows,first=true)
            for ((key,m) in next.marks) {
                val old = remote.marks[key] ?: EventMark()
                if (m.followed!=old.followed || m.registered!=old.registered) post(key.remote(m))
            }
        }
        file!!.save(next)
        prefs = next
        clear()
        retry++
        done()
    }

    suspend fun mark(choice: EventChoice,value: EventMark) = change {
        val m = value.copy(version=choice.event.version,start=choice.session.start.toString())
        if (prefs.sync && (choice.mark.followed!=m.followed || choice.mark.registered!=m.registered)) {
            post(choice.key.remote(m))
        }
        val next = prefs.update(choice.key,m)
        file!!.save(next)
        prefs = next
    }

    suspend fun submit(event: CampusEvent,images: Map<String,String>,done: () -> Unit) = change {
        val result = post(event.submit(images))
        info = if (result.getString("state")=="pending") "已提交审核，可在我的发布查看" else "活动已发布"
        selection = null
        tab = 2
        mine = 3
        clear()
        retry++
        done()
    }

    suspend fun action(event: CampusEvent,cancel: Boolean,note: String,done: () -> Unit) = change {
        post(JSONObject().put("op",if (cancel) "cancel" else "report").put("id",event.id)
            .put("version",event.version).apply { if (!cancel) put("note",note.trim()) })
        info = if (cancel) "活动已取消" else "反馈已提交"
        selection = null
        clear()
        retry++
        done()
    }
}

internal fun eventRange(day: LocalDate,calendar: Boolean): Pair<LocalDate,LocalDate> {
    if (!calendar) return day to day.plusDays(30)
    val first = day.withDayOfMonth(1)
    val monday = first.minusDays(first.dayOfWeek.value-1L)
    return monday to monday.plusDays(41)
}

@Composable
internal fun rememberEvents(model: CampusModel,journal: JournalSession,screen: Boolean,home: Boolean,
                            initialId: String?,hidden: Boolean): EventBoard {
    val board = remember(journal) { EventBoard(model,journal) }
    if (!home && !screen) return board
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now = homeClock().withSecond(0).withNano(0)
    val today = now.toLocalDate()
    val calendar = screen && board.tab==1
    val range = if (calendar) eventRange(board.date,true) else eventRange(today,false)
    val publication = screen && board.publications
    val history = screen && board.tab==2 && !publication
    val query = if (publication) "mine=true" else "from=${range.first}&to=${range.second}"
    val revision = if (!board.guest) model.live?.revision("campus") else null
    LaunchedEffect(board,query,history,screen,initialId,board.retry,lifecycle,revision,hidden,
        model.academics.cleared,model.academicRevision,journal.version) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                board.load(query,history,if (screen) initialId else null,hidden,home)
                awaitCancellation()
            } finally { board.clear() }
        }
    }
    val page = board.page
    val settings = board.prefs
    val agenda = board.agenda
    // 首页进入日历时可能在一帧内清空再读回相同内容，仍需重建已清空的场次。
    val generation = board.generation
    LaunchedEffect(board,generation,page,settings,agenda,now) {
        val choices = if (page==null) emptyList() else withContext(Dispatchers.Default) {
            eventChoices(page.items,page.me,settings,agenda,now)
        }
        if (board.generation==generation) board.choices = choices
    }
    return board
}

internal fun sampleEvents(today: LocalDate): EventPage {
    fun slot(day: Long,hour: Int,place: String) = EventSession("session-$day",
        today.plusDays(day).atTime(hour,0),today.plusDays(day).atTime(hour+2,0),place,
        instructions="虚构体验场次，无需报名。")
    val tide = CampusEvent("sample-1",1,source="org",verified=true,creditVerified=true,nickname="海岸自然社",
        title="潮间带夜观 · 寻找蓝色星光",kind="实践交流",host="海岸自然社",
        summary="在低潮时走近潮池，跟着领队记录海星、寄居蟹和藻类。自备防滑鞋与手电，遇大风顺延。",
        sessions=listOf(slot(1,18,"海洋馆南门").copy(limit=24),slot(4,18,"海洋馆南门")),
        benefits=listOf(EventBenefit("innovation","0.5","学分","自然观察","全程签到并提交观察笔记")))
    val stage = CampusEvent("sample-2",1,nickname="柚子汽水",title="天台放映室 · 冬日短片夜",kind="文化艺术",
        summary="三部学生短片与一场主创对谈。",sessions=listOf(slot(0,19,"学生活动中心"),slot(2,19,"学生活动中心")),
        benefits=listOf(EventBenefit("culture","1","次",condition="现场签到")))
    val service = CampusEvent("sample-3",1,source="org",verified=true,nickname="拾光志愿队",title="为旧书找一个新家",
        kind="志愿服务",summary="协助社区图书室整理捐赠书籍。",sessions=listOf(slot(3,9,"图书馆东侧")),
        benefits=listOf(EventBenefit("volunteer","2","小时",condition="签到、签退，时长以审核为准")))
    val play = CampusEvent("sample-4",1,nickname="南风",title="周末飞盘 · 新手体验",kind="体育运动",
        summary="一起练习传盘和接盘。",sessions=listOf(slot(0,15,"东操场"),slot(5,15,"东操场").copy(full=true)))
    return EventPage(listOf(tide,stage,service,play),EventIdentity(),"preview",false)
}
