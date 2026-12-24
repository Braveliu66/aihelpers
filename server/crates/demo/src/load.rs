//! 只在一次性的 aihelper_load 上运行。复用实际路由、鉴权、SQL 和序列化，不访问学校。
use super::api;
use axum::{
    body::{Body, to_bytes},
    http::Request,
};
use serde_json::Value;
use sqlx::PgPool;
use std::time::Instant;
use tower::ServiceExt;

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
#[ignore = "scripts/verify-academic-load.ps1 only"]
async fn academic_load() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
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
      INSERT INTO app_session(digest,account_id) SELECT sha256(convert_to(lpad(id::text,64,'0'),'UTF8')),id FROM app_account;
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
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
#[ignore = "isolated aihelper_load only"]
async fn campus_load() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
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
      INSERT INTO app_account(username,password_hash) SELECT 'feed-'||n,'disabled' FROM generate_series(1,100) n;
      INSERT INTO app_session(digest,account_id) SELECT sha256(convert_to(lpad(id::text,64,'0'),'UTF8')),id FROM app_account;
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
                    assert!(!bytes.is_empty());
                    if round >= 2 {
                        samples.push(start.elapsed().as_micros());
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
}
