use crate::{
    api,
    auth::{digest, token},
};
use axum::{
    body::{Body, to_bytes},
    http::Request,
};
use serde_json::{Value, json};
use sqlx::PgPool;
use tower::ServiceExt;
use uuid::Uuid;

pub(crate) async fn account(db: &PgPool) -> (i64, String) {
    let t = token();
    let id =
        sqlx::query_scalar::<_, i64>("INSERT INTO app_account(username) VALUES($1) RETURNING id")
            .bind(Uuid::new_v4().to_string())
            .fetch_one(db)
            .await
            .unwrap();
    sqlx::query("INSERT INTO app_session(digest,account_id) VALUES($1,$2)")
        .bind(digest(&t))
        .bind(id)
        .execute(db)
        .await
        .unwrap();
    (id, t)
}

pub(crate) async fn request(
    db: &PgPool,
    token: &str,
    method: &str,
    path: &str,
    body: Value,
    status: u16,
) -> Value {
    let (kind, data) = match body {
        Value::String(bytes) => ("application/octet-stream", bytes),
        Value::Null => ("application/json", String::new()),
        value => ("application/json", value.to_string()),
    };
    let req = Request::builder()
        .method(method)
        .uri(format!("/api/v1/{path}"))
        .header("authorization", format!("Bearer {token}"))
        .header("content-type", kind)
        .body(Body::from(data))
        .unwrap();
    let resp = api(db.clone()).oneshot(req).await.unwrap();
    assert_eq!(resp.status().as_u16(), status, "{method} {path}");
    assert_eq!(resp.headers()["cache-control"], "no-store");
    let bytes = to_bytes(resp.into_body(), 1024 * 1024).await.unwrap();
    if bytes.is_empty() {
        Value::Null
    } else if method == "GET" && path.ends_with("/file") {
        json!(String::from_utf8(bytes.to_vec()).unwrap())
    } else {
        serde_json::from_slice(&bytes).unwrap()
    }
}

#[tokio::test]
async fn library_requires_login() {
    let db = PgPool::connect_lazy("postgres://127.0.0.1:1/aihelper_test").unwrap();
    for (method, path) in [
        ("GET", "library/changes?after=0"),
        ("POST", "library/pair"),
        ("POST", "library/revoke"),
    ] {
        request(&db, "", method, path, Value::Null, 401).await;
    }
}

pub(crate) async fn database() -> PgPool {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    db
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn library_pairing_exchanges_once_and_never_opens_other_apis() {
    let db = database().await;
    let (id, user) = account(&db).await;
    let pair = || request(&db, &user, "POST", "library/pair", Value::Null, 200);
    let stale = pair().await;
    let code = pair().await;
    assert_eq!(code["code"].as_str().unwrap().len(), 12);
    let connect = |code, status| request(&db, "", "POST", "library/connect", code, status);
    connect(stale, 401).await;
    let (a, b) = tokio::join!(
        connect(code.clone(), 200),
        request(
            &db,
            &user,
            "GET",
            "library/changes?after=0",
            Value::Null,
            200
        )
    );
    assert_eq!(b["items"], json!([]));
    connect(code, 401).await;
    let desktop = a["token"].as_str().unwrap();
    request(&db, desktop, "GET", "me", Value::Null, 401).await;
    request(&db, desktop, "POST", "library/pair", Value::Null, 401).await;
    request(&db, desktop, "POST", "library/revoke", Value::Null, 401).await;
    let verify = |status| {
        request(
            &db,
            desktop,
            "GET",
            "library/changes?after=0",
            Value::Null,
            status,
        )
    };
    verify(200).await;
    request(&db, desktop, "POST", "library/disconnect", Value::Null, 200).await;
    verify(401).await;
    let other = connect(pair().await, 200).await;
    assert_eq!(a["owner"], other["owner"]);
    let pending = pair().await;
    request(&db, &user, "POST", "library/revoke", Value::Null, 200).await;
    connect(pending, 401).await;
    request(
        &db,
        other["token"].as_str().unwrap(),
        "GET",
        "library/changes",
        Value::Null,
        401,
    )
    .await;
    request(&db, &user, "GET", "library/changes", Value::Null, 200).await;
    let active = connect(pair().await, 200).await;
    let pending = pair().await;
    for disabled in [true, false] {
        sqlx::query("UPDATE app_account SET disabled=$2 WHERE id=$1")
            .bind(id)
            .bind(disabled)
            .execute(&db)
            .await
            .unwrap();
        request(
            &db,
            active["token"].as_str().unwrap(),
            "GET",
            "library/changes",
            Value::Null,
            401,
        )
        .await;
    }
    connect(pending, 401).await;
}

fn metadata() -> Value {
    json!({"kind":"file","base":0,"title":"课件","url":"","note":"","tags":"线代",
        "favorite":true,"fileName":"讲义.md","size":3,"sha256":hex::encode(digest("abc")),"deleted":false})
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn library_sync_uses_versions_and_validated_account_scoped_files() {
    let db = database().await;
    let (_, user) = account(&db).await;
    let (_, other) = account(&db).await;
    let id = Uuid::new_v4();
    let path = format!("library/items/{id}");
    let file = format!("{path}/file");
    let mut item = metadata();
    let save = |v, status| request(&db, &user, "PUT", &path, v, status);
    let mut invalid = item.clone();
    invalid["url"] = json!("https://example.org");
    save(invalid, 400).await;
    let first = save(item.clone(), 200).await;
    assert_eq!(first["id"], json!(id));
    assert_eq!(first["revision"], 1);
    assert_eq!(first["hasFile"], false);
    assert!(first.get("base").is_none());
    assert_eq!(save(item.clone(), 200).await, first);
    let get = |status| request(&db, &user, "GET", &file, Value::Null, status);
    get(404).await;
    let upload = format!("{file}?base=1");
    request(&db, &user, "PUT", &upload, json!("bad"), 400).await;
    request(&db, &other, "PUT", &upload, json!("abc"), 404).await;
    let stored = request(&db, &user, "PUT", &upload, json!("abc"), 200).await;
    assert_eq!(stored["hasFile"], true);
    assert_eq!(stored["revision"], 2);
    assert_eq!(
        request(&db, &user, "PUT", &upload, json!("abc"), 200).await,
        stored
    );
    assert_eq!(get(200).await, "abc");
    request(&db, &other, "GET", &file, Value::Null, 404).await;
    let changes = request(
        &db,
        &user,
        "GET",
        "library/changes?after=1",
        Value::Null,
        200,
    )
    .await;
    assert_eq!(changes["items"], json!([stored]));
    assert_eq!(changes["usedBytes"], 3);
    assert_eq!(changes["next"], 2);
    assert_eq!(changes["more"], false);
    let empty = request(&db, &other, "GET", "library/changes", Value::Null, 200).await;
    assert_eq!(empty["items"], json!([]));
    item["title"] = json!("离线编辑");
    item["base"] = json!(1);
    save(item.clone(), 409).await;
    item["base"] = json!(2);
    item["deleted"] = json!(true);
    assert_eq!(save(item.clone(), 200).await["revision"], 3);
    get(404).await;
    let removed = request(
        &db,
        &user,
        "GET",
        "library/changes?after=2",
        Value::Null,
        200,
    )
    .await;
    assert_eq!(removed["items"][0]["deleted"], true);
    assert_eq!(removed["usedBytes"], 3);
    item["base"] = json!(3);
    item["deleted"] = json!(false);
    save(item, 200).await;
    assert_eq!(get(200).await, "abc");
    let second = format!("library/items/{}", Uuid::new_v4());
    request(&db, &user, "PUT", &second, metadata(), 200).await;
    request(
        &db,
        &user,
        "PUT",
        &format!("{second}/file?base=5"),
        json!("abc"),
        200,
    )
    .await;
    let page = request(
        &db,
        &user,
        "GET",
        "library/changes?after=6",
        Value::Null,
        200,
    )
    .await;
    assert_eq!(page["items"], json!([]));
    assert_eq!(page["next"], 6);
    assert_eq!(page["usedBytes"], 3);
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn library_quota_and_expiry_do_not_advance_the_cursor() {
    let db = database().await;
    let (owner, user) = account(&db).await;
    let path = format!("library/items/{}", Uuid::new_v4());
    request(&db, &user, "PUT", &path, metadata(), 200).await;
    let pair = || request(&db, &user, "POST", "library/pair", Value::Null, 200);
    let expired = pair().await;
    sqlx::query("UPDATE library.space SET code_until=now(),used_bytes=268435455 WHERE owner=$1")
        .bind(owner)
        .execute(&db)
        .await
        .unwrap();
    let connect = |v, status| request(&db, "", "POST", "library/connect", v, status);
    connect(expired, 401).await;
    let active = connect(pair().await, 200).await;
    let desktop = active["token"].as_str().unwrap();
    let upload = format!("{path}/file?base=1");
    request(&db, desktop, "PUT", &upload, json!("abc"), 507).await;
    sqlx::query("UPDATE library.desktop SET expires_at=now() WHERE owner=$1")
        .bind(owner)
        .execute(&db)
        .await
        .unwrap();
    request(&db, desktop, "GET", "library/changes", Value::Null, 401).await;
    let page = request(&db, &user, "GET", "library/changes", Value::Null, 200).await;
    assert_eq!(page["next"], 1);
    assert_eq!(page["items"][0]["hasFile"], false);
    assert_eq!(page["usedBytes"], 268435455);
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn library_links_and_notes_survive_paging_and_concurrent_writes() {
    let db = database().await;
    let (owner, user) = account(&db).await;
    let link = format!("library/items/{}", Uuid::new_v4());
    let note = format!("library/items/{}", Uuid::new_v4());
    let mut draft = json!({"kind":"link","base":0,"title":"书签","url":"javascript:void(0)",
        "note":"复习","tags":"","favorite":false,"fileName":"","size":0,"sha256":"","deleted":false});
    let save = |v, status| request(&db, &user, "PUT", &link, v, status);
    save(draft.clone(), 400).await;
    draft["url"] = json!("https://example.org/");
    let mut text = draft.clone();
    text["kind"] = json!("note");
    text["url"] = json!("");
    let (a, b) = tokio::join!(
        save(draft.clone(), 200),
        request(&db, &user, "PUT", &note, text, 200)
    );
    assert_ne!(a["revision"], b["revision"]);
    draft["base"] = a["revision"].clone();
    draft["kind"] = json!("note");
    draft["url"] = json!("");
    save(draft, 409).await;
    sqlx::query(
        "INSERT INTO library.item(owner,id,revision,metadata)
        SELECT owner,gen_random_uuid(),n,metadata FROM library.item,generate_series(3,101) n
        WHERE owner=$1 AND revision=1",
    )
    .bind(owner)
    .execute(&db)
    .await
    .unwrap();
    sqlx::query("UPDATE library.space SET revision=101 WHERE owner=$1")
        .bind(owner)
        .execute(&db)
        .await
        .unwrap();
    let first = request(&db, &user, "GET", "library/changes", Value::Null, 200).await;
    assert_eq!(first["items"].as_array().unwrap().len(), 100);
    assert_eq!(first["next"], 100);
    assert_eq!(first["more"], true);
    let second = request(
        &db,
        &user,
        "GET",
        "library/changes?after=100",
        Value::Null,
        200,
    )
    .await;
    assert_eq!(second["items"].as_array().unwrap().len(), 1);
    assert_eq!(second["next"], 101);
    assert_eq!(second["more"], false);
}
