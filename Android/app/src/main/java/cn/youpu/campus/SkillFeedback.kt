package cn.youpu.campus

// 提议只带回可识别的方法名和反馈次数，不将原话、模型回复或推测写成步骤。
private val methodName = Regex("番茄钟|番茄工作法|思维导图|费曼学习法|主动回忆|间隔复习|间隔重复|错题本|错题复盘|" +
    "先盲听再跟读|先回忆再核对|先做题再看答案|盲听|跟读")
private val positiveFeedback = Regex(
    "(?:我(?:觉得|发现|用过|用了|使用了|用|试了|试过)?)?("+methodName.pattern+")" +
    "(?:这个方法|这种方法)?(?:对我(?:来说)?)?(?:确实|真的|还是|依然)?(?:非常|特别|很|挺|真)?" +
    "(?:有效|有用|有帮助|管用|好用|效果很好|效果不错|帮助很大)")
private val uncertainFeedback = Regex("(?<!来)说|听闻|告诉|转述|引用|提到|别人|同学|朋友|老师|假如|如果|可能|也许|猜|似乎|好像|" +
    "不确定|以前|过去|暂时|临时|这周|本周|本学期|这学期|[?？]")
private val negativeFeedback = Regex("没(?:有)?(?:用|效果|帮助)|无效|不(?:太)?(?:适合|好用|管用|有效|喜欢)|效果差|效果不好")

private fun String.feedbackText() = replace("，","").replace(",","").replace(" ","")

internal fun MemoryEvidence.hasMethodFeedback() = source == MemorySource.CHAT && goalId.isNotBlank() &&
    !uncertainFeedback.containsMatchIn(text) && text.memoryLines().any { line ->
        val normalized = line.feedbackText()
        positiveFeedback.matches(normalized) ||
            methodName.containsMatchIn(normalized) && negativeFeedback.containsMatchIn(normalized)
    }

internal fun methodSuggestion(
    book: MemoryBook, chats: List<ChatThread>, items: List<LibraryItem>, goal: String
): LibraryRequest? {
    val history = book.policy.permits(MemorySource.CHAT,true)
    val ongoing = book.policy.permits(MemorySource.CHAT,false)
    if (goal.isBlank() || (!history || book.historicalFeedback.isEmpty()) &&
        (!ongoing || book.newFeedback.isEmpty())) return null

    val blocked = mutableSetOf<String>()
    val active = mutableMapOf<String,MutableList<MemoryEntry>>()
    for (entry in book.entries.filter { it.goalId == goal }) {
        for (ref in entry.refs.filter { it.source == MemorySource.CHAT }) {
            if (ref.suspended || entry.paused || entry.reason.isNotBlank() || entry.until != null) blocked += ref.id
            else if (book.policy.permits(ref.source,ref.history)) active.getOrPut(ref.id) { mutableListOf() } += entry
            else blocked += ref.id
        }
    }
    val counts = linkedMapOf<String,MutableSet<String>>()
    val rejected = mutableSetOf<String>()
    for (chat in chats.filterNot { it.isolated }) for (turn in chat.turns) {
        if (turn.goalId != goal || turn.search || turn.forgotten || turn.origin.isBlank() || turn.origin in blocked) continue
        if (!(history && turn.origin in book.historicalFeedback || ongoing && turn.origin in book.newFeedback)) continue
        val evidence = active[turn.origin].orEmpty()
        val question = turn.question
        if (uncertainFeedback.containsMatchIn(question)) continue
        for (line in question.memoryLines()) {
            val text = line.feedbackText()
            val positive = positiveFeedback.matchEntire(text)
            val method = positive?.groupValues?.get(1) ?: methodName.find(text)?.value ?: continue
            if (evidence.isNotEmpty() && evidence.none { method in it.text && it.supportsEvidence(question) }) continue
            if (negativeFeedback.containsMatchIn(text)) rejected += method
            if (positive == null || memoryFact(line) in book.forgotten || memoryFact(method) in book.forgotten) continue
            counts.getOrPut(method) { mutableSetOf() } += turn.origin
        }
    }
    val (method,origins) = counts.entries.firstOrNull { (name,ids) ->
        ids.size >= 2 && name !in rejected && items.none { item ->
            val step = item.current
            !item.memory && (step.goalId.isEmpty() || step.goalId == goal) && (name in step.title || name in step.body)
        }
    } ?: return null
    return LibraryRequest(text=method,goalId=goal,
        basis="在同一目标的普通对话中，你有 "+origins.size+" 次明确反馈此方法有效。下面是可修改的示例步骤。",
        suggestedSteps=exampleSteps(method))
}

private fun exampleSteps(method: String) = when (method) {
    "番茄钟","番茄工作法" -> "选一项能在一轮内完成的小任务\n设定适合自己的专注时长，只做这件事\n记下进度，短暂休息后再决定是否继续"
    "思维导图" -> "写下中心问题，凭记忆画出分支\n补充每个分支的例子，再对照材料查漏"
    "费曼学习法" -> "用自己的话向初学者解释一个概念\n标出讲不清的地方，核对材料后再讲一次"
    "主动回忆","先回忆再核对" -> "合上材料，写出能记住的要点\n对照原文查漏，再独立复述一遍"
    "间隔复习","间隔重复" -> "不看答案回忆上次内容\n核对错漏，难点提早再练，熟悉的内容延后复习"
    "错题本","错题复盘" -> "遮住答案重新做一遍\n标出第一处错误和原因，再做一道同类题"
    "先盲听再跟读" -> "不看原文听一遍，记下听到的要点\n对照原文定位漏听处，再逐句跟读"
    "盲听" -> "不看原文听一遍，记下要点\n重听不确定的句子，最后核对原文"
    "跟读" -> "听一句原音，模仿节奏和重音\n对照原音纠正，再连起来跟读"
    else -> "先独立尝试，写下思路\n对照答案找到差异，再不看答案试一次"
}
