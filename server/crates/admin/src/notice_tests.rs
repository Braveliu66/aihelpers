use super::*;
#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn notices_audience_and_receipts() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    youpu_school::sync::init(&db).await.unwrap();
    let account:i64=sqlx::query_scalar("INSERT INTO app_account(username,password_hash) VALUES(uuidv7()::text,'test') RETURNING id").fetch_one(&db).await.unwrap();
    let mut v = json!({"title":"通知","body":"正文","audience":{"mode":"accounts","accounts":[account]},"request":"abc11111-1111-1111-1111-111111111111"});
    let preview = change(&db, "test", "notices/preview", &v)
        .await
        .ok()
        .unwrap();
    assert_eq!(preview["count"], 1);
    assert!(change(&db, "test", "notices/publish", &v).await.is_err());
    v["proof"] = preview["proof"].clone();
    let mut sent = change(&db, "test", "notices/publish", &v)
        .await
        .ok()
        .unwrap();
    assert!(change(&db, "test", "notices/publish", &v).await.is_err());
    let receipts = change(&db, "test", "notices/receipts", &sent)
        .await
        .ok()
        .unwrap();
    assert_eq!(receipts["items"][0]["account"], account.to_string());
    assert!(receipts["items"][0]["opened"].is_null());
    assert!(read(&db, "notices", Filter::default()).await.is_ok());
    assert!(read(&db, "tasks", Filter::default()).await.is_ok());
    sent["reason"] = json!("撤回");
    assert!(change(&db, "test", "notices/withdraw", &sent).await.is_ok());
    let visible: bool =
        sqlx::query_scalar("SELECT EXISTS(SELECT FROM management.notice_visible WHERE account=$1)")
            .bind(account)
            .fetch_one(&db)
            .await
            .unwrap();
    assert!(!visible);
    // 目标筛选须满足所有已选维度；学籍授权失效后即使原名单固定也不再可见。
    let student:i64=sqlx::query_scalar("WITH a AS (INSERT INTO app_account(username,school_subject)
      VALUES(uuidv7()::text,sha256(convert_to(uuidv7()::text,'UTF8'))) RETURNING id,school_subject)
      INSERT INTO academic.enrollment_verification(account,subject,enrolled,college,grade,checked_at,valid_until)
      SELECT id,school_subject,true,'测试学院','2025',now(),now()+interval '1 hour' FROM a RETURNING account")
      .fetch_one(&db).await.unwrap();
    v["audience"] = json!({"mode":"students","schools":["hitwh"],"colleges":["测试学院"],"grades":["2024","2025"],"majors":["不可推测的专业"]});
    assert!(change(&db, "test", "notices/preview", &v).await.is_err());
    v["audience"]["majors"] = json!([]);
    v["request"] = json!("abc11111-1111-1111-1111-111111111112");
    v["proof"] = change(&db, "test", "notices/preview", &v)
        .await
        .ok()
        .unwrap()["proof"]
        .clone();
    change(&db, "test", "notices/publish", &v)
        .await
        .ok()
        .unwrap();
    let visible = "SELECT EXISTS(SELECT FROM management.notice_visible WHERE account=$1)";
    assert!(
        sqlx::query_scalar::<_, bool>(visible)
            .bind(student)
            .fetch_one(&db)
            .await
            .unwrap()
    );
    sqlx::query("INSERT INTO management.notice_opt_out VALUES($1)")
        .bind(student)
        .execute(&db)
        .await
        .unwrap();
    assert!(
        !sqlx::query_scalar::<_, bool>(visible)
            .bind(student)
            .fetch_one(&db)
            .await
            .unwrap()
    );
}
