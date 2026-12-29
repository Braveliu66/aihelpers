use super::*;
use crate::auth::{digest, token};
use base64::{Engine, engine::general_purpose::STANDARD};
use image::{RgbImage, codecs::jpeg::JpegEncoder};

#[tokio::test]
async fn shares_require_a_session() {
    let db = PgPool::connect_lazy("postgres://localhost/aihelper_test").unwrap();
    call(&db, "shares", None, "", 401).await;
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn temporary_sharing_access_is_independent_and_expires() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let (id, user) = reader(&db, "fixture-limited-sharing").await;
    let (_, other) = reader(&db, "fixture-other-sharing").await;
    sqlx::query("UPDATE app_account SET password_hash='test' WHERE id=$1")
        .bind(id)
        .execute(&db)
        .await
        .unwrap();
    call(&db, "shares", None, &user, 403).await;
    sqlx::query(
        "INSERT INTO sharing.temporary_access(account_id,school,expires_at)
        VALUES($1,'hitwh',now()+interval '100 hours')",
    )
    .bind(id)
    .execute(&db)
    .await
    .unwrap();
    call(&db, "shares", None, &user, 200).await;
    call(&db, "shares", None, &other, 403).await;
    call(&db, "school/profile", None, &user, 403).await;
    call(&db, "market/items?scope=campus", None, &user, 403).await;
    sqlx::query(
        "UPDATE sharing.temporary_access SET granted_at=now()-interval '100 hours',
        expires_at=now() WHERE account_id=$1",
    )
    .bind(id)
    .execute(&db)
    .await
    .unwrap();
    call(&db, "shares", None, &user, 403).await;
    call(&db, "shares", Some(json!({})), &user, 403).await;
}

async fn request(
    db: &PgPool,
    token: &str,
    method: &str,
    path: &str,
    body: Value,
    status: u16,
) -> Value {
    let req = Request::builder()
        .method(method)
        .uri(format!("/api/v1/shares{path}"))
        .header("authorization", format!("Bearer {token}"))
        .header("content-type", "application/json")
        .body(Body::from(body.to_string()))
        .unwrap();
    let resp = api(db.clone()).oneshot(req).await.unwrap();
    assert_eq!(resp.status().as_u16(), status, "{method} {path}");
    let bytes = to_bytes(resp.into_body(), 2 * 1024 * 1024).await.unwrap();
    assert!(!String::from_utf8_lossy(&bytes).contains("fixture-"));
    serde_json::from_slice(&bytes).unwrap_or(Value::Null)
}

async fn reader(db: &PgPool, username: &str) -> (i64, String) {
    let secret = token();
    let id: i64 = sqlx::query_scalar("INSERT INTO app_account(username) VALUES($1) RETURNING id")
        .bind(username)
        .fetch_one(db)
        .await
        .unwrap();
    sqlx::query("INSERT INTO app_session(digest,account_id) VALUES($1,$2)")
        .bind(digest(&secret))
        .bind(id)
        .execute(db)
        .await
        .unwrap();
    (id, secret)
}

pub(super) fn picture() -> String {
    let mut jpeg = Vec::new();
    JpegEncoder::new(&mut jpeg)
        .encode_image(&RgbImage::new(4, 4))
        .unwrap();
    jpeg.extend_from_slice(&[0u8; 8192]);
    STANDARD.encode(jpeg)
}

// Use the production feed SQL with a fixed clock and no changes to the database clock.
async fn calendar_edges(db: &PgPool, author: i64) {
    let mut tx = db.begin().await.unwrap();
    let sql = include_str!("share_feed.sql").replace("now()", "$15::text::timestamptz");
    for (anchor, months, edge) in [
        ("2024-03-31 01:30+08", 1, "2024-02-29 01:30+08"),
        ("2025-01-31 01:30+08", 3, "2024-10-31 01:30+08"),
        ("2024-02-29 01:30+08", 12, "2023-02-28 01:30+08"),
    ] {
        for delta in [0, 1] {
            sqlx::query("UPDATE sharing.post SET created_at=$1::text::timestamptz - make_interval(secs=>$2) WHERE author=$3")
                .bind(edge).bind(delta as f64).bind(author).execute(&mut *tx).await.unwrap();
            let rows = sqlx::query_scalar::<_, String>(&sql)
                .bind("hitwh")
                .bind(author)
                .bind(None::<uuid::Uuid>)
                .bind("food")
                .bind("校园周边")
                .bind("rice")
                .bind(0)
                .bind(999999999)
                .bind("person")
                .bind(months)
                .bind(true)
                .bind("posts")
                .bind("latest")
                .bind(0i64)
                .bind(anchor)
                .fetch_all(&mut *tx)
                .await
                .unwrap();
            assert_eq!(rows.len(), usize::from(delta == 0), "{anchor} / {months}");
        }
    }
    tx.rollback().await.unwrap();
}

async fn pagination(db: &PgPool, author: i64, token: &str) {
    sqlx::query("WITH added AS (
        INSERT INTO sharing.post(school,author,tab,category,title,cents,price_type,link,place,body,tried)
        SELECT 'hitwh',$1,'goods','其他','灯',n,'item','https://example.org','','',true
        FROM generate_series(1,25) n RETURNING id)
        INSERT INTO sharing.photo(post,position,jpeg)
        SELECT id,0,$2 FROM added")
        .bind(author).bind(STANDARD.decode(picture()).unwrap()).execute(db).await.unwrap();
    for (sort, offset, first, more) in [
        ("asc", 0, 5, true),
        ("asc", 20, 25, false),
        ("desc", 0, 25, true),
    ] {
        let page = call(
            db,
            &format!("shares?tab=goods&minCents=5&sort={sort}&offset={offset}"),
            None,
            token,
            200,
        )
        .await;
        assert_eq!(page["items"][0]["cents"], first);
        assert_eq!(page["hasMore"], more);
        assert_eq!(
            page["items"].as_array().unwrap().len(),
            if more { 20 } else { 1 }
        );
    }
    sqlx::query("DELETE FROM sharing.post WHERE author=$1 AND tab='goods'")
        .bind(author)
        .execute(db)
        .await
        .unwrap();
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn sharing_filters_ownership_and_interactions() {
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
    let (a, alice) = reader(&db, "fixture-alice").await;
    let (b, bob) = reader(&db, "fixture-bob").await;
    call(&db, "shares", None, &alice, 403).await;
    sqlx::query("INSERT INTO school_identity(school,student,profile_id,account_id) VALUES('hitwh','fixture-alice',uuidv7(),$1)")
 .bind(a).execute(&db).await.unwrap();
    sqlx::query("UPDATE app_account SET school_subject=$1 WHERE id=$2")
        .bind(digest("hitwh:fixture-bob"))
        .bind(b)
        .execute(&db)
        .await
        .unwrap();
    let mut draft = json!({"tab":"food","category":"校园周边","title":"小店","priceType":"person","cents":1999,"place":"西门","link":"","body":"rice","tried":true,"photos":["invalid"]});
    call(&db, "shares", Some(draft.clone()), &alice, 400).await;
    draft["photos"] = json!([picture()]);
    let org: uuid::Uuid = sqlx::query_scalar(
        "INSERT INTO campus.event_org(account,name) VALUES($1,'模拟分享组织') RETURNING id",
    )
    .bind(a)
    .fetch_one(&db)
    .await
    .unwrap();
    let mut food = draft.clone();
    food["orgId"] = json!(org);
    food.as_object_mut().unwrap().remove("place");
    food.as_object_mut().unwrap().remove("link");
    call(&db, "shares", Some(food.clone()), &bob, 403).await;
    let made = call(&db, "shares", Some(food.clone()), &alice, 200).await;
    let url = format!("/{}", made["id"].as_str().unwrap());
    request(&db, &alice, "PUT", &url, draft.clone(), 404).await;
    request(&db, &alice, "PUT", &url, food.clone(), 200).await;
    sqlx::query("UPDATE campus.event_org SET active=false WHERE id=$1")
        .bind(org)
        .execute(&db)
        .await
        .unwrap();
    request(&db, &alice, "PUT", &url, food.clone(), 403).await;
    call(&db, "shares", Some(food), &alice, 403).await;
    let revoked = request(&db, &bob, "GET", &url, Value::Null, 200).await;
    assert_eq!(revoked["author"], "模拟分享组织");
    assert_eq!(revoked["byline"]["orgVerified"], false);
    request(&db, &alice, "DELETE", &url, Value::Null, 200).await;
    let created = call(&db, "shares", Some(draft.clone()), &alice, 200).await;
    let id = created["id"].as_str().unwrap();
    let path = format!("/{id}");
    let view = |token: &str| format!("shares{token}");
    let original = call(&db, &view(&path), None, &bob, 200).await;
    calendar_edges(&db, a).await;
    pagination(&db, a, &bob).await;
    assert_eq!(original["owned"], false);
    let url = format!("/photos/{}", original["photos"][0].as_str().unwrap());
    let jpeg = request(&db, &bob, "GET", &url, Value::Null, 200).await;
    assert!(
        jpeg["jpeg"].as_str().unwrap().len() < 8192,
        "image must be recoded"
    );
    for filter in [
        "minCents=2000",
        "maxCents=1998",
        "tab=goods",
        "priceType=item",
        "mine=posts",
        "q=absent",
    ] {
        assert_eq!(
            call(&db, &format!("shares?{filter}"), None, &bob, 200).await["items"],
            json!([])
        );
    }
    for invalid in [
        "minCents=3&maxCents=2",
        "months=2",
        "sort=other",
        "offset=-1",
    ] {
        call(&db, &format!("shares?{invalid}"), None, &bob, 400).await;
    }
    for filter in [
        "months=1",
        "months=3",
        "months=12",
        "sort=asc",
        "sort=desc",
        "sort=favorites",
        "sort=likes&tab=food&category=%E6%A0%A1%E5%9B%AD%E5%91%A8%E8%BE%B9&q=ric&tried=true&minCents=1999&maxCents=1999&priceType=person",
    ] {
        assert_eq!(
            call(&db, &format!("shares?{filter}"), None, &bob, 200).await["items"][0]["id"],
            id
        );
    }
    draft["photos"] = original["photos"].clone();
    draft["cents"] = 2000.into();
    draft["title"] = json!("更新后的小店");
    request(&db, &bob, "PUT", &path, draft.clone(), 404).await;
    request(&db, &alice, "PUT", &path, draft.clone(), 200).await;
    let updated = &call(&db, "shares?tab=food", None, &bob, 200).await["items"][0];
    assert_eq!(updated["title"], "更新后的小店");
    assert_eq!(updated["cents"], 2000);
    assert!(updated.get("_card").is_none());
    for _ in 0..2 {
        for action in ["like", "favorite"] {
            request(
                &db,
                &bob,
                "PUT",
                &format!("{path}/{action}"),
                json!({"enabled":true}),
                200,
            )
            .await;
        }
    }
    for scope in ["likes", "favorites"] {
        let list = call(&db, &format!("shares?mine={scope}"), None, &bob, 200).await;
        assert_eq!(list["items"][0][scope], 1);
        assert_eq!(list["items"][0]["createdAt"], original["createdAt"]);
    }
    let comments = format!("{path}/comments");
    request(&db, &bob, "POST", &comments, json!({"body":"推荐"}), 200).await;
    let post = call(&db, &view(&path), None, &alice, 200).await;
    assert_eq!(post["liked"], false);
    assert_eq!(post["commentCount"], 1);
    let reply = &post["comments"][0]["id"];
    request(
        &db,
        &alice,
        "POST",
        &comments,
        json!({"body":"谢谢","replyTo":reply}),
        200,
    )
    .await;
    assert_eq!(
        call(&db, &view(&path), None, &bob, 200).await["comments"][1]["replyTo"],
        *reply
    );
    request(
        &db,
        &bob,
        "POST",
        &format!("{path}/reports"),
        json!({"body":"广告"}),
        200,
    )
    .await;
    request(&db, &bob, "DELETE", &path, Value::Null, 404).await;
    // 此前已读取图片和详情。下架后本人和收藏者都不能通过旧入口访问。
    for token in [&alice, &bob] {
        assert_ne!(call(&db, "notices", None, token, 200).await["activities"], json!([]));
    }
    sqlx::query("UPDATE sharing.post SET hidden=true WHERE author=$1")
        .bind(a)
        .execute(&db)
        .await
        .unwrap();
    for token in [&alice, &bob] {
        assert_eq!(call(&db, "shares", None, token, 200).await["items"], json!([]));
        assert_eq!(call(&db, "notices", None, token, 200).await["activities"], json!([]));
        for target in [&url, &path] {
            request(&db, token, "GET", target, Value::Null, 404).await;
        }
        request(&db, token, "POST", &comments, json!({"body":"test"}), 404).await;
    }
    request(&db, &alice, "PUT", &path, draft, 404).await;
    request(&db, &alice, "DELETE", &path, Value::Null, 404).await;
    sqlx::query("UPDATE sharing.post SET hidden=false,school='other' WHERE author=$1")
        .bind(a)
        .execute(&db)
        .await
        .unwrap();
    assert_eq!(
        call(&db, "shares", None, &bob, 200).await["items"],
        json!([])
    );
    for target in [&url, &path] {
        request(&db, &bob, "GET", target, Value::Null, 404).await;
    }
    request(&db, &bob, "POST", &comments, json!({"body":"test"}), 404).await;
    sqlx::query("UPDATE sharing.post SET school='hitwh',created_at=now()-interval '2 months' WHERE author=$1")
 .bind(a).execute(&db).await.unwrap();
    assert_eq!(
        call(&db, "shares?months=1", None, &bob, 200).await["items"],
        json!([])
    );
    assert_eq!(
        call(&db, "shares?months=3", None, &bob, 200).await["items"][0]["id"],
        id
    );
    sqlx::query("INSERT INTO school_identity(school,student,profile_id,active) VALUES('hitwh','fixture-bob',uuidv7(),false)")
 .execute(&db).await.unwrap();
    request(&db, &bob, "GET", &url, Value::Null, 403).await;
    let (new_owner, _) = reader(&db, "fixture-new").await;
    sqlx::query("UPDATE school_identity SET active=true,account_id=$1 WHERE student='fixture-bob'")
        .bind(new_owner)
        .execute(&db)
        .await
        .unwrap();
    call(&db, "shares", None, &bob, 403).await;
    request(&db, &alice, "DELETE", &path, Value::Null, 200).await;
    request(&db, &alice, "GET", &url, Value::Null, 404).await;
    sqlx::query("UPDATE app_account SET disabled=true WHERE id=$1")
        .bind(a)
        .execute(&db)
        .await
        .unwrap();
    call(&db, "shares", None, &alice, 401).await;
}
