use crate::academic::*;
use chromiumoxide::Page;
use serde_json::{Value, json};
use sqlx::PgPool;
use std::collections::{BTreeMap, BTreeSet};

pub const PROFILE_ROOT: &str = ".local/school-rooms";

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn interrupted_room_run_cannot_replace_snapshot() {
    let db = sqlx::postgres::PgPoolOptions::new()
        .max_connections(1)
        .connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::sync::init(&db).await.unwrap();
    // 其他采集测试会改校历。让今天处于第 15 周，避免仅因过期日期而拒绝旧任务。
    sqlx::raw_sql(
        "SELECT pg_advisory_lock(42001);
        CREATE TEMP TABLE school_room_run (LIKE public.school_room_run INCLUDING ALL);
        CREATE TEMP TABLE old_calendar AS SELECT * FROM campus.feed_term;
        UPDATE campus.feed_term SET starts=(now() AT TIME ZONE 'Asia/Shanghai')::date-98,
        ends=(now() AT TIME ZONE 'Asia/Shanghai')::date+34 WHERE school='hitwh';",
    )
    .execute(&db)
    .await
    .unwrap();
    let day: String = sqlx::query_scalar("SELECT (starts+98)::text FROM campus.feed_term WHERE school='hitwh'")
        .fetch_one(&db)
        .await
        .unwrap();
    let day = day.as_str();
    let (date, week, last, version) = crate::sync::claim_room_day(&db, Some(day), None)
        .await
        .unwrap()
        .unwrap();
    assert_eq!((week, last), (15, 19));
    drop(DailyRun {
        db: db.clone(),
        date,
        version: version.clone(),
        week,
        last,
        active: true,
    });
    tokio::time::timeout(std::time::Duration::from_secs(3), async {
        loop {
            let ended: bool = sqlx::query_scalar(
                "SELECT state='interrupted' FROM school_room_run WHERE school='hitwh' AND run_date=$1::text::date")
                .bind(day).fetch_one(&db).await.unwrap();
            if ended {
                break;
            }
            tokio::time::sleep(std::time::Duration::from_millis(20)).await;
        }
    }).await.unwrap();
    assert!(!crate::sync::claim_rooms(&db, day).await.unwrap());
    sqlx::query("UPDATE campus.feed_term t SET starts=c.starts,ends=c.ends FROM old_calendar c WHERE c.school=t.school")
        .execute(&db).await.unwrap();
    let sample = json!({"week":15,"building":"A"});
    assert_eq!(
        publish_checked(&db, "T", &[sample], Some((day, &version))).await,
        Err("room_run_expired")
    );
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn manual_rooms_reuse_public_data_and_only_one_user_retries() {
    let db = sqlx::postgres::PgPoolOptions::new()
        .max_connections(1)
        .connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::sync::init(&db).await.unwrap();
    // 在隔离库中遮住原日表，归还校历和原快照。预约和发布使用独立事务。
    sqlx::raw_sql(
        "SELECT pg_advisory_lock(42001);
        CREATE TEMP TABLE school_room_run (LIKE public.school_room_run INCLUDING ALL);
        CREATE TEMP TABLE old_calendar AS SELECT * FROM campus.feed_term;
        CREATE TEMP TABLE old_rooms AS SELECT * FROM campus.room_weeks;
        DELETE FROM campus.room_weeks;
        UPDATE campus.feed_term SET starts='1999-01-01',ends='1999-01-31' WHERE school='hitwh';",
    )
    .execute(&db)
    .await
    .unwrap();
    assert!(matches!(claim_manual(&db).await, Err("outside_term")));
    sqlx::raw_sql(
        "UPDATE campus.feed_term SET starts=(now() AT TIME ZONE 'Asia/Shanghai')::date-7,
        ends=(now() AT TIME ZONE 'Asia/Shanghai')::date+7 WHERE school='hitwh';
        INSERT INTO campus.room_weeks(school,campus,term,week,building,rooms,checked_at)
        VALUES ('hitwh','威海','old',1,'A','[{}]',now()-interval '90 days'),
               ('hitwh','威海','new',2,'A','[]',now());",
    )
    .execute(&db)
    .await
    .unwrap();
    let mut first = claim_daily(&db).await.unwrap().unwrap();
    assert!(matches!(claim_manual(&db).await, Ok(Manual::Waiting)));
    failed(&db, &first.date, &first.version, "room_timeout")
        .await
        .unwrap();
    first.active = false;
    assert_eq!(wait_manual(&db).await, Err("rooms_unavailable"));
    assert!(claim_daily(&db).await.unwrap().is_none());
    let (a, b) = tokio::join!(claim_manual(&db), claim_manual(&db));
    let mut retry = match (a.unwrap(), b.unwrap()) {
        (Manual::Start(run), Manual::Waiting) | (Manual::Waiting, Manual::Start(run)) => run,
        _ => panic!("only one foreground request may retry"),
    };
    sqlx::query("UPDATE school_room_run SET started_at=now()-interval '31 minutes'")
        .execute(&db)
        .await
        .unwrap();
    let Manual::Start(mut current) = claim_manual(&db).await.unwrap() else {
        panic!("stale")
    };
    failed(&db, &retry.date, &retry.version, "interrupted")
        .await
        .unwrap();
    retry.active = false;
    let sample = [json!({"week":2,"building":"B","room":"101"})];
    assert_eq!(
        publish_checked(&db, "new", &sample, Some((&retry.date, &retry.version))).await,
        Err("room_run_expired")
    );
    assert!(matches!(claim_manual(&db).await, Ok(Manual::Waiting)));
    publish_checked(&db, "new", &sample, Some((&current.date, &current.version)))
        .await
        .unwrap();
    current.active = false;
    wait_manual(&db).await.unwrap();
    assert!(matches!(claim_manual(&db).await, Ok(Manual::Ready)));
    sqlx::raw_sql("DELETE FROM campus.room_weeks;
        INSERT INTO campus.room_weeks SELECT * FROM old_rooms;
        UPDATE campus.feed_term t SET starts=c.starts,ends=c.ends FROM old_calendar c WHERE c.school=t.school;")
        .execute(&db).await.unwrap();
}

// 在进入新教务时领取，先让本人任务使用同一标签。公共记录不关联登录身份。
pub(crate) struct DailyRun {
    db: PgPool,
    date: String,
    version: String,
    week: i32,
    last: i32,
    active: bool,
}

async fn claim(db: &PgPool, retry: Option<&str>) -> Result<Option<DailyRun>> {
    Ok(crate::sync::claim_room_day(db, None, retry)
        .await?
        .map(|(date, week, last, version)| DailyRun {
            db: db.clone(),
            date,
            version,
            week,
            last,
            active: true,
        }))
}

pub(crate) async fn claim_daily(db: &PgPool) -> Result<Option<DailyRun>> {
    claim(db, None).await
}

pub(crate) enum Manual {
    Ready,
    Waiting,
    Start(DailyRun),
}

// 按整个校区判定，不受当前楼宇和日期筛选影响。旧学期快照和空数组不阻止补采。
async fn status(db: &PgPool) -> Result<(bool, bool, bool, Option<String>)> {
    sqlx::query_as(
        "SELECT EXISTS(SELECT FROM campus.room_weeks w
           WHERE w.school='hitwh' AND w.campus='威海' AND jsonb_typeof(w.rooms)='array'
           AND w.rooms<>'[]'::jsonb AND (w.checked_at AT TIME ZONE 'Asia/Shanghai')::date BETWEEN t.starts AND t.ends),
         coalesce(today BETWEEN t.starts AND t.ends,false),
         coalesce(r.state='running' AND r.started_at>now()-interval '30 minutes',false),
         r.run_token::text
         FROM (SELECT (now() AT TIME ZONE 'Asia/Shanghai')::date today) d
         LEFT JOIN campus.feed_term t ON t.school='hitwh'
         LEFT JOIN school_room_run r ON r.school='hitwh' AND r.run_date=d.today",
    )
    .fetch_one(db)
    .await
    .map_err(|_| "rooms_schedule")
}

pub(crate) async fn claim_manual(db: &PgPool) -> Result<Manual> {
    let (ready, in_term, running, version) = status(db).await?;
    if ready {
        return Ok(Manual::Ready);
    }
    if !in_term {
        return Err("outside_term");
    }
    if running {
        return Ok(Manual::Waiting);
    }
    Ok(claim(db, version.as_deref())
        .await?
        .map_or(Manual::Waiting, Manual::Start))
}

pub(crate) async fn wait_manual(db: &PgPool) -> Result<()> {
    use tokio::time::{Duration, sleep, timeout};
    // 另一用户已在采集，轮询间释放连接。本次等待绝不重领或启动浏览器。
    timeout(Duration::from_secs(120), async {
        loop {
            let (ready, _, running, _) = status(db).await?;
            if ready {
                return Ok(());
            }
            if !running {
                return Err("rooms_unavailable");
            }
            sleep(Duration::from_secs(1)).await;
        }
    })
    .await
    .unwrap_or(Err("rooms_busy"))
}

async fn failed(db: &PgPool, date: &str, version: &str, reason: &str) -> Result<()> {
    sqlx::query(
        "UPDATE school_room_run SET state=$2,run_token=uuidv7() WHERE school='hitwh' AND run_date=$1::text::date
        AND state='running' AND run_token::text=$3",
    )
    .bind(date)
    .bind(reason)
    .bind(version)
    .execute(db)
    .await
    .map_err(|_| "room_save")?;
    Ok(())
}

impl Drop for DailyRun {
    fn drop(&mut self) {
        // 超时、用户退出或浏览器提前关闭时不重复爬取，也不留下正在运行的假象。
        if self.active
            && let Ok(runtime) = tokio::runtime::Handle::try_current()
        {
            let db = self.db.clone();
            let date = self.date.clone();
            let version = self.version.clone();
            runtime.spawn(async move {
                if failed(&db, &date, &version, "interrupted").await.is_err() {
                    eprintln!("ROOMS status_write_failed");
                }
            });
        }
    }
}

impl DailyRun {
    pub(crate) async fn collect(mut self, page: &Page) -> Result<()> {
        let result = collect(&self, page).await;
        if let Err(reason) = result {
            failed(&self.db, &self.date, &self.version, reason).await?;
        }
        self.active = false;
        result
    }
}

// 每个教学周一次完整筛选，日内只发布整批。列表不含采集账号身份。
async fn collect(run: &DailyRun, page: &Page) -> Result<()> {
    let (week, last) = (run.week, run.last);
    open(page, "空教室查询").await?;
    let current = call(page, "weekOptions", Value::Null, &[]).await?;
    let term = selected(&current, "pageXnxq")?;
    let weeks = options(&current, "pageZc1")?;
    if last > 53 || !(week..=last).all(|n| weeks.contains(&format!("{n}周").as_str())) {
        return Err("week_range");
    }
    let menu = call(page, "campus", Value::Null, &[]).await?;
    let buildings = array(&menu)?
        .iter()
        .map(string)
        .collect::<Result<Vec<_>>>()?;
    if buildings.len() < 2 || buildings[0] != "-全部-" {
        return Err("room_buildings");
    }
    let mut batch = vec![];
    let mut expected = None;
    let mut requests = 0;
    let mut gap = crate::RequestGap::new(std::time::Duration::from_millis(500));
    for w in week..=last {
        let label = format!("{w}周");
        let mut names = BTreeMap::new();
        for building in buildings.iter().skip(1).filter(|b| **b != "线上网络授课") {
            crate::dispatch::checkpoint(4).await?;
            let filters = json!({"pageXnxq":term,"pageZc1":label,"pageZc2":label,"pageXiaoqu":"威海校区","pageLhdm":building,"pageCddm":"-全部-"});
            gap.before_request().await;
            call(page, "filter", filters.clone(), &[]).await?;
            requests += 1;
            let mut snap = call(page, "rooms", Value::Null, &[]).await?;
            if snap["size"] == 20 && snap["pages"].as_u64().unwrap_or(0) > 1 {
                gap.before_request().await;
                call(page, "size", Value::Null, &[]).await?;
                requests += 1;
                snap = call(page, "rooms", Value::Null, &[]).await?;
            }
            let pages = snap["pages"]
                .as_u64()
                .filter(|p| (1..=100).contains(p))
                .ok_or("room_pages")?;
            let mut signatures = BTreeSet::new();
            for i in 1..=pages {
                if i > 1 {
                    gap.before_request().await;
                    call(page, "next", json!(i), &[]).await?;
                    requests += 1;
                    snap = call(page, "rooms", Value::Null, &[]).await?;
                }
                if snap["page"] != i || snap["pages"] != pages {
                    return Err("room_page_changed");
                }
                for (k, v) in filters.as_object().unwrap() {
                    if selected(&snap, k)? != v {
                        return Err("room_filter_changed");
                    }
                }
                if snap["days"]
                    != json!([
                        "星期一",
                        "星期二",
                        "星期三",
                        "星期四",
                        "星期五",
                        "星期六",
                        "星期日"
                    ])
                {
                    return Err("room_days");
                }
                let slots = array(&snap["slots"])?;
                if slots.len() != 42
                    || slots
                        .iter()
                        .enumerate()
                        .any(|(i, s)| *s != format!("{},{}", i % 6 * 2 + 1, i % 6 * 2 + 2))
                {
                    return Err("room_slots");
                }
                let list = array(&snap["data"])?;
                if !signatures.insert(snap["data"].to_string()) {
                    return Err("room_page_repeated");
                }
                if list.is_empty() || (i < pages && list.len() as u64 != snap["size"]) {
                    return Err("room_incomplete");
                }
                for row in list {
                    let name = string(&row[0])?;
                    if name == "线上网络授课" {
                        continue;
                    }
                    *names
                        .entry((building.to_string(), name.to_owned()))
                        .or_insert(0usize) += 1;
                    let cells = array(&row[1])?;
                    if cells.len() != 42 || cells.iter().any(|s| !s.is_boolean()) {
                        return Err("room_cell");
                    }
                    let days = cells
                        .as_chunks::<6>()
                        .0
                        .iter()
                        .map(|day| {
                            day.iter()
                                .enumerate()
                                .filter_map(
                                    |(i, free)| if free == true { Some(&slots[i]) } else { None },
                                )
                                .collect::<Vec<_>>()
                        })
                        .collect::<Vec<_>>();
                    batch.push(json!({"campus":"威海","week":w,"building":building,"room":name,"availableMondayToSunday":days}));
                }
            }
        }
        // 同一楼内也有相同显示名。保留所有格子，标明不能靠名称唯一定位，不按行号假定对应关系。
        for row in batch.iter_mut().filter(|r| r["week"] == w) {
            let key = (
                string(&row["building"])?.to_owned(),
                string(&row["room"])?.to_owned(),
            );
            row["ambiguous"] = json!(names[&key] > 1);
        }
        if expected.as_ref().is_some_and(|e| e != &names) {
            return Err("room_coverage_changed");
        }
        expected = Some(names);
    }
    if batch.is_empty() {
        return Err("empty_rooms");
    }
    publish_checked(&run.db, term, &batch, Some((&run.date, &run.version))).await?;
    println!(
        "ROOMS weeks={} room_weeks={} requests={requests}",
        last - week + 1,
        batch.len()
    );
    Ok(())
}

// 入口已校验每栋楼、分页及跨周场地覆盖。旧批次在提交前对读者完整可见。
pub async fn publish(db: &PgPool, term: &str, batch: &[Value]) -> Result<()> {
    publish_checked(db, term, batch, None).await
}

async fn publish_checked(
    db: &PgPool,
    term: &str,
    batch: &[Value],
    claim: Option<(&str, &str)>,
) -> Result<()> {
    if batch.is_empty() {
        return Err("empty_rooms");
    }
    let mut tx = db.begin().await.map_err(|_| "room_save")?;
    if let Some((date, version)) = claim {
        // 同一事务内提交日状态和整批教室，昨日未完成的任务不能覆盖今天的数据。
        let updated = sqlx::query(
            "UPDATE school_room_run SET state='done',run_token=uuidv7()
             WHERE school='hitwh' AND run_date=$1::text::date AND state='running'
             AND run_date=(now() AT TIME ZONE 'Asia/Shanghai')::date AND run_token::text=$2",
        )
        .bind(date)
        .bind(version)
        .execute(&mut *tx)
        .await
        .map_err(|_| "room_save")?;
        if updated.rows_affected() != 1 {
            return Err("room_run_expired");
        }
    }
    sqlx::query("DELETE FROM campus.room_weeks WHERE school='hitwh' AND campus='威海'")
        .execute(&mut *tx)
        .await
        .map_err(|_| "room_save")?;
    sqlx::query(
        "INSERT INTO campus.room_weeks(school,campus,term,week,building,rooms)
         SELECT 'hitwh','威海',$1,(v->>'week')::int,v->>'building',jsonb_agg(v ORDER BY n)
         FROM jsonb_array_elements($2::jsonb) WITH ORDINALITY AS t(v,n)
         GROUP BY (v->>'week')::int,v->>'building'",
    )
    .bind(term)
    .bind(json!(batch).to_string())
    .execute(&mut *tx)
    .await
    .map_err(|_| "room_save")?;
    tx.commit().await.map_err(|_| "room_save")
}

pub async fn read_json(
    db: &mut sqlx::PgConnection,
    id: i64,
    week: Option<i32>,
    building: Option<&str>,
) -> Result<String> {
    let raw: String = sqlx::query_scalar(
        "WITH allowed AS NOT MATERIALIZED (
          SELECT b.* FROM campus.room_weeks b JOIN school_identity i ON b.school=i.school
          LEFT JOIN campus.feed_term t ON t.school=b.school
            AND (now() AT TIME ZONE 'Asia/Shanghai')::date BETWEEN t.starts AND t.ends
          WHERE i.id=$1 AND i.active AND b.campus='威海'
            AND jsonb_typeof(b.rooms)='array' AND b.rooms<>'[]'::jsonb
            AND (t.starts IS NULL OR (b.checked_at AT TIME ZONE 'Asia/Shanghai')::date BETWEEN t.starts AND t.ends)
       ), meta AS (
          SELECT school,term,min(week) first_week,max(week) last_week,max(checked_at) checked_at
          FROM allowed GROUP BY school,term
       )
       SELECT coalesce((SELECT (to_jsonb(m) || jsonb_build_object('rooms',coalesce((
          SELECT jsonb_agg(v ORDER BY week,building,n) FROM allowed a,
          jsonb_array_elements(a.rooms) WITH ORDINALITY t(v,n)
          WHERE ($2::int IS NULL OR a.week=$2) AND ($3::text IS NULL OR a.building=$3)
       ),'[]'::jsonb)))::text FROM meta m),'null')",
    )
    .bind(id)
    .bind(week)
    .bind(building)
    .fetch_one(db)
    .await
    .map_err(|_| "rooms_read")?;
    Ok(raw)
}
