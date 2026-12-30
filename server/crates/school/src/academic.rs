//! 数据只来自已确认的学生端。返回固定错误码，不能把页面值写入错误。
use std::collections::BTreeSet;
pub type Result<T> = std::result::Result<T, &'static str>;

pub fn weeks(raw: &str) -> Result<Vec<u16>> {
    let mut result = BTreeSet::new();
    for part in raw.trim_end_matches('周').split(['，', ',', '、']) {
        let (a, b) = part.split_once('-').unwrap_or((part, part));
        let parse = |s: &str| {
            s.trim()
                .parse::<u16>()
                .ok()
                .filter(|n| (1..=53).contains(n))
                .ok_or("invalid_week")
        };
        let (a, b) = (parse(a)?, parse(b)?);
        if b < a {
            return Err("invalid_week");
        }
        result.extend(a..=b);
    }
    Ok(result.into_iter().collect())
}

pub fn complete_pages(seen: &[usize], last: usize, rows: usize, total: usize) -> Result<()> {
    if last == 0 || seen.iter().copied().ne(1..=last) || rows != total {
        return Err("incomplete_pages");
    }
    Ok(())
}

use crate::sync::{Record, record};
use chromiumoxide::{
    Page,
    cdp::browser_protocol::page::{
        DialogType, EventJavascriptDialogOpening, HandleJavaScriptDialogParams,
    },
};
use futures_util::StreamExt;
use serde_json::{Value, json};
pub fn unavailable(message: &str) -> bool {
    message.trim().trim_end_matches(['!', '！']) == "当前学期查询功能尚未开放"
}
pub async fn checked(page: &Page, script: String) -> Result<Value> {
    let mut dialogs = page
        .event_listener::<EventJavascriptDialogOpening>()
        .await
        .map_err(|_| "listener")?;
    let eval = page.evaluate(script);
    tokio::pin!(eval);
    tokio::select! {
    biased;
    event=dialogs.next()=>{
    let event=event.ok_or("closed")?;
    if event.r#type!=DialogType::Alert || !unavailable(&event.message)
    || !["http://jwts.hitwh.edu.cn/","https://jwts.hitwh.edu.cn/"].iter().any(|p|event.url.starts_with(p)){return Err("manual_dialog")}
    // Lightpanda 会在通知 CDP 后自动关闭 alert。仅在上面核实来源、类型和文案后接受这一回执。
    match page.execute(HandleJavaScriptDialogParams::new(true)).await {
        Ok(_) => (),
        Err(chromiumoxide::error::CdpError::Chrome(e))
            if e.code == -32000 && e.message == "No dialog is showing" => (),
        Err(_) => return Err("dialog_failed"),
    }
    println!("TERM_NOT_OPEN");
    Err("term_not_open")
    }
    value=&mut eval=>value.map_err(|_|"evaluate_failed")?.into_value::<Value>().map_err(|_|"bad_shape")
    }
}

pub async fn call(page: &Page, op: &str, arg: Value, fields: &[&str]) -> Result<Value> {
    let script = include_str!("read.js")
        .replace("__OP__", &json!(op).to_string())
        .replace("__FIELDS__", &json!(fields).to_string())
        .replace("__ARG__", &arg.to_string());
    let start = std::time::Instant::now();
    let value = checked(page, script).await?;
    if value.is_string() {
        return Err(match value.as_str() {
            Some("verification") => "verification",
            Some("no_schedule") => "no_schedule",
            Some("load_timeout") => "load_timeout",
            Some("filter_unknown") => "filter_unknown",
            Some("row_changed") => "row_changed",
            Some("page_missing") => "page_missing",
            _ => "structure_changed",
        });
    }
    if value == true {
        println!("NAV {op} ms={}", start.elapsed().as_millis());
    }
    Ok(value)
}
pub async fn open(page: &Page, name: &str) -> Result<()> {
    if ![
        "个人信息",
        "个人课表查询",
        "考试详细查询",
        "学分绩查询",
        "个人成绩",
        "学习进度",
        "四六级成绩",
        "创新学分",
        "空教室查询",
    ]
    .contains(&name)
    {
        return Err("outside_scope");
    }
    call(page, "open", json!(name), &[]).await.map(|_| ())
}
// 每个新会话只核对学号。完整资料由缺项或本人刷新任务单独读取。
pub async fn student_identity(page: &Page) -> Result<Value> {
    open(page, "个人信息").await?;
    call(page, "profile", Value::Null, &["学号"]).await
}
pub async fn profile(page: &Page) -> Result<Value> {
    open(page, "个人信息").await?;
    current_profile(page).await
}

// 手机核对学号后仍停留在本人页，补齐档案不需要再点击一次菜单。
pub(crate) async fn current_profile(page: &Page) -> Result<Value> {
    let fields = ["学号", "姓名", "学院", "专业", "年级", "班级", "性别"];
    let mut obj = call(page, "profile", Value::Null, &fields).await?;
    if fields
        .iter()
        .any(|k| *k != "性别" && obj[k].as_str().is_none_or(|s| s.is_empty()))
    {
        return Err("profile_incomplete");
    }
    obj["学校"] = json!("哈尔滨工业大学");
    obj["校区"] = json!("威海");
    obj["学籍状态"] = Value::Null;
    Ok(obj)
}
pub fn string(v: &Value) -> Result<&str> {
    v.as_str().filter(|s| !s.is_empty()).ok_or("field_missing")
}
pub fn array(v: &Value) -> Result<&Vec<Value>> {
    v.as_array().ok_or("list_missing")
}
pub fn selected<'a>(v: &'a Value, name: &str) -> Result<&'a str> {
    string(&v["options"][name][0])
}
pub fn options<'a>(v: &'a Value, name: &str) -> Result<Vec<&'a str>> {
    array(&v["options"][name][1])?.iter().map(string).collect()
}

pub async fn table(page: &Page, fields: &[&str]) -> Result<Value> {
    call(page, "rows", Value::Null, fields).await
}
pub fn rows(t: &Value, required: &[&str]) -> Result<Vec<Value>> {
    let headers = array(&t["headers"])?;
    if !required
        .iter()
        .all(|k| headers.iter().filter(|v| *v == k).count() == 1)
    {
        return Err("header_changed");
    }
    let mut out = Vec::new();
    for data in array(&t["data"])? {
        let cells = array(data)?;
        if cells.len() != headers.len() {
            return Err("cell_count");
        }
        let mut obj = json!({});
        for (k, v) in headers.iter().zip(cells) {
            obj[string(k)?] = if v == "" { Value::Null } else { v.clone() };
        }
        out.push(obj)
    }
    Ok(out)
}
fn n(v: &Value) -> Result<usize> {
    v.as_u64().map(|x| x as usize).ok_or("invalid_pager")
}

pub async fn scores(page: &Page, kind: &str, terms: &[String]) -> Result<Vec<Record>> {
    open(page, "个人成绩").await?;
    call(page, "sub", json!(kind), &[]).await?;
    let fields = [
        "学年学期",
        "开课院系",
        "课程代码",
        "课程名称",
        "课程性质",
        "课程类别",
        "学分",
        "成绩",
        "成绩备注",
        "是否考试课",
        "参与学分绩",
        "补考重修标记",
        "总成绩",
        "最终成绩",
        "学生成绩类别",
        "成绩提交时间",
    ];
    let mut out = vec![];
    let mut ranges = terms.to_vec();
    if ranges.is_empty() {
        ranges.push(String::new())
    }
    for term in ranges {
        if !term.is_empty() {
            call(page, "filter", json!({"pageXnxq":term}), &[]).await?;
        }
        let mut seen = vec![];
        let mut batch = vec![];
        let mut last = None;
        let mut signatures = BTreeSet::new();
        loop {
            let snap = table(page, &fields).await?;
            let current = n(&snap["page"])?;
            let pages = n(&snap["pages"])?;
            let size = n(&snap["size"])?;
            if current != seen.len() + 1
                || current > pages
                || pages > 500
                || last.replace(pages).is_some_and(|v| v != pages)
            {
                return Err("page_drift");
            }
            if !term.is_empty() && selected(&snap, "pageXnxq")? != term {
                return Err("term_changed");
            }
            let tables = array(&snap["list"])?;
            let [t] = tables.as_slice() else {
                return Err("score_table_changed");
            };
            let list = rows(
                t,
                &[
                    "学年学期",
                    "课程代码",
                    "课程名称",
                    if kind == "期末成绩查询" {
                        "最终成绩"
                    } else {
                        "成绩"
                    },
                ],
            )?;
            if (current < pages && size != list.len())
                || (pages > 1 && list.is_empty())
                || !signatures.insert(json!(list).to_string())
            {
                return Err("page_repeated");
            }
            seen.push(current);
            let total = (pages - 1) * size + list.len();
            batch.extend(list);
            if current == pages {
                complete_pages(&seen, pages, batch.len(), total)?;
                break;
            }
            crate::dispatch::checkpoint(3).await?;
            call(page, "next", json!(current + 1), &[]).await?;
        }
        let mut occurrences = std::collections::BTreeMap::new();
        for row in batch {
            let semester = string(&row["学年学期"])?;
            if !term.is_empty() && semester != term {
                return Err("term_changed");
            }
            let key = json!([
                kind,
                semester,
                string(&row["课程代码"])?,
                string(&row["课程名称"])?,
                row["开课院系"],
                row["补考重修标记"],
                row["学生成绩类别"]
            ])
            .to_string();
            let count = occurrences.entry(key.clone()).or_insert(0);
            *count += 1;
            out.push(record(
                semester,
                &format!("{key}#{count}"),
                json!({"kind":kind,"course":row}),
            ))
        }
    }
    Ok(out)
}

pub async fn progress(page: &Page) -> Result<Vec<Record>> {
    open(page, "学习进度").await?;
    let fields = [
        "要求门数",
        "已完成门数",
        "未完成门数",
        "要求学分",
        "已完成学分",
        "未完成学分",
        "学分类别",
        "模块名称",
        "是否必修",
        "已完成门数|要求门数",
        "已完成学分|要求学分",
        "已完成模块数|要求模块数",
        "模块是否通过",
    ];
    let v = table(page, &fields).await?;
    let [a, b, c, d] = array(&v["list"])?.as_slice() else {
        return Err("progress_changed");
    };
    let counts = rows(a, &fields[..3])?;
    let credits = rows(b, &fields[3..6])?;
    if counts.is_empty() || credits.is_empty() {
        return Err("empty_progress");
    }
    Ok(vec![record(
        "all",
        "progress",
        json!({"counts":counts,"credits":credits,"categories":rows(c,&["学分类别"])?, "modules":rows(d,&["模块名称","模块是否通过"])?, "referenceOnly":true}),
    )])
}
pub async fn innovation(page: &Page) -> Result<Vec<Record>> {
    open(page, "创新学分").await?;
    let fields = [
        "学年学期",
        "课程代码",
        "课程名称",
        "学分",
        "类别",
        "年度",
        "讲座名称",
        "项目代码",
        "项目名称",
        "结题状态",
        "项目类型",
        "竞赛编号",
        "竞赛名称",
        "创业编号",
        "公司名称",
        "成立时间",
        "类别名称",
        "审核状态",
        "论文编号",
        "论文名称",
        "发表时间",
        "出版年份",
        "专利编号",
        "专利名称",
        "发表年份",
    ];
    let v = table(page, &fields).await?;
    let tables = array(&v["list"])?;
    let types = [
        ("课程", "课程名称"),
        ("讲座", "讲座名称"),
        ("项目学习计划", "项目名称"),
        ("大创", "项目名称"),
        ("竞赛", "竞赛名称"),
        ("创业实践", "公司名称"),
        ("论文", "论文名称"),
        ("专利", "专利名称"),
    ];
    if tables.len() != 8 || n(&v["pages"])? != 1 {
        return Err("innovation_changed");
    }
    let mut out = vec![];
    for ((kind, name), t) in types.into_iter().zip(tables) {
        for row in rows(t, &[name])? {
            let id = [
                "课程代码",
                "项目代码",
                "竞赛编号",
                "创业编号",
                "论文编号",
                "专利编号",
            ]
            .iter()
            .find_map(|k| row[k].as_str());
            let date = [
                "学年学期",
                "年度",
                "成立时间",
                "发表时间",
                "出版年份",
                "发表年份",
            ]
            .iter()
            .find_map(|k| row[k].as_str());
            let key = json!([id, string(&row[name])?, date]).to_string();
            out.push(record(
                kind,
                &key,
                json!({"source":"创新学分","category":kind,"detail":row}),
            ))
        }
    }
    Ok(out)
}
pub async fn cet(page: &Page) -> Result<Vec<Record>> {
    open(page, "四六级成绩").await?;
    let v = call(page, "cet", Value::Null, &[]).await?;
    let mut out = vec![];
    for line in v[0]
        .as_str()
        .ok_or("cet_layout")?
        .lines()
        .filter(|s| !s.trim().is_empty())
    {
        let level = ["英语四级", "英语六级"]
            .into_iter()
            .find(|l| line.starts_with(l))
            .ok_or("cet_layout")?;
        let date = line
            .split_once("时间")
            .and_then(|(_, s)| s.split_once('月'))
            .map(|(s, _)| s.trim())
            .ok_or("cet_date")?;
        if date.chars().count() > 7 || !date.chars().all(|c| c.is_ascii_digit() || c == '年') {
            return Err("cet_date");
        }
        let mark = line
            .split_once("成绩")
            .and_then(|(_, s)| s.trim().parse::<u16>().ok())
            .filter(|v| *v <= 710)
            .ok_or("cet_mark")?;
        out.push(record(
            level,
            date,
            json!({"level":level,"date":format!("{date}月"),"score":mark,"source":"四六级成绩"}),
        ))
    }
    Ok(out)
}

fn meeting_sessions(lines: &[&str]) -> Result<Vec<Value>> {
    // 同一课程的教室可能另起一行，且由前面连续多段周次共用。
    let details = lines.join("");
    let mut ranges = details.split('[').peekable();
    let mut teacher = ranges.next().ok_or("course_shape")?;
    let mut sessions = vec![];
    let mut pending = 0;
    while let Some(part) = ranges.next() {
        let (range, tail) = part.split_once(']').ok_or("week_range")?;
        let tail = tail.trim_start_matches('周');
        let (place, next_teacher) = if ranges.peek().is_some() {
            tail.rsplit_once(['，', ',']).ok_or("course_shape")?
        } else {
            (tail, "")
        };
        sessions.push(json!({"teacher":teacher,"weeks":weeks(range)?,"place":""}));
        if !place.is_empty() {
            for session in &mut sessions[pending..] {
                session["place"] = json!(place);
            }
            pending = sessions.len();
        }
        if !next_teacher.is_empty() {
            teacher = next_teacher;
        }
    }
    Ok(sessions)
}

// 周表标题只有月日。用两端共同校验跨月时的天数，不从设备年份猜测闰年。
pub fn week_dates(title: &str) -> Result<Vec<String>> {
    let invalid = "week_dates";
    let (_, range) = title
        .trim()
        .trim_end_matches(')')
        .rsplit_once('(')
        .ok_or(invalid)?;
    let (from, to) = range.split_once('-').ok_or(invalid)?;
    let parse = |s: &str| {
        let (month, day) = s.split_once('/').ok_or(invalid)?;
        let month = month.parse::<u16>().map_err(|_| invalid)?;
        let day = day.parse::<u16>().map_err(|_| invalid)?;
        let max = match month {
            2 => 29,
            4 | 6 | 9 | 11 => 30,
            1..=12 => 31,
            _ => return Err(invalid),
        };
        if !(1..=max).contains(&day) {
            return Err(invalid);
        }
        Ok((month, day, max))
    };
    let (m, d, max) = parse(from)?;
    let (end_month, end_day, _) = parse(to)?;
    let last = if m == end_month && d + 6 == end_day {
        max
    } else if end_month == m % 12 + 1
        && (d + 6 == max + end_day || (m == 2 && d + 6 == 28 + end_day && d <= 28))
    {
        d + 6 - end_day
    } else {
        return Err(invalid);
    };
    Ok((d..=d + 6)
        .map(|day| {
            if day <= last {
                format!("{m:02}/{day:02}")
            } else {
                format!("{end_month:02}/{:02}", day - last)
            }
        })
        .collect())
}

pub fn schedule(v: &Value) -> Result<Record> {
    let grid = array(&v["grid"])?;
    let term = selected(v, "xnxq")?;
    if grid.len() != 7
        || ![
            "星期一",
            "星期二",
            "星期三",
            "星期四",
            "星期五",
            "星期六",
            "星期日",
        ]
        .iter()
        .enumerate()
        .all(|(i, s)| grid[0][i + 1].as_str().is_some_and(|x| x.starts_with(s)))
    {
        return Err("week_header");
    }
    let week = selected(v, "zc").ok();
    let mut entries = vec![];
    for (slot, row) in grid[1..].iter().enumerate() {
        let cells = array(row)?;
        if cells.len() != 9 || cells[1] != format!("{}-{}", slot * 2 + 1, slot * 2 + 2) {
            return Err("period_changed");
        }
        for (day, cell) in cells[2..].iter().enumerate() {
            let raw = cell.as_str().ok_or("schedule_cell")?;
            let lines = raw
                .lines()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .collect::<Vec<_>>();
            let mut i = 0;
            while i < lines.len() {
                let name = lines[i];
                i += 1;
                let start = i;
                while i < lines.len()
                    && (i == start
                        || lines[i].contains('[')
                        || !lines.get(i + 1).is_some_and(|s| s.contains('[')))
                {
                    i += 1;
                }
                if i == start || !lines[start].contains('[') {
                    return Err("course_shape");
                }
                let sessions = meeting_sessions(&lines[start..i])?;
                entries
                    .push(json!({"day":day+1,"period":cells[1],"name":name,"sessions":sessions}));
            }
        }
    }
    let mut data = json!({"term":term,"week":week,"entries":entries});
    if week.is_some() {
        data["dates"] = json!(week_dates(string(&v["title"])?)?);
    }
    Ok(record(term, week.unwrap_or("total"), data))
}
pub async fn grid(page: &Page) -> Result<Value> {
    call(page, "schedule", Value::Null, &[]).await
}
pub async fn weekly(page: &Page) -> Result<Value> {
    open(page, "个人课表查询").await?;
    call(page, "sub", json!("学生周课表"), &[]).await?;
    let v = grid(page).await?;
    selected(&v, "zc")?;
    Ok(v)
}
const EXAM_FIELDS: [&str; 6] = [
    "课程名称",
    "课程代码",
    "考试地点",
    "座位号",
    "考试具体时间",
    "考试时间段",
];

pub async fn exams(page: &Page) -> Result<(Vec<Record>, String, Vec<String>)> {
    open(page, "考试详细查询").await?;
    let first = table(page, &EXAM_FIELDS).await?;
    let term = selected(&first, "xnxq")?.to_owned();
    let terms = options(&first, "xnxq")?
        .into_iter()
        .filter(|s| s.starts_with("20"))
        .map(str::to_owned)
        .collect::<Vec<_>>();
    if !terms.contains(&term) {
        return Err("exam_filter");
    }
    let records = exam_pages(page, first, &term, "-全部-").await?;
    Ok((records, term, terms))
}

pub(crate) async fn makeup_exams(page: &Page, term: &str) -> Result<Vec<Record>> {
    let first = table(page, &EXAM_FIELDS).await?;
    exam_pages(page, first, term, "补考").await
}

async fn exam_pages(page: &Page, first: Value, term: &str, kind: &str) -> Result<Vec<Record>> {
    let mut pages = vec![first];
    let count = n(&pages[0]["pages"])?;
    if !(1..=500).contains(&count) {
        return Err("exam_paging");
    }
    for i in 1..=count {
        if i > 1 {
            crate::dispatch::checkpoint(2).await?;
            call(page, "next", json!(i), &[]).await?;
            pages.push(table(page, &EXAM_FIELDS).await?);
        }
        let v = &pages[i - 1];
        verify_exam_page(v, term, kind, i, count)?;
    }
    exam_page_records(&pages, term)
}

fn verify_exam_page(v: &Value, term: &str, kind: &str, index: usize, count: usize) -> Result<()> {
    if selected(v, "xnxq")? != term || selected(v, "kssjd")? != kind {
        return Err("filter_changed");
    }
    if n(&v["page"])? != index || n(&v["pages"])? != count {
        return Err("page_drift");
    }
    Ok(())
}

fn exam_rows(v: &Value) -> Result<Vec<Value>> {
    let [t] = array(&v["list"])?.as_slice() else {
        return Err("exam_structure");
    };
    rows(t, &EXAM_FIELDS)
}

pub fn exam_records(v: &Value, term: &str) -> Result<Vec<Record>> {
    if n(&v["pages"])? != 1 {
        return Err("exam_paging");
    }
    encode_exams(exam_rows(v)?, term)
}

// 全部页面核实后统一编号，同课的多场考试可跨页。
pub fn exam_page_records(pages: &[Value], term: &str) -> Result<Vec<Record>> {
    let first = pages.first().ok_or("exam_paging")?;
    if pages.len() == 1 {
        return exam_records(first, term);
    }
    let size = n(&first["size"])?;
    let kind = selected(first, "kssjd")?;
    let mut batch = vec![];
    let mut signatures = BTreeSet::new();
    for (index, v) in pages.iter().enumerate() {
        verify_exam_page(v, term, kind, index + 1, pages.len())?;
        let list = exam_rows(v)?;
        if n(&v["size"])? != size
            || list.is_empty()
            || list.len() > size
            || (index + 1 < pages.len() && list.len() != size)
            || !signatures.insert(json!(&list).to_string())
        {
            return Err("exam_paging");
        }
        batch.extend(list);
    }
    encode_exams(batch, term)
}
fn encode_exams(batch: Vec<Value>, term: &str) -> Result<Vec<Record>> {
    let mut out = vec![];
    let mut counts = std::collections::BTreeMap::new();
    for mut row in batch {
        let key = json!([
            term,
            string(&row["课程代码"])?,
            string(&row["课程名称"])?,
            row["考试时间段"]
        ])
        .to_string();
        let count = counts.entry(key.clone()).or_insert(0);
        *count += 1;
        let raw = row["考试具体时间"].as_str().unwrap_or("").to_owned();
        let valid = |s: &str| {
            s.split_once(':').is_some_and(|(h, m)| {
                h.len() <= 2
                    && m.len() == 2
                    && h.parse::<u8>().is_ok_and(|h| h < 24)
                    && m.parse::<u8>().is_ok_and(|m| m < 60)
            })
        };
        let times = raw
            .rsplit_once('-')
            .map(|(a, b)| {
                (
                    a.trim().rsplit([')', '）', ' ']).next().unwrap_or(""),
                    b.trim(),
                )
            })
            .filter(|(a, b)| valid(a) && valid(b));
        row["start"] = json!(times.map(|p| p.0));
        row["end"] = json!(times.map(|p| p.1));
        row["pending"] = json!(raw.is_empty() || raw.contains("待定"));
        row["type"] = match row["考试时间段"].as_str() {
            Some(s @ ("补考" | "期中" | "期末")) => json!(s),
            _ => Value::Null,
        };
        out.push(record(term, &format!("{key}#{count}"), row))
    }
    Ok(out)
}
pub async fn gpa(page: &Page) -> Result<(Vec<Record>, Vec<String>)> {
    open(page, "学分绩查询").await?;
    let grades = crate::grades::read(page).await?;
    let mut data = json!(grades);
    let courses = data["courses"].take();
    data.as_object_mut().unwrap().remove("courses");
    let mut out = vec![record("cumulative", "summary", data)];
    let mut terms = BTreeSet::new();
    let mut counts = std::collections::BTreeMap::new();
    for c in array(&courses)? {
        terms.insert(string(&c["term"])?.to_owned());
        let key = json!([c["term"], c["code"], c["name"], c["department"]]).to_string();
        let count = counts.entry(key.clone()).or_insert(0);
        *count += 1;
        out.push(record("courses", &format!("{key}#{count}"), c.clone()))
    }
    Ok((out, terms.into_iter().collect()))
}
pub async fn range(page: &Page, from: &str, to: &str, scope: &str) -> Result<Record> {
    call(page, "range", json!([from, to]), &[]).await?;
    let v = call(page, "summary", Value::Null, &[]).await?;
    if selected(&v, "pageXnxqks")? != from || selected(&v, "pageXnxqjs")? != to {
        return Err("term_changed");
    }
    let terms = array(&v["terms"])?;
    let menu = options(&v, "pageXnxqks")?;
    let index = |term: &str| menu.iter().position(|s| *s == term).ok_or("unknown_term");
    let valid = index(to)?..=index(from)?;
    if terms.is_empty()
        || terms.iter().any(|t| {
            !t.as_str()
                .and_then(|s| index(s).ok())
                .is_some_and(|i| valid.contains(&i))
        })
    {
        return Err("range_mismatch");
    }
    let mut data = json!({"from":from,"to":to,"totalsScopeVerified":false});
    let values = array(&v["summary"])?;
    for (label, key) in [
        ("您的平均学分绩为：", "average_text"),
        ("专业排名为：", "rank"),
        ("∑考试课学分绩：", "exam_points"),
        ("∑考试课学分数：", "exam_credits"),
        ("考查课不及格学分数：", "failed_non_exam_credits"),
        ("计算学期数：", "calculated_terms"),
    ] {
        let mut matches = values.iter().filter(|s| s[0] == label);
        let val = string(&matches.next().ok_or("summary_missing")?[1])?;
        if matches.next().is_some() {
            return Err("duplicate_summary");
        }
        data[key] = if key == "rank" {
            let (a, b) = val.split_once('/').ok_or("bad_rank")?;
            let (a, b) = (
                a.trim().parse::<u32>().map_err(|_| "bad_rank")?,
                b.trim().parse::<u32>().map_err(|_| "bad_rank")?,
            );
            if a == 0 || a > b {
                return Err("bad_rank");
            }
            json!([a, b])
        } else if key == "calculated_terms" {
            json!(val.parse::<u32>().map_err(|_| "bad_terms")?)
        } else {
            let num = val.parse::<f64>().map_err(|_| "bad_number")?;
            if !num.is_finite() || num < 0. {
                return Err("bad_number");
            }
            if key == "average_text" {
                data["average"] = json!(num);
                json!(val)
            } else {
                json!(num)
            }
        };
    }
    Ok(record(scope, from, data))
}
