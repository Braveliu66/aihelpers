//! 只由 verify-academic-load.ps1 -Events 在一次性 aihelper_load 中执行。
use super::*;
use axum::Router;

async fn read(router: &Router, user: usize, path: &str, status: u16) -> Bytes {
    let req = Request::get(path)
        .header("authorization", format!("Bearer {user:064}"))
        .body(Body::empty())
        .unwrap();
    let response = router.clone().oneshot(req).await.unwrap();
    assert_eq!(response.status().as_u16(), status);
    to_bytes(response.into_body(), 8 * 1024 * 1024)
        .await
        .unwrap()
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
#[ignore = "isolated aihelper_load only"]
async fn calendar() {
    let db = super::super::database(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(
        sqlx::query_scalar::<_, String>("select current_database()")
            .fetch_one(&db)
            .await
            .unwrap(),
        "aihelper_load"
    );
    super::super::init(&db).await.unwrap();
    sqlx::raw_sql(r#"
        INSERT INTO app_account(username,password_hash)
          SELECT 'events-'||n,'disabled' FROM generate_series(1,101) n;
        INSERT INTO app_session(digest,account_id,expires_at)
          SELECT sha256(convert_to(lpad(id::text,64,'0'),'UTF8')),id,now()+interval '1 hour' FROM app_account;
        INSERT INTO school_identity(school,student,profile_id,account_id)
          SELECT 'hitwh',username,uuidv7(),id FROM app_account;
        UPDATE app_account SET school_subject=sha256(convert_to('hitwh:'||username,'UTF8')) WHERE id%2=0;
        -- The publisher can inspect its own restricted posts. Readers 1..100 cannot.
        INSERT INTO campus.event(author) SELECT 101 FROM generate_series(1,1200) n;
        INSERT INTO campus.event_revision(event,version,state,data)
        SELECT id,1,'published',jsonb_build_object('title','周末实践'||n,'host','志愿服务社',
          'nickname','同学','kind','志愿服务','summary',repeat('校园实践',45),
          'avatar','','poster','','qr','','link','','orgId','',
          'eligible','{"colleges":[],"grades":[]}'::jsonb,
          'visible',CASE WHEN n%10=0 THEN '{"colleges":[],"grades":["受限"]}'::jsonb
            ELSE '{"colleges":[],"grades":[]}'::jsonb END,
          'benefits','[]'::jsonb,'sessions',jsonb_build_array(jsonb_build_object('id','first',
            'start',day||'T10:00','end',day||'T11:00','place','报告厅','limit',60,
            'deadline','','opens','','instructions','现场参加','signup','','full',false)))
        FROM (SELECT id,row_number() OVER (ORDER BY id) n,
          (now() AT TIME ZONE 'Asia/Shanghai')::date + (row_number() OVER (ORDER BY id)%30)::int AS day
          FROM campus.event) e;
        ANALYZE;
    "#).execute(&db).await.unwrap();
    let router = api(db.clone());
    let path = "/api/v1/campus/events";
    let mut cold = vec![];
    let mut keys = vec![String::new(); 100];
    let mut first = tokio::task::JoinSet::new();
    for user in 1..=100 {
        let router = router.clone();
        first.spawn(async move {
            let start = Instant::now();
            let result = read(&router, user, path, 200).await;
            (user, result, start.elapsed().as_micros())
        });
    }
    while let Some(task) = first.join_next().await {
        let (user, body, elapsed) = task.unwrap();
        cold.push(elapsed);
        let data: Value = serde_json::from_slice(&body).unwrap();
        assert_eq!(data["items"].as_array().unwrap().len(), 60);
        let key = url::form_urlencoded::Serializer::new(String::new())
            .append_pair("version", data["version"].as_str().unwrap())
            .finish();
        keys[user - 1] = format!("{path}?{key}");
    }
    cold.sort_unstable();
    println!(
        "EVENTS cold concurrency=100 n=100 p50_us={} p95_us={} p99_us={}",
        cold[49], cold[94], cold[98]
    );
    for conditional in [false, true] {
        let mut tasks = tokio::task::JoinSet::new();
        let started = Instant::now();
        for (i, key) in keys.iter().enumerate() {
            let router = router.clone();
            let route = if conditional {
                key.clone()
            } else {
                path.to_owned()
            };
            tasks.spawn(async move {
                let mut samples = vec![];
                let mut bytes = 0;
                for _ in 0..10 {
                    let t = Instant::now();
                    let body = read(&router, i + 1, &route, 200).await;
                    samples.push(t.elapsed().as_micros());
                    bytes += body.len();
                    let v: Value = serde_json::from_slice(&body).unwrap();
                    if conditional {
                        assert_eq!(v["unchanged"], true);
                    } else {
                        let rows = v["items"].as_array().unwrap();
                        assert_eq!(rows.len(), 60);
                        assert!(
                            rows.iter()
                                .all(|r| r["visible"]["grades"] == serde_json::json!([]))
                        );
                    }
                }
                (samples, bytes)
            });
        }
        let mut times = vec![];
        let mut size = 0;
        while let Some(task) = tasks.join_next().await {
            let (samples, bytes) = task.unwrap();
            times.extend(samples);
            size += bytes;
        }
        times.sort_unstable();
        assert_eq!(times.len(), 1000);
        println!(
            "EVENTS conditional={conditional} concurrency=100 n=1000 rps={:.1} p50_us={} p95_us={} p99_us={} avg_bytes={}",
            1000.0 / started.elapsed().as_secs_f64(),
            times[499],
            times[949],
            times[989],
            size / 1000
        );
    }
    sqlx::query("UPDATE campus.event_revision SET state='cancelled' WHERE state='published'")
        .execute(&db)
        .await
        .unwrap();
    let after: Value = serde_json::from_slice(&read(&router, 1, &keys[0], 200).await).unwrap();
    assert_eq!(after["items"], serde_json::json!([]));
    sqlx::query("UPDATE school_identity SET active=false WHERE account_id=2")
        .execute(&db)
        .await
        .unwrap();
    read(&router, 2, &keys[1], 403).await;
    println!("EVENTS content invalidation and account revocation ok");
}
