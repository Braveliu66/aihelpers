use sqlx::postgres::PgPoolOptions;
use youpu_school::{assign_slot, claim_refresh, read_notices, refresh_once};

const PAGE: &str = r#"<div class="list_list_wrap"><li><a href="/2026/0101/c1024a123/page.htm">示例</a>
<span class="news-time2">2026-01-01</span></li></div>"#;

#[tokio::test(flavor = "current_thread")]
#[ignore = "requires a fresh isolated aihelper_test database"]
async fn shared_snapshot_and_staggered_accounts() {
    let pool = PgPoolOptions::new()
        .max_connections(5)
        .connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    let name: String = sqlx::query_scalar("select current_database()")
        .fetch_one(&pool)
        .await
        .unwrap();
    assert_eq!(name, "aihelper_test");
    sqlx::raw_sql(include_str!("../../../migrations/001_sources.sql"))
        .execute(&pool)
        .await
        .unwrap();
    let a = assign_slot(&pool, 301).await.unwrap();
    let b = assign_slot(&pool, 302).await.unwrap();
    assert_ne!(a, b);
    assert_eq!(assign_slot(&pool, 301).await.unwrap(), a);
    assert!(claim_refresh(&pool).await.unwrap().is_none());
    sqlx::query("UPDATE refresh_slot SET authorized_until=now()+interval '1 day', due=now()-interval '1 second' WHERE identity_id=301")
        .execute(&pool).await.unwrap();
    let (left, right) = tokio::join!(claim_refresh(&pool), claim_refresh(&pool));
    assert_eq!(
        left.unwrap()
            .into_iter()
            .chain(right.unwrap())
            .collect::<Vec<_>>(),
        [301]
    );
    assert!(claim_refresh(&pool).await.unwrap().is_none());
    assert!(!youpu_school::schedule_refresh(&pool, 302).await.unwrap());
    assert!(youpu_school::schedule_refresh(&pool, 301).await.unwrap());
    assert!(!youpu_school::schedule_refresh(&pool, 301).await.unwrap());
    let time: i32 = sqlx::query_scalar("SELECT extract(epoch FROM (due AT TIME ZONE 'Asia/Shanghai')::time)::int FROM refresh_slot WHERE identity_id=301")
        .fetch_one(&pool).await.unwrap();
    assert_eq!(time, a);
    assert!(read_notices(&pool).await.unwrap().is_empty());
    assert!(
        !refresh_once(&pool, || async { panic!("disabled") })
            .await
            .unwrap()
    );
    sqlx::query("update public_source set enabled = true")
        .execute(&pool)
        .await
        .unwrap();
    let (one, two) = tokio::join!(
        refresh_once(&pool, || async { Ok(PAGE.to_owned()) }),
        refresh_once(&pool, || async { Ok(PAGE.to_owned()) })
    );
    assert_ne!(one.unwrap(), two.unwrap());
    assert_eq!(read_notices(&pool).await.unwrap().len(), 1);
    assert!(
        !refresh_once(&pool, || async { panic!("duplicate") })
            .await
            .unwrap()
    );
    sqlx::query("update public_source set next_check = now()")
        .execute(&pool)
        .await
        .unwrap();
    assert!(
        refresh_once(&pool, || async { Ok("<form/>".into()) })
            .await
            .is_err()
    );
    assert_eq!(read_notices(&pool).await.unwrap().len(), 1);
    sqlx::query("update public_source set enabled = false")
        .execute(&pool)
        .await
        .unwrap();
    assert!(read_notices(&pool).await.unwrap().is_empty());
}
