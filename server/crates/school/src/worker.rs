use crate::{academic::*, sync::*};
use chromiumoxide::Page;
use serde_json::{Value, json};
use sqlx::PgPool;
use std::collections::BTreeSet;

pub struct Worker<'a> {
    pub db: &'a PgPool,
    pub page: &'a Page,
    pub id: i64,
    // 手机复用验证时读到的本周页面，后续任务由同一会话串行调度。
    pub mobile_week: Option<&'a Value>,
}
impl Worker<'_> {
    pub async fn state(&self, job: i64, state: &str, reason: Option<&str>) -> Result<()> {
        let done=sqlx::query("UPDATE school_job SET state=$3,reason=$4,updated_at=now() WHERE id=$1 AND owner=$2 AND reason IS NULL AND state IN ('queued','partial','running') AND EXISTS(SELECT 1 FROM school_identity WHERE id=$2 AND active AND (NOT periodic OR background_until>now()))")
 .bind(job).bind(self.id).bind(state).bind(reason).execute(self.db).await.map_err(|_|"job_update")?;
        if done.rows_affected() == 0 {
            return Err("cancelled");
        }
        Ok(())
    }
    async fn put(&self, job: i64, section: &str, data: &[Record]) -> Result<[i64; 3]> {
        save(self.db, self.id, job, section, data).await
    }
    async fn partial(&self, job: i64) -> Result<()> {
        self.state(job, "partial", None).await
    }
    // 已校验筛选项、表头和页码的空表仍要继续查相邻学期补考。
    // 若与已保存的当前学期数据冲突，保留旧值并在补考查询后报告异常。
    pub(crate) async fn save_current_exams(
        &self,
        job: i64,
        term: &str,
        current: &[Record],
    ) -> Result<bool> {
        if current.is_empty() {
            return sqlx::query_scalar(
                "SELECT EXISTS(SELECT FROM academic.exam_arrangements WHERE owner=$1 AND scope=$2)",
            )
            .bind(self.id)
            .bind(term)
            .fetch_one(self.db)
            .await
            .map_err(|_| "read_failed");
        }
        self.put(job, "exams", current).await?;
        Ok(false)
    }
    pub async fn run(&self, job: i64, section: &str, scope: &str, person: &Value) -> Result<()> {
        self.state(job, "running", None).await?;
        let start = std::time::Instant::now();
        let result = self.collect(job, section, scope, person).await;
        let state = match result {
            Ok(()) => "done",
            Err("verification") => "verification",
            Err("cancelled") => return result,
            Err("term_not_open") => "partial",
            Err(_) => "failed",
        };
        self.state(job, state, result.err()).await?;
        if state == "done"
            && matches!(
                section,
                "scores" | "exams" | "gpa" | "cet" | "innovation" | "progress"
            )
        {
            // 同一会话里主动刷新覆盖已排队的同范围周期任务，单学期查询不覆盖全量。
            let scope = scope.trim_start_matches("mobile:");
            sqlx::query(
                "UPDATE school_job SET state='done',updated_at=now() WHERE owner=$1 AND section=$2
                AND periodic AND state='queued' AND (scope=$3 OR ($3='all' AND scope='refresh'))",
            )
            .bind(self.id)
            .bind(section)
            .bind(scope)
            .execute(self.db)
            .await
            .map_err(|_| "job_update")?;
        }
        println!(
            "TASK {section} {state} {} ms={}",
            result.err().unwrap_or("ok"),
            start.elapsed().as_millis()
        );
        result
    }
    async fn collect(&self, job: i64, section: &str, scope: &str, person: &Value) -> Result<()> {
        let p = self.page;
        let scope = scope.strip_prefix("mobile:").unwrap_or(scope);
        let data = match section {
            // 学籍补验由同一会话的 verification 适配器完成，不复制整份个人资料。
            "profile" if scope == "enrollment" => {
                let complete: bool = sqlx::query_scalar(
                    "SELECT EXISTS(SELECT FROM academic.verification_subject s
                     JOIN academic.enrollment_verification v USING(account,subject)
                     WHERE s.owner=$1 AND requested_at IS NULL AND checked_at IS NOT NULL)",
                )
                .bind(self.id)
                .fetch_one(self.db)
                .await
                .map_err(|_| "verification_check")?;
                return if complete {
                    Ok(())
                } else {
                    Err("verification_incomplete")
                };
            }
            "profile" => {
                let profile = if person["姓名"].is_string() {
                    person.clone()
                } else {
                    profile(p).await?
                };
                if profile["学号"] != person["学号"] {
                    return Err("identity_mismatch");
                }
                vec![record("current", "profile", profile)]
            }
            "schedule" => return self.schedule(job, scope).await,
            "gpa" => return self.grades(job, scope).await,
            "exams" => {
                let (current, term, terms) = exams(p).await?;
                self.note_term(
                    &term,
                    &terms.iter().map(String::as_str).collect::<Vec<_>>(),
                    job,
                )
                .await?;
                let retained = self.save_current_exams(job, &term, &current).await?;
                self.partial(job).await?;
                let index = terms
                    .iter()
                    .position(|t| *t == term)
                    .ok_or("term_unknown")?;
                // 本学期全部已含补考。另查上学期及下学期的补考，未开放不清掉旧结果。
                let mut closed = false;
                for (i, t) in terms
                    .iter()
                    .enumerate()
                    .filter(|(i, _)| i.abs_diff(index) == 1)
                {
                    self.partial(job).await?;
                    match call(p, "filter", json!({"xnxq":t,"kssjd":"补考"}), &[]).await {
                        Err("term_not_open") => {
                            closed = true;
                            continue;
                        }
                        Err(e) => return Err(e),
                        Ok(_) => (),
                    }
                    let mut extra = makeup_exams(p, t).await?;
                    let today: String = sqlx::query_scalar(
                        "SELECT to_char(now() AT TIME ZONE 'Asia/Shanghai','YYYYMMDD')",
                    )
                    .fetch_one(self.db)
                    .await
                    .map_err(|_| "date")?;
                    extra.retain(|r| {
                        let date: String = r.data["考试具体时间"]
                            .as_str()
                            .unwrap_or("")
                            .chars()
                            .filter(char::is_ascii_digit)
                            .take(8)
                            .collect();
                        if date.len() == 8 {
                            date >= today
                        } else {
                            i < index
                        }
                    });
                    if !extra.is_empty() {
                        self.put(job, section, &extra).await?;
                    }
                }
                if retained {
                    return Err("empty_snapshot");
                }
                return if closed { Err("term_not_open") } else { Ok(()) };
            }
            "scores" => {
                let mut terms = vec![];
                if scope == "refresh" {
                    let (current, previous) = self.terms().await?;
                    terms.push(current);
                    if let Some(previous) = previous {
                        terms.push(previous)
                    }
                    for row in array(&results(self.db, self.id, "scores").await?)? {
                        let course = &row["data"]["course"];
                        if course["成绩"].is_null() && course["最终成绩"].is_null() {
                            terms.push(string(&row["scope"])?.to_owned())
                        }
                    }
                    terms.sort();
                    terms.dedup();
                } else if let Some(term) = scope.strip_prefix("term:") {
                    terms.push(term.to_owned())
                }
                let mut all = scores(p, "期中成绩查询", &terms).await?;
                self.state(job, "running", None).await?;
                all.extend(scores(p, "期末成绩查询", &terms).await?);
                all
            }
            "progress" => progress(p).await?,
            "cet" => cet(p).await?,
            "innovation" => innovation(p).await?,
            _ => return Err("invalid_section"),
        };
        // 只有完成结构及分页核验的空列表可以记为完成，写入接口继续拒绝空批次覆盖旧数据。
        if data.is_empty() && matches!(section, "scores" | "innovation" | "cet") {
            return Ok(());
        }
        let change = self.put(job, section, &data).await?;
        if section == "profile" && !matches!(data[0].data["性别"].as_str(), Some("男" | "女")) {
            return Err("gender_unverified");
        }
        if section == "scores" && change[0] + change[1] > 0 {
            self.followup(job, "progress", "all").await?;
        }
        Ok(())
    }
    // 后续任务不得把周期授权升级为手动授权，手机单项刷新也不授予额外的代查权限。
    async fn followup(&self, job: i64, section: &str, scope: &str) -> Result<()> {
        sqlx::query("INSERT INTO school_job(owner,section,scope,periodic)
            SELECT i.id,$3,$4,j.periodic OR j.scope LIKE 'mobile:%'
            FROM school_identity i JOIN school_job j ON j.owner=i.id
            WHERE i.id=$1 AND j.id=$2 AND i.active AND j.state IN ('running','partial') AND j.reason IS NULL
             AND ((NOT j.periodic AND j.scope NOT LIKE 'mobile:%') OR i.background_until>now())
             AND NOT EXISTS(SELECT FROM school_job pending WHERE pending.owner=i.id AND pending.section=$3
                AND pending.state='queued' AND pending.scope NOT LIKE 'mobile:%')
            ON CONFLICT DO NOTHING")
            .bind(self.id).bind(job).bind(section).bind(scope).execute(self.db).await.map_err(|_|"enqueue_failed")?;
        Ok(())
    }
    async fn note_term(&self, term: &str, terms: &[&str], job: i64) -> Result<()> {
        let i = terms
            .iter()
            .position(|s| *s == term)
            .ok_or("term_missing")?;
        let old: Option<String> =
            sqlx::query_scalar("SELECT current_term FROM academic.academic_terms WHERE owner=$1")
                .bind(self.id)
                .fetch_optional(self.db)
                .await
                .map_err(|_| "term_read")?;
        sqlx::query("INSERT INTO academic.academic_terms(owner,current_term,previous_term) VALUES($1,$2,$3) ON CONFLICT(owner) DO UPDATE SET current_term=$2,previous_term=$3,checked_at=now()").bind(self.id).bind(term).bind(terms.get(i+1).copied()).execute(self.db).await.map_err(|_|"term_write")?;
        if old.is_some_and(|o| o != term) {
            for s in ["progress", "gpa"] {
                self.followup(job, s, if s == "gpa" { "rollover" } else { "all" })
                    .await?;
            }
        }
        Ok(())
    }
    async fn terms(&self) -> Result<(String, Option<String>)> {
        sqlx::query_as(
            "SELECT current_term,previous_term FROM academic.academic_terms WHERE owner=$1",
        )
        .bind(self.id)
        .fetch_one(self.db)
        .await
        .map_err(|_| "term_missing")
    }
    async fn grades(&self, job: i64, scope: &str) -> Result<()> {
        let p = self.page;
        let records = results(self.db, self.id, "gpa").await?;
        let old = array(&records)?;
        let known = old
            .iter()
            .filter(|r| r["scope"] == "courses")
            .filter_map(|r| r["data"]["term"].as_str())
            .map(str::to_owned)
            .collect::<BTreeSet<_>>();
        let terms = if scope == "all"
            && !known.is_empty()
            && old.iter().any(|r| r["scope"] == "cumulative")
        {
            open(p, "学分绩查询").await?;
            known.into_iter().collect::<Vec<_>>()
        } else {
            let (all, terms) = gpa(p).await?;
            self.put(job, "gpa", &all).await?;
            terms
        };
        self.partial(job).await?;
        if scope == "first" {
            return Ok(());
        }
        // 没有课表或考试学期的账号仍可读取累计学分绩，分学期查询才用当前学期。
        let (current, _) = self.terms().await?;
        let mut unavailable = false;
        for term in &terms {
            crate::dispatch::checkpoint(3).await?;
            if (scope == "all" || (scope != "rollover" && term != &current))
                && old
                    .iter()
                    .any(|r| r["scope"] == "semester" && r["data"]["from"] == *term)
            {
                continue;
            }
            self.partial(job).await?;
            match range(p, term, term, "semester").await {
                Ok(rec) => {
                    self.put(job, "gpa", &[rec]).await?;
                }
                Err("term_not_open" | "range_mismatch") => unavailable = true,
                Err(e) => return Err(e),
            }
        }
        for from in terms.iter().filter(|s| s.ends_with("秋季")) {
            crate::dispatch::checkpoint(3).await?;
            let y = from
                .trim_end_matches("秋季")
                .parse::<u32>()
                .map_err(|_| "unknown_year")?
                + 1;
            let to = format!("{y}夏季");
            if !terms.contains(&to) || to == current || !terms.contains(&format!("{y}春季")) {
                continue;
            }
            if old
                .iter()
                .any(|r| r["scope"] == "year" && r["data"]["from"] == *from)
            {
                continue;
            }
            self.partial(job).await?;
            let rec = range(p, from, &to, "year").await?;
            self.put(job, "gpa", &[rec]).await?;
        }
        if unavailable {
            Err("term_not_open")
        } else {
            Ok(())
        }
    }
    async fn schedule(&self, job: i64, scope: &str) -> Result<()> {
        let p = self.page;
        let previous = results(self.db, self.id, "schedule").await?;
        let old = array(&previous)?;
        let week = match self.mobile_week {
            Some(v) => v.clone(),
            None => weekly(p).await?,
        };
        let term = selected(&week, "xnxq")?;
        self.note_term(term, &options(&week, "xnxq")?, job).await?;
        let now = selected(&week, "zc")?;
        let weeks = options(&week, "zc")?;
        let pos = weeks.iter().position(|w| *w == now).ok_or("no_week")?;
        let current = schedule(&week)?;
        guard_week(old, &current)?;
        if scope == "first" {
            self.put(job, "schedule", &[current]).await?;
            return Ok(());
        }
        self.partial(job).await?;
        open(p, "个人课表查询").await?;
        let total = schedule(&grid(p).await?)?;
        if total.scope != term || total.item != "total" {
            return Err("term_changed");
        }
        guard_week(old, &total)?;
        let mut need = BTreeSet::new();
        if let Some(prev) = old
            .iter()
            .find(|r| r["data"]["term"] == term && r["data"]["week"].is_null())
            .filter(|_| scope == "refresh")
        {
            need.insert(pos + 1);
            // 旧周表没有日期，只在首次补齐时多取缺失的周。
            for (i, label) in weeks.iter().enumerate() {
                if !old.iter().any(|r| {
                    r["scope"] == term && r["key"] == *label && r["data"]["dates"].is_array()
                }) {
                    need.insert(i);
                }
            }
            let a = array(&prev["data"]["entries"])?;
            let b = array(&total.data["entries"])?;
            for entry in a
                .iter()
                .filter(|e| !b.contains(e))
                .chain(b.iter().filter(|e| !a.contains(e)))
            {
                for s in array(&entry["sessions"])? {
                    for n in array(&s["weeks"])? {
                        need.insert(n.as_u64().ok_or("week")? as usize - 1);
                    }
                }
            }
        } else {
            need.extend(0..weeks.len());
        }
        let initial = scope == "all"
            && !old
                .iter()
                .any(|r| r["scope"] == term && r["key"] == "total");
        let mut batch = vec![total];
        if !initial
            || !old
                .iter()
                .any(|r| r["scope"] == term && r["data"] == current.data)
        {
            batch.push(current);
        }
        call(p, "sub", json!("学生周课表"), &[]).await?;
        let mut gap = crate::RequestGap::new(std::time::Duration::from_millis(400));
        for i in need {
            if i == pos || i >= weeks.len() {
                continue;
            }
            if initial
                && old.iter().any(|r| {
                    r["scope"] == term && r["key"] == weeks[i] && r["data"]["dates"].is_array()
                })
            {
                continue;
            }
            gap.wait().await;
            crate::dispatch::checkpoint(3).await?;
            self.partial(job).await?;
            gap.started();
            call(p, "filter", json!({"zc":weeks[i]}), &[]).await?;
            let v = grid(p).await?;
            if selected(&v, "zc")? != weeks[i] || selected(&v, "xnxq")? != term {
                return Err("week_mismatch");
            }
            let r = schedule(&v)?;
            guard_week(old, &r)?;
            if initial {
                self.put(job, "schedule", &[r]).await?;
            } else {
                batch.push(r);
            }
        }
        self.put(job, "schedule", &batch).await?;
        Ok(())
    }
}
fn guard_week(old: &[Value], current: &Record) -> Result<()> {
    if current.data["entries"] == json!([])
        && old.iter().any(|r| {
            r["scope"] == current.scope
                && r["key"] == current.item
                && r["data"]["entries"]
                    .as_array()
                    .is_some_and(|v| !v.is_empty())
        })
    {
        return Err("week_empty_unconfirmed");
    }
    Ok(())
}

pub(crate) const FIRST: [(&str, &str); 10] = [
    ("profile", "all"),
    ("schedule", "first"),
    ("exams", "all"),
    ("gpa", "first"),
    ("schedule", "all"),
    ("scores", "all"),
    ("gpa", "all"),
    ("progress", "all"),
    ("cet", "all"),
    ("innovation", "all"),
];

pub(crate) async fn finished(db: &PgPool, id: i64) -> Result<BTreeSet<(String, String)>> {
    let finished:Vec<(String,String)>=sqlx::query_as(
        "SELECT DISTINCT section,replace(scope,'mobile:','') FROM school_job WHERE owner=$1 AND structured
         AND (state='done' OR (section='exams' AND state='partial' AND reason='term_not_open'))
         AND CASE section
          WHEN 'profile' THEN false
          WHEN 'schedule' THEN EXISTS(SELECT FROM academic.schedules WHERE owner=$1 AND
               (item='total' OR school_job.scope IN ('first','mobile:first')))
          WHEN 'scores' THEN state='done'
          WHEN 'gpa' THEN EXISTS(SELECT FROM academic.gpa_statistics WHERE owner=$1 AND scope='cumulative')
          WHEN 'exams' THEN state='done' OR EXISTS(SELECT FROM academic.exam_arrangements WHERE owner=$1)
          WHEN 'progress' THEN EXISTS(SELECT FROM academic.learning_progress WHERE owner=$1)
          WHEN 'cet' THEN state='done'
          WHEN 'innovation' THEN state='done'
          ELSE false END
         UNION SELECT 'profile','all' FROM academic.students WHERE owner=$1 AND data->>'性别' IN ('男','女')
         AND NOT EXISTS(SELECT FROM unnest(ARRAY['学号','姓名','学院','专业','年级','班级']) key
            WHERE nullif(btrim(data->>key),'') IS NULL)"
    ).bind(id).fetch_all(db).await.map_err(|_|"job_read")?;
    Ok(finished.into_iter().collect())
}

pub async fn first(db: &PgPool, id: i64) -> Result<()> {
    // 调用方已持有浏览器独占锁，恢复本次身份上次意外中止的任务。
    sqlx::query(
        "UPDATE school_job SET state='queued' WHERE owner=$1 AND structured AND scope NOT LIKE 'mobile:%'
       AND state IN ('running','partial') AND reason IS NULL",
    )
    .bind(id)
    .execute(db)
    .await
    .map_err(|_| "job_recovery")?;
    let completed = finished(db, id).await?;
    for (section, scope) in FIRST {
        if !completed.contains(&(section.into(), scope.into())) {
            enqueue(db, id, section, scope).await?;
        }
    }
    Ok(())
}
pub async fn drain(worker: &Worker<'_>, person: &Value) -> Result<()> {
    loop {
        if !crate::dispatch::on_mobile() && crate::dispatch::foreground_waiting(worker.db).await? {
            break;
        }
        let next:Option<(i64,String,String)>=sqlx::query_as("SELECT j.id,section,scope FROM school_job j JOIN school_identity i ON i.id=owner WHERE owner=$1 AND structured AND j.scope NOT LIKE 'mobile:%' AND state='queued' AND active AND (NOT periodic OR background_until>now()) ORDER BY j.periodic,j.id LIMIT 1")
 .bind(worker.id).fetch_optional(worker.db).await.map_err(|_|"job_read")?;
        let Some((job, section, scope)) = next else {
            break;
        };
        crate::dispatch::checkpoint(if scope == "refresh" { 2 } else { 3 }).await?;
        if let Err(
            e @ ("verification" | "manual_dialog" | "job_update" | "identity_mismatch"
            | "permission_changed" | "collector_db" | "collector_key"),
        ) = worker.run(job, &section, &scope, person).await
        {
            return Err(e);
        }
    }
    Ok(())
}
