use super::*;
use axum::{
    body::{Body, to_bytes},
    http::Request,
};
use tower::ServiceExt;

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn market_requires_a_session_and_never_promotes_an_unbound_account() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let router = crate::api(db.clone());
    call(&router, "", "inbox", Value::Null, 401).await;
    let token = fixture(&db, false).await;
    let profile = call(&router, &token, "inbox", Value::Null, 200).await;
    assert_eq!(profile["me"]["student"], false);
    assert_eq!(profile["me"]["label"], "外校 · 未认证");
    call(
        &router,
        &token,
        "action",
        json!({"op":"publish","school":"hitwh"}),
        403,
    )
    .await;
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn temporary_access_is_account_specific_market_only_and_expires() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let router = crate::api(db.clone());
    let token = fixture(&db, false).await;
    let other = fixture(&db, false).await;
    let id: i64 = sqlx::query_scalar(
        "UPDATE app_account SET password_hash='test'
        WHERE id=(SELECT account_id FROM app_session WHERE digest=$1) RETURNING id",
    )
    .bind(crate::auth::digest(&token))
    .fetch_one(&db)
    .await
    .unwrap();
    sqlx::query(
        "INSERT INTO market.temporary_access(account_id, school, expires_at)
        VALUES ($1, 'hitwh', now()+interval '100 hours')",
    )
    .bind(id)
    .execute(&db)
    .await
    .unwrap();
    let me = &call(&router, &token, "inbox", Value::Null, 200).await["me"];
    assert_eq!(me["temporary"], true);
    assert_eq!(me["label"], "本校学生 · 临时");
    assert_eq!(me["gender"], "");
    call(&router, &other, "items?scope=campus", Value::Null, 403).await;
    call(&router, &token, "items?scope=campus", Value::Null, 200).await;
    let post = json!({"op":"publish","scope":"campus","title":"教材","price":900,
        "condition":"九成新","category":"教材","description":"无划线","place":"图书馆"});
    call(&router, &token, "action", post.clone(), 200).await;
    let shares = Request::builder()
        .uri("/api/v1/shares")
        .header("authorization", format!("Bearer {token}"))
        .body(Body::empty())
        .unwrap();
    assert_eq!(router.clone().oneshot(shares).await.unwrap().status(), 403);
    sqlx::query(
        "UPDATE market.temporary_access SET granted_at=now()-interval '101 hours',
        expires_at=now()-interval '1 hour' WHERE account_id=$1",
    )
    .bind(id)
    .execute(&db)
    .await
    .unwrap();
    call(&router, &token, "items?scope=campus", Value::Null, 403).await;
    call(&router, &token, "action", post, 403).await;
    let me = &call(&router, &token, "inbox", Value::Null, 200).await["me"];
    assert_eq!(me["student"], false);
    assert_eq!(me["temporary"], false);
}

async fn call(router: &Router, token: &str, path: &str, data: Value, code: u16) -> Value {
    let req = Request::builder()
        .uri(format!("/api/v1/market/{path}"))
        .method(if data.is_null() { "GET" } else { "POST" })
        .header("authorization", format!("Bearer {token}"))
        .header("content-type", "application/json")
        .body(Body::from(data.to_string()))
        .unwrap();
    let r = router.clone().oneshot(req).await.unwrap();
    assert_eq!(r.status().as_u16(), code, "{path} {}", data["op"]);
    let bytes = to_bytes(r.into_body(), 65536).await.unwrap();
    serde_json::from_slice(&bytes).unwrap_or(Value::Null)
}
async fn fixture(db: &PgPool, school: bool) -> String {
    let t = crate::auth::token();
    sqlx::query(
        "WITH u AS (INSERT INTO app_account(username,school_subject)
        VALUES(uuidv7()::text,CASE WHEN $1 THEN $2::bytea ELSE NULL END) RETURNING id)
        INSERT INTO app_session(account_id,digest,school_login) SELECT id,$2,$1 FROM u",
    )
    .bind(school)
    .bind(crate::auth::digest(&t))
    .execute(db)
    .await
    .unwrap();
    t
}
#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn private_photos_need_consent_and_an_image_capable_recipient() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let r = Market {
        relays: relay::Relays::for_test(&db).await,
        db: db.clone(),
    }
    .routes();
    let (s, b, x) = (
        fixture(&db, true).await,
        fixture(&db, false).await,
        fixture(&db, false).await,
    );
    let listing = json!({"op":"publish","scope":"city","title":"台灯","price":900,"condition":"九成新",
        "category":"其他","description":"可调光","place":"图书馆"});
    let item = call(&r, &s, "action", listing, 200).await["id"].clone();
    let mut buf = Vec::new();
    image::codecs::jpeg::JpegEncoder::new(&mut buf)
        .encode_image(&image::RgbImage::new(8, 4))
        .unwrap();
    let photo = STANDARD.encode(buf);
    let ask = json!({"op":"ask","item":item,"clientId":Uuid::new_v4(),"text":"你好"});
    let mut invalid = ask.clone();
    invalid["photo"] = json!(photo);
    call(&r, &b, "action", invalid, 400).await;
    let request = call(&r, &b, "action", ask, 200).await;
    let t = request["thread"].clone();
    assert_eq!(request["isRequest"], true);
    let send = json!({"op":"send","thread":t,"clientId":Uuid::new_v4(),"photo":photo});
    call(&r, &b, "action", send.clone(), 409).await;
    call(&r, &s, "action", json!({"op":"accept","thread":t}), 200).await;
    call(&r, &x, "action", send.clone(), 403).await;
    let mut bad = send.clone();
    bad["photo"] = json!("ZmFrZQ==");
    call(&r, &s, "action", bad, 400).await;
    let result = call(&r, &s, "action", send.clone(), 200).await;
    assert_eq!(call(&r, &s, "action", send.clone(), 200).await, result);
    for token in [&b, &x] {
        assert_eq!(
            call(&r, token, "pending", Value::Null, 200).await["messages"],
            json!([])
        );
    }
    let path = format!("pending?images=true&thread={}", t.as_str().unwrap());
    assert_eq!(
        call(&r, &x, &path, Value::Null, 200).await["messages"],
        json!([])
    );
    let batch = call(&r, &b, &path, Value::Null, 200).await;
    let msg = &batch["messages"][0];
    assert_eq!(msg["id"], result["id"]);
    assert_eq!(msg["text"], "[图片]");
    let bytes = STANDARD.decode(msg["photo"].as_str().unwrap()).unwrap();
    assert_eq!(image::load_from_memory(&bytes).unwrap().width(), 8);
    call(&r, &b, "action", json!({"op":"ack","ids":[msg["id"]]}), 200).await;
    let recall = json!({"op":"recall","thread":t,"id":msg["id"]});
    let audit = format!("recalls?thread={}", t.as_str().unwrap());
    call(&r, &x, &audit, Value::Null, 403).await;
    call(&r, &b, "action", recall.clone(), 403).await;
    call(
        &r,
        &b,
        "action",
        json!({"op":"recall","thread":t,"id":request["id"]}),
        409,
    )
    .await;
    for owner in [&s, &b] {
        call(&r, &s, "action", recall.clone(), 200).await;
        let history = call(&r, owner, &audit, Value::Null, 200).await;
        assert_eq!(history["ids"], json!([msg["id"]]));
        assert_eq!(history["items"][0]["mine"], owner == &s);
        assert_eq!(
            call(&r, owner, "inbox", Value::Null, 200).await["threads"][0]["recallVersion"],
            1
        );
    }
    assert_eq!(call(&r, &s, "action", send, 200).await["recalled"], true);
    assert_eq!(
        call(&r, &b, &path, Value::Null, 200).await["messages"],
        json!([])
    );
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn product_deletion_mute_block_and_receipts() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let relays = relay::Relays::for_test(&db).await;
    let r = Market {
        db: db.clone(),
        relays: relays.clone(),
    }
    .routes();
    let (s, b, x) = (
        fixture(&db, true).await,
        fixture(&db, false).await,
        fixture(&db, false).await,
    );
    let listing = json!({"op":"publish","scope":"city","title":"物理教材","price":900,"condition":"九成新",
        "category":"教材","description":"无划线","place":"图书馆"});
    let item = call(&r, &s, "action", listing, 200).await["id"].clone();
    let ask = json!({"op":"ask","item":item,"clientId":Uuid::new_v4(),"text":"在吗"});
    let first = call(&r, &b, "action", ask.clone(), 200).await;
    assert_eq!(call(&r, &b, "action", ask, 200).await, first);
    let t = &first["thread"];
    let send = |text: &str| json!({"op":"send","thread":t,"clientId":Uuid::new_v4(),"text":text});
    call(&r, &b, "action", send("before"), 409).await;
    let accept = json!({"op":"accept","thread":t});
    call(&r, &x, "action", accept.clone(), 403).await;
    call(&r, &s, "action", accept, 200).await;
    call(&r, &x, "action", send("forged"), 403).await;
    let inbox = call(&r, &s, "inbox", Value::Null, 200).await;
    let peer = &inbox["threads"][0]["peer"]["id"];
    let relation = |mode: &str| json!({"op":"relation","peer":peer,"mode":mode});
    assert_eq!(inbox["threads"][0]["unread"], 1);
    let ack = json!({"op":"ack","ids":[first["id"]]});
    call(&r, &x, "action", ack.clone(), 200).await;
    let pending = call(&r, &s, "pending", Value::Null, 200).await;
    assert_eq!(pending["messages"][0]["text"], "在吗");
    call(&r, &s, "action", ack.clone(), 200).await;
    call(&r, &s, "action", ack, 200).await;
    assert_eq!(
        call(&r, &s, "pending", Value::Null, 200).await["messages"],
        json!([])
    );
    call(
        &r,
        &s,
        "action",
        json!({"op":"read","thread":t,"lastId":first["id"]}),
        200,
    )
    .await;
    call(&r, &s, "action", json!({"op":"sold","item":item}), 200).await;
    let finish = json!({"op":"finish","item":item,"lastId":first["id"]});
    call(&r, &s, "action", finish.clone(), 200).await;
    call(&r, &s, "action", relation("mute"), 200).await;
    call(&r, &b, "action", send("quiet"), 200).await;
    let muted = call(&r, &s, "inbox", Value::Null, 200).await;
    let row = &muted["threads"][0];
    assert_eq!(row["ended"], "sold");
    assert_eq!(row["title"], "");
    assert_eq!(row["folded"], true);
    assert_eq!(row["unread"], 0);
    assert_eq!(
        call(&r, &s, "pending", Value::Null, 200).await["messages"][0]["text"],
        "quiet"
    );
    call(&r, &s, "action", relation("block"), 200).await;
    for who in [&s, &b] {
        call(&r, who, "action", send("blocked"), 403).await;
    }
    call(&r, &s, "action", relation("normal"), 200).await;
    assert_eq!(
        call(&r, &s, "pending", Value::Null, 200).await["messages"],
        json!([])
    );
    let msg = send("again");
    let delivered = call(&r, &b, "action", msg.clone(), 200).await;
    assert_eq!(call(&r, &b, "action", msg, 200).await, delivered);
    call(&r, &s, "action", finish, 409).await;
    let received = call(&r, &s, "inbox", Value::Null, 200).await;
    assert_eq!(received["threads"][0]["folded"], false);
    assert_eq!(received["threads"][0]["unread"], 1);
    assert_eq!(received["threads"][0]["lastId"], delivered["id"]);
    assert!(!received.to_string().contains("again"));
    assert_eq!(
        call(&r, &s, "pending", Value::Null, 200).await["messages"]
            .as_array()
            .unwrap()
            .len(),
        1
    );
    let remove = json!({"op":"recall","thread":t,"id":delivered["id"]});
    let ack = json!({"op":"ack","ids":[delivered["id"]]});
    tokio::join!(
        call(&r, &b, "action", remove.clone(), 200),
        call(&r, &s, "action", ack, 200),
        call(&r, &b, "action", remove, 200)
    );
    let refreshed = call(&r, &s, "inbox", Value::Null, 200).await;
    assert_eq!(refreshed["threads"][0]["unread"], 0);
    assert_eq!(refreshed["threads"][0]["recallVersion"], 1);
    assert_eq!(refreshed["threads"][0]["lastId"], first["id"]);
    // 拉黑后双方仍须补删旧副本，但不允许借撤回产生新的会话动作。
    call(&r, &s, "action", relation("block"), 200).await;
    let audit = format!("recalls?thread={}", t.as_str().unwrap());
    let revoked = call(&r, &s, &audit, Value::Null, 200).await;
    assert_eq!(revoked["ids"], json!([delivered["id"]]));
    call(
        &r,
        &b,
        "action",
        json!({"op":"recall","thread":t,"id":delivered["id"]}),
        403,
    )
    .await;
    assert_eq!(
        call(&r, &s, "pending", Value::Null, 200).await["messages"],
        json!([])
    );
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn one_blocked_buyer_does_not_prevent_others_from_finishing_a_group() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let relays = relay::Relays::for_test(&db).await;
    let r = Market {
        db: db.clone(),
        relays: relays.clone(),
    }
    .routes();
    let (s, b, x) = (
        fixture(&db, true).await,
        fixture(&db, false).await,
        fixture(&db, false).await,
    );
    let listing = json!({"op":"publish","scope":"city","title":"大学英语","price":1000,"condition":"九成新",
        "category":"教材","description":"无划线","place":"图书馆"});
    let item = call(&r, &s, "action", listing, 200).await["id"].clone();
    let request = || json!({"op":"ask","item":item,"clientId":Uuid::new_v4(),"text":"在吗"});
    let offline = Market::offline(db.clone()).routes();
    call(&offline, &b, "action", request(), 503).await;
    assert_eq!(
        call(&r, &s, "inbox", Value::Null, 200).await["threads"],
        json!([])
    );
    let ask = request();
    let (a, copy) = tokio::join!(
        call(&r, &b, "action", ask.clone(), 200),
        call(&r, &b, "action", ask, 200)
    );
    assert_eq!(a, copy);
    let other = call(&r, &x, "action", request(), 200).await;
    for t in [&a, &other] {
        call(
            &r,
            &s,
            "action",
            json!({"op":"accept","thread":t["thread"]}),
            200,
        )
        .await;
    }
    let tx = call(&r, &x, "inbox", Value::Null, 200).await;
    assert_eq!(tx["threads"].as_array().unwrap().len(), 1);
    call(
        &r,
        &s,
        "action",
        json!({"op":"ack","ids":[other["id"]]}),
        200,
    )
    .await;
    call(
        &r,
        &x,
        "action",
        json!({"op":"relation","mode":"block","peer":tx["threads"][0]["peer"]["id"]}),
        200,
    )
    .await;
    call(
        &r,
        &s,
        "action",
        json!({"op":"finish","item":item,"lastId":a["id"]}),
        200,
    )
    .await;
    let msg = json!({"op":"send","thread":a["thread"],"text":"还有吗","clientId":Uuid::new_v4()});
    call(&r, &b, "action", msg, 200).await;
    let view = call(&r, &s, "inbox", Value::Null, 200).await;
    assert_eq!(view["threads"][0]["folded"], false);
    assert_eq!(view["threads"][0]["unread"], 2);
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn cross_school_inbox_uses_the_original_seller_route_even_after_deletion() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let m = Market {
        db: db.clone(),
        relays: relay::Relays::for_test(&db).await,
    };
    let r = m.clone().routes();
    let buyer = fixture(&db, false).await;
    let seller = fixture(&db, true).await;
    let owner = |token: &str| {
        sqlx::query_scalar::<_, i64>("SELECT account_id FROM app_session WHERE digest=$1")
            .bind(crate::auth::digest(token))
            .fetch_one(&db)
    };
    let b = user(&db, owner(&buyer).await.unwrap()).await.unwrap();
    let s = user(&db, owner(&seller).await.unwrap()).await.unwrap();
    // 合成两个已下架分组，模拟卖方换校，旧会话不能改走当前学校。
    for (school, other) in [("hitwh", "sdu"), ("sdu", "hitwh")] {
        let t:Uuid=sqlx::query_scalar("WITH g AS (
             INSERT INTO market.grp(seller,school,ended) VALUES ($1,$2,'withdraw') RETURNING id)
             INSERT INTO market.thread(group_id,buyer,state) SELECT id,$3,'accepted' FROM g RETURNING id")
             .bind(s.id).bind(school).bind(b.id).fetch_one(&db).await.unwrap();
        for (token, recipient) in [(&seller, b.id), (&buyer, s.id)] {
            let data = json!({"op":"send","thread":t,"clientId":Uuid::new_v4(),"text":"hello","school":other});
            let id = uuid(&call(&r, token, "action", data, 200).await["id"]).unwrap();
            assert!(
                m.relays
                    .get(other, recipient, &[id])
                    .await
                    .unwrap()
                    .is_empty()
            );
            assert_eq!(
                m.relays.get(school, recipient, &[id]).await.unwrap().len(),
                1
            );
        }
    }
    for token in [&seller, &buyer] {
        let batch = call(&r, token, "pending", Value::Null, 200).await;
        assert_eq!(batch["messages"].as_array().unwrap().len(), 2);
        let ids: Vec<_> = batch["messages"]
            .as_array()
            .unwrap()
            .iter()
            .map(|v| &v["id"])
            .collect();
        let ack = json!({"op":"ack","ids":ids});
        let _ = tokio::join!(
            call(&r, token, "action", ack.clone(), 200),
            call(&r, token, "action", ack, 200)
        );
        let box_ = call(&r, token, "inbox", Value::Null, 200).await;
        assert!(
            box_["threads"]
                .as_array()
                .unwrap()
                .iter()
                .all(|v| v["unread"] == 1)
        );
    }
}
