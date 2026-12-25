package cn.youpu.campus

import java.net.URI
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters.nextOrSame

internal sealed interface CampusCommand
internal data class AddTask(val title: String, val day: LocalDate) : CampusCommand
internal enum class CampusSource(val label: String) : CampusCommand {
    TASKS("今日待办"), SCHEDULE("今日课表"), NOTICES("学校通知"), LECTURES("校园讲座"),
    JOBS("校招实习"), DAILY("AI 日报"), EXAMS("考试安排"), GRADES("个人成绩"),
    GPA("学分绩与排名"), ROOMS("空闲教室"), HELP("添加待办"),
    OTHER_DAY("其他日期")
}

private const val DAYS = "(今天|今日|明天|后天|周[一二三四五六日天])"
private val withDate = Regex("${DAYS}待办[：:]\\s*(.+)")
private val withTitle = Regex("(?:请)?(?:帮我)?把(.+?)(?:加入|加到)${DAYS}(?:的)?待办(?:清单)?[。]?")
private val ambiguous = Regex("[、；;，,？?\\n]|[这那][个场条份]|^它$|选一|帮我|批量|分别|改成|删除|还有|以及|同时|然后|和|合适|推荐|任选|或者")
private val otherDay = Regex("明天|后天|昨天|下周|周[一二三四五六日天]|下星期")
private val queryPrefix = Regex("^(请)?(帮我)?(查一下|查询|查查|查|看看|查看|看一下|列出)?(我的)?")

// 只有用户输入走这个入口。模型回复、通知正文和搜索结果不能发起操作。
internal fun parseCampusCommand(input: String, today: LocalDate): CampusCommand? {
    val text = input.trim()
    val match = withDate.matchEntire(text)
    val values = match?.let { it.groupValues[1] to it.groupValues[2] }
        ?: withTitle.matchEntire(text)?.let { it.groupValues[2] to it.groupValues[1] }
    if (values != null) {
        val title = values.second.trim()
        if (title.isBlank() || title.length > 100 || ambiguous.containsMatchIn(title)) return CampusSource.HELP
        val date = when (values.first) {
            "今天", "今日" -> today
            "明天" -> today.plusDays(1)
            "后天" -> today.plusDays(2)
            else -> today.with(nextOrSame(DayOfWeek.of("一二三四五六日".indexOf(values.first.last()).let {
                if (it < 0) 7 else it + 1
            })))
        }
        return AddTask(title, date)
    }
    val q = text.trimEnd('？','?','。').replaceFirst(queryPrefix,"")
    return when {
        "待办" in q && listOf("加入","加到","删除","修改","清空","取消","完成所有","新增").any { it in q } -> CampusSource.HELP
        otherDay.containsMatchIn(q) && listOf("课表","课程表","待办","什么课","几节课","有课吗").any { it in q } -> CampusSource.OTHER_DAY
        else -> ToolRegistry.match(q)
    }
}

internal fun chatEndpoint(raw: String): String? = runCatching {
    val u = URI(raw.trim().trimEnd('/'))
    require(u.scheme == "https" && u.host != null && u.rawUserInfo == null &&
        u.rawQuery == null && u.rawFragment == null && u.port in -1..65535 && u.port != 0)
    if (u.path.endsWith("/chat/completions")) u.toString() else "$u/chat/completions"
}.getOrNull()

internal enum class Thinking(val label: String) { AUTO("自动"), FAST("快速"), DEEP("深入") }

internal fun useReasoning(mode: Thinking, question: String) = when (mode) {
    Thinking.FAST -> false
    Thinking.DEEP -> true
    Thinking.AUTO -> question.length > 400 || listOf("分析","比较","推导","证明","规划","权衡","为什么错","深入","利弊","值得").any { it in question }
}

internal const val DEEPSEEK = "https://api.deepseek.com"
internal const val FLASH = "deepseek-flash"

// 密钥与该地址绑定，编辑地址后必须重新输入。禁止自动生成含凭据的 toString。
internal class AssistantConfig(
    val base: String, val model: String, val secret: String,
    val window: Int = defaultWindow(base,model),
    val compression: Compression = Compression.LOCAL, val custom: AssistantConfig? = null
) {
    val endpoint = requireNotNull(chatEndpoint(base))
    val deepSeek = endpoint == "$DEEPSEEK/chat/completions" && model == FLASH
    init {
        require(model.isNotBlank() && secret.isNotEmpty() && secret.all { it.code in 33..126 })
        require(window in windowRange)
        require((compression == Compression.CUSTOM) == (custom != null))
    }
}
