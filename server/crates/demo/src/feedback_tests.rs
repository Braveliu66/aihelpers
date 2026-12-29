use crate::library_tests::{account, database, request};
use serde_json::{Value, json};
use uuid::Uuid;

// 全局反馈数量和唯一超级管理员会影响并行的手机审核测试。
pub(crate) static FEEDBACK_LOCK: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());

fn input() -> Value {
    json!({"requestId":Uuid::new_v4(),"category":"bug","content":"  组队\n页面  ",
        "platform":"harmony","version":"0.0.10"})
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn feedback_is_private_limited_and_idempotent_per_account() {
    let _guard = FEEDBACK_LOCK.lock().await;
    let db = database().await;
    let (owner, token) = account(&db).await;
    let (second, other) = account(&db).await;
    let send = |body, status| request(&db, &token, "POST", "feedback", body, status);
    for (key, invalid) in [
        ("content", "  "),
        ("content", "a\0b"),
        ("content", &"字".repeat(1001)),
        ("category", "unknown"),
        ("version", "v3"),
        ("version", "0.28"),
        ("platform", "other"),
        ("requestId", "invalid"),
        ("account", "untrusted"),
    ] {
        let mut bad = input();
        bad[key] = json!(invalid);
        send(bad, 400).await;
    }
    let body = input();
    let (first, repeated) = tokio::join!(send(body.clone(), 200), send(body.clone(), 200));
    assert_eq!(first, repeated);
    let id = Uuid::parse_str(first["id"].as_str().unwrap()).unwrap();
    assert_eq!(first, json!({"id":id}));
    let stored: String =
        sqlx::query_scalar("SELECT content FROM management.feedback WHERE id=$1 AND account=$2")
            .bind(id)
            .bind(owner)
            .fetch_one(&db)
            .await
            .unwrap();
    assert_eq!(stored, "组队\n页面");
    let mut changed = body.clone();
    changed["content"] = json!("改动");
    send(changed, 409).await;
    let another = request(&db, &other, "POST", "feedback", body.clone(), 200).await;
    assert_ne!(another, first);
    let mut android = input();
    android["platform"] = json!("android");
    for invalid in [
        "0.0.10",
        "0",
        ".28",
        "0.",
        "0.28-dev",
        "0.２８",
        &format!("0.{}", "1".repeat(31)),
    ] {
        android["version"] = json!(invalid);
        send(android.clone(), 400).await;
    }
    android["version"] = json!("0.28");
    let receipt = send(android.clone(), 200).await;
    assert_eq!(send(android.clone(), 200).await, receipt);
    android["requestId"] = body["requestId"].clone();
    send(android, 409).await;
    for _ in 0..3 {
        let mut valid = input();
        valid["content"] = json!("🍃".repeat(1000));
        send(valid, 200).await;
    }
    send(input(), 429).await;
    assert_eq!(send(body.clone(), 200).await, first);
    sqlx::query("UPDATE management.feedback SET created=now()-interval '1 hour' WHERE id=$1")
        .bind(id)
        .execute(&db)
        .await
        .unwrap();
    send(input(), 200).await;
    sqlx::query("UPDATE app_session SET expires_at=now() WHERE account_id=$1")
        .bind(second)
        .execute(&db)
        .await
        .unwrap();
    request(&db, &other, "POST", "feedback", input(), 401).await;
    sqlx::query("UPDATE app_account SET disabled=true WHERE id=$1")
        .bind(owner)
        .execute(&db)
        .await
        .unwrap();
    send(body, 401).await;
    sqlx::query("DELETE FROM app_account WHERE id IN ($1,$2)")
        .bind(owner)
        .bind(second)
        .execute(&db)
        .await
        .unwrap();
}
