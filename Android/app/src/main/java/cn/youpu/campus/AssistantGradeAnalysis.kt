package cn.youpu.campus

import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

private val gradeIntent = Regex("分析|统计|汇总|总结|比较|对比|变化|趋势|波动|下降|下滑|掉了|上升|提高了|影响|贡献|拖累|拉低|均分|平均|加权|几门|多少门|挂科|不及格|(?:重修|补考)了?(?:几|多少)|分布|退步|进步|为什么|原因")
private val gradeTerm = Regex("""(\d{4})\s*年?\s*([春夏秋])季?(?:学期)?""")
private val gradeYear = Regex("""(\d{4})(?:[-–至](\d{4}))?学年""")
private val gradeReason = Regex("原因|为什么|影响|贡献|拖累|拉低|下降|下滑|掉了|上升")
private val gradeSubjects = Regex("高数|线代|大物|大英|数学|英语|物理|化学|语文|体育|计算机|概率论")
private val gradeKind = Regex("期中|期末|重修|补考")

// 模型只可缩小范围。普通单科查询留给原查询路径，不能以 operation 或 all 变成全表统计。
internal fun gradeAnalysis(data: JSONObject, question: String, query: CampusQuery): CampusAnswer? {
    if (query.source != CampusSource.GRADES || !gradeIntent.containsMatchIn(question)) return null
    val entries = scoreEntries(data.optJSONArray("items") ?: return CampusAnswer("尚未同步成绩。"))
    val terms = gradeTerm.findAll(question).map { it.groupValues[1] + it.groupValues[2] }.toSet()
    val year = gradeYear.find(question)?.groupValues?.get(1)
    val term = gradeTerm.matchEntire(query.term)?.let { it.groupValues[1] + it.groupValues[2] }
    val byYear = (query.scope == "year" || "学年" in question) && terms.isEmpty() && term == null
    if (terms.isEmpty() && term == null && query.term.isNotBlank() && year == null)
        return CampusAnswer("无法识别指定学期，请给出年份和季节。")
    val periods = terms.ifEmpty { setOfNotNull(term) }
    val byTerm = query.scope == "semester" || periods.isNotEmpty() || "学期" in question ||
        query.operation in listOf("trend","compare") || Regex("趋势|变化|比较|对比|排名|名次").containsMatchIn(question)

    val explicit = entries.map { it.name }.distinct().filter { it.isNotBlank() && matchesCourse(question,it) }
    val subjects = explicit.ifEmpty { gradeSubjects.findAll(question).map { it.value }.toList() }
        .ifEmpty { listOfNotNull(courseBeforeMetric(question)) }
    val course = query.course.ifBlank { query.keyword.takeIf { key ->
        key.isNotBlank() && entries.any { matchesCourse(it.name,key) }
    }.orEmpty() }
    val kinds = gradeKind.findAll(question).map { it.value }
        .filter { it == "期中" || it == "期末" || "${it}成绩" in question }.toSet()
        .ifEmpty { setOfNotNull(query.kind.takeIf { it.isNotBlank() }) }
    val ranking = Regex("学分绩|绩点|排名|名次|gpa",RegexOption.IGNORE_CASE).containsMatchIn(question)
    val selected = entries.filter { e ->
        (periods.isEmpty() || periods.any { e.term.startsWith(it) }) &&
            (year == null || e.academicYear().startsWith(year)) &&
            (subjects.isEmpty() || subjects.any { matchesCourse(e.name,it) }) && matchesCourse(e.name,course) &&
            ("期中" in kinds || "期中" !in e.kind) && (kinds.isEmpty() || kinds.any { e.hasKind(it) }) &&
            (!ranking || e.course.valueOfField("参与学分绩") !in listOf("否","不参与","0","false"))
    }.sortedBy { termOrder(it.term) }
    if (selected.isEmpty()) return CampusAnswer("没有匹配的课程成绩记录，无法统计。")
    val names = selected.map { it.name }.distinct()
    if ((course.isNotBlank() || subjects.isNotEmpty()) && names.size > 1 && !requestsAllScores(question) &&
        !Regex("与|和|、").containsMatchIn(question))
        return CampusAnswer("请确认具体课程，暂不提供成绩。",names.take(4).map { CampusItem(it) },attachable=false)
    val groups = selected.groupBy { when {
        byYear -> it.academicYear()
        byTerm -> it.term.ifBlank { "学期未知" }
        else -> "已同步范围"
    } }
    val notes = buildList {
        add("本机按修读记录统计，补考重修分开计次")
        add(if (kinds.isEmpty()) "不含期中" else kinds.joinToString("、"))
        if (byYear) add("学年按秋季至次年夏季分组")
        if (ranking) add("剔除明确不参与学分绩的记录，非校方口径，不能据此推断排名或因果")
        if (course.isNotBlank() || subjects.isNotEmpty()) add(names.take(4).joinToString("、"))
        if (periods.any { termName -> selected.none { it.term.startsWith(termName) } }) add("部分指定学期无记录")
        if (groups.size > 1 && query.operation != "count") add("差值相对上一组有记录的数据")
    }
    val evidence = gradeReason.containsMatchIn(question)
    val compareCourses = Regex("课程|科目|哪门|哪些课|各科").containsMatchIn(question) &&
        Regex("变化|比较|对比|进步|退步").containsMatchIn(question)
    var previous: GradeGroup? = null
    val rows = groups.map { (title,records) ->
        val group = GradeGroup(records)
        val examples = groups.size <= 2 || title == groups.keys.last()
        val detail = group.describe(previous,query.operation,evidence && examples,compareCourses && examples)
        previous = group
        CampusItem(title,detail)
    }
    return CampusAnswer(notes.joinToString(" · "),rows,attachable=false)
}

// 用户说了具体课名，但该课不在已同步的课程中时，禁止退回全体均值。
private fun courseBeforeMetric(question: String): String? {
    if (Regex("排名|名次|学分绩|绩点|gpa",RegexOption.IGNORE_CASE).containsMatchIn(question)) return null
    val simplified = question.replace(gradeTerm,"").replace(gradeYear,"").replace(gradeKind,"")
        .replace(Regex("(?:按|本|各|每|分|上|下|所有|跨|不同|这|每个|最近两个)?学[期年]|为什么|请|帮我|计算|统计|分析|比较|对比|查询|查一下|看看|一下|我|的|所有|全部|各科|整体|总共|历年|每个|各个|这门|课程|学分|加权|[，,。？?\\s]"),"")
        .removePrefix("成绩")
    if (simplified.startsWith("平均")) return null
    return Regex("^([一-龥A-Za-z0-9（）()]+?)(?:成绩|分数|平均|均分|趋势)").find(simplified)?.groupValues?.get(1)
}

private fun ScoreEntry.academicYear(): String {
    val match = gradeTerm.find(term) ?: return "学年未知"
    val start = match.groupValues[1].toInt() - if (match.groupValues[2] == "秋") 0 else 1
    return "$start–${start+1}学年"
}

private fun ScoreEntry.hasKind(label: String) = listOf(kind,course.valueOfField("补考重修标记"),
    course.valueOfField("学生成绩类别")).any { value ->
        value != null && label in value && "非$label" !in value && "未$label" !in value
    }

private class GradeRecord(entry: ScoreEntry) {
    val name = entry.name
    val identity = name to entry.course.valueOfField("课程代码")
    private val raw = entry.course.valueOfField("最终成绩") ?: entry.course.valueOfField("成绩") ?: entry.course.valueOfField("总成绩")
    val mark = raw?.toDoubleOrNull()?.takeIf { it in 0.0..100.0 }
    val weight = entry.course.valueOfField("学分")?.toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() && mark != null }
    val failed = mark?.let { it < 60 } ?: (raw in listOf("不及格","不合格","未通过"))
}

private fun Double?.gradeNumber() = this?.let { String.format(Locale.ROOT,"%.2f",it) } ?: "无可用数据"

private class GradeGroup(private val entries: List<ScoreEntry>) {
    val records = entries.map(::GradeRecord)
    val scores = records.mapNotNull { it.mark }
    val mean = scores.takeIf { it.isNotEmpty() }?.average()
    val weighted = records.filter { it.weight != null }
    val credits = weighted.sumOf { it.weight!! }
    val average = if (credits > 0) weighted.sumOf { it.mark!! * it.weight!! } / credits else null

    fun describe(previous: GradeGroup?, operation: String, evidence: Boolean, compareCourses: Boolean) = buildList {
        add("共 ${records.size} 次，百分制 ${scores.size} 次，非百分制或缺分 ${records.size-scores.size}")
        if (operation !in listOf("average","weighted_average")) {
            val failed = records.filter { it.failed }
            add("不及格 ${failed.size} 次（${failed.distinctBy { it.name }.size} 个课名，百分制低于60或明确未通过），重修 ${entries.count { it.hasKind("重修") }} 次，补考 ${entries.count { it.hasKind("补考") }} 次")
        }
        if (operation == "count") return@buildList
        if (operation != "weighted_average") {
            add("均分 ${mean.gradeNumber()}")
            if (mean != null && previous?.mean != null) add("均分变化 ${(mean-previous.mean).gradeNumber()}")
        }
        if (operation != "average") {
            add("有效学分加权 ${average.gradeNumber()}（${weighted.size} 次）")
            if (average != null && previous?.average != null) add("加权变化 ${(average-previous.average).gradeNumber()}")
        }
        if (compareCourses && previous != null) {
            val before = previous.records.groupBy { it.identity }
            val changes = records.groupBy { it.identity }.mapNotNull { (key,rows) ->
                val first = before[key]?.singleOrNull()?.mark ?: return@mapNotNull null
                val last = rows.singleOrNull()?.mark ?: return@mapNotNull null
                key.first to (last-first)
            }.sortedByDescending { abs(it.second) }.take(2)
            if (changes.isEmpty()) add("没有两组均可唯一匹配的百分制课程")
            else add("同课分数变化节选 " + changes.joinToString("、") { "${it.first} ${it.second.gradeNumber()}" })
        } else if (evidence && average != null) {
            // 以比较期均分为基线，全部课程的贡献之和等于两期加权均分差。
            val base = previous?.average ?: average
            val effect = weighted.groupBy { it.name }.mapValues { (_,rows) ->
                rows.sumOf { (it.mark!!-base) * it.weight!! } / credits
            }
            val examples = effect.entries.filter { abs(it.value) >= 0.005 }
                .sortedByDescending { abs(it.value) }.take(2)
            if (examples.isNotEmpty()) add("相对${if (previous?.average == null) "本组" else "上组"}加权均分的贡献节选（分）" +
                examples.joinToString("、") { "${it.key} ${it.value.gradeNumber()}" })
        }
    }.joinToString("；")
}
