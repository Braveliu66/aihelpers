use axum::{body::Body, http::Request};
use sqlx::PgPool;
use tower::ServiceExt;

#[tokio::test]
async fn student_and_device_require_auth_even_with_an_etag() {
    let db = PgPool::connect_lazy("postgres://127.0.0.1:1/aihelper_test").unwrap();
    let student = crate::student_api(
        crate::auth::Accounts::new(db.clone(), true),
        crate::market::Market::offline(db.clone()),
        false,
    );
    for (app, prefix) in [(crate::api(db), ""), (student, "/student")] {
        for path in ["", "/marks", "/photos/00000000-0000-4000-8000-000000000000"] {
            let req = Request::get(format!("{prefix}/api/v1/campus/events{path}"))
                .header("if-none-match", "*")
                .body(Body::empty())
                .unwrap();
            assert_eq!(app.clone().oneshot(req).await.unwrap().status(), 401);
        }
    }
}

use super::*;
use crate::auth::{digest, token};
use axum::body::to_bytes;
use base64::{Engine, engine::general_purpose::STANDARD};

fn sample() -> Value {
    json!({
        "op":"submit", "orgId":"", "nickname":"访客甲", "title":"模拟讲座", "summary":"测试",
        "kind":"学术讲座", "host":"虚构活动社", "link":"https://example.org",
        "visible":{"colleges":[],"grades":[]}, "eligible":{"colleges":[],"grades":["2032"]},
        "sessions":[{"id":"a","start":"2032-02-29T13:00","end":"2032-02-29T14:00","limit":15},
                    {"id":"b","start":"2032-03-10T16:00","full":true}],
        "benefits":[{"type":"volunteer","amount":"1","unit":"小时","condition":"签到"}]
    })
}

#[test]
fn student_input_cannot_grant_trust_or_forge_sessions() {
    fn valid(input: Value) -> bool {
        let Ok(Operation::Submit(mut draft)) = serde_json::from_value(input) else {
            return false;
        };
        draft.validate().is_ok()
    }
    assert!(valid(sample()));
    for (field, value) in [
        ("verified", json!(true)),
        ("creditVerified", json!(true)),
        ("state", json!("published")),
        ("link", json!("javascript:alert()")),
        ("link", json!("http://u:p@example.org")),
        ("summary", json!("甲".repeat(3001))),
        ("kind", json!("自定义")),
        ("title", json!(" ")),
        ("sessions", json!([])),
        ("sessions", json!(vec![sample()["sessions"][0].clone(); 21])),
        ("benefits", json!(vec![sample()["benefits"][0].clone(); 11])),
        ("visible", json!({"grades":[""]})),
        ("nickname", json!("甲".repeat(31))),
    ] {
        let mut x = sample();
        x[field] = value;
        assert!(!valid(x), "{field}");
    }
    for (field, value) in [
        ("start", json!("2031-02-29T13:00")),
        ("id", json!("b")),
        ("id", json!("a".repeat(65))),
        ("end", json!("2032-02-29T12:59")),
        ("opens", json!("2032-02-29T15:00")),
        ("signup", json!("file:///tmp")),
        ("limit", json!(-1)),
    ] {
        let mut x = sample();
        x["sessions"][0][field] = value;
        assert!(!valid(x), "{field}");
    }
}

fn jpeg() -> String {
    let mut bytes = vec![];
    image::codecs::jpeg::JpegEncoder::new(&mut bytes)
        .encode_image(&image::RgbImage::new(4, 4))
        .unwrap();
    bytes.extend(b"private-exif");
    STANDARD.encode(bytes)
}

async fn fixture(db: &PgPool, direct: bool) -> (String, i64) {
    let key = token();
    let name = format!("fixture-event-{}", Uuid::new_v4());
    let subject = digest(&format!("hitwh:{name}"));
    let id: i64 = sqlx::query_scalar(
        "INSERT INTO app_account(username,school_subject) VALUES($1,$2) RETURNING id",
    )
    .bind(&name)
    .bind(direct.then_some(&subject))
    .fetch_one(db)
    .await
    .unwrap();
    sqlx::query("INSERT INTO app_session(account_id,digest) VALUES ($1,$2)")
        .bind(id)
        .bind(digest(&key))
        .execute(db)
        .await
        .unwrap();
    if !direct {
        sqlx::query("INSERT INTO school_identity(school,student,profile_id,account_id) VALUES ('hitwh',$1,uuidv7(),$2)")
            .bind(name).bind(id).execute(db).await.unwrap();
    }
    (key, id)
}

async fn request(
    app: &Router,
    key: &str,
    suffix: &str,
    body: Option<Value>,
) -> axum::response::Response {
    let req = Request::builder()
        .method(if body.is_some() { "POST" } else { "GET" })
        .uri(format!("/api/v1/campus/events{suffix}"))
        .header("authorization", format!("Bearer {key}"))
        .header("content-type", "application/json")
        .body(Body::from(body.map(|v| v.to_string()).unwrap_or_default()))
        .unwrap();
    app.clone().oneshot(req).await.unwrap()
}

async fn call(app: &Router, key: &str, suffix: &str, body: Option<Value>, code: u16) -> Value {
    let res = request(app, key, suffix, body).await;
    assert_eq!(res.status(), code, "{suffix}");
    let jpeg = res
        .headers()
        .get("content-type")
        .is_some_and(|v| v == "image/jpeg");
    let bytes = to_bytes(res.into_body(), 1024 * 1024).await.unwrap();
    if jpeg {
        assert!(bytes.starts_with(&[255, 216]) && bytes.ends_with(&[255, 217]));
        return Value::Null;
    }
    if code != 200 {
        return Value::Null;
    }
    let data: Value = serde_json::from_slice(&bytes).unwrap();
    assert!(!data.to_string().contains("fixture-event-"));
    data
}

async fn database() -> PgPool {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    db
}

#[tokio::test]
#[ignore = "isolated aihelper_test"]
async fn publishing_marks_photos_visibility_and_version_conflicts() {
    let db = database().await;
    let app = crate::api(db.clone());
    let (author, account) = fixture(&db, false).await;
    let (peer, direct) = fixture(&db, true).await;
    let mut draft = sample();
    draft["poster"] = json!(jpeg());
    let first = call(&app, &author, "", Some(draft.clone()), 200).await;
    assert_eq!(first["state"], "pending");
    let id = first["id"].as_str().unwrap();
    let path = format!("?id={id}");
    let personal = format!("{path}&mine=true");
    let mine = call(&app, &author, &personal, None, 200).await;
    let photo = format!("/photos/{}", mine["items"][0]["poster"].as_str().unwrap());
    call(&app, &peer, &path, None, 404).await;
    call(&app, &peer, &photo, None, 404).await;
    call(&app, &author, &photo, None, 200).await;
    sqlx::query("UPDATE campus.event_revision SET state='published',credit_verified=true,note='仅作者可见' WHERE event=$1")
        .bind(Uuid::parse_str(id).unwrap()).execute(&db).await.unwrap();
    let shown = call(&app, &peer, &path, None, 200).await;
    let item = &shown["items"][0];
    assert_eq!(item["creditVerified"], true);
    assert_eq!(item["note"], "");
    assert_eq!(item["sessions"][0]["full"], false);
    assert_eq!(item["benefits"][0]["scope"], draft["eligible"]);
    call(&app, &peer, &photo, None, 200).await;
    // Parallel fixtures change the school feed, college list and event epoch.
    // A different stamp requires a complete response. An equal one must hit.
    let mut tag = shown["version"].as_str().unwrap().to_owned();
    let mut path_v = format!("{path}&version={tag}");
    let mut hit = false;
    for _ in 0..20 {
        let checked = call(&app, &peer, &path_v, None, 200).await;
        if checked["version"] == tag {
            assert_eq!(checked, json!({"version":tag,"unchanged":true}));
            hit = true;
            break;
        }
        assert_eq!(checked["items"], shown["items"]);
        tag = checked["version"].as_str().unwrap().to_owned();
        path_v = format!("{path}&version={tag}");
    }
    assert!(hit, "no stable version after 20 revalidations");
    assert_eq!(
        call(&app, &author, &path_v, None, 200).await["items"][0]["owned"],
        true
    );
    let mark = json!({"op":"mark","id":id,"session":"b","followed":true,"registered":true});
    let mut invalid = mark.clone();
    invalid["session"] = json!("missing");
    call(&app, &peer, "", Some(invalid), 400).await;
    call(&app, &peer, "", Some(mark.clone()), 200).await;
    call(&app, &peer, "", Some(mark), 200).await;
    assert_eq!(
        call(&app, &peer, "/marks", None, 200).await["items"]
            .as_array()
            .unwrap()
            .len(),
        1
    );
    assert_eq!(
        call(&app, &author, "/marks", None, 200).await["items"],
        json!([])
    );
    let report = json!({"op":"report","id":id,"version":1,"note":"待复核"});
    call(&app, &peer, "", Some(report.clone()), 200).await;
    call(&app, &peer, "", Some(report), 200).await;
    draft["id"] = json!(id);
    draft["version"] = json!(1);
    draft["title"] = json!("编辑待审");
    draft.as_object_mut().unwrap().remove("poster");
    draft["qr"] = json!(jpeg());
    call(&app, &peer, "", Some(draft.clone()), 403).await;
    call(&app, &author, "", Some(draft.clone()), 200).await;
    call(&app, &author, "", Some(draft), 409).await;
    let edit = call(&app, &author, &personal, None, 200).await;
    assert_eq!(edit["items"][0]["version"], 2);
    assert_eq!(edit["items"][0]["creditVerified"], false);
    assert_eq!(edit["items"][0]["poster"], item["poster"]);
    let qr = format!("/photos/{}", edit["items"][0]["qr"].as_str().unwrap());
    call(&app, &peer, &qr, None, 404).await;
    assert_eq!(
        call(&app, &peer, &path, None, 200).await["items"][0]["title"],
        "模拟讲座"
    );
    let cancel = json!({"op":"cancel","id":id,"version":2});
    call(&app, &peer, "", Some(cancel.clone()), 403).await;
    call(&app, &author, "", Some(cancel.clone()), 200).await;
    call(&app, &author, "", Some(cancel), 409).await;
    let cancelled = call(&app, &peer, &path_v, None, 200).await;
    assert_eq!(cancelled["items"][0]["state"], "cancelled");
    assert_eq!(cancelled["items"][0]["version"], 1);
    call(&app, &peer, &qr, None, 404).await;
    sqlx::query("UPDATE school_identity SET active=false WHERE account_id=$1")
        .bind(account)
        .execute(&db)
        .await
        .unwrap();
    call(&app, &author, &path_v, None, 403).await;
    call(&app, &author, &photo, None, 403).await;
    sqlx::query("DELETE FROM app_session WHERE account_id=$1")
        .bind(direct)
        .execute(&db)
        .await
        .unwrap();
    call(&app, &peer, &path_v, None, 401).await;
}

#[tokio::test]
#[ignore = "isolated aihelper_test"]
async fn organization_handover_scope_revocation_and_competing_edits() {
    let db = database().await;
    let app = crate::api(db.clone());
    let (author, a) = fixture(&db, true).await;
    let (reader, b) = fixture(&db, false).await;
    let (next, n) = fixture(&db, true).await;
    let org: Uuid = sqlx::query_scalar(
        "INSERT INTO campus.event_org(account,name) VALUES ($1,'合成活动社') RETURNING id",
    )
    .bind(a)
    .fetch_one(&db)
    .await
    .unwrap();
    let mut draft = sample();
    draft["orgId"] = json!(org);
    draft["poster"] = json!(jpeg());
    draft["visible"] = json!({"colleges":["合成学院"],"grades":["2032"]});
    call(&app, &reader, "", Some(draft.clone()), 403).await;
    let response = call(&app, &author, "", Some(draft.clone()), 200).await;
    assert_eq!(response["state"], "published");
    let id = response["id"].as_str().unwrap();
    let path = format!("?id={id}");
    let listing = call(&app, &author, &path, None, 200).await;
    let entry = &listing["items"][0];
    assert_eq!(entry["nickname"], "合成活动社");
    assert_eq!(entry["verified"], true);
    assert_eq!(entry["creditVerified"], false);
    let avatar = format!("/photos/{}", entry["poster"].as_str().unwrap());
    call(&app, &reader, &path, None, 404).await;
    call(&app, &reader, &avatar, None, 404).await;
    let mark = json!({"op":"mark","id":id,"session":"b","followed":true,"registered":false});
    call(&app, &reader, "", Some(mark.clone()), 404).await;
    sqlx::raw_sql("INSERT INTO campus.schools VALUES('hitwh','测试') ON CONFLICT DO NOTHING;
        INSERT INTO campus.campuses(school,name) VALUES('hitwh','合成活动校区');
        INSERT INTO campus.colleges(campus,name) SELECT id,'合成学院' FROM campus.campuses WHERE name='合成活动校区';
        INSERT INTO campus.majors(college,name) SELECT id,'合成专业' FROM campus.colleges WHERE name='合成学院';
        INSERT INTO campus.classes(major,reported_grade,name) SELECT id,'2032','合成班级' FROM campus.majors WHERE name='合成专业';")
        .execute(&db).await.unwrap();
    sqlx::query("INSERT INTO academic.enrollments(owner,class_id) SELECT i.id,k.id FROM school_identity i,campus.classes k
        WHERE i.account_id=$1 AND k.name='合成班级'").bind(b).execute(&db).await.unwrap();
    let visible = call(&app, &reader, &path, None, 200).await;
    assert_eq!(visible["me"]["college"], "合成学院");
    assert_eq!(visible["me"]["grade"], "2032");
    call(&app, &reader, &avatar, None, 200).await;
    call(&app, &reader, "", Some(mark), 200).await;
    sqlx::query("UPDATE academic.enrollments SET current_grade='2033' WHERE owner=(SELECT id FROM school_identity WHERE account_id=$1)")
        .bind(b).execute(&db).await.unwrap();
    call(
        &app,
        &reader,
        &format!("{path}&version={}", visible["version"].as_str().unwrap()),
        None,
        404,
    )
    .await;
    call(&app, &reader, &avatar, None, 404).await;
    assert_eq!(
        call(&app, &reader, "/marks", None, 200).await["items"],
        json!([])
    );
    sqlx::query("UPDATE campus.event_org SET account=$1 WHERE id=$2")
        .bind(n)
        .bind(org)
        .execute(&db)
        .await
        .unwrap();
    draft["id"] = json!(id);
    draft["version"] = json!(1);
    draft["poster"] = json!("");
    call(&app, &author, "", Some(draft.clone()), 403).await;
    call(&app, &author, &avatar, None, 404).await;
    let (first, second) = tokio::join!(
        request(&app, &next, "", Some(draft.clone())),
        request(&app, &next, "", Some(draft))
    );
    let mut codes = [first.status().as_u16(), second.status().as_u16()];
    codes.sort();
    assert_eq!(codes, [200, 409]);
    call(&app, &next, &avatar, None, 404).await;
    let newest = call(&app, &next, &path, None, 200).await;
    assert_eq!(newest["items"][0]["version"], 2);
    assert_eq!(newest["items"][0]["poster"], "");
    sqlx::query("UPDATE campus.event_org SET active=false WHERE id=$1")
        .bind(org)
        .execute(&db)
        .await
        .unwrap();
    let revoked = call(
        &app,
        &next,
        &format!("{path}&version={}", newest["version"].as_str().unwrap()),
        None,
        200,
    )
    .await;
    assert_eq!(revoked["items"][0]["nickname"], "合成活动社");
    assert_eq!(revoked["items"][0]["byline"]["orgVerified"], false);
    let mut stale = sample();
    stale["orgId"] = json!(org);
    call(&app, &next, "", Some(stale.clone()), 403).await;
    stale["id"] = json!(id);
    stale["version"] = json!(2);
    call(&app, &next, "", Some(stale), 403).await;
    call(
        &app,
        &next,
        "",
        Some(json!({"op":"cancel","id":id,"version":2})),
        403,
    )
    .await;
}

#[tokio::test]
#[ignore = "isolated aihelper_test"]
async fn range_overlap_order_and_stable_pages() {
    let db = database().await;
    let app = crate::api(db.clone());
    let (key, who) = fixture(&db, true).await;
    let mut event = sample();
    event.as_object_mut().unwrap().remove("op");
    event["sessions"] = json!([
        {"id":"x","start":"2097-01-01T23:00","end":"2097-01-02T02:00"},
        {"id":"y","start":"2097-01-10T18:00"}]);
    sqlx::query("WITH added AS (INSERT INTO campus.event(author) SELECT $1 FROM generate_series(1,61) RETURNING id)
        INSERT INTO campus.event_revision(event,version,state,data) SELECT id,1,'published',$2 FROM added")
        .bind(who).bind(event).execute(&db).await.unwrap();
    call(&app, &key, "?from=2097-01-01&to=2097-03-04", None, 400).await;
    call(&app, &key, "?from=2097-01-03&to=2097-01-02", None, 400).await;
    call(&app, &key, "?from=2097-02-29&to=2097-03-01", None, 400).await;
    let first = "?from=2097-01-02&to=2097-01-02";
    let page = call(&app, &key, first, None, 200).await;
    let items = page["items"].as_array().unwrap();
    assert_eq!(items.len(), 60);
    assert_eq!(page["more"], true);
    assert!(
        items
            .windows(2)
            .all(|w| w[0]["id"].as_str() < w[1]["id"].as_str())
    );
    let version = page["version"].as_str().unwrap();
    let last = call(
        &app,
        &key,
        &format!("{first}&offset=60&version={version}"),
        None,
        200,
    )
    .await;
    assert_eq!(last["items"].as_array().unwrap().len(), 1);
    assert_eq!(last["more"], false);
    assert!(last["items"][0]["id"].as_str() > items[59]["id"].as_str());
    let empty = call(
        &app,
        &key,
        &format!("?from=2097-01-03&to=2097-01-09&version={version}"),
        None,
        200,
    )
    .await;
    assert_eq!(empty["items"], json!([]));
    let requests = (0..12).map(|_| call(&app, &key, first, None, 200));
    for result in futures_util::future::join_all(requests).await {
        assert_eq!(result["items"], page["items"]);
    }
}

#[tokio::test]
#[ignore = "isolated aihelper_test"]
async fn organization_invitation_is_single_use_and_controls_avatar() {
    let db = database().await;
    let app = crate::api(db.clone());
    let (ordinary, _) = fixture(&db, false).await;
    let (first, _) = fixture(&db, true).await;
    let (second, _) = fixture(&db, true).await;
    let code = Uuid::new_v4().simple().to_string();
    sqlx::query("INSERT INTO campus.org_invite(name,digest) VALUES('模拟新社团',$1)")
        .bind(digest(&code))
        .execute(&db)
        .await
        .unwrap();
    let path = "/organizations";
    for key in [&first, &second] {
        sqlx::query("UPDATE app_session SET school_login=true WHERE digest=$1")
            .bind(digest(key))
            .execute(&db)
            .await
            .unwrap();
    }
    call(&app, &ordinary, path, None, 403).await;
    assert_eq!(
        call(&app, &ordinary, "/organizations?options=true", None, 200).await["items"],
        json!([])
    );
    let check = json!({"op":"check","code":code});
    assert_eq!(
        call(&app, &first, path, Some(check.clone()), 200).await["name"],
        "模拟新社团"
    );
    call(&app, &ordinary, path, Some(check.clone()), 403).await;
    let mut claim = json!({"op":"claim","code":code,"intro":"活动组织","avatar":"invalid"});
    call(&app, &first, path, Some(claim.clone()), 400).await;
    let mut bytes = vec![];
    image::codecs::jpeg::JpegEncoder::new(&mut bytes)
        .encode_image(&image::RgbImage::new(128, 128))
        .unwrap();
    claim["avatar"] = json!(format!("data:image/jpeg;base64,{}", STANDARD.encode(bytes)));
    call(&app, &ordinary, path, Some(claim.clone()), 403).await;
    let result = call(&app, &first, path, Some(claim.clone()), 200).await;
    call(&app, &second, path, Some(claim), 404).await;
    call(&app, &first, path, Some(check), 404).await;
    assert_eq!(
        call(&app, &first, path, None, 200).await["items"][0]["intro"],
        "活动组织"
    );
    assert!(
        call(&app, &second, path, None, 200).await["items"]
            .as_array()
            .unwrap()
            .is_empty()
    );
    let mut draft = sample();
    draft["orgId"] = result["id"].clone();
    let mut forged = draft.clone();
    forged["avatar"] = json!(jpeg());
    call(&app, &first, "", Some(forged), 400).await;
    call(&app, &second, "", Some(draft.clone()), 403).await;
    let post = call(&app, &first, "", Some(draft), 200).await;
    assert_eq!(post["state"], "published");
    let data = call(
        &app,
        &second,
        &format!("?id={}", post["id"].as_str().unwrap()),
        None,
        200,
    )
    .await;
    let row = &data["items"][0];
    assert_eq!(row["orgIntro"], "活动组织");
    assert_eq!(row["nickname"], "模拟新社团");
    let same: bool =
        sqlx::query_scalar("SELECT avatar_version=$1 FROM campus.event_org WHERE id=$2")
            .bind(Uuid::parse_str(row["byline"]["avatarVersion"].as_str().unwrap()).unwrap())
            .bind(Uuid::parse_str(result["id"].as_str().unwrap()).unwrap())
            .fetch_one(&db)
            .await
            .unwrap();
    assert!(same);
}
