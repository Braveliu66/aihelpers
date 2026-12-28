//! 校区公共栏目。只接收白名单字段，不把校方响应或个人会话写入日志。
use crate::academic::Result;
use base64::{Engine, engine::general_purpose::STANDARD};
use chrono::{NaiveDate, NaiveDateTime};
use regex::Regex;
use scraper::{Html, Selector};
use serde_json::{Value, json};
use std::sync::LazyLock;
use url::Url;

mod collect;
mod employment;
mod notice;
mod public_browser;
pub use collect::{refresh, run};
pub use employment::{active_until, employment_detail};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Channel {
    Notice,
    Lecture,
    Abroad,
    Disclosure,
    Job,
    Internship,
    Startup,
    Fair,
}

pub const CHANNELS: [Channel; 8] = [
    Channel::Notice,
    Channel::Lecture,
    Channel::Abroad,
    Channel::Disclosure,
    Channel::Job,
    Channel::Internship,
    Channel::Startup,
    Channel::Fair,
];

impl Channel {
    pub fn key(self) -> &'static str {
        match self {
            Self::Notice => "notice",
            Self::Lecture => "lecture",
            Self::Abroad => "abroad",
            Self::Disclosure => "disclosure",
            Self::Job => "job",
            Self::Internship => "internship",
            Self::Startup => "startup",
            Self::Fair => "fair",
        }
    }
    pub fn parse(name: &str) -> Result<Self> {
        CHANNELS
            .into_iter()
            .find(|c| c.key() == name)
            .ok_or("invalid_channel")
    }
    fn directory(self) -> Option<(&'static str, &'static str)> {
        match self {
            Self::Notice => Some(("1024", "1024")),
            Self::Lecture => Some(("xsjz", "1452")),
            Self::Abroad => Some(("lxzx", "4769")),
            Self::Disclosure => Some(("xxgk", "")),
            _ => None,
        }
    }
}

pub struct Window {
    start: NaiveDate,
    end: NaiveDate,
}

fn date(s: &str) -> Result<NaiveDate> {
    s.parse().map_err(|_| "invalid_date")
}
impl Window {
    pub fn new(start: &str, end: &str, today: &str) -> Result<Self> {
        let (start, end, today) = (date(start)?, date(end)?, date(today)?);
        if today < start || today > end {
            return Err("outside_term");
        }
        Ok(Self { start, end: today })
    }
    pub fn contains(&self, raw: &str) -> Result<bool> {
        let d = if raw.len() == 10 {
            date(raw)?
        } else {
            NaiveDateTime::parse_from_str(raw, "%Y-%m-%d %H:%M:%S")
                .map_err(|_| "invalid_date")?
                .date()
        };
        let first = self
            .start
            .checked_sub_months(chrono::Months::new(1))
            .ok_or("invalid_date")?;
        Ok((first..=self.end).contains(&d)
            && d.checked_add_months(chrono::Months::new(6))
                .is_some_and(|end| end > self.end))
    }
}

#[derive(Debug, Clone)]
pub struct Article {
    pub channel: Channel,
    pub body: Option<String>,
    pub key: String,
    pub title: String,
    pub link: String,
    pub published: String,
    pub publisher: Option<String>,
    pub summary: Option<String>,
    pub facts: Value,
}
pub struct Page {
    pub items: Vec<Article>,
    pub pages: usize,
    pub total: usize,
    pub keys: Vec<String>,
}

fn text(v: &Value, k: &str) -> Option<String> {
    v[k].as_str()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(String::from)
}

static CONTACT: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)电话|联系|微信|邮箱|qq|手机|密码|口令|@|\d{7,}|\d{3,4}[- ]\d{3,4}[- ]\d{4}")
        .unwrap()
});
fn clean(s: &str) -> Option<String> {
    let s = s.trim();
    (!s.is_empty() && !CONTACT.is_match(s) && !s.contains(['<', '>']))
        .then(|| s.chars().take(180).collect())
}
fn fact(facts: &mut Value, key: &str, raw: Option<String>) {
    if let Some(s) = raw.and_then(|v| clean(&v)) {
        facts[key] = json!(s);
    }
}

const JOB_ORIGIN: &str = "https://job.hitwh.edu.cn";
const JOB: &str = "https://job.hitwh.edu.cn/zhxy-whxszyfzpt/zpxx";
const TODAY: &str = "https://today.hitwh.edu.cn";
const SIZE: usize = 10;
pub fn jobs(channel: Channel, raw: &str, w: &Window, number: usize) -> Result<Page> {
    let root: Value = serde_json::from_str(raw).map_err(|_| "job_json")?;
    if root["isSuccess"] != true {
        return Err("job_unavailable");
    }
    let m = &root["module"];
    let rows = m["data"].as_array().ok_or("job_rows")?;
    let total = m["total"].as_u64().ok_or("job_total")? as usize;
    let pages = total.div_ceil(SIZE).max(1);
    if number == 0
        || number > pages
        || rows.len() != SIZE.min(total.saturating_sub((number - 1) * SIZE))
    {
        return Err("job_incomplete");
    }
    let mut out = Page {
        items: vec![],
        pages,
        total,
        keys: vec![],
    };
    let fair = channel == Channel::Fair;
    for row in rows {
        let published = text(row, "fbsj").ok_or("missing_date")?;
        if !w.contains(&published)? {
            out.keys.push(text(row, "id").unwrap_or(published));
            continue;
        }
        let key = text(row, "id")
            .filter(|s| s.len() <= 100 && s.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-'))
            .ok_or("job_id")?;
        out.keys.push(key.clone());
        let title = text(row, if fair { "zczphmc" } else { "zpxxmc" }).ok_or("job_title")?;
        let Some(title) = clean(&title) else { continue };
        let route = if fair { "zczphxq" } else { "zpxxxq" };
        let link = format!("{JOB}/{route}?id={}", STANDARD.encode(&key));
        let mut facts = json!({});
        if fair {
            fact(&mut facts, "eventDate", text(row, "zphrq"));
            fact(&mut facts, "eventTime", text(row, "zphjtsj"));
            if let Some(place) = text(row, "zphcd") {
                let place = Html::parse_fragment(&place);
                let label = place.root_element().text().collect::<String>();
                let href = place
                    .select(&selector("a[href]"))
                    .next()
                    .and_then(|a| a.attr("href"))
                    .unwrap_or(label.trim());
                if let Ok(u) = Url::parse(href) {
                    if u.scheme() == "https"
                        && u.username().is_empty()
                        && u.password().is_none()
                        && u.query().is_none()
                        && u.fragment().is_none()
                    {
                        facts["meetingUrl"] = json!(u.as_str());
                    }
                } else if ["腾讯会议", "飞书会议", "线上宣讲", "直播间"]
                    .iter()
                    .any(|s| label.contains(s))
                {
                    fact(&mut facts, "meeting", Some(label))
                } else {
                    fact(&mut facts, "location", Some(label))
                }
            }
        } else {
            fact(&mut facts, "deadline", text(row, "zpjsrq"));
            fact(&mut facts, "startDate", text(row, "zpksrq"));
            let degrees: Vec<_> = [("bkxlyq", "本科"), ("ssxlyq", "硕士"), ("bsxlyq", "博士")]
                .into_iter()
                .filter_map(|(k, v)| (row[k] == "1" || row[k] == 1).then_some(v))
                .collect();
            if !degrees.is_empty() {
                facts["degrees"] = json!(degrees);
            }
            let location = match &row["gzdd"] {
                v if v == "1" || v == 1 => Some("全球".into()),
                v if v == "2" || v == 2 => Some("海外".into()),
                _ => text(row, "gzddshengmc").or_else(|| text(row, "gzddmc")),
            };
            fact(&mut facts, "location", location);
        }
        let html = text(row, if fair { "pcdzpyq" } else { "pcdzwyq" });
        let summary = html.and_then(|s| {
            let doc = Html::parse_fragment(&s);
            let lines = doc
                .root_element()
                .text()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .collect::<Vec<_>>();
            employment::extract_job(&mut facts, &lines);
            lines.iter().find_map(|s| clean(s))
        });
        out.items.push(Article {
            channel,
            body: None,
            key,
            title,
            link,
            published,
            publisher: text(row, "dwmc").and_then(|s| clean(&s)),
            summary,
            facts,
        });
    }
    Ok(out)
}

fn selector(s: &str) -> Selector {
    Selector::parse(s).unwrap()
}
fn number(doc: &Html, s: &str) -> Result<usize> {
    doc.select(&selector(s))
        .next()
        .and_then(|e| e.text().collect::<String>().trim().parse().ok())
        .ok_or("pagination")
}
pub fn today(channel: Channel, html: &str, w: &Window, n: usize) -> Result<Page> {
    let (_, prefix) = channel.directory().ok_or("invalid_channel")?;
    let doc = Html::parse_document(html);
    let list = doc
        .select(&selector(".list_list_wrap"))
        .next()
        .ok_or("missing_list")?;
    if n == 1 && list.inner_html().trim() == "<!-- No Data -->" {
        return Ok(Page {
            items: vec![],
            pages: 1,
            total: 0,
            keys: vec![],
        });
    }
    let pages = number(&doc, "em.all_pages")?;
    let total = number(&doc, "em.all_count")?;
    if n != number(&doc, "em.curr_page")? || pages < n || total == 0 {
        return Err("pagination");
    }
    let mut page = Page {
        items: vec![],
        pages,
        total,
        keys: vec![],
    };
    let base = Url::parse(TODAY).unwrap();
    static PATH: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"^/\d{4}/\d{4}/c(\d+)a(\d+)/page\.htm$").unwrap());
    // 校方把分页栏和文章列表放在同一容器内，页数、跳转按钮也使用 li。
    for li in list.select(&selector(
        "li:not(.pages_count):not(.page_nav):not(.page_jump)",
    )) {
        let a = li
            .select(&selector("a[href]"))
            .next()
            .ok_or("missing_link")?;
        let published = li
            .select(&selector("span.news-time2"))
            .next()
            .ok_or("missing_date")?
            .text()
            .collect::<String>()
            .trim()
            .to_owned();
        let href = a.attr("href").unwrap();
        page.keys.push(href.to_owned());
        if !w.contains(&published)? {
            continue;
        }
        let url = base.join(href).map_err(|_| "article_link")?;
        let caps = PATH.captures(url.path()).ok_or("article_path")?;
        if url.origin() != base.origin()
            || !url.username().is_empty()
            || url.password().is_some()
            || url.query().is_some()
            || url.fragment().is_some()
            || (!prefix.is_empty() && &caps[1] != prefix)
        {
            return Err("article_link");
        }
        let value = a
            .attr("title")
            .map(String::from)
            .unwrap_or_else(|| a.text().collect());
        if value.trim().is_empty() {
            return Err("missing_title");
        }
        if let Some(title) = clean(&value) {
            page.items.push(Article {
                channel,
                body: None,
                key: caps[2].to_owned(),
                title,
                published,
                link: url.into(),
                publisher: None,
                summary: None,
                facts: json!({}),
            });
        }
    }
    if page.keys.is_empty() {
        return Err("empty_page");
    }
    Ok(page)
}

fn summary(lines: &[&str]) -> Option<String> {
    lines
        .iter()
        .filter(|s| s.chars().count() >= 12)
        .filter_map(|s| clean(s))
        .max_by_key(|s| {
            [
                "截止", "报名", "申请", "招聘", "岗位", "讲座", "举办", "将于", "时间", "要求",
            ]
            .iter()
            .filter(|x| s.contains(**x))
            .count()
        })
}
fn extract(facts: &mut Value, lines: &[&str]) {
    for (i, line) in lines.iter().enumerate() {
        let Some((label, v)) = line.split_once(['：', ':']) else {
            continue;
        };
        let key = match label
            .trim()
            .trim_start_matches(|c: char| "一二三四五六七八九十、.0123456789 ".contains(c))
        {
            "时间" | "报告时间" | "讲座时间" | "活动时间" | "举办时间" => {
                "eventTime"
            }
            "地点" | "报告地点" | "讲座地点" | "活动地点" => "location",
            "报告人" | "主讲人" | "主讲嘉宾" | "报告专家" | "主讲" | "报告嘉宾" | "讲座嘉宾"
            | "报告人简介" => "speaker",
            "报名时间" | "申请时间" => "registrationTime",
            "报名截止" | "报名截止时间" | "申请截止时间" => "deadline",
            "申请要求" | "报名条件" | "申请条件" | "申报条件" | "招聘要求" => {
                "requirements"
            }
            "招聘岗位" | "招聘职位" | "岗位名称" | "招聘方向" | "岗位" => {
                "positions"
            }
            "专业要求" | "需求专业" | "招聘专业" => "majors",
            "适用对象" | "面向对象" | "参加对象" | "申请对象" => "audience",
            "主办单位" | "主办方" => "organizer",
            "工作单位" | "报告人单位" => "affiliation",
            "项目院校" | "合作院校" => "university",
            "项目名称" | "项目介绍" => "project",
            _ => continue,
        };
        let value = if v.trim().is_empty() {
            lines.get(i + 1).copied().unwrap_or("")
        } else {
            v
        };
        if let Some(value) = clean(value) {
            let values = facts
                .as_object_mut()
                .unwrap()
                .entry(key)
                .or_insert_with(|| json!([]));
            if let Some(a) = values.as_array_mut()
                && !a.contains(&json!(value))
            {
                a.push(json!(value))
            }
        }
    }
}

fn restricted(visible: &str) -> bool {
    [
        "仅限校内访问",
        "仅限校内用户访问",
        "本文限校内",
        "请先登录后查看",
    ]
    .iter()
    .any(|s| visible.contains(s))
}

pub fn detail(item: &mut Article, html: &str) -> Result<bool> {
    let doc = Html::parse_document(html);
    let visible = doc.root_element().text().collect::<String>();
    if restricted(&visible) {
        return Ok(false);
    }
    let Some(body) = doc.select(&selector(".wp_articlecontent")).next() else {
        // 通用页脚含“统一身份认证管理”链接，不能用来判断文章已转为受限。
        if ["限校内", "校内访问", "请先登录"]
            .iter()
            .any(|s| visible.contains(s))
            || doc
                .select(&selector("input[type=password]"))
                .next()
                .is_some()
        {
            return Ok(false);
        }
        return Err("detail_format");
    };
    if body.text().all(|line| line.trim().is_empty())
        && body.select(&selector("img,a[href]")).next().is_none()
    {
        return Err("empty_detail");
    }
    let meta = doc
        .select(&selector(".article_author"))
        .next()
        .ok_or("detail_meta")?
        .text()
        .collect::<String>();
    let (unit, day) = meta.split_once("发布时间：").ok_or("detail_date")?;
    if day.split_whitespace().next() != Some(&item.published) {
        return Err("detail_date");
    }
    item.publisher = unit.split_once("来源：").and_then(|(_, s)| clean(s));
    let lines: Vec<_> = body
        .select(&selector("p,li,td"))
        .map(|p| p.text().collect::<String>())
        .chain(body.select(&selector("tr")).filter_map(|row| {
            let sel = selector("td,th");
            let mut cells = row.select(&sel);
            let label = cells.next()?.text().collect::<String>();
            let value = cells.next()?.text().collect::<String>();
            Some(format!(
                "{}：{}",
                label.trim().trim_end_matches(['：', ':']),
                value.trim()
            ))
        }))
        .collect();
    let lines: Vec<_> = lines
        .iter()
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .collect();
    extract(&mut item.facts, &lines);
    // 仅生成可公开的纯文本候选，写入时按栏目判断是否需要保留。
    item.body = notice::public_text(body);
    if item.channel != Channel::Notice {
        item.summary = summary(&lines);
    }
    Ok(true)
}
