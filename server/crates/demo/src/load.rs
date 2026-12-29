//! 只在一次性的 aihelper_load 上运行。复用实际路由、鉴权、SQL 和序列化，不访问学校。
use super::api;
use axum::{
    body::{Body, Bytes, to_bytes},
    http::Request,
};
use serde_json::Value;
use sqlx::PgPool;
use std::time::Instant;
use tower::ServiceExt;

#[path = "events_load.rs"]
mod events;

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
#[ignore = "scripts/verify-academic-load.ps1 only"]
async fn academic_load() {
    let db = super::database(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    let name: String = sqlx::query_scalar("select current_database()")
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(name, "aihelper_load");
    super::init(&db).await.unwrap();
    sqlx::raw_sql("
      INSERT INTO app_account(username,password_hash) SELECT 'load-'||n,'disabled' FROM generate_series(1,10000) n;
      INSERT INTO app_session(digest,account_id,expires_at) SELECT sha256(convert_to(lpad(id::text,64,'0'),'UTF8')),id,now()+interval '1 hour' FROM app_account;
      INSERT INTO school_identity(school,student,profile_id,account_id)
        SELECT 'hitwh',username,uuidv7(),id FROM app_account ORDER BY id;
      INSERT INTO academic.schedules(owner,scope,item,data)
        SELECT id,'T','第'||w||'周',jsonb_build_object('term','T','week','第'||w||'周','student',id,'entries',repeat('x',950))
        FROM school_identity CROSS JOIN generate_series(1,19) w;
      INSERT INTO academic.grades(owner,scope,item,data)
        SELECT id,'T'||t,k::text,jsonb_build_object('student',id,'kind','期末成绩查询','course',
          jsonb_build_object('课程代码',k,'课程名称',repeat('x',385)))
        FROM school_identity CROSS JOIN generate_series(1,7) t CROSS JOIN generate_series(1,9) k;
      INSERT INTO campus.room_weeks(school,campus,term,week,building,rooms)
        SELECT 'hitwh','威海','T',w,b::text,jsonb_agg(jsonb_build_object('room',r,'details',repeat('x',390)))
        FROM generate_series(1,19) w CROSS JOIN generate_series(1,14) b CROSS JOIN generate_series(1,13) r
        GROUP BY w,b;
      ANALYZE;
    ").execute(&db).await.unwrap();
    let router = api(db.clone());
    let mut tasks = tokio::task::JoinSet::new();
    let start = Instant::now();
    let paths = [
        "schedule?week=8",
        "scores?term=T4",
        "rooms?week=8&building=2",
    ];
    for client in 0..100 {
        let router = router.clone();
        tasks.spawn(async move {
            let mut times = vec![];
            for round in 0..63 {
                let user = 1 + client + 100 * round;
                let k = (client + round) % 3;
                let req = Request::builder()
                    .uri(format!("/api/v1/school/{}", paths[k]))
                    .header("authorization", format!("Bearer {user:064}"))
                    .body(Body::empty())
                    .unwrap();
                let t = Instant::now();
                let res = router.clone().oneshot(req).await.unwrap();
                assert_eq!(res.status(), 200);
                let bytes = to_bytes(res.into_body(), 32768).await.unwrap();
                if round >= 3 {
                    times.push((k, t.elapsed().as_micros()));
                }
                let body: Value = serde_json::from_slice(&bytes).unwrap();
                if k == 2 {
                    assert_eq!(body["rooms"].as_array().unwrap().len(), 13);
                } else {
                    let rows = body.as_array().unwrap();
                    assert_eq!(rows.len(), if k == 0 { 1 } else { 9 });
                    assert!(rows.iter().all(|row| row["data"]["student"] == user));
                }
            }
            times
        });
    }
    let mut samples = [vec![], vec![], vec![]];
    while let Some(task) = tasks.join_next().await {
        for (k, t) in task.unwrap() {
            samples[k].push(t)
        }
    }
    println!(
        "LOAD elapsed_with_warmup_ms={} connections={}",
        start.elapsed().as_millis(),
        db.size()
    );
    for (path, mut times) in paths.into_iter().zip(samples) {
        times.sort_unstable();
        assert_eq!(times.len(), 2000);
        println!(
            "LOAD {path} samples={} p50_us={} p95_us={} p99_us={}",
            times.len(),
            times[999],
            times[1899],
            times[1979]
        );
    }
    let path = "school/rooms?week=8&building=2";
    let (status, tag, _) = browse(&router, 1, path, None).await;
    assert_eq!(status, 200);
    assert_eq!(browse(&router, 2, path, Some(&tag)).await.0, 304);
    sqlx::query("UPDATE campus.room_weeks SET rooms='[]' WHERE week=8 AND building='2'")
        .execute(&db)
        .await
        .unwrap();
    let (status, _, data) = browse(&router, 2, path, Some(&tag)).await;
    assert_eq!(status, 200);
    assert_eq!(
        serde_json::from_slice::<Value>(&data).unwrap()["rooms"],
        serde_json::json!([])
    );
    sqlx::query("UPDATE school_identity SET active=false WHERE account_id=1")
        .execute(&db)
        .await
        .unwrap();
    assert_eq!(browse(&router, 1, path, Some(&tag)).await.0, 403);
    println!("CHECK replacement room snapshot and authorization ok");
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
#[ignore = "isolated aihelper_load only"]
async fn campus_load() {
    let db = super::database(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(
        sqlx::query_scalar::<_, String>("SELECT current_database()")
            .fetch_one(&db)
            .await
            .unwrap(),
        "aihelper_load"
    );
    super::init(&db).await.unwrap();
    sqlx::raw_sql("
      INSERT INTO app_account(username,password_hash) SELECT 'feed-'||n,'disabled' FROM generate_series(1,10000) n;
      INSERT INTO app_session(digest,account_id,expires_at) SELECT sha256(convert_to(lpad(id::text,64,'0'),'UTF8')),id,now()+interval '1 hour' FROM app_account;
      INSERT INTO school_identity(school,student,profile_id,account_id)
        SELECT 'hitwh',username,uuidv7(),id FROM app_account;
      UPDATE app_account SET school_subject=sha256(convert_to('hitwh:'||username,'UTF8')) WHERE id%2=0;
      UPDATE campus.feed_term SET starts=current_date-50,ends=current_date+40;
      UPDATE campus.feed_source SET enabled=true,approval='test',allowed_until=now()+interval '1 day';
      INSERT INTO campus.feed_article(school,site,channel,external_id,term_start,published,title,publisher,link,summary,facts,expires)
      SELECT school,site,channel,i::text,starts,today-(i%50),'招聘'||i,'单位','https://job.hitwh.edu.cn/',repeat('字',150),'{}',now()+interval '1 day'
      FROM campus.feed_access CROSS JOIN generate_series(1,672) i WHERE channel='job';
      ANALYZE;
    ").execute(&db).await.unwrap();
    let id: String = sqlx::query_scalar("SELECT id::text FROM campus.feed_visible LIMIT 1")
        .fetch_one(&db)
        .await
        .unwrap();
    let router = api(db.clone());
    for path in [
        String::from("articles?channel=job"),
        format!("articles/{id}"),
    ] {
        let mut tasks = tokio::task::JoinSet::new();
        for user in 1..=100 {
            let router = router.clone();
            let path = path.clone();
            tasks.spawn(async move {
                let mut samples = vec![];
                for round in 0..12 {
                    let req = Request::builder()
                        .uri(format!("/api/v1/campus/{path}"))
                        .header("authorization", format!("Bearer {user:064}"))
                        .body(Body::empty())
                        .unwrap();
                    let start = Instant::now();
                    let res = router.clone().oneshot(req).await.unwrap();
                    assert_eq!(res.status(), 200);
                    let bytes = to_bytes(res.into_body(), 65536).await.unwrap();
                    let elapsed = start.elapsed().as_micros();
                    let data: Value = serde_json::from_slice(&bytes).unwrap();
                    if path.contains('?') {
                        let rows = data["items"].as_array().unwrap();
                        assert_eq!(rows.len(), 20);
                        assert!(
                            rows.iter()
                                .all(|v| v["channel"] == "job" && v["revision"] == 1)
                        );
                    } else {
                        assert_eq!(data["id"], path.trim_start_matches("articles/"));
                    }
                    if round >= 2 {
                        samples.push(elapsed);
                    }
                }
                samples
            });
        }
        let mut times = vec![];
        while let Some(task) = tasks.join_next().await {
            times.extend(task.unwrap())
        }
        times.sort_unstable();
        println!(
            "LOAD campus {} n={} p50_us={} p95_us={}",
            if path.contains('?') { "list" } else { "detail" },
            times.len(),
            times[499],
            times[949]
        );
    }
    if let Ok(seconds) = std::env::var("YOUPU_LOAD_SECONDS") {
        let seconds: usize = seconds.parse().unwrap();
        // Compare the former three-request sequence against the merged first page
        // with the same users and warm/cold mix. No legacy path in the app.
        assert!(refresh(&router, 100, 100, true).await);
        assert!(refresh(&router, 100, 100, false).await);
        let burst = refresh(&router, 1000, 10_000, false).await;
        assert!(burst, "burst failed");
        // Send the same 10,000 refreshes earlier to leave time for the last
        // response. Check completion within 10s, not just the arrival rate.
        assert!(
            refresh(&router, 1100, 10_000, false).await,
            "completion deadline missed"
        );
        let steady = if seconds > 0 {
            refresh(&router, 500, 500 * seconds, false).await
        } else {
            true
        };
        assert!(steady, "refresh failure rate or consistency");
    }
    let enabled = std::env::var("YOUPU_BROWSE_CACHE").as_deref() != Ok("0");
    if enabled && std::env::var_os("YOUPU_REDIS_URL").is_some() {
        let first = browse(&router, 1, LIST, None).await;
        let hits = crate::browse::count("redis");
        let second = browse(&api(db.clone()), 2, LIST, None).await;
        assert_eq!(first, second);
        assert!(
            crate::browse::count("redis") > hits,
            "Redis hit missing: timeouts={} errors={} queries={}",
            crate::browse::count("redis_timeout"),
            crate::browse::count("redis_error"),
            crate::browse::count("query")
        );
        println!("CHECK cross-instance list identical");
    }
    if enabled {
        let [memory, redis, merged, query] =
            ["memory", "redis", "merged", "query"].map(crate::browse::count);
        let hits = memory + redis + merged;
        println!(
            "LOAD cache memory={memory} redis={redis} merged={merged} query={query} hit_pct={:.2}",
            100. * hits as f64 / (hits + query) as f64
        );
        assert!(hits >= 9 * query && hits > 0);
    }
    social(&db, &router).await;
    cache_changes(&db, &router).await;
}

async fn browse(
    router: &axum::Router,
    user: usize,
    path: &str,
    tag: Option<&str>,
) -> (u16, String, Bytes) {
    let mut req = Request::builder()
        .uri(format!("/api/v1/{path}"))
        .header("authorization", format!("Bearer {user:064}"));
    if let Some(tag) = tag {
        req = req.header("If-None-Match", tag);
    }
    let res = router
        .clone()
        .oneshot(req.body(Body::empty()).unwrap())
        .await
        .unwrap();
    let tag = res
        .headers()
        .get("etag")
        .map(|v| v.to_str().unwrap().to_owned())
        .unwrap_or_default();
    (
        res.status().as_u16(),
        tag,
        to_bytes(res.into_body(), 4 * 1024 * 1024).await.unwrap(),
    )
}

const LIST: &str = "campus/articles?site=employment&activeOnly=true";
const SOURCES: &str = "campus/sources";

// Each arrival opens a screen with one authenticated request, including source health.
async fn refresh(router: &axum::Router, rate: usize, n: usize, comparison: bool) -> bool {
    let expected = std::sync::Arc::new(browse(router, 1, LIST, None).await);
    assert_eq!(expected.0, 200);
    let page = serde_json::from_slice::<Value>(&expected.2).unwrap();
    assert_eq!(page["items"].as_array().unwrap().len(), 20);
    assert_eq!(page["sources"]["items"].as_array().unwrap().len(), 8);
    let mut set = tokio::task::JoinSet::new();
    let mut samples = Vec::new();
    let mut errors = 0;
    let mut peak = 0;
    let mut sent = 0;
    let start = Instant::now();
    for i in 0..n {
        let due = start + std::time::Duration::from_micros((i * 1_000_000 / rate) as u64);
        if due > Instant::now() {
            tokio::time::sleep_until(due.into()).await;
        }
        while let Some(r) = set.try_join_next() {
            samples.push(r.unwrap())
        }
        let router = router.clone();
        let expected = expected.clone();
        let user = i % 10000 + 1;
        set.spawn(async move {
            let warm = i % 5 != 0;
            let list = browse(&router, user, LIST, warm.then_some(expected.1.as_str()));
            let (a, extra) = if comparison {
                let v = browse(&router, user, "school/profile/verification", None).await;
                assert_eq!(v.0, 200);
                let (a, source) = tokio::join!(list, browse(&router, user, SOURCES, None));
                assert_eq!(source.0, 200);
                (a, source.2.len() + v.2.len())
            } else {
                (list.await, 0)
            };
            if a.0 >= 400 {
                return (false, due.elapsed().as_micros(), 1, 0);
            }
            assert_eq!(a.1, expected.1);
            if warm {
                assert_eq!(a.0, 304);
                assert!(a.2.is_empty());
            } else {
                assert_eq!(&a, expected.as_ref());
            }
            (
                true,
                due.elapsed().as_micros(),
                if comparison { 3 } else { 1 },
                a.2.len() + extra,
            )
        });
        peak = peak.max(set.len());
        if (i + 1) % (rate * 60) == 0 {
            println!("PROGRESS refresh {}/{}", i + 1, n);
        }
    }
    while let Some(r) = set.join_next().await {
        samples.push(r.unwrap())
    }
    let elapsed = start.elapsed().as_secs_f64();
    let mut times = Vec::new();
    let mut bytes = 0usize;
    for (ok, t, count, len) in samples {
        if !ok {
            errors += 1;
        }
        times.push(t);
        sent += count;
        bytes += len
    }
    times.sort_unstable();
    println!(
        "LOAD refresh comparison={comparison} rate={rate} n={n} seconds={elapsed:.3} req={sent} peak_tasks={peak} errors={errors} p50_us={} p95_us={} p99_us={} bytes={bytes}",
        times[n / 2],
        times[n * 95 / 100],
        times[n * 99 / 100]
    );
    errors * 1000 < n && (rate != 1100 || (elapsed <= 10.0 && errors == 0))
}

async fn cache_changes(db: &PgPool, router: &axum::Router) {
    let (status, old, body) = browse(router, 1, LIST, None).await;
    assert_eq!(status, 200);
    let id = serde_json::from_slice::<Value>(&body).unwrap()["items"][0]["id"]
        .as_str()
        .unwrap()
        .to_owned();
    let sources = browse(router, 2, SOURCES, None).await;
    assert_eq!(
        serde_json::from_slice::<Value>(&body).unwrap()["sources"],
        serde_json::from_slice::<Value>(&sources.2).unwrap()
    );
    let stamp = || {
        sqlx::query_scalar::<_, uuid::Uuid>(
            "SELECT stamp FROM campus.browse_version WHERE kind='feed-home'",
        )
        .fetch_one(db)
    };
    let before = stamp().await.unwrap();
    sqlx::raw_sql(
        "DELETE FROM campus.feed_article WHERE false;
        UPDATE campus.feed_source SET heartbeat=now() WHERE channel='job';
        UPDATE campus.feed_article SET title=title,verified=now(),detail_checked=now() WHERE channel='job'",
    )
    .execute(db)
    .await
    .unwrap();
    assert_eq!(before, stamp().await.unwrap());
    let again = browse(router, 2, LIST, Some(&old)).await;
    assert_eq!(again.0, 304);
    assert!(again.2.is_empty());
    // A fresh API instance must survive a dead Redis address without serving unverified data.
    let mut accounts = crate::auth::Accounts::new(db.clone(), false);
    std::sync::Arc::get_mut(&mut accounts.browse)
        .unwrap()
        .disconnect_for_test();
    let degraded =
        super::api_with_market(accounts, crate::market::Market::offline(db.clone()), false);
    assert_eq!(browse(&degraded, 2, LIST, Some(&old)).await.0, 304);
    assert_eq!(browse(&degraded, 2, LIST, None).await.2, body);
    println!("CHECK unavailable Redis fallback ok");
    sqlx::query(
        "UPDATE campus.feed_article SET title='更新', revision=revision+1 WHERE id=$1::text::uuid",
    )
    .bind(id)
    .execute(db)
    .await
    .unwrap();
    let (status, new, body) = browse(router, 1, LIST, Some(&old)).await;
    assert_eq!(status, 200);
    assert_ne!(new, old);
    assert_eq!(
        serde_json::from_slice::<Value>(&body).unwrap()["items"][0]["title"],
        "更新"
    );
    sqlx::query("UPDATE campus.feed_article SET active_until=(now() AT TIME ZONE 'Asia/Shanghai') + interval '1 second' WHERE title='更新'")
        .execute(db).await.unwrap();
    let (code, before, body) = browse(router, 1, LIST, None).await;
    assert_eq!(code, 200);
    assert_eq!(
        serde_json::from_slice::<Value>(&body).unwrap()["items"][0]["title"],
        "更新"
    );
    tokio::time::sleep(std::time::Duration::from_millis(1050)).await;
    let (code, _, body) = browse(router, 1, LIST, Some(&before)).await;
    assert_eq!(code, 200);
    assert_ne!(
        serde_json::from_slice::<Value>(&body).unwrap()["items"][0]["title"],
        "更新"
    );
    println!("CHECK time-only job expiry without version write ok");
    sqlx::query("UPDATE school_identity SET active=false WHERE account_id=1")
        .execute(db)
        .await
        .unwrap();
    assert_eq!(browse(router, 1, LIST, Some(&new)).await.0, 403);
    sqlx::query("UPDATE campus.feed_source SET enabled=false WHERE channel='job'")
        .execute(db)
        .await
        .unwrap();
    let (status, _, body) = browse(router, 2, LIST, Some(&new)).await;
    assert_eq!(status, 200);
    assert_eq!(
        serde_json::from_slice::<Value>(&body).unwrap()["items"],
        serde_json::json!([])
    );
    println!("CHECK conditional, update, revoked identity, withdrawn channel ok");
}

// Account-dependent responses must validate the current viewer even with a valid ETag.
async fn social(db: &PgPool, router: &axum::Router) {
    sqlx::raw_sql("
        INSERT INTO sharing.member(account) SELECT id FROM app_account WHERE id<=100;
        INSERT INTO experience.member(account) SELECT id FROM app_account WHERE id<=100;
        INSERT INTO market.profile(account_id) SELECT id FROM app_account WHERE id<=100;
        INSERT INTO sharing.post(school,author,tab,category,title,cents,price_type,link,place,body,tried)
          SELECT 'hitwh',1,'goods','其他','分享'||i,50,'item','','',repeat('好物',100),true FROM generate_series(1,32)i;
        INSERT INTO sharing.reaction SELECT id,2,'like' FROM sharing.post;
        INSERT INTO experience.post(author,school,kind,campus_wide)
          SELECT 1,'hitwh',CASE WHEN i%2=0 THEN 'story' ELSE 'help' END,true FROM generate_series(1,32)i;
        INSERT INTO experience.post_version(post,title,body,state)
          SELECT id,'合成经验',repeat('内容',120),'published' FROM experience.post;
        INSERT INTO market.grp(seller,school) SELECT 1,'hitwh' FROM generate_series(1,20);
        INSERT INTO market.item(id,scope,title,price,category,condition,description,place)
          SELECT id,'campus','合成教材',200,'书籍','九成新','完好','图书馆' FROM market.grp;
        INSERT INTO market.favorite SELECT 2,id FROM market.item;
        ANALYZE;
    ").execute(db).await.unwrap();
    for path in [
        "shares",
        "experiences",
        "market/items?scope=campus",
        "friendship/status",
    ] {
        let mut tasks = tokio::task::JoinSet::new();
        for user in 1..=100 {
            let router = router.clone();
            tasks.spawn(async move {
                let start = Instant::now();
                let (code, tag, body) = browse(&router, user, path, None).await;
                let full = start.elapsed().as_micros();
                assert_eq!(code, 200, "{path}");
                assert!(!tag.is_empty());
                let value: Value = serde_json::from_slice(&body).unwrap();
                if path == "friendship/status" {
                    assert_eq!(value["eligible"], false);
                    assert!(value["serverTime"].is_number());
                } else {
                    let items = value["items"].as_array().unwrap();
                    assert_eq!(items.len(), 20, "{path}");
                    for item in items {
                        if path.starts_with("market/") {
                            assert_eq!(item["favorite"], user == 2);
                        } else {
                            assert_eq!(item["owned"], user == 1);
                            if path == "shares" {
                                assert_eq!(item["liked"], user == 2)
                            }
                        }
                    }
                }
                let start = Instant::now();
                let (code, again, bytes) = browse(&router, user, path, Some(&tag)).await;
                let checked = start.elapsed().as_micros();
                assert_eq!(code, 304, "{path}");
                assert_eq!(again, tag);
                assert!(bytes.is_empty());
                (full, checked, body.len())
            });
        }
        let mut a = Vec::new();
        let mut b = Vec::new();
        let mut saved = 0;
        while let Some(r) = tasks.join_next().await {
            let (x, y, z) = r.unwrap();
            a.push(x);
            b.push(y);
            saved += z;
        }
        a.sort_unstable();
        b.sort_unstable();
        println!(
            "LOAD social {path} users=100 full_p95_us={} revalidate_p95_us={} saved_bytes={saved}",
            a[94], b[94]
        );
    }
    let (code, tag, _) = browse(router, 2, "shares", None).await;
    assert_eq!(code, 200);
    assert_eq!(browse(router, 3, "shares", Some(&tag)).await.0, 200);
    sqlx::query("DELETE FROM sharing.reaction WHERE account=2")
        .execute(db)
        .await
        .unwrap();
    let (code, _, body) = browse(router, 2, "shares", Some(&tag)).await;
    assert_eq!(code, 200);
    assert_eq!(
        serde_json::from_slice::<Value>(&body).unwrap()["items"][0]["liked"],
        false
    );
    let (_, tag, _) = browse(router, 2, "market/items?scope=campus", None).await;
    sqlx::query("DELETE FROM market.item")
        .execute(db)
        .await
        .unwrap();
    let (code, _, body) = browse(router, 2, "market/items?scope=campus", Some(&tag)).await;
    assert_eq!(code, 200);
    assert_eq!(
        serde_json::from_slice::<Value>(&body).unwrap()["items"],
        serde_json::json!([])
    );
    println!("CHECK account isolation, unlike and item removal ok");
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
#[ignore = "isolated aihelper_load only"]
async fn team_load() {
    let db = super::database(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_load"));
    super::init(&db).await.unwrap();
    sqlx::raw_sql("
 INSERT INTO app_account(username) SELECT 'load-'||n FROM generate_series(1,100) n;
 INSERT INTO app_session(digest,account_id,expires_at) SELECT sha256(convert_to(lpad(id::text,64,'0'),'UTF8')),id,now()+interval '1 hour' FROM app_account;
 INSERT INTO school_identity(school,student,profile_id,account_id) SELECT 'hitwh',username,uuidv7(),id FROM app_account;
 INSERT INTO academic.enrollment_verification(account,subject,checked_at,valid_until,enrolled) SELECT account,subject,now(),now()+interval '1 hour',true FROM academic.verification_subject;
 INSERT INTO teams.person(account,subject) SELECT account,subject FROM academic.verification_subject;
 INSERT INTO teams.room(leader,colleges,finish,info)
 SELECT (SELECT id FROM teams.person LIMIT 1),'{}',2100000000,jsonb_build_object('kind','运动','title','羽毛球','fields',ARRAY['进阶','体育馆'],'capacity',4,'deadline',2099900000+n,'start',2099999999,'note',repeat('测试',50))
 FROM generate_series(1,10000) n;
 ANALYZE;").execute(&db).await.unwrap();
    let app = api(db);
    for path in ["teams", "teams?view=home"] {
        team_reads(&app, path).await;
    }
}

async fn team_reads(app: &axum::Router, path: &'static str) {
    let mut jobs = tokio::task::JoinSet::new();
    let start = Instant::now();
    for u in 1..=100 {
        let app = app.clone();
        jobs.spawn(async move {
            let mut times = vec![];
            let mut tag = None;
            for i in 0..30 {
                let t = Instant::now();
                let (code, next, data) = browse(&app, u, path, tag.as_deref()).await;
                times.push(t.elapsed().as_micros());
                assert_eq!(code, if i == 0 { 200 } else { 304 });
                if i == 0 {
                    if path.ends_with("home") {
                        let page = serde_json::from_slice::<Value>(&data).unwrap();
                        assert!(page["mine"]["waiting"].is_number());
                        assert!(!page["templates"].is_null());
                    }
                    assert_eq!(
                        serde_json::from_slice::<Value>(&data).unwrap()["items"]
                            .as_array()
                            .unwrap()
                            .len(),
                        20
                    );
                    tag = Some(next);
                }
            }
            times
        });
    }
    let mut first = vec![];
    let mut times = vec![];
    while let Some(job) = jobs.join_next().await {
        let batch = job.unwrap();
        first.push(batch[0]);
        times.extend(batch);
    }
    times.sort_unstable();
    first.sort_unstable();
    println!("{path} first 100 p95={}us", first[95]);
    println!(
        "{path} 100 concurrent / {} requests {:?} p95={}us p99={}us",
        times.len(),
        start.elapsed(),
        times[2850],
        times[2970]
    );
}
