use super::*;

#[tokio::test]
async fn configuration_never_uses_a_shared_or_implicit_database() {
    let main = PgPool::connect_lazy("postgres://localhost/main").unwrap();
    let key = "21".repeat(32);
    for cfg in [
        r#"{"a":"postgres://localhost/main"}"#,
        r#"{"a":"postgres://localhost/other?dbname=main"}"#,
        r#"{"a":"postgres://localhost/shared","b":"postgres://127.0.0.1/shared"}"#,
        r#"{"a":"postgres://localhost"}"#,
        r#"{"":"postgres://localhost/other"}"#,
    ] {
        assert!(Relays::configure(&main, cfg, &key).is_err());
    }
    let valid = r#"{"a":"postgres://localhost/relay_a","b":"postgres://localhost/relay_b"}"#;
    assert!(Relays::configure(&main, valid, "").is_err());
    assert!(Relays::configure(&main, valid, "invalid").is_err());
    let relays = Relays::configure(&main, valid, &key).unwrap();
    assert!(relays.enabled("a"));
    assert!(!relays.enabled("missing"));
    assert!(relays.get("missing", 1, &[]).await.is_err());
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn school_partition_delivery_retry_ack_revoke_and_expiry() {
    let main = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    let relays = Relays::for_test(&main).await;
    let id = Uuid::new_v4();
    let thread = Uuid::new_v4();
    let body = "离线中转测试";
    for _ in 0..2 {
        relays.put("hitwh", id, thread, 1, 2, body).await.unwrap();
    }
    assert!(relays.put("hitwh", id, thread, 1, 2, "替换").await.is_err());
    assert!(relays.put("hitwh", id, thread, 1, 3, body).await.is_err());
    assert!(relays.get("sdu", 2, &[id]).await.unwrap().is_empty());
    assert!(relays.get("hitwh", 1, &[id]).await.unwrap().is_empty());
    assert_eq!(
        relays.get("hitwh", 2, &[id]).await.unwrap(),
        vec![(id, body.to_owned())]
    );
    let db = &relays.school("hitwh").await.unwrap().pool;
    let (encrypted, hours): (Vec<u8>, i32) = sqlx::query_as(
        "SELECT payload,extract(epoch FROM expires_at-created_at)::int / 3600 FROM market_transfer",
    )
    .fetch_one(db)
    .await
    .unwrap();
    assert_eq!(hours, 72);
    assert!(!encrypted.windows(body.len()).any(|s| s == body.as_bytes()));
    sqlx::query("UPDATE market_transfer SET recipient=3")
        .execute(db)
        .await
        .unwrap();
    assert!(relays.get("hitwh", 3, &[id]).await.is_err());
    relays.remove("hitwh", &[id]).await.unwrap();
    relays.remove("hitwh", &[id]).await.unwrap();
    let count: i64 = sqlx::query_scalar("SELECT count(*) FROM market_transfer")
        .fetch_one(db)
        .await
        .unwrap();
    assert_eq!(count, 0);
    let another = Uuid::new_v4();
    relays
        .put("sdu", another, thread, 1, 2, body)
        .await
        .unwrap();
    relays
        .put("hitwh", another, thread, 1, 2, body)
        .await
        .unwrap();
    sqlx::query("UPDATE market_transfer SET expires_at=now()")
        .execute(db)
        .await
        .unwrap();
    assert!(relays.get("hitwh", 2, &[another]).await.unwrap().is_empty());
    relays.cleanup().await.unwrap();
    let count: i64 = sqlx::query_scalar("SELECT count(*) FROM market_transfer")
        .fetch_one(db)
        .await
        .unwrap();
    assert_eq!(count, 0);
    assert_eq!(relays.get("sdu", 2, &[another]).await.unwrap().len(), 1);
    relays.remove("sdu", &[another]).await.unwrap();
    assert!(relays.get("sdu", 2, &[another]).await.unwrap().is_empty());
}
