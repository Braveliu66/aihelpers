package cn.youpu.campus

// 只登记查询。模型和技能只能选择已登记的来源，写入仍通过单独的确认流程。
internal object ToolRegistry {
    private data class Tool(val source: CampusSource, val description: String, val pattern: Regex,
        val section: String? = null)

    private val tools = listOf(
        Tool(CampusSource.SCHEDULE, "今日课程、节次和教室", Regex(
            "我?(?:今天|今日)?的?(?:课表|课程表|有(?:什么|哪些|几节|多少节)课|有课吗|上什么课|上几节课)")),
        Tool(CampusSource.TASKS, "今天及此前未完成的待办", Regex(
            "我?(?:今天|今日)?的?(?:还?有(?:什么|哪些|多少))?(?:未完成的?)?待办(?:清单|事项)?")),
        Tool(CampusSource.GPA, "按校方原值查询学分绩和专业排名", Regex(
            "(?:我|本|这|分|上|下|最近|累计|平均|当前|的|学期|学年)*(?:学分绩|专业排名|专业名次|绩点|gpa)(?:是?多少名?|第几名?|怎么样)?"),"gpa"),
        Tool(CampusSource.GRADES, "查询课程成绩，沿用成绩页的隐藏设置", Regex(
            "(?:.*(?:成绩单?|分数)(?:是多少|多少|出来了吗|出了吗|如何|怎么样|公布了吗)?|.*考了(?:几|多少)分)"),"scores"),
        Tool(CampusSource.EXAMS, "查询考试时间、地点和座位，标注时间待定", Regex(
            "(?:考试|考试安排|考试时间|考试地点|考场|.*(?:什么时候|几点|哪天|在哪[里儿]?)考(?:试)?|" +
                ".*(?:考试|考场)(?:时间|安排|地点|在哪|什么时候|是几|还有|几点|哪天|定了吗).*|" +
                "我?(?:下一场|下次|最近的?|今天|明天|后天)(?:有(?:哪些|什么))?考试(?:吗)?)"),"exams"),
        Tool(CampusSource.ROOMS, "按日期和节次查询空教室快照", Regex(
            ".*(?:空闲?教室|自习室|教室空闲|教室有空)(?:吗|有哪些|在哪[里儿]?|有哪些可用|可以自习吗)?"),"rooms"),
        Tool(CampusSource.NOTICES, "学校通知公告和原文链接", Regex(
            "(?:今天|最近|最新)?(?:有(?:什么|哪些))?(?:学校通知|校园通知|通知公告|通知)")),
        Tool(CampusSource.LECTURES, "校园讲座和举办时间", Regex(
            "(?:今天|最近|最新)?(?:有(?:什么|哪些))?(?:校园|学术)?讲座")),
        Tool(CampusSource.JOBS, "校招和实习机会", Regex(
            "(?:今天|最近|最新)?(?:有(?:什么|哪些))?(?:校招实习|校招|实习|就业)(?:信息|岗位|机会)?")),
        Tool(CampusSource.DAILY, "最新一期 AI 日报节选", Regex("(?:今天|今日|最新)?的?ai(?:日报|hot)"))
    )
    val sources = tools.map { it.source }
    fun describe(source: CampusSource) = tools.firstOrNull { it.source == source }?.description ?: source.label
    fun section(source: CampusSource) = tools.firstOrNull { it.source == source }?.section
    fun match(question: String): CampusSource? {
        val text = question.replace(" ","").lowercase()
        if (listOf("别查","不要","不想查","不用查","提高","提升","不满意","害怕","担心","焦虑","难受","只想聊").any { it in text })
            return null
        return tools.firstOrNull { it.pattern.matches(text) }?.source
    }
}
