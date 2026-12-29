use serde_json::Value;
use sqlx::PgPool;

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn school_events_keep_sessions_apart_and_follow_source_access() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(
        sqlx::query_scalar::<_, String>("SELECT current_database()")
            .fetch_one(&db)
            .await
            .unwrap(),
        "aihelper_test"
    );
    super::init(&db).await.unwrap();
    let mut tx = db.begin().await.unwrap();
    sqlx::raw_sql(r#"
        UPDATE campus.feed_term SET starts=(now() AT TIME ZONE 'Asia/Shanghai')::date-2,
            ends=(now() AT TIME ZONE 'Asia/Shanghai')::date+2;
        UPDATE campus.feed_source SET enabled=true, allowed_until=now()-interval '1 hour'
            WHERE channel='lecture';
        INSERT INTO campus.feed_article(school,site,channel,external_id,term_start,published,title,link,facts,expires)
        SELECT school,site,channel,'cal-'||n,starts,today,'讲座'||n,'https://example.org/'||n,info::jsonb,now()+interval '2 days'
        FROM campus.feed_access CROSS JOIN (VALUES
          (1,'{"eventTime":["2026年12月29日（周二）09:30–11:00","2026-12-29 14:30"],"location":["一楼","二楼"]}'),
          (2,'{"deadline":["2026-12-29 14:30"]}'),
          (3,'{"eventTime":["2026-02-31 14:30","另行通知"]}'),
          (4,'{"eventTime":["2026年12月30日 下午3:00"],"location":["报告厅"]}')
        ) AS a(n,info) WHERE channel='lecture';
    "#).execute(&mut *tx).await.unwrap();
    let rows = sqlx::query_scalar::<_, Value>(
        "SELECT data FROM campus.school_event WHERE data->>'link' LIKE 'https://example.org/%' ORDER BY first_day",
    ).fetch_all(&mut *tx).await.unwrap();
    assert_eq!(rows.len(), 2);
    let sessions = rows[0]["sessions"].as_array().unwrap();
    assert_eq!(sessions.len(), 2);
    assert_eq!(sessions[0]["start"], "2026-12-29T09:30");
    assert_eq!(sessions[0]["end"], "2026-12-29T11:00");
    assert_eq!(sessions[1]["start"], "2026-12-29T14:30");
    assert_ne!(sessions[0]["id"], sessions[1]["id"]);
    assert_eq!(sessions[1]["place"], "地点待核实");
    assert_eq!(rows[1]["sessions"][0]["start"], "2026-12-30T15:00");
    assert_eq!(rows[1]["sessions"][0]["place"], "报告厅");
    assert_eq!(rows[0]["benefits"], serde_json::json!([]));
    assert!(sqlx::query_scalar::<_,bool>("SELECT bool_and(expires=campus.feed_expiry((now() AT TIME ZONE 'Asia/Shanghai')::date)) FROM campus.school_event WHERE data->>'link' LIKE 'https://example.org/%'")
        .fetch_one(&mut *tx).await.unwrap());
    sqlx::query("UPDATE campus.feed_article SET published=(now() AT TIME ZONE 'Asia/Shanghai')::date-interval '7 months 1 day' WHERE channel='lecture' AND external_id='cal-1'").execute(&mut *tx).await.unwrap();
    assert_eq!(sqlx::query_scalar::<_,i64>("SELECT count(*) FROM campus.school_event WHERE data->>'link' LIKE 'https://example.org/%'").fetch_one(&mut *tx).await.unwrap(),1);
    sqlx::query("UPDATE campus.feed_source SET enabled=false WHERE channel='lecture'")
        .execute(&mut *tx)
        .await
        .unwrap();
    let count = sqlx::query_scalar::<_, i64>(
        "SELECT count(*) FROM campus.school_event WHERE data->>'link' LIKE 'https://example.org/%'",
    )
    .fetch_one(&mut *tx)
    .await
    .unwrap();
    assert_eq!(count, 0);
    tx.rollback().await.unwrap();
}
