use super::api;
use axum::{
    body::{Body, to_bytes},
    http::Request,
};
use serde_json::{Value, json};
use sqlx::PgPool;
use tower::ServiceExt;

#[tokio::test]
async fn https_app_uses_accounts_without_device_or_desktop_access() {
    let db = PgPool::connect_lazy("postgres://127.0.0.1:1/aihelper_test").unwrap();
    let app = super::https_api(
        super::auth::Accounts::new(db.clone(), true),
        super::market::Market::offline(db.clone()),
        false,
    );
    db.close().await;
    for (method, path, expected) in [
        ("GET", "/api/v1/health", 503),
        ("POST", "/api/v1/auth/register", 400),
        ("POST", "/api/v1/auth/login", 400),
        ("GET", "/api/v1/me", 401),
        ("POST", "/api/v1/feedback", 401),
        ("GET", "/api/v1/feedback", 405),
        ("GET", "/api/v1/admin/feedback", 404),
        ("GET", "/api/v1/library/changes", 401),
        ("GET", "/library/", 404),
        ("POST", "/api/v1/library/connect", 404),
        ("GET", "/student/api/v1/health", 404),
        ("GET", "/api/v1/teams", 404),
    ] {
        let req = Request::builder().method(method).uri(path)
            .header("content-type", "application/json").body(Body::from("{}")).unwrap();
        assert_eq!(app.clone().oneshot(req).await.unwrap().status(), expected, "{path}");
    }
}

#[tokio::test]
async fn paired_router_excludes_registration_and_keeps_mobile_login() {
    let db = PgPool::connect_lazy("postgres://127.0.0.1:1/aihelper_test").unwrap();
    let local = api(db.clone());
    let paired = super::api_with_market(
        super::auth::Accounts::new(db.clone(), true),
        super::market::Market::offline(db.clone()),
        true,
    );
    let check = |app: axum::Router, path| async move {
        let req = Request::post(path)
            .header("content-type", "application/json")
            .body(Body::from("{}"))
            .unwrap();
        app.oneshot(req).await.unwrap().status()
    };
    let register = "/api/v1/auth/register";
    let students = super::student_api(
        super::auth::Accounts::new(db.clone(), true),
        super::market::Market::offline(db.clone()),
        false,
    );
    let pilot = super::student_api(
        super::auth::Accounts::new(db.clone(), true),
        super::market::Market::offline(db.clone()),
        true,
    );
    assert_eq!(check(pilot, "/student/api/v1/teams").await, 401);
    assert_eq!(check(students.clone(), "/student/api/v1/teams").await, 404);
    assert_eq!(check(paired.clone(), "/api/v1/teams").await, 401);
    assert_eq!(check(students.clone(), register).await, 404);
    assert_eq!(check(students.clone(), "/student/library/").await, 404);
    assert_eq!(
        check(students.clone(), "/student/api/v1/library/connect").await,
        404
    );
    assert_eq!(check(paired.clone(), "/api/v1/library/pair").await, 401);
    assert_eq!(check(students.clone(), "/api/v1/health").await, 404);
    assert_eq!(
        check(students.clone(), "/student/api/v1/auth/register").await,
        400
    );
    assert_eq!(
        check(students.clone(), "/student/api/v1/school/login").await,
        422
    );
    assert_eq!(check(students, "/student/api/v1/me").await, 405);
    assert_eq!(
        check(paired.clone(), "/student/api/v1/auth/register").await,
        404
    );
    assert_eq!(check(local.clone(), register).await, 400);
    assert_eq!(check(paired.clone(), register).await, 404);
    assert_eq!(check(paired.clone(), "/api/v1/auth/login").await, 400);
    assert_eq!(check(paired.clone(), "/api/v1/school/login").await, 422);
    assert_eq!(check(local, "/api/v1/health").await, 404);
    assert_eq!(check(paired.clone(), "/api/v1/health").await, 405);
    db.close().await;
    let request = Request::get("/api/v1/health").body(Body::empty()).unwrap();
    assert_eq!(paired.oneshot(request).await.unwrap().status(), 503);
}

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
    let bytes = to_bytes(resp.into_body(), 65536).await.unwrap();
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
    call(&db, "campus/articles", None, "", 401).await;
    for path in [
        "sources",
        "job-options",
        "articles",
        "article-versions",
        "articles/31000000-0000-4000-8000-000000000000",
    ] {
        call(&db, &format!("campus/{path}"), None, token, 403).await;
    }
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
    call(&db, "school/profile", None, "", 401).await;
    call(&db, "school/login", None, &"x".repeat(64), 401).await;
    call(
        &db,
        "school/login",
        Some(json!({"student":"","deviceKey":""})),
        "",
        400,
    )
    .await;
    call(
        &db,
        "school/login/verify",
        Some(json!({"action":"sms"})),
        token,
        401,
    )
    .await;
    call(&db, "school/profile", None, token, 403).await;
    let owner = sqlx::query_scalar::<_, i64>("SELECT id FROM app_account WHERE username='one'")
        .fetch_one(&db)
        .await
        .unwrap();
    sqlx::query("INSERT INTO sharing.temporary_access(account_id,school,expires_at) VALUES($1,'hitwh',now()+interval '1 hour')")
        .bind(owner).execute(&db).await.unwrap();
    call(&db, "campus/sources", None, token, 403).await;
    // A verified direct account can read before the first schedule sync.
    let direct = second["token"].as_str().unwrap();
    sqlx::query("UPDATE app_account SET school_subject=sha256(convert_to('hitwh:isolated','UTF8')) WHERE username='two'")
        .execute(&db).await.unwrap();
    call(&db, "campus/sources", None, direct, 200).await;
    let id = youpu_school::sync::bind(
        &db,
        "31000000-0000-4000-8000-000000000000",
        "isolated",
        Some(owner),
    )
    .await
    .unwrap();
    call(&db, "campus/sources", None, direct, 403).await;
    let brief = call(&db, "me", None, token, 200).await;
    assert_eq!(brief["authenticated"], true);
    assert_eq!(brief["profileVersion"], 0);
    assert_eq!(call(&db, "me", None, direct, 200).await["authenticated"], false);
    let sources = call(&db, "campus/sources", None, token, 200).await;
    assert_eq!(call(&db,"campus/articles",None,token,200).await["sources"],sources);
    call(&db,"campus/articles",None,direct,403).await;
    assert_eq!(sources["items"].as_array().unwrap().len(), 8);
    assert!(
        sources["items"]
            .as_array()
            .unwrap()
            .iter()
            .all(|v| v["state"] == "disabled")
    );
    call(&db, "campus/articles?channel=unknown", None, token, 400).await;
    call(&db, "campus/articles?from=2026-02-30", None, token, 400).await;
    call(&db, "campus/articles?limit=101", None, token, 400).await;
    call(&db, "campus/articles?cursor=bad", None, token, 400).await;
    let tag = conditional(&db, token, None, 200).await.unwrap();
    conditional(&db, token, Some(&tag), 304).await;
    check_feed(&db, token).await;
    // Disabled channels have the same representation again. Calendar changes alone
    // must not invalidate the rolling window.
    conditional(&db, token, Some(&tag), 304).await;
    sqlx::query("UPDATE campus.feed_source SET enabled=true WHERE channel='job'")
        .execute(&db).await.unwrap();
    conditional(&db, token, Some(&tag), 200).await;
    sqlx::query("UPDATE campus.feed_source SET enabled=false WHERE channel='job'")
        .execute(&db).await.unwrap();
    assert_eq!(
        call(&db, "school/profile", None, token, 200).await,
        json!([])
    );
    call(
        &db,
        "school/profile",
        None,
        second["token"].as_str().unwrap(),
        403,
    )
    .await;
    call(&db, "school/rooms/refresh", Some(json!({})), token, 400).await;
    use youpu_school::sync::{enqueue, record, save};
    let task = enqueue(&db, id, "schedule", "all").await.unwrap();
    let rows = [1, 2].map(|w| {
        record(
            "T",
            &format!("第{w}周"),
            json!({"term":"T","week":format!("第{w}周"),"entries":[]}),
        )
    });
    save(&db, id, task, "schedule", &rows).await.unwrap();
    assert_eq!(
        call(&db, "school/schedule", None, token, 200)
            .await
            .as_array()
            .unwrap()
            .len(),
        2
    );
    let week = call(&db, "school/schedule?week=2", None, token, 200).await;
    assert_eq!(week.as_array().unwrap().len(), 1);
    assert_eq!(week[0]["data"]["week"], "第2周");
    call(&db, "school/schedule?week=0", None, token, 400).await;
    call(&db, "school/scores?week=2", None, token, 400).await;
    call(&db, "school/gpa?scope=cumulative", None, token, 200).await;
    let rooms = [
        json!({"week":1,"building":"A"}),
        json!({"week":2,"building":"A"}),
        json!({"week":2,"building":"B"}),
    ];
    youpu_school::rooms::publish(&db, "T", &rooms)
        .await
        .unwrap();
    assert!(
        youpu_school::rooms::publish(&db, "T2", &[json!({"week":0,"building":"B"})])
            .await
            .is_err()
    );
    let room = call(&db, "school/rooms?week=2&building=A", None, token, 200).await;
    assert_eq!(room["rooms"], json!([rooms[1]]));
    assert_eq!(
        call(&db, "school/rooms", None, token, 200).await["rooms"]
            .as_array()
            .unwrap()
            .len(),
        3
    );
    call(&db, "school/scores?owner=1", None, token, 400).await;
    // 直登平台会话可读本人各栏目，不能借用其他账号绑定的身份。
    sqlx::query("UPDATE app_session SET school_login=true,school_owner=$1 WHERE account_id=$2")
        .bind(id)
        .bind(owner)
        .execute(&db)
        .await
        .unwrap();
    for section in [
        "exams",
        "rooms",
        "scores",
        "profile",
        "cet",
        "innovation",
        "gpa",
        "progress",
        "jobs",
    ] {
        let path = format!("school/{section}");
        let result = call(&db, &path, None, token, 200).await;
        if section == "rooms" {
            assert!(result["rooms"].is_array());
        } else {
            assert!(result.is_array());
        }
        call(&db, &path, None, second["token"].as_str().unwrap(), 403).await;
    }
    sqlx::query("UPDATE app_session SET school_login=false,school_owner=NULL WHERE account_id=$1")
        .bind(owner)
        .execute(&db)
        .await
        .unwrap();
    let job = call(&db, "school/exams/refresh", Some(json!({})), token, 202).await;
    assert_eq!(
        job,
        call(&db, "school/exams/refresh", Some(json!({})), token, 202).await
    );
    let path = format!("school/jobs/{}/cancel", job["id"]);
    call(&db, &path, Some(json!({})), token, 200).await;
    assert_eq!(
        call(&db, "school/jobs", None, token, 200).await[0]["state"],
        "cancelled"
    );
    sqlx::query("UPDATE school_identity SET active=false WHERE id=$1")
        .bind(id)
        .execute(&db)
        .await
        .unwrap();
    call(&db, "school/profile", None, token, 403).await;
    conditional(&db, token, Some(&tag), 403).await;
    call(&db, "auth/logout", Some(json!({})), token, 200).await;
    conditional(&db, token, Some(&tag), 401).await;
    call(&db, "me", None, token, 401).await;
    let new = call(&db, "auth/login", creds, "", 200).await;
    assert_ne!(first["token"], new["token"]);
    sqlx::query("UPDATE app_session SET expires_at=now() WHERE account_id=$1")
        .bind(owner)
        .execute(&db)
        .await
        .unwrap();
    call(&db, "me", None, new["token"].as_str().unwrap(), 401).await;
}

#[path = "daily_tests.rs"]
mod daily_tests;
#[path = "errand_tests.rs"]
mod errand_tests;
#[path = "experience_tests.rs"]
mod experience_tests;
#[path = "team_tests.rs"]
mod team_tests;
#[path = "share_tests.rs"]
mod share_tests;

async fn feed_state(db: &PgPool, token: &str) -> Value {
    let response = call(db, "campus/sources", None, token, 200).await;
    response["items"]
        .as_array()
        .unwrap()
        .iter()
        .find(|v| v["channel"] == "job")
        .unwrap()["state"]
        .clone()
}
async fn check_job_filters(db: &PgPool, token: &str) {
    sqlx::query(
        r#"UPDATE campus.feed_article SET facts = CASE external_id
        WHEN '1' THEN '{"degrees":["本科","硕士"],"majors":["软件工程","计算机科学与技术"]}'
        WHEN '2' THEN '{"degrees":["硕士"]}'
        WHEN '3' THEN '{"majors":["机械工程"]}'
        WHEN '4' THEN '{"degrees":[],"majors":["专业不限，数学优先，具备良好的学习、执行与协作能力"]}'
        WHEN '5' THEN '{"degrees":["本科"],"majors":[" "]}'
        WHEN '6' THEN '{"degrees":null,"majors":null}'
        WHEN '7' THEN '{"majors":["计算机类"]}'
        ELSE '{}' END::jsonb WHERE channel='job' AND external_id::int BETWEEN 1 AND 7"#,
    )
    .execute(db)
    .await
    .unwrap();
    let options = "campus/job-options";
    call(db, options, None, "", 401).await;
    let before = call(db, options, None, token, 200).await;
    assert_eq!(before["majors"].as_array().unwrap().len(), 4);
    assert_eq!(before["degrees"].as_array().unwrap().len(), 2);
    assert!(
        before["majors"]
            .as_array()
            .unwrap()
            .contains(&json!("软件工程"))
    );
    call(db, "campus/articles?degree=%20", None, token, 400).await;
    call(db, "campus/articles?major=%20", None, token, 400).await;
    let degree = "degree=%E6%9C%AC%E7%A7%91"; // 本科
    let major = "major=%E8%AE%A1%E7%AE%97%E6%9C%BA"; // 计算机
    for single in [degree, major] {
        let page = call(
            db,
            &format!("campus/articles?site=employment&{single}"),
            None,
            token,
            200,
        )
        .await;
        assert_eq!(page["items"].as_array().unwrap().len(), 11);
    }
    let query = format!("site=employment&activeOnly=true&{degree}&{major}");
    let page = call(db, &format!("campus/articles?{query}"), None, token, 200).await;
    let rows = page["items"].as_array().unwrap();
    assert_eq!(rows.len(), 9);
    assert_eq!(rows[0]["title"], "校园招聘1");
    assert_eq!(rows[1]["title"], "校园招聘4");
    let keys = call(
        db,
        &format!("campus/article-versions?{query}"),
        None,
        token,
        200,
    )
    .await;
    assert_eq!(keys["items"].as_array().unwrap().len(), rows.len());
    let titles = "campus/article-titles";
    let lookup = json!({"ids":[rows[0]["id"],rows[0]["id"],uuid::Uuid::nil()]});
    call(db, titles, Some(lookup.clone()), "", 401).await;
    let result = call(db, titles, Some(lookup), token, 200).await;
    assert_eq!(
        result["items"],
        json!([{"id":rows[0]["id"],"revision":keys["items"][0]["revision"],"title":rows[0]["title"]}])
    );
    call(
        db,
        titles,
        Some(json!({"ids":vec![uuid::Uuid::nil();101]})),
        token,
        400,
    )
    .await;
    for (i, row) in rows.iter().enumerate() {
        assert_eq!(keys["items"][i]["id"], row["id"]);
    }
    let next = call(
        db,
        &format!(
            "campus/articles?{query}&limit=1&cursor={}",
            rows[0]["id"].as_str().unwrap()
        ),
        None,
        token,
        200,
    )
    .await;
    assert_eq!(next["items"][0]["title"], "校园招聘4");
    sqlx::query(r#"UPDATE campus.feed_article SET facts='{"degrees":["专科"],"majors":["智能建造","物联网工程（卓越班）"]}'
        WHERE channel='job' AND external_id='1'"#).execute(db).await.unwrap();
    let after = call(db, options, None, token, 200).await;
    assert!(
        after["degrees"]
            .as_array()
            .unwrap()
            .contains(&json!("专科"))
    );
    let majors = after["majors"].as_array().unwrap();
    assert!(majors.contains(&json!("智能建造")));
    assert!(majors.contains(&json!("物联网工程（卓越班）")));
    assert!(!majors.contains(&json!("软件工程")));
    let new = call(
        db,
        "campus/articles?site=employment&degree=%E4%B8%93%E7%A7%91",
        None,
        token,
        200,
    )
    .await;
    assert_eq!(new["items"].as_array().unwrap().len(), 10);
}

async fn check_feed(db: &PgPool, token: &str) {
    sqlx::raw_sql("UPDATE campus.feed_term SET starts=(now() AT TIME ZONE 'Asia/Shanghai')::date-10,
        ends=(now() AT TIME ZONE 'Asia/Shanghai')::date+10;
        UPDATE campus.feed_source SET enabled=true,approval='test',allowed_until=now()+interval '1 day',
        next_check=now()+interval '1 hour' WHERE channel='job';
        INSERT INTO campus.feed_article(school,site,channel,external_id,term_start,published,title,publisher,link,facts,expires)
        SELECT school,site,channel,i::text,starts,today-i,'校园招聘'||i,'某单位','https://job.hitwh.edu.cn/','{}',now()+interval '1 hour'
        FROM campus.feed_access CROSS JOIN generate_series(-1,11) i WHERE channel='job';
        UPDATE campus.feed_source SET checked_at=now(),success_term=(SELECT starts FROM campus.feed_term),had_items=true WHERE channel='job';")
        .execute(db).await.unwrap();
    assert_eq!(feed_state(db, token).await, "ready");
    let page = call(db, "campus/articles?channel=job&limit=1", None, token, 200).await;
    assert_eq!(page["items"][0]["title"], "校园招聘0");
    let id = page["nextCursor"].as_str().unwrap();
    let path = format!("campus/articles/{id}");
    assert_eq!(call(db, &path, None, token, 200).await["id"], id);
    let next = call(
        db,
        &format!("campus/articles?cursor={id}&q=%E6%8B%9B&publisher=%E5%8D%95"),
        None,
        token,
        200,
    )
    .await;
    assert_eq!(next["items"].as_array().unwrap().len(), 11);
    assert_eq!(next["items"][0]["title"], "校园招聘1");
    assert!(next["nextCursor"].is_null());
    let today: String =
        sqlx::query_scalar("SELECT today::text FROM campus.feed_access WHERE channel='job'")
            .fetch_one(db)
            .await
            .unwrap();
    let filtered = call(
        db,
        &format!("campus/articles?from={today}&to={today}"),
        None,
        token,
        200,
    )
    .await;
    assert_eq!(filtered["items"].as_array().unwrap().len(), 1);
    sqlx::query(r#"UPDATE campus.feed_article SET active_until=(now() AT TIME ZONE 'Asia/Shanghai')-interval '1 hour', facts='{"positions":["Rust"]}'::jsonb WHERE channel='job' AND external_id='0'"#).execute(db).await.unwrap();
    let active = call(
        db,
        "campus/articles?site=employment&activeOnly=true",
        None,
        token,
        200,
    )
    .await;
    assert_eq!(active["items"].as_array().unwrap().len(), 11);
    let keys = call(
        db,
        "campus/article-versions?site=employment&q=rust",
        None,
        token,
        200,
    )
    .await;
    assert_eq!(keys["items"].as_array().unwrap().len(), 1);
    assert_eq!(
        keys["items"][0],
        json!({"id":id,"revision":1,"channel":"job"})
    );
    check_job_filters(db, token).await;
    call(db, "campus/articles?site=unknown", None, token, 400).await;
    let empty = call(db, "campus/articles?site=today", None, token, 200).await;
    assert_eq!(empty["items"], json!([]));
    sqlx::query(
        "UPDATE campus.feed_article SET body='招聘正文' WHERE channel='job' AND external_id='0'",
    )
    .execute(db)
    .await
    .unwrap();
    assert_eq!(call(db, &path, None, token, 200).await["body"], "招聘正文");
    assert!(
        call(db, "campus/articles?channel=job&limit=1", None, token, 200).await["items"][0]
            .get("body")
            .is_none()
    );
    sqlx::raw_sql("UPDATE campus.feed_source SET enabled=true,approval='test',allowed_until=now()+interval '1 day' WHERE channel='notice';
    INSERT INTO campus.feed_article(school,site,channel,external_id,term_start,published,title,link,body,facts,expires)
        SELECT school,site,channel,'test',starts,today,'通知','https://today.hitwh.edu.cn/',repeat('段落',300),'{}',now()+interval '1 day' FROM campus.feed_access WHERE channel='notice'").execute(db).await.unwrap();
    let notice = call(db, "campus/articles?site=today", None, token, 200).await["items"][0].clone();
    assert!(notice.get("body").is_none());
    let url = format!("campus/articles/{}", notice["id"].as_str().unwrap());
    assert_eq!(
        call(db, &url, None, token, 200).await["body"],
        "段落".repeat(300)
    );
    sqlx::query("UPDATE campus.feed_source SET enabled=false WHERE channel='notice'")
        .execute(db)
        .await
        .unwrap();
    call(db, &url, None, token, 404).await;
    sqlx::query("UPDATE campus.feed_source SET last_error='timeout' WHERE channel='job'")
        .execute(db)
        .await
        .unwrap();
    call(db, &path, None, token, 200).await;
    assert_eq!(feed_state(db, token).await, "failed");
    sqlx::query("UPDATE campus.feed_source SET last_error=NULL WHERE channel='job'")
        .execute(db)
        .await
        .unwrap();
    sqlx::query("UPDATE campus.feed_article SET published=(now() AT TIME ZONE 'Asia/Shanghai')::date-interval '7 months 1 day' WHERE channel='job'")
        .execute(db)
        .await
        .unwrap();
    call(db, &path, None, token, 404).await;
    assert_eq!(feed_state(db, token).await, "expired");
    assert_eq!(
        call(db, "campus/job-options", None, token, 200).await,
        json!({"degrees":[],"majors":[]})
    );
    sqlx::query("UPDATE campus.feed_source SET had_items=false WHERE channel='job'")
        .execute(db)
        .await
        .unwrap();
    assert_eq!(feed_state(db, token).await, "empty");
    sqlx::query("UPDATE campus.feed_source SET enabled=false WHERE channel='job'")
        .execute(db)
        .await
        .unwrap();
    assert_eq!(
        call(db, "campus/articles", None, token, 200).await["items"],
        json!([])
    );
}

#[tokio::test]
async fn friendship_rejects_unauthenticated_requests() {
    let db = PgPool::connect_lazy("postgres://localhost/aihelper_test").unwrap();
    call(&db, "friendship/status", None, "", 401).await;
}

async fn conditional(db: &PgPool, token: &str, tag: Option<&str>, status: u16) -> Option<String> {
    let mut request = Request::builder()
        .uri("/api/v1/campus/sources")
        .header("authorization", format!("Bearer {token}"));
    if let Some(tag) = tag {
        request = request.header("if-none-match", tag);
    }
    let resp = api(db.clone())
        .oneshot(request.body(Body::empty()).unwrap())
        .await
        .unwrap();
    assert_eq!(resp.status(), status);
    let result = resp
        .headers()
        .get("etag")
        .map(|v| v.to_str().unwrap().to_owned());
    if status == 304 {
        assert_eq!(result.as_deref(), tag);
        assert!(to_bytes(resp.into_body(), 0).await.unwrap().is_empty());
    }
    result
}
#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn notices_read_scope_and_state() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    super::init(&db).await.unwrap();
    let register =
        |username: &str| Some(json!({"username":username,"password":"fixture-password-A"}));
    let me = call(&db, "auth/register", register("readera"), "", 200).await;
    let other = call(&db, "auth/register", register("readerb"), "", 200).await;
    let token = me["token"].as_str().unwrap();
    let stranger = other["token"].as_str().unwrap();
    let id:String=sqlx::query_scalar("WITH n AS (INSERT INTO management.notice(actor,title,body,audience)
 VALUES('test','title','text',jsonb_build_object('mode','all')) RETURNING id)
 INSERT INTO management.notice_recipient(notice,account) SELECT id,$1 FROM n RETURNING notice::text")
 .bind(sqlx::query_scalar::<_,i64>("SELECT id FROM app_account WHERE username='readera'").fetch_one(&db).await.unwrap())
 .fetch_one(&db).await.unwrap();
    // 好物互动仅本人可见，服务端不得返回评论原文。
    sqlx::raw_sql("INSERT INTO sharing.temporary_access(account_id,school,expires_at)
        SELECT id,'hitwh',now()+interval '1 hour' FROM app_account WHERE username IN ('readera','readerb');
      INSERT INTO sharing.member(account) SELECT id FROM app_account WHERE username IN ('readera','readerb');
      WITH p AS (INSERT INTO sharing.post(school,author,tab,category,title,cents,price_type,link,place,body,tried)
       SELECT 'hitwh',id,'goods','test','title',1,'item','','','',true FROM app_account WHERE username='readera' RETURNING id)
      INSERT INTO sharing.comment(post,author,body) SELECT p.id,a.id,'fixture-private' FROM p,app_account a WHERE a.username='readerb';")
      .execute(&db).await.unwrap();
    let path = "notices";
    assert_eq!(
        call(&db, path, None, token, 200).await["activities"][0]["type"],
        "share"
    );
    assert_eq!(
        call(&db, path, None, stranger, 200).await["activities"],
        json!([])
    );
    call(&db, path, None, "", 401).await;
    assert_eq!(
        call(&db, path, None, stranger, 200).await["items"],
        json!([])
    );
    let send = |action: &str| Some(json!({"ids":[id],"action":action}));
    call(&db, "notices/state", send("read"), stranger, 200).await;
    call(&db, "notices/state", send("delivered"), token, 200).await;
    assert_eq!(
        call(&db, path, None, token, 200).await["items"][0]["read"],
        false
    );
    call(&db, "notices/state", send("read"), token, 200).await;
    assert_eq!(
        call(&db, path, None, token, 200).await["items"][0]["read"],
        true
    );
    call(&db, "notices/state", send("delete"), token, 200).await;
    assert_eq!(
        call(&db, path, None, token, 200).await["items"][0]["body"],
        ""
    );
    call(
        &db,
        "notices/state",
        Some(json!({"ids":[],"action":"targeting-off"})),
        token,
        200,
    )
    .await;
    assert_eq!(call(&db, path, None, token, 200).await["targeting"], false);
    for action in ["favorite", "delete", "read"] {
        call(
            &db,
            "message-states",
            Some(json!({"keys":["a".repeat(64)],"action":action})),
            token,
            200,
        )
        .await;
    }
    let states = call(&db, "message-states", None, token, 200).await;
    assert_eq!(states["items"][0]["deleted"], true);
    assert_eq!(states["items"][0]["favorite"], false);
    assert_eq!(
        call(&db, "message-states", None, stranger, 200).await["items"],
        json!([])
    );
    // 不让通知测试的 1 分钱好物进入下一项分享筛选测试。
    sqlx::query("DELETE FROM sharing.post WHERE author=(SELECT id FROM app_account WHERE username='readera')")
        .execute(&db).await.unwrap();
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn student_registration_and_account_login() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    super::init(&db).await.unwrap();
    let app = super::student_api(
        super::auth::Accounts::new(db.clone(), true),
        super::market::Market::offline(db),
        false,
    );
    for (path, status) in [("register", 200), ("register", 409), ("login", 200)] {
        let req = Request::post(format!("/student/api/v1/auth/{path}"))
            .header("content-type", "application/json")
            .body(Body::from(
                json!({"username":"student-test","password":"fixture-password-X"}).to_string(),
            ))
            .unwrap();
        let reply = app.clone().oneshot(req).await.unwrap();
        assert_eq!(reply.status(), status);
        if status == 200 {
            let body = to_bytes(reply.into_body(), 65536).await.unwrap();
            let session: Value = serde_json::from_slice(&body).unwrap();
            let req = Request::get("/student/api/v1/me")
                .header(
                    "authorization",
                    format!("Bearer {}", session["token"].as_str().unwrap()),
                )
                .body(Body::empty())
                .unwrap();
            assert_eq!(app.clone().oneshot(req).await.unwrap().status(), 200);
        }
    }
}

#[test]
fn https_listener_is_private_outside_linux_containers() {
    use std::net::Ipv4Addr;
    assert_eq!(super::origin_host(false, true).unwrap(), Ipv4Addr::LOCALHOST);
    assert!(super::origin_host(false, false).is_err());
    assert!(super::origin_host(true, true).is_err());
    if cfg!(target_os = "linux") {
        assert_eq!(super::origin_host(true, false).unwrap(), Ipv4Addr::UNSPECIFIED);
    } else {
        assert!(super::origin_host(true, false).is_err());
    }
}
