use crate::academic::*;
use chromiumoxide::Page;
use serde_json::{Value, json};
use sqlx::PgPool;
use std::collections::{BTreeMap, BTreeSet};

pub const PROFILE_ROOT: &str = ".local/school-rooms";

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn public_collector_stale_generation_cannot_publish() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::sync::init(&db).await.unwrap();
    let profile:String=sqlx::query_scalar("INSERT INTO management.public_collector(alias,state,revision) VALUES('room-revoked','enabled',3) RETURNING profile::text").fetch_one(&db).await.unwrap();
    let stale = (profile.parse().unwrap(), 1);
    let sample = json!({"week":1,"building":"A"});
    assert_eq!(
        publish_checked(&db, "T", &[sample], Some(stale)).await,
        Err("permission_changed")
    );
    sqlx::query("DELETE FROM management.public_collector WHERE alias='room-revoked'")
        .execute(&db)
        .await
        .unwrap();
}

// 只信任独立配置首次核实的主体。拒绝已有个人采集身份，不写学生档案。
pub async fn verify_profile(
    db: &PgPool,
    id: uuid::Uuid,
    student: &str,
    register: bool,
) -> Result<()> {
    use sha2::{Digest, Sha256};
    let personal: bool = sqlx::query_scalar(
        "SELECT EXISTS(SELECT 1 FROM school_identity WHERE school='hitwh' AND student=$1)",
    )
    .bind(student)
    .fetch_one(db)
    .await
    .map_err(|_| "room_identity")?;
    if personal {
        return Err("personal_profile_forbidden");
    }
    let file = std::path::Path::new(PROFILE_ROOT)
        .join(id.to_string())
        .join("room-owner");
    let digest = Sha256::new()
        .chain_update(id.as_bytes())
        .chain_update(student)
        .finalize();
    if register && !file.exists() {
        std::fs::write(file, digest).map_err(|_| "room_identity")
    } else if std::fs::read(file).map_err(|_| "room_identity")? == digest[..] {
        Ok(())
    } else {
        Err("identity_mismatch")
    }
}

// 每个教学周一次完整筛选，日内只发布整批。列表不含采集账号身份。
pub(crate) async fn collect(db: &PgPool, page: &Page, permit: (uuid::Uuid, i64)) -> Result<()> {
    // 按校区维护的学期起止日算周次，不打开专用账号的个人课表。
    let (week, last): (i32, i32) = sqlx::query_as(
        "SELECT (today-starts)/7+1,(ends-starts)/7+1
        FROM campus.feed_term,(SELECT (now() AT TIME ZONE 'Asia/Shanghai')::date today) d
        WHERE school='hitwh' AND today BETWEEN starts AND ends",
    )
    .fetch_optional(db)
    .await
    .map_err(|_| "room_calendar")?
    .ok_or("outside_term")?;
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
    publish_checked(db, term, &batch, Some(permit)).await?;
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
    permit: Option<(uuid::Uuid, i64)>,
) -> Result<()> {
    if batch.is_empty() {
        return Err("empty_rooms");
    }
    let mut tx = db.begin().await.map_err(|_| "room_save")?;
    if let Some((profile, revision)) = permit {
        // 与停用、移除互斥。停用后重新启用也不能写入旧任务结果。
        let updated = sqlx::query(
            "UPDATE management.public_collector SET checked_at=now(),last_error=NULL
          WHERE profile=$1::uuid AND revision=$2 AND state='enabled'",
        )
        .bind(profile.to_string())
        .bind(revision)
        .execute(&mut *tx)
        .await
        .map_err(|_| "room_save")?;
        if updated.rows_affected() != 1 {
            return Err("permission_changed");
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
          WHERE i.id=$1 AND i.active AND b.campus='威海'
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
