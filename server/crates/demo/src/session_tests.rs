use super::*;
use axum::{
    body::{Body, to_bytes},
    http::Request,
};
use tower::ServiceExt;

async fn request(
    db: &PgPool,
    endpoint: &str,
    bearer: &str,
    body: Option<Value>,
    code: u16,
) -> Value {
    let req = Request::builder()
        .method(if body.is_some() { "POST" } else { "GET" })
        .uri(format!("/api/v1/{endpoint}"))
        .header("content-type", "application/json")
        .header("authorization", format!("Bearer {bearer}"))
        .body(Body::from(body.map(|b| b.to_string()).unwrap_or_default()))
        .unwrap();
    let res = crate::api(db.clone()).oneshot(req).await.unwrap();
    assert_eq!(res.status().as_u16(), code, "{endpoint}");
    serde_json::from_slice(&to_bytes(res.into_body(), 4096).await.unwrap()).unwrap_or(Value::Null)
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn device_renewal_rotates_without_extending_deadline() {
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
    crate::init(&db).await.unwrap();
    let name = format!("device{}", &token()[..12]);
    let password = token();
    let credentials = Some(json!({"username":name,"password":password}));
    let first = request(&db, "auth/register", "", credentials.clone(), 200).await;
    assert_eq!(first["schoolLogin"], false);
    let access = first["token"].as_str().unwrap();
    let refresh = first["refreshToken"].as_str().unwrap();
    let deadline = first["expiresAt"].as_i64().unwrap();
    let valid: bool = sqlx::query_scalar("SELECT refresh_digest=$1 AND expires_at BETWEEN (((now() AT TIME ZONE 'Asia/Shanghai')+interval '3 months'-interval '1 min') AT TIME ZONE 'Asia/Shanghai') AND (((now() AT TIME ZONE 'Asia/Shanghai')+interval '3 months') AT TIME ZONE 'Asia/Shanghai')
        AND device_until BETWEEN (((now() AT TIME ZONE 'Asia/Shanghai')+interval '12 months'-interval '1 min') AT TIME ZONE 'Asia/Shanghai') AND (((now() AT TIME ZONE 'Asia/Shanghai')+interval '12 months') AT TIME ZONE 'Asia/Shanghai')
        FROM app_session WHERE digest=$2")
        .bind(digest(refresh)).bind(digest(access)).fetch_one(&db).await.unwrap();
    assert!(valid);
    request(&db, "me", refresh, None, 401).await;
    sqlx::query("UPDATE app_session SET expires_at=now() WHERE digest=$1")
        .bind(digest(access))
        .execute(&db)
        .await
        .unwrap();
    request(&db, "me", access, None, 401).await;
    let body = Some(json!({"refreshToken":refresh}));
    let next = request(&db, "auth/refresh", "", body.clone(), 200).await;
    request(&db, "auth/refresh", "", body, 401).await;
    assert_eq!(next["expiresAt"], deadline);
    let renewed:bool=sqlx::query_scalar("SELECT expires_at <= device_until AND expires_at BETWEEN
        (((now() AT TIME ZONE 'Asia/Shanghai')+interval '3 months'-interval '1 min') AT TIME ZONE 'Asia/Shanghai')
        AND (((now() AT TIME ZONE 'Asia/Shanghai')+interval '3 months') AT TIME ZONE 'Asia/Shanghai') FROM app_session WHERE digest=$1")
        .bind(digest(next["token"].as_str().unwrap())).fetch_one(&db).await.unwrap();
    assert!(renewed);
    assert_ne!(first["refreshToken"], next["refreshToken"]);
    let token2 = next["token"].as_str().unwrap();
    assert_eq!(
        request(&db, "me", token2, None, 200).await["username"],
        name
    );
    sqlx::query("UPDATE app_session SET device_until=now()+interval '1 minute',expires_at=now() WHERE digest=$1")
        .bind(digest(token2)).execute(&db).await.unwrap();
    let final_session = request(
        &db,
        "auth/refresh",
        "",
        Some(json!({"refreshToken":next["refreshToken"]})),
        200,
    )
    .await;
    let final_token = final_session["token"].as_str().unwrap();
    let capped: bool =
        sqlx::query_scalar("SELECT expires_at=device_until FROM app_session WHERE digest=$1")
            .bind(digest(final_token))
            .fetch_one(&db)
            .await
            .unwrap();
    assert!(capped);
    request(&db, "auth/logout", final_token, Some(json!({})), 200).await;
    request(
        &db,
        "auth/refresh",
        "",
        Some(json!({"refreshToken":final_session["refreshToken"]})),
        401,
    )
    .await;
    let active = request(&db, "auth/login", "", credentials.clone(), 200).await;
    let last = request(&db, "auth/login", "", credentials, 200).await;
    sqlx::query("UPDATE app_session SET device_until=now(), expires_at=now() WHERE digest=$1")
        .bind(digest(last["token"].as_str().unwrap()))
        .execute(&db)
        .await
        .unwrap();
    request(
        &db,
        "auth/refresh",
        "",
        Some(json!({"refreshToken":last["refreshToken"]})),
        401,
    )
    .await;
    // 沿用已注册的账号，避免并发测试额外占用密码哈希限流名额。
    sqlx::query("UPDATE app_account SET disabled=true WHERE username=$1")
        .bind(&name)
        .execute(&db)
        .await
        .unwrap();
    request(
        &db,
        "auth/login",
        "",
        Some(json!({"username":name,"password":password})),
        401,
    )
    .await;
    request(
        &db,
        "auth/refresh",
        "",
        Some(json!({"refreshToken":active["refreshToken"]})),
        401,
    )
    .await;
    request(&db, "me", active["token"].as_str().unwrap(), None, 401).await;
}
