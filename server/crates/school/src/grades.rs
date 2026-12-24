//! 只读当前账号已打开的学分绩查询页。原始数据不实现 Debug，不写日志或缓存。
use chromiumoxide::Page;
use std::time::Instant;

pub type Snapshot = (Vec<(String, String)>, Vec<Vec<String>>);
type Result<T> = std::result::Result<T, &'static str>;

#[derive(serde::Serialize)]
pub struct Grades {
    pub average_text: String,
    pub calculated_terms: u32,
    pub average: f64,
    pub rank: (u32, u32),
    pub exam_points: f64,
    pub exam_credits: f64,
    pub failed_non_exam_credits: f64,
    pub courses: Vec<Course>,
}

#[derive(serde::Serialize)]
pub struct Course {
    pub term: String,
    pub code: String,
    pub name: String,
    pub nature: String,
    pub category: String,
    pub department: String,
    pub exam: bool,
    pub credits: f64,
    pub score: f64,
    pub points: Option<f64>,
}

fn number(s: &str) -> Result<f64> {
    s.trim()
        .parse::<f64>()
        .ok()
        .filter(|n| n.is_finite() && *n >= 0.)
        .ok_or("invalid_grade_number")
}

pub fn parse((summary, rows): Snapshot) -> Result<Grades> {
    let field = |label: &str| {
        let mut hits = summary
            .iter()
            .filter(|(key, _)| key.trim().trim_end_matches(['：', ':']) == label);
        let value = hits.next().ok_or("grade_summary_missing")?.1.trim();
        if hits.next().is_some() {
            return Err("grade_summary_duplicate");
        }
        Ok(value)
    };
    let (place, total) = field("专业排名为")?
        .split_once('/')
        .ok_or("grade_rank_invalid")?;
    let as_rank = |s: &str| s.trim().parse::<u32>().map_err(|_| "grade_rank_invalid");
    let rank = (as_rank(place)?, as_rank(total)?);
    if rank.0 == 0 || rank.0 > rank.1 {
        return Err("grade_rank_invalid");
    }
    let (header, data) = rows.split_first().ok_or("grade_table_missing")?;
    if data.is_empty() {
        return Err("grade_rows_missing");
    }
    let names = [
        "学年学期",
        "课程代码",
        "课程名称",
        "课程性质",
        "课程类别",
        "开课院系",
        "是否考试课",
        "学分",
        "成绩",
        "学分绩",
    ];
    let mut idx = [0; 10];
    for (i, key) in names.iter().enumerate() {
        let mut columns = header.iter().enumerate().filter(|(_, v)| v.trim() == *key);
        idx[i] = columns.next().ok_or("grade_column_missing")?.0;
        if columns.next().is_some() {
            return Err("grade_column_duplicate");
        }
    }
    let mut courses = Vec::with_capacity(data.len());
    let (mut points_sum, mut credits_sum) = (0., 0.);
    for row in data {
        if row.len() != header.len() {
            return Err("grade_row_incomplete");
        }
        let [
            term,
            code,
            name,
            nature,
            category,
            department,
            exam,
            credits,
            score,
            points,
        ] = idx.map(|i| row[i].trim());
        if term.is_empty() || code.is_empty() || name.is_empty() {
            return Err("grade_course_missing");
        }
        let points = match (exam, points) {
            ("", "") => None,
            ("是", s) => Some(number(s)?),
            _ => return Err("grade_exam_changed"),
        };
        let credits = number(credits)?;
        let score = number(score)?;
        if let Some(value) = points {
            if (credits * score - value).abs() > 0.005 {
                return Err("grade_product_mismatch");
            }
            points_sum += value;
            credits_sum += credits;
        }
        courses.push(Course {
            term: term.into(),
            code: code.into(),
            name: name.into(),
            nature: nature.into(),
            category: category.into(),
            department: department.into(),
            exam: exam == "是",
            credits,
            score,
            points,
        });
    }
    let exam_points = number(field("∑考试课学分绩")?)?;
    let exam_credits = number(field("∑考试课学分数")?)?;
    if (exam_points - points_sum).abs() > 0.005 || (exam_credits - credits_sum).abs() > 0.005 {
        return Err("grade_totals_mismatch");
    }
    Ok(Grades {
        average_text: field("您的平均学分绩为")?.to_owned(),
        calculated_terms: field("计算学期数")?
            .parse()
            .map_err(|_| "invalid_term_count")?,
        average: number(field("您的平均学分绩为")?)?,
        rank,
        exam_points,
        exam_credits,
        failed_non_exam_credits: number(field("考查课不及格学分数")?)?,
        courses,
    })
}

// 仅传输两个表的指定节点，不传整页 HTML、链接、表单和用户身份。
pub async fn read(page: &Page) -> Result<Grades> {
    let start = Instant::now();
    let result=page.evaluate(r#"(() => {
        if(!['http://jwts.hitwh.edu.cn','https://jwts.hitwh.edu.cn'].includes(location.origin))return null;
        const links=[...document.links].filter(a=>a.textContent.trim()==='学分绩查询' && a.getClientRects().length);
        if(links.length!==1||links[0].origin!==location.origin||!links[0].target)return null;
        const frames=[...document.querySelectorAll('iframe')].filter(f=>f.name===links[0].target);
        const d=frames.length===1 && frames[0].contentDocument;
        if(!d||d.location.origin!==location.origin||d.readyState!=='complete')return null;
        const tables=[...d.querySelectorAll("table")].filter(t=>t.getClientRects().length);
        if(tables.length!==2)return null;
        if ([...d.querySelectorAll('a,button')].some(e=>e.getClientRects().length&&/^(下页|下一页|末页|尾页)$/.test(e.textContent.trim())))return false;
        const summary=[...tables[0].querySelectorAll('span')].filter(e=>e.nextElementSibling?.matches('span')&&e.textContent.trim().endsWith('：'));
        if(!summary.length||tables[1].rows.length<2)return null;
        return [summary.map(e=>[e.textContent,e.nextElementSibling.textContent]),
            [...tables[1].rows].map(row=>[...row.cells].map(c=>c.textContent))];
    })()"#).await.map_err(|_|"grade_frame_unavailable")?;
    if result.value().is_none() {
        return Err("grade_frame_pending");
    }
    if result.value().and_then(|v| v.as_bool()) == Some(false) {
        return Err("grade_pagination_unverified");
    }
    let snapshot = result
        .into_value::<Snapshot>()
        .map_err(|_| "grade_shape_changed")?;
    let parse_start = Instant::now();
    let grades = parse(snapshot)?;
    let parse_us = parse_start.elapsed().as_micros();
    let terms = grades
        .courses
        .iter()
        .map(|c| &c.term)
        .collect::<std::collections::HashSet<_>>()
        .len();
    let exam_count = grades.courses.iter().filter(|c| c.exam).count();
    println!(
        "GRADE_READ rows={} terms={terms} exams={exam_count} snapshot_us={} parse_us={parse_us}",
        grades.courses.len(),
        parse_start.duration_since(start).as_micros()
    );
    Ok(grades)
}
