//! 每项数据按教务身份隔离。只在校方页面已核实、整个查询范围完整时调用 save。
use crate::academic::Result;
use serde_json::{Value, json};
use sqlx::{PgPool, Row};
pub const SECTIONS: [&str; 8] = [
    "profile",
    "schedule",
    "exams",
    "gpa",
    "scores",
    "progress",
    "cet",
    "innovation",
];
pub async fn init(db: &PgPool) -> Result<()> {
    let mut tx = db.begin().await.map_err(|_| "schema_failed")?;
    sqlx::query("SELECT pg_advisory_xact_lock(710014)")
        .execute(&mut *tx)
        .await
        .map_err(|_| "schema_failed")?;
    // 002～004 同一事务完成。重复 ALTER 会与在途的账号和教务读取争抢表锁。
    let base_ready: bool =
        sqlx::query_scalar("SELECT to_regprocedure('academic.link_courses(bigint)') IS NOT NULL")
            .fetch_one(&mut *tx)
            .await
            .map_err(|_| "schema_failed")?;
    if !base_ready {
        for sql in [
            include_str!("../../../migrations/002_accounts.sql"),
            include_str!("../../../migrations/003_academic.sql"),
            include_str!("../../../migrations/004_academic_tables.sql"),
        ] {
            sqlx::raw_sql(sql)
                .execute(&mut *tx)
                .await
                .map_err(|_| "schema_failed")?;
        }
    }
    for sql in [
        include_str!("../../../migrations/009_device_sessions.sql"),
        include_str!("../../../migrations/010_daily.sql"),
        include_str!("../../../migrations/011_daily_reader.sql"),
    ] {
        sqlx::raw_sql(sql)
            .execute(&mut *tx)
            .await
            .map_err(|_| "schema_failed")?;
    }
    // 005 在同一事务完整创建。已有库重复替换视图会和运行中的采集续租形成锁环。
    let feed_ready: bool =
        sqlx::query_scalar("SELECT to_regclass('campus.feed_visible') IS NOT NULL")
            .fetch_one(&mut *tx)
            .await
            .map_err(|_| "schema_failed")?;
    if !feed_ready {
        sqlx::raw_sql(include_str!("../../../migrations/005_campus_feed.sql"))
            .execute(&mut *tx)
            .await
            .map_err(|_| "schema_failed")?;
    }
    for (column, sql) in [
        (
            "detail_checked",
            include_str!("../../../migrations/006_feed_details.sql"),
        ),
        (
            "body",
            include_str!("../../../migrations/007_notice_body.sql"),
        ),
    ] {
        let applied: bool = sqlx::query_scalar(
            "SELECT EXISTS(SELECT FROM pg_attribute
            WHERE attrelid='campus.feed_article'::regclass AND attname=$1 AND NOT attisdropped)",
        )
        .bind(column)
        .fetch_one(&mut *tx)
        .await
        .map_err(|_| "schema_failed")?;
        if !applied {
            sqlx::raw_sql(sql)
                .execute(&mut *tx)
                .await
                .map_err(|_| "schema_failed")?;
        }
    }
    let fallback: bool = sqlx::query_scalar(
        "SELECT to_regprocedure('campus.needs_body(text,text,jsonb)') IS NOT NULL",
    )
    .fetch_one(&mut *tx)
    .await
    .map_err(|_| "schema_failed")?;
    if !fallback {
        sqlx::raw_sql(include_str!(
            "../../../migrations/008_feed_body_fallback.sql"
        ))
        .execute(&mut *tx)
        .await
        .map_err(|_| "schema_failed")?;
    }
    if !sqlx::query_scalar::<_,bool>("SELECT to_regclass('management.owner') IS NOT NULL")
        .fetch_one(&mut *tx).await.map_err(|_| "schema_failed")? {
        sqlx::raw_sql(include_str!("../../../migrations/012_admin.sql")).execute(&mut *tx).await.map_err(|_| "schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('sharing.post') IS NOT NULL")
        .fetch_one(&mut *tx)
        .await
        .map_err(|_| "schema_failed")?
    {
        sqlx::raw_sql(include_str!("../../../migrations/013_shares.sql"))
            .execute(&mut *tx)
            .await
            .map_err(|_| "schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('sharing.temporary_access') IS NOT NULL")
        .fetch_one(&mut *tx)
        .await
        .map_err(|_| "schema_failed")?
    {
        sqlx::raw_sql(include_str!("../../../migrations/015_sharing_access.sql"))
            .execute(&mut *tx)
            .await
            .map_err(|_| "schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('experience.post') IS NOT NULL")
        .fetch_one(&mut *tx).await.map_err(|_| "schema_failed")? {
        sqlx::raw_sql(include_str!("../../../migrations/016_experience.sql"))
            .execute(&mut *tx).await.map_err(|_| "experience_schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('experience.temporary_access') IS NOT NULL")
        .fetch_one(&mut *tx).await.map_err(|_| "schema_failed")? {
        sqlx::raw_sql(include_str!("../../../migrations/017_experience_access.sql"))
            .execute(&mut *tx).await.map_err(|_| "experience_access_schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('academic.enrollment_verification') IS NOT NULL")
        .fetch_one(&mut *tx).await.map_err(|_| "schema_failed")?
    {
        sqlx::raw_sql(include_str!("../../../migrations/018_student_verification.sql"))
            .execute(&mut *tx).await.map_err(|_| "enrollment_schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('academic.school_lane') IS NOT NULL")
        .fetch_one(&mut *tx)
        .await
        .map_err(|_| "schema_failed")?
    {
        sqlx::raw_sql(include_str!("../../../migrations/021_school_queue.sql"))
            .execute(&mut *tx)
            .await
            .map_err(|_| "school_queue_schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>(
        "SELECT EXISTS(SELECT FROM pg_attribute WHERE attrelid='app_session'::regclass AND attname='school_profile' AND NOT attisdropped)",
    ).fetch_one(&mut *tx).await.map_err(|_| "schema_failed")? {
        sqlx::raw_sql(include_str!("../../../migrations/022_school_logout.sql"))
            .execute(&mut *tx).await.map_err(|_| "school_logout_schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>(
        "SELECT to_regclass('management.public_collector') IS NOT NULL",
    )
    .fetch_one(&mut *tx)
    .await
    .map_err(|_| "schema_failed")?
    {
        sqlx::raw_sql(include_str!("../../../migrations/023_public_collector.sql"))
            .execute(&mut *tx)
            .await
            .map_err(|_| "schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('management.notice') IS NOT NULL")
        .fetch_one(&mut *tx).await.map_err(|_| "schema_failed")?
    {
        sqlx::raw_sql(include_str!("../../../migrations/025_notices.sql"))
            .execute(&mut *tx).await.map_err(|_| "notice_schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('management.collector_challenge') IS NOT NULL")
        .fetch_one(&mut *tx).await.map_err(|_| "schema_failed")?
    {
        sqlx::raw_sql(include_str!("../../../migrations/034_collector_login.sql"))
            .execute(&mut *tx).await.map_err(|_| "collector_schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('academic.gpa_history') IS NOT NULL")
        .fetch_one(&mut *tx)
        .await
        .map_err(|_| "schema_failed")?
    {
        sqlx::raw_sql(include_str!("../../../migrations/027_gpa_history.sql"))
            .execute(&mut *tx)
            .await
            .map_err(|_| "gpa_history_schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('campus.event') IS NOT NULL")
        .fetch_one(&mut *tx)
        .await
        .map_err(|_| "schema_failed")?
    {
        sqlx::raw_sql(include_str!("../../../migrations/032_campus_events.sql"))
            .execute(&mut *tx)
            .await
            .map_err(|_| "event_schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('campus.org_invite') IS NOT NULL")
        .fetch_one(&mut *tx).await.map_err(|_| "schema_failed")?
    {
        sqlx::raw_sql(include_str!("../../../migrations/035_organization.sql"))
            .execute(&mut *tx).await.map_err(|_| "organization_schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>(
        "SELECT to_regprocedure('campus.feed_expiry(date)') IS NOT NULL",
    )
    .fetch_one(&mut *tx)
    .await
    .map_err(|_| "schema_failed")?
    {
        sqlx::raw_sql(include_str!("../../../migrations/037_collection.sql"))
            .execute(&mut *tx)
            .await
            .map_err(|_| "collection_schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>(
        "SELECT to_regprocedure('campus.feed_slot(timestamptz)') IS NOT NULL",
    )
    .fetch_one(&mut *tx)
    .await
    .map_err(|_| "schema_failed")?
    {
        sqlx::raw_sql(include_str!("../../../migrations/053_feed_schedule.sql"))
            .execute(&mut *tx)
            .await
            .map_err(|_| "collection_schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>(
        "SELECT EXISTS(SELECT FROM pg_attribute WHERE attrelid='school_room_run'::regclass
         AND attname='run_token' AND NOT attisdropped)",
    )
    .fetch_one(&mut *tx)
    .await
    .map_err(|_| "schema_failed")?
    {
        sqlx::raw_sql(include_str!("../../../migrations/042_room_run.sql"))
            .execute(&mut *tx)
            .await
            .map_err(|_| "room_run_schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('management.feedback') IS NOT NULL")
        .fetch_one(&mut *tx)
        .await
        .map_err(|_| "schema_failed")?
    {
        sqlx::raw_sql(include_str!("../../../migrations/043_feedback.sql"))
            .execute(&mut *tx)
            .await
            .map_err(|_| "feedback_schema_failed")?;
    }
    if !sqlx::query_scalar::<_, bool>(
        "SELECT EXISTS(SELECT FROM pg_constraint WHERE conrelid='management.feedback'::regclass
         AND conname='feedback_platform_allowed')",
    )
    .fetch_one(&mut *tx)
    .await
    .map_err(|_| "schema_failed")?
    {
        sqlx::raw_sql(include_str!("../../../migrations/044_feedback_android.sql"))
            .execute(&mut *tx)
            .await
            .map_err(|_| "feedback_schema_failed")?;
    }
    tx.commit().await.map_err(|_| "schema_failed")
}

#[cfg(test)]
#[path = "event_projection_tests.rs"]
mod event_projection_tests;

pub async fn bind(db: &PgPool, profile: &str, student: &str, account: Option<i64>) -> Result<i64> {
    if student.trim().is_empty() {
        return Err("no_student");
    }
    sqlx::query_scalar("INSERT INTO school_identity(school,student,profile_id,account_id)
 VALUES('hitwh',$1,$2::uuid,$3) ON CONFLICT(profile_id) DO UPDATE SET account_id=coalesce(school_identity.account_id,excluded.account_id)
 WHERE school_identity.student=excluded.student AND school_identity.active AND
 (excluded.account_id IS NULL OR school_identity.account_id IS NULL OR school_identity.account_id=excluded.account_id) RETURNING id")
 .bind(student).bind(profile).bind(account).fetch_one(db).await.map_err(|_|"identity_conflict")
}
pub async fn enqueue(db: &PgPool, id: i64, section: &str, scope: &str) -> Result<i64> {
    if !SECTIONS.contains(&section) {
        return Err("invalid_section");
    }
    sqlx::query_scalar(
        "INSERT INTO school_job(owner,section,scope)
 SELECT id,$2,$3 FROM school_identity WHERE id=$1 AND active
 ON CONFLICT(owner,section,scope) WHERE state IN ('queued','running','partial') AND reason IS NULL
 DO UPDATE SET structured=true,periodic=false RETURNING id",
    )
    .bind(id)
    .bind(section)
    .bind(scope)
    .fetch_one(db)
    .await
    .map_err(|_| "enqueue_failed")
}
pub async fn cancel(db: &PgPool, id: i64, job: i64) -> Result<bool> {
    Ok(sqlx::query("UPDATE school_job SET state='cancelled',updated_at=now() WHERE owner=$1 AND id=$2 AND state IN ('queued','running','partial') AND reason IS NULL")
 .bind(id).bind(job).execute(db).await.map_err(|_|"cancel_failed")?.rows_affected()==1)
}
// 只有固定的表名进入 SQL，所有用户输入经绑定传入。
fn table(section: &str) -> Result<&'static str> {
    match section {
        "profile" => Ok("students"),
        "schedule" => Ok("schedules"),
        "scores" => Ok("grades"),
        "exams" => Ok("exam_arrangements"),
        "gpa" => Ok("gpa_statistics"),
        "progress" => Ok("learning_progress"),
        "cet" => Ok("cet_scores"),
        "innovation" => Ok("innovation_credits"),
        _ => Err("invalid_section"),
    }
}

pub async fn results(db: &PgPool, id: i64, section: &str) -> Result<Value> {
    filtered(db, id, section, None, None).await
}

pub async fn filtered(
    db: &PgPool,
    id: i64,
    section: &str,
    scope: Option<&str>,
    week: Option<i32>,
) -> Result<Value> {
    let mut conn = db.acquire().await.map_err(|_| "read_failed")?;
    let raw = filtered_json(&mut conn, id, section, scope, week).await?;
    serde_json::from_str(&raw).map_err(|_| "read_failed")
}

pub async fn filtered_json(
    db: &mut sqlx::PgConnection,
    id: i64,
    section: &str,
    scope: Option<&str>,
    week: Option<i32>,
) -> Result<String> {
    let source = if section == "gpa" && scope.is_none_or(|s| s == "courses") {
        // 两边都唯一才能把学分绩明细关联到个人成绩。
        "SELECT d.scope,d.item,d.data,d.revision,d.checked_at,
        CASE WHEN m.n=1 AND count(m.score) OVER(PARTITION BY m.score)=1 THEN m.score END score
        FROM academic.gpa_details d LEFT JOIN LATERAL (
          SELECT min(g.item) score,count(*) n FROM academic.grades g
          WHERE g.owner=d.owner AND g.scope=d.term AND g.kind='期末成绩查询'
          AND g.course_code=d.course_code AND g.course_name=d.course_name AND g.department=d.department
          ) m ON m.n=1 WHERE d.owner=$1 AND ($2::text IS NULL OR d.scope=$2)
        UNION ALL SELECT scope,item,data,revision,checked_at,NULL FROM academic.gpa_statistics
        WHERE owner=$1 AND ($2 IS NULL OR scope=$2)".to_owned()
    } else {
        format!(
            "SELECT scope,item,data,revision,checked_at,NULL::text score FROM academic.{}
                 WHERE owner=$1 AND ($2::text IS NULL OR scope=$2)",
            table(section)?
        )
    };
    let history = if section == "gpa" && scope.is_none_or(|s| s == "cumulative") {
        "|| CASE WHEN r.scope='cumulative' THEN jsonb_build_object('history',(
            SELECT jsonb_agg(jsonb_build_object('checkedAt',h.checked_at,'data',h.data)
                             ORDER BY h.checked_at,h.revision)
            FROM academic.gpa_history h WHERE h.owner=$1 AND h.item=r.item))
            ELSE '{}'::jsonb END"
    } else {
        ""
    };
    let sql=format!("SELECT coalesce(jsonb_agg(jsonb_build_object('key',item,'scope',scope,'data',data,
        'revision',revision,'checkedAt',checked_at,'scoreKey',score) {history} ORDER BY scope,item),'[]'::jsonb)::text
        FROM ({source}) r WHERE $3::text IS NULL OR item=$3");
    let raw: String = sqlx::query_scalar(&sql)
        .bind(id)
        .bind(scope)
        .bind(week.map(|w| format!("第{w}周")))
        .fetch_one(db)
        .await
        .map_err(|_| "read_failed")?;
    Ok(raw)
}

#[derive(serde::Serialize)]
pub struct Record {
    pub scope: String,
    pub item: String,
    pub data: Value,
}
pub fn record(scope: &str, item: &str, data: Value) -> Record {
    Record {
        scope: scope.to_owned(),
        item: item.to_owned(),
        data,
    }
}

// 批量比较后一次写入。不以列表缺席判断删除，换学期的旧课表除外。
pub async fn save(
    db: &PgPool,
    id: i64,
    job: i64,
    section: &str,
    records: &[Record],
) -> Result<[i64; 3]> {
    if records.is_empty() {
        return Err("empty_snapshot");
    }
    let start = std::time::Instant::now();
    let mut tx = db.begin().await.map_err(|_| "begin_failed")?;
    sqlx::query("SELECT j.id FROM school_job j JOIN school_identity i ON i.id=j.owner WHERE j.id=$1 AND owner=$2 AND section=$3 AND active AND (NOT periodic OR background_until>now()) AND reason IS NULL AND state IN ('queued','running','partial') FOR UPDATE")
 .bind(job).bind(id).bind(section).fetch_one(&mut *tx).await.map_err(|_|"cancelled")?;
    if section=="profile" && !matches!(records[0].data["性别"].as_str(),Some("男"|"女"))
        && sqlx::query_scalar::<_,bool>("SELECT EXISTS(SELECT FROM academic.students
            WHERE owner=$1 AND data->>'性别' IN ('男','女'))")
        .bind(id).fetch_one(&mut *tx).await.map_err(|_|"read_failed")? {
        return Err("gender_unverified");
    }
    if section == "schedule" {
        let term = records[0].data["term"].as_str().ok_or("missing_term")?;
        if !records.iter().all(|r| r.data["term"] == term) {
            return Err("term_changed");
        }
        sqlx::query("DELETE FROM academic.schedules WHERE owner=$1 AND scope<>$2")
            .bind(id)
            .bind(term)
            .execute(&mut *tx)
            .await
            .map_err(|_| "term_cleanup")?;
    }
    let mut counts = [0i64; 3];
    let mut batches = vec![(table(section)?, vec![])];
    if section == "gpa" {
        batches.push(("gpa_details", vec![]));
    }
    for row in records {
        let idx = usize::from(section == "gpa" && row.scope == "courses");
        batches[idx].1.push(row);
    }
    for (name, batch) in batches {
        if batch.is_empty() {
            continue;
        }
        let sql = format!(
            "WITH incoming AS (
          SELECT * FROM jsonb_to_recordset($2::jsonb) AS v(scope text,item text,data jsonb))
          INSERT INTO academic.{name} AS r(owner,scope,item,data)
          SELECT $1,scope,item,data FROM incoming
          ON CONFLICT(owner,scope,item) DO UPDATE SET
          data=CASE WHEN r.data=excluded.data THEN r.data ELSE excluded.data END,
          checked_at=now(),revision=r.revision+(r.data<>excluded.data)::int
          RETURNING OLD.revision AS prior, NEW.revision AS current"
        );
        let saved = sqlx::query(&sql)
            .bind(id)
            .bind(json!(batch).to_string())
            .fetch_all(&mut *tx)
            .await
            .map_err(|_| "save_failed")?;
        for row in saved {
            counts[match row.get::<Option<i32>, _>("prior") {
                None => 0,
                Some(prior) if prior != row.get::<i32, _>("current") => 1,
                _ => 2,
            }] += 1;
        }
    }
    if section == "profile" || section == "scores" {
        let link = if section == "profile" {
            "SELECT academic.link_student($1)"
        } else {
            "SELECT academic.link_courses($1)"
        };
        sqlx::query(link)
            .bind(id)
            .execute(&mut *tx)
            .await
            .map_err(|_| "link_failed")?;
    }
    let [added, changed, unchanged] = counts;
    tx.commit().await.map_err(|_| "commit_failed")?;
    println!(
        "SAVE {section} added={added} changed={changed} unchanged={unchanged} db_ms={}",
        start.elapsed().as_millis()
    );
    Ok([added, changed, unchanged])
}

pub async fn due(db: &PgPool, id: i64) -> Result<u64> {
    let sql="WITH local_clock AS (SELECT (now() AT TIME ZONE 'Asia/Shanghai')::date AS today)
 INSERT INTO school_job(owner,section,scope,periodic)
 SELECT i.id,q.s,CASE WHEN q.s IN ('exams','cet','innovation') THEN 'all' ELSE 'refresh' END,true FROM school_identity i CROSS JOIN local_clock
 CROSS JOIN (VALUES ('exams'),('scores'),('gpa'),('innovation'),('cet')) q(s)
 WHERE i.id=$1 AND i.active AND i.background_until>now()
 AND (q.s<>'cet' OR i.cet_release<=today)
 AND NOT EXISTS(SELECT FROM school_job j WHERE j.owner=i.id AND j.structured AND j.section=q.s
 AND j.scope NOT LIKE 'term:%' AND (
   (j.state IN ('queued','running','partial') AND j.reason IS NULL)
   OR (j.state='failed' AND j.updated_at>now()-interval '1 hour')
   OR (j.state IN ('done','verification','cancelled','partial') AND (j.updated_at AT TIME ZONE 'Asia/Shanghai')::date >=
   CASE WHEN q.s='cet' THEN i.cet_release WHEN (q.s='exams' AND i.exam_daily_until>=today) OR (q.s IN ('scores','gpa') AND i.score_daily_until>=today) THEN today ELSE today-6 END)))
 ON CONFLICT DO NOTHING";
    Ok(sqlx::query(sql)
        .bind(id)
        .execute(db)
        .await
        .map_err(|_| "schedule_failed")?
        .rows_affected())
}

// 学期和日期在同一条语句确定，所有实例共享 (school, run_date) 唯一约束。
pub(crate) async fn claim_room_day(
    db: &PgPool,
    local_time: Option<&str>,
    // 仅手动重试可传入刚读取的行版本。若其他人已领取或发布，旧版本不可再用。
    retry: Option<&str>,
) -> Result<Option<(String, i32, i32, String)>> {
    sqlx::query_as(
        "WITH calendar AS (
            SELECT school, today, (today-starts)/7+1 first_week, (ends-starts)/7+1 last_week
            FROM campus.feed_term,
              (SELECT coalesce($1::text::timestamp, now() AT TIME ZONE 'Asia/Shanghai')::date today) d
            WHERE school='hitwh' AND today BETWEEN starts AND ends
        ), claimed AS (
            INSERT INTO school_room_run(school,run_date,state,started_at)
            SELECT school,today,'running',now() FROM calendar
            ON CONFLICT(school,run_date) DO UPDATE SET state='running',started_at=now(),run_token=excluded.run_token
            WHERE school_room_run.run_token::text=$2 AND (school_room_run.state<>'running'
              OR school_room_run.started_at IS NULL OR school_room_run.started_at<=now()-interval '30 minutes')
            RETURNING school,run_token::text AS version
        )
        SELECT today::text,first_week,last_week,version FROM claimed JOIN calendar USING(school)",
    )
    .bind(local_time)
    .bind(retry)
    .fetch_optional(db)
    .await
    .map_err(|_| "rooms_schedule")
}

pub async fn claim_rooms(db: &PgPool, local_time: &str) -> Result<bool> {
    Ok(claim_room_day(db, Some(local_time), None).await?.is_some())
}
