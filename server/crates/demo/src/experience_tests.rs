use super::*;
use crate::auth::{digest, token};

#[tokio::test]
async fn experiences_require_auth() {
    let db = PgPool::connect_lazy("postgres://localhost/aihelper_test").unwrap();
    call(&db, "experiences", None, "", 401).await;
}

async fn user(db: &PgPool, name: &str, bound: bool) -> String {
    let key = token();
    let id: i64 = sqlx::query_scalar("INSERT INTO app_account(username) VALUES($1) RETURNING id")
        .bind(name)
        .fetch_one(db)
        .await
        .unwrap();
    sqlx::query("INSERT INTO app_session(digest,account_id) VALUES($1,$2)")
        .bind(digest(&key))
        .bind(id)
        .execute(db)
        .await
        .unwrap();
    if bound {
        sqlx::query("INSERT INTO school_identity(school,student,profile_id,account_id) VALUES('hitwh',$1,uuidv7(),$2)").bind(name).bind(id).execute(db).await.unwrap();
    }
    key
}

async fn moderate(db: &PgPool, id: &Value, decision: &str) -> bool {
    sqlx::query_scalar("SELECT experience.moderate($1::text::uuid,$2,'admin','测试')")
        .bind(id.as_str().unwrap())
        .bind(decision)
        .fetch_one(db)
        .await
        .unwrap()
}
#[tokio::test]
#[ignore = "isolated database"]
async fn experience_archive_needs_latest_discussion() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let x = "experiences";
    let owner = user(&db, "fixture-exp-a", true).await;
    let peer = user(&db, "fixture-exp-b", true).await;
    let other = user(&db, "fixture-exp-c", false).await;
    call(&db, x, None, &other, 403).await;
    let question=call(&db,x,Some(json!({"op":"submit","kind":"help","title":"如何选课","body":"求助","categories":["其他","选课学习"]})),&owner,200).await;
    let id = &question["id"];
    let path = format!("experiences?id={}", id.as_str().unwrap());
    call(&db, &path, None, &peer, 404).await;
    assert!(moderate(&db, &question["version"], "approve").await);
    assert!(!moderate(&db, &question["version"], "approve").await);
    call(
        &db,
        x,
        Some(json!({"op":"reply","id":id,"body":"先看时间"})),
        &peer,
        200,
    )
    .await;
    let view = call(&db, &path, None, &owner, 200).await;
    let rid = &view["items"][0]["replies"][0]["id"];
    let solve = json!({"op":"solve","id":id,"reply":rid,"enabled":true});
    call(&db, x, Some(solve.clone()), &peer, 400).await;
    assert_eq!(
        call(&db, x, Some(solve.clone()), &owner, 200).await["prompt"],
        true
    );
    assert_eq!(
        call(&db, x, Some(solve), &owner, 200).await["prompt"],
        false
    );
    let view = call(&db, &path, None, &owner, 200).await;
    let rev = &view["items"][0]["revision"];
    let device = uuid::Uuid::new_v4();
    let draft = json!({"op":"submit","kind":"story","source":id,"device":device,"revision":rev,"version":question["version"],"title":"选课经验","body":"先核对安排","categories":["选课学习"]});
    let story = call(&db, x, Some(draft.clone()), &owner, 200).await;
    assert_eq!(
        call(&db, x, Some(draft), &owner, 200).await["id"],
        story["id"]
    );
    call(
        &db,
        x,
        Some(json!({"op":"reply","id":id,"body":"补充","reply":rid})),
        &peer,
        200,
    )
    .await;
    assert!(moderate(&db, &story["version"], "approve").await);
    let view = call(&db, &path, None, &owner, 200).await;
    let mut ack =
        json!({"op":"confirm","id":story["id"],"source":id,"device":device,"revision":rev});
    call(&db, x, Some(ack.clone()), &owner, 409).await;
    ack["revision"] = view["items"][0]["revision"].clone();
    call(&db, x, Some(ack.clone()), &peer, 404).await;
    assert_eq!(
        call(&db, x, Some(ack.clone()), &owner, 200).await["finished"],
        true
    );
    call(&db, x, Some(ack), &owner, 200).await;
    call(&db, &path, None, &owner, 404).await;
    let items = call(&db, x, None, &peer, 200).await;
    assert!(
        items["items"]
            .as_array()
            .unwrap()
            .iter()
            .any(|p| p["id"] == story["id"])
    );
    assert_eq!(
        call(&db, "experiences/me", None, &owner, 200).await["archives"][0]["finished"],
        true
    );
}

#[tokio::test]
#[ignore = "isolated database"]
async fn experience_college_review_and_reports() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let x = "experiences";
    let a = user(&db, "fixture-xp-owner", true).await;
    let b = user(&db, "fixture-xp-student", true).await;
    let other = user(&db, "fixture-xp-outside", true).await;
    sqlx::raw_sql("INSERT INTO campus.schools VALUES('hitwh','测试') ON CONFLICT DO NOTHING;
 INSERT INTO campus.campuses(school,name) VALUES('hitwh','测试学院校区');
 INSERT INTO campus.colleges(campus,name) SELECT id,unnest(ARRAY['甲','乙']) FROM campus.campuses WHERE name='测试学院校区';
 INSERT INTO campus.majors(college,name) SELECT id,'测试方向' FROM campus.colleges WHERE name='甲';
 INSERT INTO campus.classes(major,reported_grade,name) SELECT id,'测试年级','测试班' FROM campus.majors WHERE name='测试方向';
 INSERT INTO academic.enrollments(owner,class_id) SELECT i.id,c.id FROM school_identity i,campus.classes c WHERE i.student='fixture-xp-student' AND c.name='测试班';").execute(&db).await.unwrap();
    let ids:Vec<uuid::Uuid>=sqlx::query_scalar("SELECT c.id FROM campus.colleges c JOIN campus.campuses s ON s.id=c.campus WHERE s.name='测试学院校区'").fetch_all(&db).await.unwrap();
    let mut input = json!({"op":"submit","kind":"story","title":"课程","body":"旧版","categories":["选课学习","其他"],"colleges":ids,"photos":[super::share_tests::picture()]});
    let created = call(&db, x, Some(input.clone()), &a, 200).await;
    let id = &created["id"];
    let view = format!("experiences?id={}", id.as_str().unwrap());
    let admin = include_str!("../../admin/src/experience.sql");
    let queue: Value = sqlx::query_scalar(admin)
        .bind("")
        .bind(created["version"].as_str().unwrap())
        .bind(0_i64)
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(queue["photos"].as_array().unwrap().len(), 1);
    assert!(moderate(&db, &created["version"], "approve").await);
    call(&db, &view, None, &other, 404).await;
    call(&db, &view, None, &b, 404).await;
    let mut setting = json!({"op":"setting","kind":"college","enabled":true});
    call(&db, x, Some(setting.clone()), &b, 200).await;
    let page=call(&db,"experiences?categories=%E9%80%89%E8%AF%BE%E5%AD%A6%E4%B9%A0%2C%E5%85%B6%E4%BB%96&scope=college",None,&b,200).await;
    assert_eq!(page["items"].as_array().unwrap().len(), 1);
    let photo = page["items"][0]["photos"][0].as_str().unwrap();
    let img = format!("experiences/photos/{photo}");
    call(&db, &img, None, &b, 200).await;
    call(&db, &img, None, &other, 404).await;
    input["id"] = id.clone();
    input["body"] = json!("新版");
    input["photos"] = json!([photo]);
    let edit = call(&db, x, Some(input.clone()), &a, 200).await;
    assert_eq!(
        call(&db, &view, None, &b, 200).await["items"][0]["body"],
        "旧版"
    );
    assert!(moderate(&db, &edit["version"], "return").await);
    let draft = call(&db, &format!("{view}&mine=draft"), None, &a, 200).await;
    assert_eq!(draft["items"][0]["state"], "returned");
    let edit = call(&db, x, Some(input), &a, 200).await;
    assert!(moderate(&db, &edit["version"], "approve").await);
    call(&db, &img, None, &b, 404).await;
    for _ in 0..2 {
        call(
            &db,
            x,
            Some(json!({"op":"favorite","id":id,"enabled":true})),
            &b,
            200,
        )
        .await;
    }
    call(
        &db,
        x,
        Some(json!({"op":"reply","id":id,"body":"追问"})),
        &b,
        200,
    )
    .await;
    let v = call(&db, &view, None, &a, 200).await;
    let result = &v["items"][0];
    assert_eq!(result["body"], "新版");
    assert_eq!(result["favorites"], 1);
    let rid = &result["replies"][0]["id"];
    call(
        &db,
        x,
        Some(json!({"op":"report","id":id,"reply":rid,"body":"举报"})),
        &a,
        200,
    )
    .await;
    let report: Value = sqlx::query_scalar(admin)
        .bind("reports")
        .bind("")
        .bind(0_i64)
        .fetch_one(&db)
        .await
        .unwrap();
    assert!(moderate(&db, &report["id"], "hide").await);
    assert_eq!(
        call(&db, &view, None, &b, 200).await["items"][0]["count"],
        0
    );
    setting["enabled"] = json!(false);
    call(&db, x, Some(setting), &b, 200).await;
    call(&db, &view, None, &b, 404).await;
    assert!(
        call(&db, "experiences?mine=favorites", None, &b, 200).await["items"]
            .as_array()
            .unwrap()
            .is_empty()
    );
    call(&db, x, Some(json!({"op":"withdraw","id":id})), &a, 200).await;
    call(&db, &view, None, &a, 404).await;
}

#[tokio::test]
#[ignore = "isolated database"]
async fn temporary_experience_is_account_scoped_and_expires() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let owner = user(&db, "fixture-xp-temporary", false).await;
    let other = user(&db, "fixture-xp-other", false).await;
    let id:i64 = sqlx::query_scalar("UPDATE app_account SET password_hash='test' WHERE username='fixture-xp-temporary' RETURNING id")
        .fetch_one(&db).await.unwrap();
    call(&db, "experiences/me", None, &owner, 403).await;
    sqlx::query("INSERT INTO experience.temporary_access(account_id,school,expires_at) VALUES($1,'hitwh',now()+interval '100 hours')")
        .bind(id).execute(&db).await.unwrap();
    let me = call(&db, "experiences/me", None, &owner, 200).await;
    assert!(me["college"].is_null());
    call(&db, "experiences", None, &other, 403).await;
    call(&db, "shares", None, &owner, 403).await;
    call(&db, "school/profile", None, &owner, 403).await;
    let post = json!({"op":"submit","kind":"story","title":"测试限时权限","body":"体验","categories":["其他"]});
    let created = call(&db, "experiences", Some(post.clone()), &owner, 200).await;
    assert!(moderate(&db, &created["version"], "approve").await);
    let path = format!("experiences?id={}", created["id"].as_str().unwrap());
    call(&db, &path, None, &owner, 200).await;
    sqlx::query("UPDATE experience.temporary_access SET granted_at=now()-interval '100 hours',expires_at=now() WHERE account_id=$1")
        .bind(id).execute(&db).await.unwrap();
    call(&db, &path, None, &owner, 403).await;
    call(&db, "experiences", Some(post), &owner, 403).await;
}

#[tokio::test]
#[ignore = "isolated database"]
async fn verified_organization_story_has_a_fixed_publisher() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let owner = user(&db, "fixture-organization-owner", true).await;
    let peer = user(&db, "fixture-organization-peer", true).await;
    let org:String=sqlx::query_scalar("INSERT INTO campus.event_org(name,account)
        SELECT '模拟公益社',id FROM app_account WHERE username='fixture-organization-owner' RETURNING id::text")
        .fetch_one(&db).await.unwrap();
    let x = "experiences";
    let mut draft = json!({"op":"submit","kind":"story","orgId":org,"title":"报名指南","body":"经验内容","categories":["其他"]});
    call(&db, x, Some(draft.clone()), &peer, 403).await;
    let mut help = draft.clone();
    help["kind"] = json!("help");
    assert_eq!(
        call(&db, x, Some(help), &owner, 200).await["state"],
        "published"
    );
    let published = call(&db, x, Some(draft.clone()), &owner, 200).await;
    assert_eq!(published["state"], "published");
    let path = format!("experiences?id={}", published["id"].as_str().unwrap());
    let item = call(&db, &path, None, &peer, 200).await;
    assert_eq!(item["items"][0]["author"], "模拟公益社");
    assert_eq!(item["items"][0]["orgId"], org);
    draft["id"] = published["id"].clone();
    let mut personal = draft.clone();
    personal.as_object_mut().unwrap().remove("orgId");
    call(&db, x, Some(personal.clone()), &owner, 409).await;
    personal.as_object_mut().unwrap().remove("id");
    let pending = call(&db, x, Some(personal), &owner, 200).await;
    call(
        &db,
        &format!("experiences?id={}", pending["id"].as_str().unwrap()),
        None,
        &peer,
        404,
    )
    .await;
    draft["body"] = json!("组织修订");
    call(&db, x, Some(draft.clone()), &owner, 200).await;
    assert_eq!(
        call(&db, &path, None, &peer, 200).await["items"][0]["body"],
        "组织修订"
    );
    sqlx::query("UPDATE campus.event_org SET active=false WHERE id::text=$1")
        .bind(&org)
        .execute(&db)
        .await
        .unwrap();
    call(&db, x, Some(draft), &owner, 403).await;
    let post = &call(&db, &path, None, &peer, 200).await["items"][0];
    assert_eq!(post["author"], "模拟公益社");
    assert_eq!(post["byline"]["orgVerified"], false);
    let feed = call(&db, "experiences?kind=story", None, &peer, 200).await;
    let card = feed["items"]
        .as_array()
        .unwrap()
        .iter()
        .find(|item| item["id"] == published["id"])
        .unwrap();
    assert_eq!(card["body"], "组织修订");
    assert_eq!(card["byline"]["orgVerified"], false);
    assert!(card.get("_card").is_none());
}
