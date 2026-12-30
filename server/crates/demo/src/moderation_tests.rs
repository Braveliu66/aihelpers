use super::*;
use axum::body::{Body, to_bytes};
use axum::http::Request;
use tower::ServiceExt;

pub(super) async fn call(
    app: &Router,
    path: &str,
    token: &str,
    data: Option<Value>,
    expected: Code,
) -> Value {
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
    for path in [
        "queue",
        "stream",
        "results",
        "feedback",
        "resources",
        "resources/overview?range=live",
        "resources/overview?range=invalid",
    ] {
        call(&app, path, "student-session", None, Code::UNAUTHORIZED).await;
    }
    call(
        &app,
        "feedback/read",
        "student-session",
        Some(json!({"ids":[Uuid::new_v4()]})),
        Code::UNAUTHORIZED,
    )
    .await;
    let cookie = app
        .clone()
        .oneshot(
            Request::get("/api/v1/moderation/feedback")
                .header("cookie", format!("__Host-youpu-admin={}", "0".repeat(64)))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(cookie.status(), Code::UNAUTHORIZED);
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
async fn resource_snapshot_requires_current_super_admin_and_only_contains_metrics() {
    let db = crate::library_tests::database().await;
    let app = routes_with_monitor(db.clone(), Some(overview::sample_for_test(&db)));
    let token = Uuid::new_v4().simple().to_string().repeat(2);
    let read = |status| call(&app, "resources", &token, None, status);
    let overview = |status| call(&app, "resources/overview?range=day", &token, None, status);
    read(DENIED).await;
    overview(DENIED).await;
    let admin: Uuid = sqlx::query_scalar(
        "INSERT INTO management.mobile_admin(name,role) VALUES(uuidv7()::text,'super_admin') RETURNING id",
    ).fetch_one(&db).await.unwrap();
    let device: Uuid = sqlx::query_scalar(
        "INSERT INTO management.review_device(actor,label,token_digest,paired,admin_id)
         VALUES('test','合成设备',sha256(convert_to($1,'UTF8')),now(),$2) RETURNING id",
    )
    .bind(&token)
    .bind(admin)
    .fetch_one(&db)
    .await
    .unwrap();
    let snapshot = read(Code::OK).await;
    let keys = [
        "sampled_at",
        "scope",
        "cpu_percent",
        "memory_used_bytes",
        "memory_total_bytes",
        "disk_used_bytes",
        "disk_total_bytes",
        "api_memory_bytes",
        "uptime_seconds",
        "pool_size",
        "pool_idle",
    ];
    assert_eq!(snapshot.as_object().unwrap().len(), keys.len());
    assert!(keys.iter().all(|k| snapshot.get(*k).is_some()));
    assert!(matches!(
        snapshot["scope"].as_str(),
        Some("host" | "container")
    ));
    assert!(snapshot["sampled_at"].as_u64().unwrap() > 0);
    assert!(snapshot["pool_idle"].as_u64().unwrap() <= snapshot["pool_size"].as_u64().unwrap());
    assert!(
        snapshot["memory_used_bytes"].as_u64().unwrap()
            <= snapshot["memory_total_bytes"].as_u64().unwrap()
    );
    assert!(snapshot["api_memory_bytes"].as_u64().unwrap() > 0);
    assert!(snapshot["disk_total_bytes"].as_u64().unwrap() > 0);
    assert!(
        snapshot["disk_used_bytes"].as_u64().unwrap()
            <= snapshot["disk_total_bytes"].as_u64().unwrap()
    );
    assert!(snapshot["uptime_seconds"].is_u64());
    assert!((0.0..=100.0).contains(&snapshot["cpu_percent"].as_f64().unwrap()));
    assert_eq!(snapshot["sampled_at"], read(Code::OK).await["sampled_at"]);
    let data = overview(Code::OK).await;
    assert_eq!(data["step_seconds"], 300);
    assert_eq!(data["range"], "day");
    assert_eq!(data["history"].as_array().unwrap().len(), 1);
    assert!(data["service"]["memory_bytes"].as_u64().unwrap() > 0);
    assert!(data["host"].is_null());
    assert_eq!(data["containers"], json!([]));
    for path in [
        "resources/overview?range=bad",
        "resources/overview?host=bad",
    ] {
        call(&app, path, &token, None, BAD).await;
    }
    let data = call(&app, "resources/overview", &token, None, Code::OK).await;
    assert_eq!(data["range"], "live");
    assert_eq!(data["step_seconds"], 15);
    sqlx::query("UPDATE management.mobile_admin SET role='admin' WHERE id=$1")
        .bind(admin)
        .execute(&db)
        .await
        .unwrap();
    read(Code::FORBIDDEN).await;
    overview(Code::FORBIDDEN).await;
    sqlx::query("UPDATE management.review_device SET revoked=now() WHERE id=$1")
        .bind(device)
        .execute(&db)
        .await
        .unwrap();
    read(DENIED).await;
    overview(DENIED).await;
    sqlx::query("DELETE FROM management.review_device WHERE id=$1")
        .bind(device)
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("DELETE FROM management.mobile_admin WHERE id=$1")
        .bind(admin)
        .execute(&db)
        .await
        .unwrap();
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
    let admin: Uuid = sqlx::query_scalar(
        "INSERT INTO management.mobile_admin(name) VALUES(uuidv7()::text) RETURNING id",
    )
    .fetch_one(&db)
    .await
    .unwrap();
    sqlx::query("UPDATE management.review_device SET admin_id=$1 WHERE id=$2")
        .bind(admin)
        .bind(device)
        .execute(&db)
        .await
        .unwrap();
    call(&app, "feedback", token, None, Code::FORBIDDEN).await;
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
        AND action='moderation/return' AND strpos(target,$1)>0
        AND actor=(SELECT name FROM management.mobile_admin WHERE id=$2)",
    )
    .bind(device.to_string())
    .bind(admin)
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

async fn feedback_packet(updates: &mut axum::body::BodyDataStream) -> Value {
    use futures_util::StreamExt;
    let bytes = tokio::time::timeout(Duration::from_secs(5), updates.next())
        .await
        .unwrap()
        .unwrap()
        .unwrap();
    let data = std::str::from_utf8(&bytes).unwrap();
    assert!(!data.contains("合成正文") && !data.contains("request_id"));
    serde_json::from_str(data.trim().strip_prefix("data:").unwrap()).unwrap()
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn moderation_feedback_requires_permission_and_tracks_read_per_device() {
    use futures_util::StreamExt;
    let _guard = crate::feedback_tests::FEEDBACK_LOCK.lock().await;
    let db = crate::library_tests::database().await;
    let app = routes(db.clone());
    let (owner, student) = crate::library_tests::account(&db).await;
    call(&app, "feedback", &student, None, DENIED).await;
    let admin: Uuid = sqlx::query_scalar(
        "INSERT INTO management.mobile_admin(name,role) VALUES(uuidv7()::text,'super_admin') RETURNING id",
    ).fetch_one(&db).await.unwrap();
    let token = Uuid::new_v4().simple().to_string().repeat(2);
    let other = Uuid::new_v4().simple().to_string().repeat(2);
    let devices: Vec<Uuid> = sqlx::query_scalar(
        "INSERT INTO management.review_device(actor,label,token_digest,paired)
         SELECT 'test','合成设备',sha256(convert_to(t,'UTF8')),now() FROM unnest($1::text[]) t RETURNING id",
    ).bind([&token, &other].as_slice()).fetch_all(&db).await.unwrap();
    let mark = |ids: Value, status| {
        call(
            &app,
            "feedback/read",
            &token,
            Some(json!({"ids":ids})),
            status,
        )
    };
    let queue = || call(&app, "queue", &token, None, Code::OK);
    let ordinary = queue().await;
    assert_eq!(ordinary["role"], "admin");
    assert!(ordinary.get("feedback").is_none());
    call(&app, "feedback", &token, None, Code::FORBIDDEN).await;
    mark(json!([Uuid::new_v4()]), Code::FORBIDDEN).await;
    let mut updates = app
        .clone()
        .oneshot(
            Request::get("/api/v1/moderation/stream")
                .header("authorization", format!("Bearer {token}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap()
        .into_body()
        .into_data_stream();
    let initial = feedback_packet(&mut updates).await;
    assert_eq!(initial["role"], "admin");
    assert!(initial.get("feedback").is_none());
    sqlx::query("UPDATE management.review_device SET admin_id=$1 WHERE id=ANY($2)")
        .bind(admin)
        .bind(&devices)
        .execute(&db)
        .await
        .unwrap();
    let granted = feedback_packet(&mut updates).await;
    let empty = json!({"total":0,"unread":0,"latestId":null});
    assert_eq!(granted["role"], "super_admin");
    assert_eq!(granted["feedback"], empty);
    let ids: Vec<Uuid> = sqlx::query_scalar(
        "INSERT INTO management.feedback(account,request_id,category,content,platform,version,created)
         SELECT $1,uuidv7(),'bug','合成正文'||n,'android','0.28',to_timestamp(1700000000)
         FROM generate_series(1,21) n RETURNING id",
    ).bind(owner).fetch_all(&db).await.unwrap();
    let full = json!({"total":21,"unread":21,"latestId":ids[20]});
    let summary = queue().await;
    assert_eq!(summary["role"], "super_admin");
    assert_eq!(summary["feedback"], full);
    assert!(!summary.to_string().contains("合成正文"));
    assert_eq!(feedback_packet(&mut updates).await["feedback"], full);
    call(&app, "feedback?before=bad", &token, None, BAD).await;
    let list = || call(&app, "feedback", &token, None, Code::OK);
    let first = list().await;
    assert_eq!(first["hasMore"], true);
    assert_eq!(first["items"].as_array().unwrap().len(), 20);
    assert_eq!(
        first["items"][0],
        json!({"id":ids[20],"category":"bug","content":"合成正文21",
        "platform":"android","version":"0.28","created":1700000000,"unread":true})
    );
    assert_eq!(first["items"][19]["id"], json!(ids[1]));
    let second = call(
        &app,
        &format!("feedback?before={}", ids[1]),
        &token,
        None,
        Code::OK,
    )
    .await;
    assert_eq!(second["hasMore"], false);
    assert_eq!(second["items"].as_array().unwrap().len(), 1);
    assert_eq!(second["items"][0]["id"], json!(ids[0]));
    for bad in [json!([]), json!(["bad"]), json!(ids)] {
        mark(bad, BAD).await;
    }
    for _ in 0..2 {
        assert_eq!(mark(json!(&ids[1..]), Code::OK).await, json!({"ok":true}));
    }
    let read = json!({"total":21,"unread":1,"latestId":ids[20]});
    assert_eq!(feedback_packet(&mut updates).await["feedback"], read);
    assert_eq!(queue().await["feedback"], read);
    assert_eq!(list().await["items"][0]["unread"], false);
    assert_eq!(
        call(&app, "queue", &other, None, Code::OK).await["feedback"],
        full
    );
    sqlx::query("DELETE FROM app_account WHERE id=$1")
        .bind(owner)
        .execute(&db)
        .await
        .unwrap();
    assert_eq!(feedback_packet(&mut updates).await["feedback"], empty);
    assert_eq!(mark(json!(ids[1..]), Code::OK).await, json!({"ok":true}));
    let remaining: i64 =
        sqlx::query_scalar("SELECT count(*) FROM management.feedback_read WHERE device=ANY($1)")
            .bind(&devices)
            .fetch_one(&db)
            .await
            .unwrap();
    assert_eq!(remaining, 0);
    sqlx::query("UPDATE management.mobile_admin SET role='admin' WHERE id=$1")
        .bind(admin)
        .execute(&db)
        .await
        .unwrap();
    let demoted = feedback_packet(&mut updates).await;
    assert_eq!(demoted["role"], "admin");
    assert!(demoted.get("feedback").is_none());
    call(&app, "feedback", &token, None, Code::FORBIDDEN).await;
    mark(json!([ids[0]]), Code::FORBIDDEN).await;
    sqlx::query("UPDATE management.review_device SET revoked=now() WHERE admin_id=$1")
        .bind(admin)
        .execute(&db)
        .await
        .unwrap();
    assert!(
        tokio::time::timeout(Duration::from_secs(5), updates.next())
            .await
            .unwrap()
            .is_none()
    );
    call(&app, "feedback", &token, None, DENIED).await;
    mark(json!([ids[0]]), DENIED).await;
    sqlx::query("DELETE FROM management.review_device WHERE admin_id=$1")
        .bind(admin)
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("DELETE FROM management.mobile_admin WHERE id=$1")
        .bind(admin)
        .execute(&db)
        .await
        .unwrap();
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
