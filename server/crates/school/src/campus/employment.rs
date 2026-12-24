use super::*;

// 结束时间为开区间。只有日期的公告在北京时间次日零点失效。
pub fn active_until(facts: &Value) -> Option<String> {
    let deadline = text(facts, "eventDate")
        .or_else(|| text(facts, "deadline"))
        .or_else(|| {
            facts["deadline"]
                .as_array()?
                .first()?
                .as_str()
                .map(str::to_owned)
        })?;
    if let Ok(t) = NaiveDateTime::parse_from_str(&deadline, "%Y-%m-%d %H:%M:%S") {
        return Some(t.to_string());
    }
    let day = date(&deadline).ok()?;
    if let Some(times) = text(facts, "eventTime")
        && let Some((_, end)) = times.rsplit_once(['-', '–', '—', '~', '至', '～'])
        && let Ok(t) = chrono::NaiveTime::parse_from_str(end.trim(), "%H:%M")
    {
        return Some(day.and_time(t).to_string());
    }
    Some(day.succ_opt()?.and_hms_opt(0, 0, 0)?.to_string())
}

fn names(facts: &mut Value, rows: &Value, field: &str, key: &str) {
    if let Some(rows) = rows.as_array() {
        let mut values = Vec::new();
        for row in rows {
            if let Some(v) = text(row, field).and_then(|v| clean(&v))
                && !values.contains(&v)
            {
                values.push(v);
            }
        }
        if !values.is_empty() {
            facts[key] = json!(values);
        }
    }
}

pub(super) fn extract_job(facts: &mut Value, lines: &[&str]) {
    extract(facts, lines);
    // 结构化标记只有三个层次。只补明确列出的学历，不把要求句子作为新选项。
    static QUALIFIER: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new("以上|以下|优先|应届|毕业|至少|不低于|及其|要求|仅限|不限于").unwrap()
    });
    for line in lines {
        let Some((label, raw)) = line.split_once(['：', ':']) else {
            continue;
        };
        if !matches!(
            label.trim(),
            "学历" | "学历要求" | "招聘学历" | "要求学历" | "需求学历"
        ) {
            continue;
        }
        let Some(raw) = clean(raw) else { continue };
        let values: Vec<_> = raw
            .trim_end_matches(['。', '；', ';'])
            .split(['、', ',', '，', '/', '；', ';'])
            .map(str::trim)
            .collect();
        if !values.iter().all(|s| {
            (2..=12).contains(&s.chars().count())
                && s.chars().all(char::is_alphabetic)
                && !QUALIFIER.is_match(s)
        }) {
            continue;
        }
        let degrees = facts
            .as_object_mut()
            .unwrap()
            .entry("degrees")
            .or_insert_with(|| json!([]));
        if let Some(a) = degrees.as_array_mut() {
            for value in values {
                if !a.iter().any(|d| d == value) {
                    a.push(json!(value));
                }
            }
        }
    }
}

pub fn employment_detail(channel: Channel, item: &mut Article, raw: &str) -> Result<bool> {
    let root: Value = serde_json::from_str(raw).map_err(|_| "job_detail_json")?;
    if root["isSuccess"] != true {
        return Err("job_detail_unavailable");
    }
    let m = &root["module"];
    let (key, title, body) = if channel == Channel::Fair {
        ("zczphxx", "zczphmc", "zpyq")
    } else {
        ("zpxx_xq", "zpxxmc", "zwyq")
    };
    let row = &m[key];
    let day = text(row, "fbsj").ok_or("job_detail_date")?;
    if day.get(..10) != item.published.get(..10)
        || text(row, title).and_then(|s| clean(&s)).as_ref() != Some(&item.title)
    {
        return Err("job_detail_mismatch");
    }
    if let Some(v) = text(row, "dwmc").and_then(|v| clean(&v)) {
        item.publisher = Some(v)
    }
    let f = &mut item.facts;
    fact(f, "location", text(row, "gzddmc"));
    fact(f, "industry", text(row, "dwhymc"));
    names(f, &m["zpxx_zpzw"], "zwmc", "positions");
    names(f, &m["zpxx_zpzw"], "sjzwflmc", "jobCategories");
    names(f, &m["zpxx_zpzy"], "zymc", "majors");
    if let Some(html) = text(m, body) {
        let doc = Html::parse_fragment(&html);
        if restricted(&doc.root_element().text().collect::<String>()) {
            return Ok(false);
        }
        let mut parts: Vec<String> = doc
            .select(&selector("p,li,tr"))
            .map(|p| p.text().collect::<Vec<_>>().join(" "))
            .collect();
        if parts.is_empty() {
            parts = doc.root_element().text().map(str::to_owned).collect()
        }
        let lines: Vec<_> = parts
            .iter()
            .flat_map(|p| p.lines())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .collect();
        extract_job(f, &lines);
        item.summary = summary(&lines).or_else(|| item.summary.take());
        item.body = notice::public_text(doc.root_element());
    }
    Ok(true)
}
