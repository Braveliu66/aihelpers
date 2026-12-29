use super::*;
use serde_json::json;
use crate::auth::{digest, token};
use axum::{
    body::{Body, to_bytes},
    http::Request,
};
use tower::ServiceExt;

async fn call(app: &Router, key: &str, path: &str, body: Option<Value>, expected: u16) -> Value {
    let request = Request::builder()
        .uri(format!("/api/v1/{path}"))
        .method(if body.is_some() { "PUT" } else { "GET" })
        .header("authorization", format!("Bearer {key}"))
        .header("content-type", "application/json")
        .body(Body::from(body.unwrap_or_default().to_string()))
        .unwrap();
    let response = app.clone().oneshot(request).await.unwrap();
    assert_eq!(response.status().as_u16(), expected);
    let data = to_bytes(response.into_body(), 100_000).await.unwrap();
    serde_json::from_slice(&data).unwrap_or_default()
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn profile_approval_guards_revisions_and_keeps_public_data_until_approved() {
    use base64::{Engine, engine::general_purpose::STANDARD};
    let db = sqlx::PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let app = crate::api(db.clone());
    let key = token();
    let who: i64 = sqlx::query_scalar(
        "INSERT INTO app_account(username) VALUES('private-test-name') RETURNING id",
    )
    .fetch_one(&db)
    .await
    .unwrap();
    sqlx::query("INSERT INTO app_session(digest,account_id) VALUES($1,$2)")
        .bind(digest(&key))
        .bind(who)
        .execute(&db)
        .await
        .unwrap();
    let path = "me/appearance";
    call(&app, "unknown", path, None, 401).await;
    assert_eq!(
        call(&app, &key, path, None, 200).await["nickname"],
        "校园同学"
    );
    for bad in [
        json!({"nickname":"private-test-name"}),
        json!({"nickname":"bad\nname"}),
        json!({"nickname":"小禾","avatar":"bad"}),
    ] {
        call(&app, &key, path, Some(bad), 400).await;
    }
    let mut jpeg = vec![];
    image::codecs::jpeg::JpegEncoder::new(&mut jpeg)
        .encode_image(&image::RgbImage::new(128, 128))
        .unwrap();
    let draft = json!({"nickname":"小禾","avatar":format!("data:image/jpeg;base64,{}",STANDARD.encode(jpeg))});
    let pending = call(&app, &key, path, Some(draft.clone()), 200).await;
    assert_eq!(pending["nickname"], "校园同学");
    assert_eq!(pending["draft"]["state"], "pending");
    call(&app, &key, path, Some(draft), 409).await;
    let first = pending["draft"]["version"].as_str().unwrap();
    let photo = format!("avatars/{first}");
    call(&app, &key, &photo, None, 404).await;
    let review = |id: Uuid, approve: bool, offset: i64| {
        sqlx::query_scalar::<_,bool>(
        "SELECT campus.review_profile(id,version+$3,$2,'请修改') FROM campus.profile_revision WHERE id=$1")
        .bind(id).bind(approve).bind(offset).fetch_one(&db)
    };
    let id = Uuid::parse_str(first).unwrap();
    assert!(!review(id, true, 1).await.unwrap());
    assert!(review(id, true, 0).await.unwrap());
    assert!(!review(id, true, 0).await.unwrap());
    assert!(
        !call(&app, &key, &photo, None, 200).await["jpeg"]
            .as_str()
            .unwrap()
            .is_empty()
    );
    let edited = call(
        &app,
        &key,
        path,
        Some(json!({"nickname":"新名","version":first})),
        200,
    )
    .await;
    assert_eq!(edited["nickname"], "小禾");
    assert_eq!(edited["draft"]["avatar"], edited["avatar"]);
    let second = Uuid::parse_str(edited["draft"]["version"].as_str().unwrap()).unwrap();
    assert!(review(second, false, 0).await.unwrap());
    let rejected = call(&app, &key, path, None, 200).await;
    assert_eq!(rejected["nickname"], "小禾");
    assert_eq!(rejected["draft"]["reason"], "请修改");
    assert_eq!(rejected["draft"]["state"], "rejected");
    let replacement = call(
        &app,
        &key,
        path,
        Some(json!({"nickname":"已改","avatar":"","version":second})),
        200,
    )
    .await;
    let id = Uuid::parse_str(replacement["draft"]["version"].as_str().unwrap()).unwrap();
    assert!(review(id, true, 0).await.unwrap());
    call(&app, &key, &photo, None, 404).await;
    assert_eq!(call(&app, &key, path, None, 200).await["nickname"], "已改");
}
