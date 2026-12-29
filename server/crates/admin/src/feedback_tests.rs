use super::*;

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn feedback_lists_only_the_selected_category_and_no_account_data() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    youpu_school::sync::init(&db).await.unwrap();
    let id: i64 =
        sqlx::query_scalar("INSERT INTO app_account(username) VALUES(uuidv7()::text) RETURNING id")
            .fetch_one(&db)
            .await
            .unwrap();
    sqlx::query(
        "INSERT INTO management.feedback(account, request_id, category, content, platform, version)
        SELECT $1, uuidv7(), CASE WHEN n=0 THEN 'other' ELSE 'suggestion' END,
          '<tag>'||n, CASE WHEN n=21 THEN 'android' ELSE 'harmony' END,
          CASE WHEN n=21 THEN '0.28' ELSE '0.0.10' END FROM generate_series(0,21) n",
    )
    .bind(id)
    .execute(&db)
    .await
    .unwrap();
    let list = |page| {
        read(
            &db,
            "feedback",
            Filter {
                kind: "suggestion".into(),
                page,
                ..Default::default()
            },
        )
    };
    let first = list(1).await.ok().unwrap();
    let second = list(2).await.ok().unwrap();
    assert_eq!(first["items"].as_array().unwrap().len(), 20);
    assert_eq!(second["items"].as_array().unwrap().len(), 1);
    let latest = &first["items"][0];
    assert!(latest["id"].is_string() && latest["created"].is_string());
    assert_eq!(second["items"][0]["content"], "<tag>1");
    assert_eq!(second["items"][0]["platform"], "harmony");
    assert_eq!(second["items"][0]["version"], "0.0.10");
    assert_eq!(
        latest,
        &json!({"id": latest["id"], "category":"suggestion","created":latest["created"],
        "content":"<tag>21","platform":"android","version":"0.28"})
    );
    sqlx::query("DELETE FROM app_account WHERE id=$1")
        .bind(id)
        .execute(&db)
        .await
        .unwrap();
}
