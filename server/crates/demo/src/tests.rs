use super::api;
use axum::{
    body::{Body, to_bytes},
    http::Request,
};
use serde_json::{Value, json};
use sqlx::PgPool;
use tower::ServiceExt;

async fn call(db: &PgPool, path: &str, body: Option<Value>, token: &str, expected: u16) -> Value {
    let req = Request::builder()
        .method(if body.is_none() { "GET" } else { "POST" })
        .uri(format!("/api/v1/{path}"))
        .header("content-type", "application/json")
        .header("authorization", format!("Bearer {token}"))
        .body(Body::from(body.map(|v| v.to_string()).unwrap_or_default()))
        .unwrap();
    let resp = api(db.clone()).oneshot(req).await.unwrap();
    assert_eq!(resp.status().as_u16(), expected, "{path}");
    let bytes = to_bytes(resp.into_body(), 4096).await.unwrap();
    assert!(!String::from_utf8_lossy(&bytes).contains("fixture-"));
    serde_json::from_slice(&bytes).unwrap_or(Value::Null)
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn login_is_scoped_revocable_and_expires() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    let name: String = sqlx::query_scalar("select current_database()")
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(name, "aihelper_test");
    super::init(&db).await.unwrap();
    let creds = Some(json!({"username":"one","password":"fixture-password-A"}));
    call(&db, "me", None, "", 401).await;
    call(
        &db,
        "auth/register",
        Some(json!({"username":"one","password":"x"})),
        "",
        400,
    )
    .await;
    let first = call(&db, "auth/register", creds.clone(), "", 200).await;
    let token = first["token"].as_str().unwrap();
    call(&db, "auth/register", creds.clone(), "", 409).await;
    call(
        &db,
        "auth/login",
        Some(json!({"username":"one","password":"fixture-password-B"})),
        "",
        401,
    )
    .await;
    let second = call(
        &db,
        "auth/register",
        Some(json!({"username":"two","password":"fixture-password-C"})),
        "",
        200,
    )
    .await;
    assert_eq!(
        call(&db, "me", None, second["token"].as_str().unwrap(), 200).await["username"],
        "two"
    );
    assert_eq!(call(&db, "me", None, token, 200).await["username"], "one");
    call(&db, "auth/logout", Some(json!({})), token, 200).await;
    call(&db, "me", None, token, 401).await;
    let new = call(&db, "auth/login", creds, "", 200).await;
    assert_ne!(first["token"], new["token"]);
    sqlx::query("UPDATE app_session SET expires_at=now()")
        .execute(&db)
        .await
        .unwrap();
    call(&db, "me", None, new["token"].as_str().unwrap(), 401).await;
}
