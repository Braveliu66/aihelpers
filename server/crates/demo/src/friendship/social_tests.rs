use super::*;
use crate::market::{Market, relay::Relays};
use axum::{
    Router,
    body::{Body, to_bytes},
    http::Request,
};
use serde_json::{Value, json};
use sqlx::PgPool;
use tower::ServiceExt;
use uuid::Uuid;

async fn call(api: &Router, token: &str, method: &str, url: &str, body: Value, code: u16) -> Value {
    let request = Request::builder()
        .method(method)
        .uri(url)
        .header("authorization", format!("Bearer {token}"))
        .header("content-type", "application/json")
        .body(Body::from(body.to_string()))
        .unwrap();
    let response = api.clone().oneshot(request).await.unwrap();
    assert_eq!(response.status().as_u16(), code, "{method} {url}");
    let bytes = to_bytes(response.into_body(), 65536).await.unwrap();
    serde_json::from_slice(&bytes).unwrap_or(Value::Null)
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn chat_requires_student_session() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let api = social::routes()
        .merge(events::live_routes())
        .with_state(Market::offline(db));
    for path in [
        "/relationships",
        "/conversations",
        "/messages/pending",
        "/sync",
        "/events",
        "/api/v1/live",
    ] {
        call(&api, "", "GET", path, Value::Null, 401).await;
    }
}

async fn student(db: &PgPool) -> (i64, String) {
    let token = crate::auth::token();
    let digest = crate::auth::digest(&token);
    let id: i64 = sqlx::query_scalar(
        "INSERT INTO app_account(username,school_subject) VALUES(uuidv7()::text,$1) RETURNING id",
    )
    .bind(&digest)
    .fetch_one(db)
    .await
    .unwrap();
    sqlx::query("INSERT INTO app_session(account_id,digest,school_login) VALUES($1,$2,true)")
        .bind(id)
        .bind(&digest)
        .execute(db)
        .await
        .unwrap();
    sqlx::query("UPDATE app_account SET school_subject=NULL WHERE id=$1")
        .bind(id)
        .execute(db)
        .await
        .unwrap();
    sqlx::query("WITH i AS (INSERT INTO school_identity(school,student,profile_id,account_id) VALUES('hitwh',uuidv7()::text,uuidv7(),$1) RETURNING id)
       INSERT INTO academic.students(owner,scope,item,data) SELECT id,'profile','profile',jsonb_build_object('性别','男') FROM i")
        .bind(id).execute(db).await.unwrap();
    sqlx::query("INSERT INTO friendship.profile(account) VALUES($1)")
        .bind(id)
        .execute(db)
        .await
        .unwrap();
    (id, token)
}
async fn pair(db: &PgPool, a: i64, b: i64) -> Uuid {
    sqlx::query("INSERT INTO friendship.round(id,cutoff,reveal_at,state,config) SELECT '1970-01-02',now(),now(),'revealed',config
    FROM friendship.settings ON CONFLICT DO NOTHING").execute(db).await.unwrap();
    let id:Uuid=sqlx::query_scalar("INSERT INTO friendship.match(a,b,round_id,result,reveal_at,expires)
    VALUES($1,$2,'1970-01-02',$3,now()-interval '1 min',now()+interval '1 day') RETURNING id")
    .bind(a).bind(b).bind(json!({"resultMode":"combined","commonActivities":[{"id":"badminton","name":"羽毛球","time":"周六下午"}]}))
    .fetch_one(db).await.unwrap();
    sqlx::query(
        "INSERT INTO friendship.match_member(match_id,account,round_id,decision)
    VALUES($1,$2,'1970-01-02','accept'),($1,$3,'1970-01-02','pending')",
    )
    .bind(id)
    .bind(a)
    .bind(b)
    .execute(db)
    .await
    .unwrap();
    let mut tx = db.begin().await.unwrap();
    assert_eq!(
        social::connect(&mut tx, id, a, b).await,
        Err(StatusCode::CONFLICT)
    );
    sqlx::query("UPDATE friendship.match_member SET decision='accept' WHERE match_id=$1")
        .bind(id)
        .execute(&mut *tx)
        .await
        .unwrap();
    for _ in 0..2 {
        social::connect(&mut tx, id, a, b).await.unwrap();
    }
    tx.commit().await.unwrap();
    id
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn mutual_delivery_expiry_permissions_and_events() {
    use futures_util::StreamExt;
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let service = Market {
        db: db.clone(),
        relays: Relays::for_test(&db).await,
    };
    let api = social::routes().with_state(service.clone());
    let (a, alice) = student(&db).await;
    let (b, bob) = student(&db).await;
    let (_, other) = student(&db).await;
    let id = pair(&db, a, b).await;
    let path = format!("/conversations/{id}/messages");
    let relation = format!("/relationships/{id}");
    let send = || json!({"clientId":Uuid::new_v4(),"text":"仅本机保存😀"});
    let nobody = call(&api, &other, "GET", "/conversations", Value::Null, 200).await;
    assert_eq!(nobody["items"], json!([]));
    call(&api, &other, "POST", &path, send(), 403).await;
    let msg = send();
    let sent = call(&api, &alice, "POST", &path, msg.clone(), 200).await;
    assert_eq!(sent, call(&api, &alice, "POST", &path, msg, 200).await);
    let events = call(&api, &bob, "GET", "/sync", Value::Null, 200).await;
    assert_eq!(events["events"].as_array().unwrap().len(), 2);
    assert_eq!(events["events"][1]["type"], "message");
    assert_eq!(events["events"][1]["ref"], json!(id));
    assert_eq!(events["events"][1]["messageId"], sent["id"]);
    assert!(events["events"][0].get("messageId").is_none());
    assert!(!events.to_string().contains("仅本机"));
    let after = events["events"][0]["id"].as_i64().unwrap();
    let req = Request::builder()
        .uri(format!("/events?after={after}"))
        .header("authorization", format!("Bearer {bob}"))
        .body(Body::empty())
        .unwrap();
    let response = api.clone().oneshot(req).await.unwrap();
    assert_eq!(response.headers()["content-type"], "text/event-stream");
    let mut stream = response.into_body().into_data_stream();
    let line = tokio::time::timeout(std::time::Duration::from_secs(2), stream.next())
        .await
        .unwrap()
        .unwrap()
        .unwrap();
    let text = String::from_utf8(line.to_vec()).unwrap();
    assert!(text.contains("message") && !text.contains("仅本机"));
    let ack = json!({"ids":[sent["id"]]});
    call(&api, &other, "POST", "/messages/ack", ack.clone(), 200).await;
    let received = call(&api, &bob, "GET", "/messages/pending", Value::Null, 200).await;
    assert_eq!(received["messages"][0]["text"], "仅本机保存😀");
    let scoped = format!("/messages/pending?thread={id}");
    assert_eq!(
        call(&api, &bob, "GET", &scoped, Value::Null, 200).await,
        received
    );
    let later = format!("{scoped}&after={}", sent["id"].as_str().unwrap());
    let absent = format!("/messages/pending?thread={}", Uuid::new_v4());
    for (user, url) in [(&bob, &later), (&bob, &absent), (&other, &scoped)] {
        let empty = call(&api, user, "GET", url, Value::Null, 200).await;
        assert_eq!(empty, json!({"messages":[], "expired":[], "more":false}));
    }
    for _ in 0..2 {
        call(&api, &bob, "POST", "/messages/ack", ack.clone(), 200).await;
    }
    let mid = Uuid::parse_str(sent["id"].as_str().unwrap()).unwrap();
    assert!(
        service
            .relays
            .get("hitwh", b, &[mid])
            .await
            .unwrap()
            .is_empty()
    );
    let chat = call(&api, &bob, "GET", "/conversations", Value::Null, 200).await;
    assert_eq!(chat["items"][0]["unread"], 1);
    assert_eq!(chat["items"][0]["lastChatAt"], sent["at"]);
    call(
        &api,
        &bob,
        "PUT",
        &relation,
        json!({"action":"read","lastId":mid}),
        200,
    )
    .await;
    let recall = format!("{path}/{mid}/recall");
    let history = format!("/recalls?thread={id}");
    call(&api, &bob, "POST", &recall, Value::Null, 403).await;
    call(&api, &other, "GET", &history, Value::Null, 403).await;
    for owner in [&alice, &bob] {
        call(&api, &alice, "POST", &recall, Value::Null, 200).await;
        let rows = call(&api, owner, "GET", &history, Value::Null, 200).await;
        assert_eq!(rows["ids"], json!([mid]));
        let events = call(&api, owner, "GET", "/sync", Value::Null, 200).await;
        let event = events["events"].as_array().unwrap().last().unwrap();
        assert_eq!(event["type"], "recall");
        assert_eq!(event["ref"], json!(id));
        assert_eq!(event["messageId"], json!(mid));
        let chat = call(&api, owner, "GET", "/conversations", Value::Null, 200).await;
        assert_eq!(chat["items"][0]["recallVersion"], 1);
        assert_eq!(chat["items"][0]["lastChatAt"], 0);
    }
    let old = call(&api, &alice, "POST", &path, send(), 200).await;
    sqlx::query("UPDATE friendship.delivery SET sent_at=now()-interval '73 hours' WHERE thread=$1 AND status='waiting'")
    .bind(id).execute(&db).await.unwrap();
    let too_late = format!("{path}/{}/recall", old["id"].as_str().unwrap());
    call(&api, &alice, "POST", &too_late, Value::Null, 409).await;
    chat::sweep(&service).await.unwrap();
    let pending = call(&api, &bob, "GET", "/messages/pending", Value::Null, 200).await;
    assert_eq!(pending["messages"], json!([]));
    assert_eq!(pending["expired"][0]["id"], old["id"]);
    call(
        &api,
        &bob,
        "POST",
        "/messages/ack",
        json!({"ids":[old["id"]]}),
        200,
    )
    .await;
    let remove = send();
    let waiting = call(&api, &alice, "POST", &path, remove.clone(), 200).await;
    let retract = format!("{path}/{}/recall", waiting["id"].as_str().unwrap());
    call(&api, &alice, "POST", &retract, Value::Null, 200).await;
    assert_eq!(
        call(&api, &bob, "GET", "/messages/pending", Value::Null, 200).await["messages"],
        json!([])
    );
    assert_eq!(
        call(&api, &alice, "POST", &path, remove, 200).await["recalled"],
        true
    );
    call(&api, &alice, "POST", &path, send(), 200).await;
    sqlx::query("INSERT INTO friendship.block(account,peer) VALUES($1,$2)")
        .bind(a)
        .bind(b)
        .execute(&db)
        .await
        .unwrap();
    call(&api, &bob, "POST", &path, send(), 403).await;
    call(&api, &bob, "GET", &history, Value::Null, 403).await;
    let blocked = call(&api, &bob, "GET", "/messages/pending", Value::Null, 200).await;
    assert_eq!(blocked["messages"], json!([]));
    assert_eq!(blocked["expired"], json!([]));
    sqlx::query("UPDATE school_identity SET active=false WHERE account_id=$1")
        .bind(a)
        .execute(&db)
        .await
        .unwrap();
    call(&api, &alice, "GET", "/sync", Value::Null, 403).await;
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn invitation_changes_need_new_consent_and_close_is_final() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let api = social::routes().with_state(Market::offline(db.clone()));
    let (a, alice) = student(&db).await;
    let (b, bob) = student(&db).await;
    let id = pair(&db, a, b).await;
    let relation = format!("/relationships/{id}");
    let at = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as i64
        + 86400000;
    let inv = Uuid::new_v4();
    let path = format!("/invitations/{inv}");
    let plan = json!({"id":inv,"thread":id,"activity":"badminton","at":at,"end":at+3600000,"place":"体育馆"});
    let mut unrelated = plan.clone();
    unrelated["activity"] = json!("not-a-match");
    call(&api, &alice, "POST", "/invitations", unrelated, 409).await;
    for _ in 0..2 {
        call(&api, &alice, "POST", "/invitations", plan.clone(), 200).await;
    }
    let accept = |revision| json!({"action":"accept","revision":revision});
    call(&api, &alice, "PUT", &path, accept(1), 409).await;
    for _ in 0..2 {
        call(&api, &bob, "PUT", &path, accept(1), 200).await;
    }
    let edit =
        json!({"action":"edit","revision":2,"at":at+300000,"end":at+3600000,"place":"二号馆"});
    for _ in 0..2 {
        call(&api, &bob, "PUT", &path, edit.clone(), 200).await;
    }
    call(&api, &bob, "PUT", &path, accept(3), 409).await;
    call(&api, &alice, "PUT", &path, accept(1), 409).await;
    call(&api, &alice, "PUT", &path, accept(3), 200).await;
    call(
        &api,
        &alice,
        "PUT",
        &relation,
        json!({"action":"request","kind":"partner"}),
        200,
    )
    .await;
    let decision = json!({"action":"accept","kind":"partner"});
    call(&api, &alice, "PUT", &relation, decision.clone(), 409).await;
    call(&api, &bob, "PUT", &relation, decision, 200).await;
    let list = call(&api, &bob, "GET", "/relationships", Value::Null, 200).await;
    assert_eq!(list["items"][0]["partner"], "accepted");
    let invites = list["items"][0]["invitations"].as_array().unwrap();
    assert_eq!(invites.len(), 1);
    assert_eq!(invites[0]["place"], "二号馆");
    assert_eq!(invites[0]["revision"], 4);
    assert_eq!(invites[0]["state"], "accepted");
    for _ in 0..2 {
        call(
            &api,
            &alice,
            "PUT",
            &relation,
            json!({"action":"close"}),
            200,
        )
        .await;
    }
    call(&api, &bob, "PUT", &path, accept(3), 403).await;
    let closed = call(&api, &bob, "GET", "/conversations", Value::Null, 200).await;
    assert_eq!(closed["items"], json!([]));
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn live_stream_wakes_on_commit_and_revalidates_session() {
    use futures_util::StreamExt;
    use tokio::time::{Duration, timeout};
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let (owner, token) = student(&db).await;
    let service = Market::offline(db.clone());
    events::start(&service);
    let api = social::routes()
        .merge(events::live_routes())
        .with_state(service);
    let req = Request::builder()
        .uri("/events")
        .header("authorization", format!("Bearer {token}"))
        .body(Body::empty())
        .unwrap();
    let live = api
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/live")
                .header("authorization", format!("Bearer {token}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(live.status(), 200);
    let mut updates = live.into_body().into_data_stream();
    assert!(
        String::from_utf8(updates.next().await.unwrap().unwrap().to_vec())
            .unwrap()
            .contains("ready")
    );
    let events = api.oneshot(req).await.unwrap();
    assert_eq!(events.status(), 200);
    let mut stream = events.into_body().into_data_stream();
    // 热身并确认连接无历史，不依赖监听器初次与数据库握手的固定时长。
    let window = Duration::from_secs(8);
    let signal = "SELECT pg_notify('friendship_changed',$1::bigint::text)";
    let mut tx = db.begin().await.unwrap();
    sqlx::query("INSERT INTO friendship.event(account,kind) VALUES($1,'expiry')")
        .bind(owner)
        .execute(&mut *tx)
        .await
        .unwrap();
    assert!(
        timeout(Duration::from_millis(100), stream.next())
            .await
            .is_err()
    );
    tx.commit().await.unwrap();
    let received = timeout(window, async {
        loop {
            if let Ok(item) = timeout(Duration::from_millis(250), stream.next()).await {
                break item.unwrap().unwrap();
            }
            sqlx::query(signal).bind(owner).execute(&db).await.unwrap();
        }
    })
    .await
    .unwrap();
    assert!(
        String::from_utf8(received.to_vec())
            .unwrap()
            .contains("expiry")
    );
    // 同一隔离库中的公共资讯更新、监听器初次握手可能穿插进来。
    let mut private = updates
        .filter_map(|item| async move {
            let text = String::from_utf8(item.unwrap().to_vec()).unwrap();
            match text.trim() {
                "data: ready" | "data: daily" | "data: campus" => None,
                topic => Some(topic.to_owned()),
            }
        })
        .boxed();
    assert_eq!(
        timeout(window, private.next()).await.unwrap().as_deref(),
        Some("data: friendship")
    );
    // 其他账号的个人事件不能广播，同一账号不同主题不能互相覆盖。
    for payload in [
        format!("{}:market", owner + 1),
        "0:market".to_owned(),
        format!("{owner}:academic"),
        format!("{owner}:experience"),
    ] {
        sqlx::query("SELECT pg_notify('youpu_live',$1)")
            .bind(payload)
            .execute(&db)
            .await
            .unwrap();
    }
    let mut topics = timeout(window, private.by_ref().take(2).collect::<Vec<_>>())
        .await
        .unwrap();
    topics.sort();
    assert_eq!(topics, ["data: academic", "data: experience"]);

    // 用真实触发器验证联系申请、静默投递、批量新消息。只写目录，不连接中转库。
    let (buyer, _) = student(&db).await;
    sqlx::query("INSERT INTO market.profile(account_id) VALUES($1),($2)")
        .bind(owner)
        .bind(buyer)
        .execute(&db)
        .await
        .unwrap();
    let thread: Uuid = sqlx::query_scalar(
        "WITH g AS (INSERT INTO market.grp(seller,school) VALUES ($1,'hitwh') RETURNING id)
        INSERT INTO market.thread(group_id,buyer,state) SELECT id,$2,'accepted' FROM g RETURNING id"
    ).bind(owner).bind(buyer).fetch_one(&db).await.unwrap();
    assert_eq!(
        timeout(window, private.next()).await.unwrap().as_deref(),
        Some("data: market")
    );
    let delivery = "INSERT INTO market.delivery(thread,sender,recipient,client_id,silent)
        SELECT $1,$2,$3,uuidv7(),$4 FROM generate_series(1,3)";
    for silent in [true, false] {
        sqlx::query(delivery)
            .bind(thread)
            .bind(buyer)
            .bind(owner)
            .bind(silent)
            .execute(&db)
            .await
            .unwrap();
        if silent {
            assert!(
                timeout(Duration::from_millis(150), private.next())
                    .await
                    .is_err()
            );
        }
    }
    assert_eq!(
        timeout(window, private.next()).await.unwrap().as_deref(),
        Some("data: market_message")
    );

    sqlx::query("DELETE FROM app_session WHERE account_id=$1")
        .bind(owner)
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("INSERT INTO friendship.event(account,kind) VALUES($1,'message')")
        .bind(owner)
        .execute(&db)
        .await
        .unwrap();
    assert!(timeout(window, stream.next()).await.unwrap().is_none());
    assert!(timeout(window, private.next()).await.unwrap().is_none());
}
