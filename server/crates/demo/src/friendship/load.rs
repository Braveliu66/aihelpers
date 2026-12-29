//! scripts/verify-academic-load.ps1 -Friendship -MatchN 1000。每次独立压测库，不访问校方或模型。
use super::rounds;
use axum::{
    Router,
    body::{Body, to_bytes},
    http::Request,
};
use serde_json::Value;
use sqlx::PgPool;
use std::time::{Duration, Instant};
use tower::ServiceExt;

#[cfg(windows)]
fn peak_kib() -> u64 {
    use std::os::windows::process::CommandExt;
    let query = format!("(Get-Process -Id {}).PeakWorkingSet64", std::process::id());
    let output = std::process::Command::new("powershell.exe")
        .args(["-NoProfile", "-NonInteractive", "-Command", &query])
        .creation_flags(0x08000000)
        .output()
        .unwrap();
    assert!(output.status.success());
    String::from_utf8(output.stdout)
        .unwrap()
        .trim()
        .parse::<u64>()
        .unwrap()
        / 1024
}
#[cfg(not(windows))]
fn peak_kib() -> u64 {
    std::fs::read_to_string("/proc/self/status")
        .unwrap_or_default()
        .lines()
        .find_map(|line| {
            line.strip_prefix("VmHWM:")?
                .split_whitespace()
                .next()?
                .parse()
                .ok()
        })
        .unwrap_or(0)
}

async fn status(api: &Router, id: i32) -> u128 {
    let req = Request::builder()
        .uri("/api/v1/friendship/status")
        .header("authorization", format!("Bearer {id:064}"))
        .body(Body::empty())
        .unwrap();
    let t = Instant::now();
    let res = api.clone().oneshot(req).await.unwrap();
    assert_eq!(res.status(), 200);
    let data = to_bytes(res.into_body(), 65536).await.unwrap();
    let elapsed = t.elapsed().as_micros();
    assert_eq!(
        serde_json::from_slice::<Value>(&data).unwrap()["eligible"],
        true
    );
    elapsed
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
#[ignore = "isolated aihelper_load only"]
async fn weekly() {
    let n: i32 = std::env::var("YOUPU_MATCH_N").unwrap().parse().unwrap();
    assert!(matches!(n, 100 | 1000 | 10000));
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_host(), "127.0.0.1");
    assert_eq!(
        sqlx::query_scalar::<_, String>("SELECT current_database()")
            .fetch_one(&db)
            .await
            .unwrap(),
        "aihelper_load"
    );
    crate::init(&db).await.unwrap();
    let empty: bool = sqlx::query_scalar("SELECT NOT EXISTS(SELECT FROM app_account)")
        .fetch_one(&db)
        .await
        .unwrap();
    assert!(empty, "use a fresh container for each scale");
    sqlx::query(
        "INSERT INTO app_account(username,school_subject) SELECT 'match-load-'||i,
        sha256(convert_to('hitwh:match-load-'||i,'UTF8')) FROM generate_series(1,$1) i",
    )
    .bind(n)
    .execute(&db)
    .await
    .unwrap();
    sqlx::raw_sql("
      INSERT INTO app_session(digest,account_id,school_login)
          SELECT sha256(convert_to(lpad(id::text,64,'0'),'UTF8')),id,true FROM app_account;
      INSERT INTO school_identity(school,student,profile_id) SELECT 'hitwh',username,uuidv7() FROM app_account;
      INSERT INTO academic.students(owner,scope,item,data)
          SELECT id,'profile','profile',jsonb_build_object('性别',CASE WHEN (id-1)%2=0 THEN '男' ELSE '女' END) FROM school_identity;
      INSERT INTO friendship.profile(account) SELECT id FROM app_account;
      INSERT INTO friendship.round(id,cutoff,reveal_at,config)
          SELECT current_date-1,now()-interval '30 minutes',now(),config FROM friendship.settings;
      INSERT INTO friendship.registration(account,round_id,data,card,revision)
          SELECT i+1,current_date-1,jsonb_build_object(
             'mode',(ARRAY['friendship','partner','combined'])[i%3+1],
             'targetGender',(ARRAY['any','male','female'])[(i/31)%3+1],
             'allowLowerScore',i%5=0,
             'request',jsonb_build_object('confirmThree',true),
             'profile',jsonb_build_object('interests',jsonb_build_array('摄影'),'showInterests',true),
             'answers',(SELECT jsonb_object_agg(q->>'id',(i*19/(k+2))%3) FROM friendship.settings s,
                        jsonb_array_elements(s.config->'items') WITH ORDINALITY AS bank(q,k)),
             'important',CASE WHEN i%3=0 THEN jsonb_build_array('q3','q1') ELSE '[]'::jsonb END,
             'activities',jsonb_build_array(jsonb_build_object('id','badminton','confirmed',true,'slots',jsonb_build_array((i%7+1)||':afternoon'),
                'goal','健身','level',2,'desiredLevel',0,'frequency',2,'longTerm',true))),
             '{}'::jsonb,1
          FROM (SELECT id::int-1 i FROM app_account) input;
      ANALYZE;").execute(&db).await.unwrap();

    let router = crate::api(db.clone());
    for client in 1..=4 {
        status(&router, client).await;
    }
    let mut baseline = vec![];
    for batch in 0..10 {
        let mut idle = tokio::task::JoinSet::new();
        for client in 1..=4 {
            let api = router.clone();
            idle.spawn(async move { status(&api, client + batch * 4).await });
        }
        while let Some(result) = idle.join_next().await {
            baseline.push(result.unwrap());
        }
    }
    baseline.sort_unstable();
    let idle_p95 = baseline[(95 * baseline.len()).div_ceil(100) - 1];
    let mut tasks = tokio::task::JoinSet::new();
    let worker = db.clone();
    let start = Instant::now();
    let tick = tokio::spawn(async move {
        rounds::tick(&worker).await.unwrap();
        start.elapsed()
    });
    let mut samples = vec![];
    while !tick.is_finished() {
        for client in 1..=4 {
            let api = router.clone();
            let id = client + samples.len() as i32 % n;
            tasks.spawn(async move { status(&api, id).await });
        }
        while let Some(res) = tasks.join_next().await {
            samples.push(res.unwrap());
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    let elapsed = tick.await.unwrap();
    samples.sort_unstable();
    let len = samples.len();
    assert!(len > 0);
    let (paired, unique, notified): (i64, i64, i64) = sqlx::query_as(
        "SELECT count(*), count(DISTINCT account),
         (SELECT count(*) FROM friendship.event WHERE kind='match')
         FROM friendship.match_member WHERE round_id=current_date-1",
    )
    .fetch_one(&db)
    .await
    .unwrap();
    assert!(paired > i64::from(n) && paired <= 3 * unique && paired % 2 == 0);
    let max_cards: i64 = sqlx::query_scalar("SELECT max(cards) FROM (SELECT count(*) cards FROM friendship.match_member WHERE round_id=current_date-1 GROUP BY account) counts")
        .fetch_one(&db).await.unwrap();
    assert_eq!(max_cards, 3);
    // 只有实际获得卡片的人收到揭晓通知。
    assert_eq!(notified, unique);
    let max_answers: i64 = sqlx::query_scalar(
        "SELECT max((result->>'commonCount')::bigint)
        FROM friendship.match WHERE round_id=current_date-1",
    )
    .fetch_one(&db)
    .await
    .unwrap();
    assert_eq!(max_answers, 25);
    let (standard,relaxed,invalid):(i64,i64,i64)=sqlx::query_as("WITH classified AS (
        SELECT mm.account,(m.result->>'relaxed')::boolean AS relaxed,
        least((m.result#>>'{scores,friendship}')::int,(m.result#>>'{scores,partner}')::int) AS score
        FROM friendship.match_member mm JOIN friendship.match m ON m.id=mm.match_id WHERE mm.round_id=current_date-1)
        SELECT count(DISTINCT account) FILTER(WHERE NOT relaxed),count(DISTINCT account) FILTER(WHERE relaxed),
        count(*) FILTER(WHERE score<50 OR (score<70) IS DISTINCT FROM relaxed) FROM classified")
        .fetch_one(&db).await.unwrap();
    assert_eq!(invalid, 0);
    let unmatched = i64::from(n) - unique;
    println!(
        "LOAD friendship n={n} candidate_pairs={} standard_people={standard} relaxed_people={relaxed} unmatched={unmatched} unmatched_pct={:.2} tick_ms={} peak_kib={} status_samples={len} idle_p95_us={idle_p95} p50_us={} p95_us={} max_us={}",
        paired / 2,
        unmatched as f64 * 100.0 / f64::from(n),
        elapsed.as_millis(),
        peak_kib(),
        samples[(len - 1) / 2],
        samples[(95 * len).div_ceil(100) - 1],
        samples[len - 1]
    );
}
