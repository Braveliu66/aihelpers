use super::*;

async fn change(
    db: &PgPool,
    token: &str,
    method: &str,
    path: &str,
    body: Value,
    status: u16,
) -> Value {
    let req = Request::builder()
        .method(method)
        .uri(format!("/api/v1/ai-daily/{path}"))
        .header("content-type", "application/json")
        .header("authorization", format!("Bearer {token}"))
        .body(Body::from(if body.is_null() {
            String::new()
        } else {
            body.to_string()
        }))
        .unwrap();
    let resp = api(db.clone()).oneshot(req).await.unwrap();
    assert_eq!(resp.status().as_u16(), status, "{method} {path}");
    let bytes = to_bytes(resp.into_body(), 8192).await.unwrap();
    serde_json::from_slice(&bytes).unwrap_or(Value::Null)
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn subscription_finished_and_favorites_follow_account() {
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
    super::super::init(&db).await.unwrap();
    call(&db, "ai-daily/latest", None, "", 401).await;
    let creds = Some(json!({"username":"daily1","password":"fixture-daily-pass"}));
    let one = call(&db, "auth/register", creds.clone(), "", 200).await;
    let phone = call(&db, "auth/login", creds, "", 200).await;
    let other = call(
        &db,
        "auth/register",
        Some(json!({"username":"daily2","password":"fixture-daily-pass"})),
        "",
        200,
    )
    .await;
    let a = one["token"].as_str().unwrap();
    let b = phone["token"].as_str().unwrap();
    let c = other["token"].as_str().unwrap();
    let state = "ai-daily/subscription";
    let favs = "ai-daily/favorites";
    assert_eq!(call(&db, state, None, a, 200).await["subscribed"], false);
    change(
        &db,
        a,
        "PUT",
        "subscription",
        json!({"subscribed":true}),
        200,
    )
    .await;
    assert_eq!(call(&db, state, None, b, 200).await["subscribed"], true);
    assert_eq!(call(&db, state, None, c, 200).await["subscribed"], false);
    change(
        &db,
        c,
        "PUT",
        "subscription",
        json!({"subscribed":true,"account_id":1}),
        400,
    )
    .await;

    let today: String =
        sqlx::query_scalar("SELECT (now() AT TIME ZONE 'Asia/Shanghai')::date::text")
            .fetch_one(&db)
            .await
            .unwrap();
    let report = json!({"date":today,"title":"demo","summary":"","url":"https://aihot.news/daily","items":[
        {"id":"A123","title":"Paper","section":"研究","summary":"","source":"Example","url":"https://aihot.news/a","original":"https://example.org/"}
    ]});
    sqlx::query("UPDATE ai_daily_source SET enabled=true,issue_date=$1::text::date,report=$2::text::jsonb,checked_at=now(),next_check=now()+interval '10 minutes',last_error=NULL")
        .bind(&today).bind(report.to_string()).execute(&db).await.unwrap();
    sqlx::query("UPDATE ai_daily_source SET issue_date=issue_date-1, report=jsonb_set(report,'{date}',to_jsonb(issue_date-1))")
        .execute(&db).await.unwrap();
    let pending = call(&db, state, None, b, 200).await;
    assert_eq!(pending["ready"], false);
    assert!(
        pending["date"].is_null(),
        "No stale card before publication"
    );
    sqlx::query("UPDATE ai_daily_source SET issue_date=issue_date+1, report=jsonb_set(report,'{date}',to_jsonb(issue_date+1))")
        .execute(&db).await.unwrap();
    assert_eq!(call(&db, state, None, b, 200).await["ready"], true);
    assert!(call(&db, state, None, b, 200).await["readDate"].is_null());
    change(&db, a, "PUT", "favorites/unknown", Value::Null, 404).await;
    for _ in 0..2 {
        change(&db, a, "PUT", "favorites/A123", Value::Null, 200).await;
        change(&db, b, "PUT", "read", json!({"date":today}), 200).await;
    }
    change(&db, a, "PUT", "read", json!({"date":"2099-01-01"}), 400).await;
    change(&db, a, "PUT", "read", json!({"date":"2020-01-01"}), 200).await;
    assert_eq!(call(&db, state, None, a, 200).await["readDate"], today);
    change(
        &db,
        b,
        "PUT",
        "subscription",
        json!({"subscribed":false}),
        200,
    )
    .await;
    change(&db, c, "DELETE", "favorites/A123", Value::Null, 200).await;
    assert_eq!(call(&db, favs, None, c, 200).await["items"], json!([]));
    let saved = call(&db, favs, None, b, 200).await;
    assert_eq!(saved["items"].as_array().unwrap().len(), 1);
    assert_eq!(saved["items"][0]["title"], "Paper");
    change(&db, b, "DELETE", "favorites/A123", Value::Null, 200).await;
    assert_eq!(call(&db, favs, None, a, 200).await["items"], json!([]));
    // A due issue must never start a source fetch in the request handler.
    sqlx::query("UPDATE ai_daily_source SET next_check=now()-interval '1 minute'")
        .execute(&db).await.unwrap();
    assert_eq!(call(&db, state, None, a, 200).await["ready"], false);
    assert_eq!(call(&db, "ai-daily/latest", None, a, 200).await["state"], "pending");
    assert!(sqlx::query_scalar::<_,bool>("SELECT next_check<now() FROM ai_daily_source")
        .fetch_one(&db).await.unwrap());
    sqlx::query("UPDATE ai_daily_source SET enabled=false")
        .execute(&db)
        .await
        .unwrap();
}
