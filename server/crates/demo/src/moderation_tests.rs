use super::*;
use axum::body::{Body, to_bytes};
use axum::http::Request;
use tower::ServiceExt;

async fn call(app: &Router, path: &str, token: &str, data: Option<Value>, expected: Code) -> Value {
    let request = Request::builder()
        .method(if data.is_some() { "POST" } else { "GET" })
        .uri(format!("/api/v1/moderation/{path}"))
        .header("authorization", format!("Bearer {token}"))
        .header("content-type", "application/json")
        .body(Body::from(data.map(|v| v.to_string()).unwrap_or_default()))
        .unwrap();
    let r = app.clone().oneshot(request).await.unwrap();
    assert_eq!(r.status(), expected);
    assert_eq!(r.headers()["cache-control"], "no-store");
    let bytes = to_bytes(r.into_body(), 1_000_000).await.unwrap();
    serde_json::from_slice(&bytes).unwrap_or_default()
}

#[tokio::test]
async fn student_credentials_do_not_grant_review_access() {
    let db = PgPool::connect_lazy("postgres://127.0.0.1/aihelper_test").unwrap();
    let app = crate::https_api(
        crate::auth::Accounts::new(db.clone(), true),
        crate::market::Market::offline(db.clone()),
        false,
    );
    let disabled = app
        .clone()
        .oneshot(
            Request::get("/api/v1/moderation/queue")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(disabled.status(), Code::NOT_FOUND);
    let app = app.merge(routes(db));
    for path in ["queue", "stream", "results"] {
        call(&app, path, "student-session", None, Code::UNAUTHORIZED).await;
    }
    let r = app
        .oneshot(
            Request::get("/api/v1/admin/accounts")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(r.status(), Code::NOT_FOUND);
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn moderation_pair_once_details_version_audit_and_revoke() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let app = routes(db.clone());
    let code = Uuid::new_v4().simple().to_string();
    let device: Uuid = sqlx::query_scalar(
        "INSERT INTO management.review_device(actor,label,pair_digest)
        VALUES('test','合成设备',sha256(convert_to($1,'UTF8'))) RETURNING id",
    )
    .bind(&code)
    .fetch_one(&db)
    .await
    .unwrap();
    let pair = || Some(json!({"code":code}));
    let response = call(&app, "pair", "", pair(), Code::OK).await;
    let token = response["token"].as_str().unwrap();
    call(&app, "pair", "", pair(), Code::UNAUTHORIZED).await;
    call(&app, "queue", &"0".repeat(64), None, Code::UNAUTHORIZED).await;
    let account: i64 = sqlx::query_scalar(
        "INSERT INTO app_account(username,school_subject)
        VALUES(uuidv7()::text,sha256(convert_to(uuidv7()::text,'UTF8'))) RETURNING id",
    )
    .fetch_one(&db)
    .await
    .unwrap();
    let (id, version): (Uuid, String) = sqlx::query_as(
        "INSERT INTO campus.profile_revision(account,nickname,avatar)
        VALUES($1,'测试昵称','data:image/jpeg;base64,AQID') RETURNING id,version::text",
    )
    .bind(account)
    .fetch_one(&db)
    .await
    .unwrap();
    let key = json!({"id":id,"version":version,"kind":"profile"});
    let queue = call(&app, "queue", token, None, Code::OK).await;
    assert!(!queue.to_string().contains("AQID"));
    assert!(queue["counts"]["profile"].as_u64().unwrap() >= 1);
    assert!(
        queue["items"]
            .as_array()
            .unwrap()
            .iter()
            .any(|item| item["id"] == key["id"])
    );
    sqlx::query("UPDATE app_account SET disabled=true WHERE id=$1").bind(account)
        .execute(&db).await.unwrap();
    let pending = call(&app, "queue", token, None, Code::OK).await;
    assert!(pending["items"].as_array().unwrap().iter().all(|item| item["id"]!=key["id"]));
    call(&app, "detail", token, Some(key.clone()), Code::CONFLICT).await;
    sqlx::query("UPDATE app_account SET disabled=false WHERE id=$1").bind(account)
        .execute(&db).await.unwrap();
    let detail = call(&app, "detail", token, Some(key.clone()), Code::OK).await;
    assert!(detail.to_string().contains("AQID"));
    let mut decision = key.clone();
    decision["action"] = json!("return");
    decision["reason"] = json!("");
    call(
        &app,
        "decision",
        token,
        Some(decision.clone()),
        Code::BAD_REQUEST,
    )
    .await;
    decision["reason"] = json!("请更换头像");
    decision["version"] = json!("0");
    call(
        &app,
        "decision",
        token,
        Some(decision.clone()),
        Code::CONFLICT,
    )
    .await;
    decision["version"] = json!(version);
    call(&app, "decision", token, Some(decision.clone()), Code::OK).await;
    call(&app, "decision", token, Some(decision), Code::CONFLICT).await;
    call(&app, "detail", token, Some(key), Code::CONFLICT).await;
    let results = call(&app, "results", token, None, Code::OK).await;
    assert_eq!(results["items"].as_array().unwrap().len(), 1);
    assert_eq!(results["items"][0]["action"], "return");
    let count: i64 = sqlx::query_scalar(
        "SELECT count(*) FROM management.audit WHERE success
        AND action='moderation/return' AND strpos(target,$1)>0",
    )
    .bind(device.to_string())
    .fetch_one(&db)
    .await
    .unwrap();
    assert_eq!(count, 1);
    sqlx::query("UPDATE management.review_device SET revoked=now() WHERE id=$1")
        .bind(device)
        .execute(&db)
        .await
        .unwrap();
    call(&app, "queue", token, None, Code::UNAUTHORIZED).await;
    call(&app, "stream", token, None, Code::UNAUTHORIZED).await;
    call(&app, "results", token, None, Code::UNAUTHORIZED).await;
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn moderation_all_types_same_size_replacement_and_concurrent_approval() {
    use futures_util::StreamExt;

    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let app = routes(db.clone());
    let code = Uuid::new_v4().simple().to_string();
    sqlx::query(
        "INSERT INTO management.review_device(actor,label,pair_digest)
        VALUES('test','过期设备',sha256(convert_to($1,'UTF8')))",
    )
    .bind(&code)
    .execute(&db)
    .await
    .unwrap();
    sqlx::query(
        "UPDATE management.review_device SET created=now()-interval '6 minutes'
        WHERE pair_digest=sha256(convert_to($1,'UTF8'))",
    )
    .bind(&code)
    .execute(&db)
    .await
    .unwrap();
    call(
        &app,
        "pair",
        "",
        Some(json!({"code":code})),
        Code::UNAUTHORIZED,
    )
    .await;
    let token = hex::encode(Uuid::new_v4().as_bytes()).repeat(2);
    sqlx::query(
        "INSERT INTO management.review_device(actor,label,token_digest,paired)
        VALUES('test','合成设备',sha256(convert_to($1,'UTF8')),now())",
    )
    .bind(&token)
    .execute(&db)
    .await
    .unwrap();
    let account: i64 = sqlx::query_scalar(
        "INSERT INTO app_account(username,school_subject)
        VALUES(uuidv7()::text,sha256(convert_to(uuidv7()::text,'UTF8'))) RETURNING id",
    )
    .fetch_one(&db)
    .await
    .unwrap();
    let event: Uuid =
        sqlx::query_scalar("INSERT INTO campus.event(author) VALUES($1) RETURNING id")
            .bind(account)
            .fetch_one(&db)
            .await
            .unwrap();
    let insert_event = "INSERT INTO campus.event_revision(event,version,state,data)
        VALUES($1,$2,'pending',$3)";
    let data = json!({"title":"测试活动","sessions":[{"start":"2098-01-01 08:00"}]});
    sqlx::query(insert_event)
        .bind(event)
        .bind(1_i32)
        .bind(&data)
        .execute(&db)
        .await
        .unwrap();
    let stream = || {
        app.clone().oneshot(
            Request::get("/api/v1/moderation/stream")
                .header("authorization", format!("Bearer {token}"))
                .body(Body::empty())
                .unwrap(),
        )
    };
    let mut updates = stream().await.unwrap().into_body().into_data_stream();
    let first = updates.next().await.unwrap().unwrap();
    let first = std::str::from_utf8(&first).unwrap();
    assert!(first.contains("\"reset\":true") && first.contains(&event.to_string()));
    assert!(!first.contains("测试活动"));
    let mut tx = db.begin().await.unwrap();
    sqlx::query("UPDATE campus.event_revision SET state='old' WHERE event=$1")
        .bind(event)
        .execute(&mut *tx)
        .await
        .unwrap();
    sqlx::query(insert_event)
        .bind(event)
        .bind(2_i32)
        .bind(&data)
        .execute(&mut *tx)
        .await
        .unwrap();
    tx.commit().await.unwrap();
    let delta = tokio::time::timeout(Duration::from_secs(5), async {
        loop {
            let bytes = updates.next().await.unwrap().unwrap();
            let data = std::str::from_utf8(&bytes).unwrap();
            if data.contains(&event.to_string()) {
                break serde_json::from_str::<Value>(data.trim().strip_prefix("data:").unwrap())
                    .unwrap();
            }
        }
    })
    .await
    .unwrap();
    assert_eq!(delta["reset"], false);
    for (section, version) in [("removed", "1"), ("items", "2")] {
        assert!(
            delta[section]
                .as_array()
                .unwrap()
                .iter()
                .any(|row| row["id"] == event.to_string() && row["version"] == version)
        );
    }
    drop(updates);
    let stale = json!({"kind":"event","id":event,"version":"1","action":"approve","reason":""});
    call(&app, "decision", &token, Some(stale), Code::CONFLICT).await;
    let valid = json!({"kind":"event","id":event,"version":"2","action":"approve","reason":""});
    let approve = || {
        app.clone().oneshot(
            Request::post("/api/v1/moderation/decision")
                .header("authorization", format!("Bearer {token}"))
                .header("content-type", "application/json")
                .body(Body::from(valid.to_string()))
                .unwrap(),
        )
    };
    let (a, b) = tokio::join!(approve(), approve());
    let mut statuses = [a.unwrap().status(), b.unwrap().status()];
    statuses.sort();
    assert_eq!(statuses, [Code::OK, Code::CONFLICT]);
    let mut keys = vec![];
    for kind in ["story", "help"] {
        let (post,version):(Uuid,Uuid)=sqlx::query_as("WITH m AS (INSERT INTO experience.member(account)
            VALUES($1) ON CONFLICT DO NOTHING), p AS (INSERT INTO experience.post(author,school,kind,campus_wide)
            VALUES($1,'hitwh',$2,true) RETURNING id)
            INSERT INTO experience.post_version(post,title,body) SELECT id,'测试','合成内容' FROM p RETURNING post,id")
            .bind(account).bind(kind).fetch_one(&db).await.unwrap();
        keys.push(json!({"kind":kind,"id":post,"version":version}));
    }
    let (room, version): (Uuid, Uuid) = sqlx::query_as(
        "WITH p AS (INSERT INTO teams.person(account,subject)
        VALUES($1,sha256('moderation team')) RETURNING id)
        INSERT INTO teams.room(leader,colleges,draft,version,finish,created)
        SELECT id,'{}'::text[],$2,uuidv7(),4070910000,100 FROM p RETURNING id,version",
    )
    .bind(account)
    .bind(json!({"title":"组队","deadline":4070900000_i64,"end":4070910000_i64,"capacity":2}))
    .fetch_one(&db)
    .await
    .unwrap();
    keys.push(json!({"kind":"team","id":room,"version":version}));
    let review:Uuid=sqlx::query_scalar("WITH p AS (INSERT INTO friendship.profile(account,draft)
        VALUES($1,$2) RETURNING account)
        INSERT INTO friendship.review(account,kind,content) SELECT account,'card',$2 FROM p RETURNING id")
        .bind(account).bind(json!({"intro":"仅审核此句"})).fetch_one(&db).await.unwrap();
    keys.push(json!({"kind":"friendship","id":review,"version":review}));
    let mut restored = stream().await.unwrap().into_body().into_data_stream();
    let bytes = restored.next().await.unwrap().unwrap();
    let packet = std::str::from_utf8(&bytes).unwrap();
    assert!(!packet.contains(&event.to_string()) && packet.contains(&room.to_string()));
    let restored: Value =
        serde_json::from_str(packet.trim().strip_prefix("data:").unwrap()).unwrap();
    assert!(
        restored["items"]
            .as_array()
            .unwrap()
            .iter()
            .any(|item| item["id"] == room.to_string() && item["created"].as_i64().unwrap() > 100)
    );
    for mut key in keys {
        let detail = call(&app, "detail", &token, Some(key.clone()), Code::OK).await;
        assert!(detail["data"].is_object());
        key["action"] = json!("approve");
        key["reason"] = json!("");
        call(&app, "decision", &token, Some(key), Code::OK).await;
    }
    assert_eq!(
        call(&app, "results", &token, None, Code::OK).await["items"]
            .as_array()
            .unwrap()
            .len(),
        5
    );
}
