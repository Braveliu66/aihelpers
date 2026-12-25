use super::*;

#[test]
fn privacy_projection_only_includes_selected_fields() {
    let p = json!({"publicFields":["communication"],"friendship":{"communication":["倾听"],"values":["真诚"]},"sourceCategories":["journal"]});
    assert_eq!(
        portrait::public(&p),
        json!({"friendship":{"communication":["倾听"]}})
    );
    assert_eq!(portrait::public(&json!({})), json!({}));
}

use axum::{
    body::{Body, to_bytes},
    http::Request,
};
use tower::ServiceExt;

async fn request(
    db: &PgPool,
    token: &str,
    method: &str,
    path: &str,
    v: Value,
    status: u16,
) -> Value {
    let req = Request::builder()
        .uri(format!("/api/v1/friendship/{path}"))
        .method(method)
        .header("content-type", "application/json")
        .header("authorization", format!("Bearer {token}"))
        .body(Body::from(v.to_string()))
        .unwrap();
    let res = crate::api(db.clone()).oneshot(req).await.unwrap();
    assert_eq!(res.status().as_u16(), status, "{method} {path}");
    serde_json::from_slice(&to_bytes(res.into_body(), 100000).await.unwrap()).unwrap_or(Value::Null)
}
async fn person(db: &PgPool, gender: &str) -> (i64, String) {
    let token = crate::auth::token();
    let d = crate::auth::digest(&token);
    let id: i64 = sqlx::query_scalar(
        "INSERT INTO app_account(username,school_subject) VALUES(uuidv7()::text,$1) RETURNING id",
    )
    .bind(&d)
    .fetch_one(db)
    .await
    .unwrap();
    sqlx::query("INSERT INTO app_session(account_id,digest,school_login) VALUES($1,$2,true)")
        .bind(id)
        .bind(&d)
        .execute(db)
        .await
        .unwrap();
    assert_eq!(
        request(db, &token, "GET", "status", Value::Null, 200).await["eligible"],
        false
    );
    request(db, &token, "GET", "profile", Value::Null, 403).await;
    sqlx::query("INSERT INTO academic.enrollment_verification(account,subject,checked_at,valid_until,gender,enrolled) VALUES($1,$2,now(),now()+interval '1 day',$3,true)")
   .bind(id).bind(&d).bind(gender).execute(db).await.unwrap();
    (id, token)
}
#[tokio::test]
#[ignore = "uses isolated aihelper_test"]
async fn registration_to_mutual_once() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let (a, ta) = person(&db, "male").await;
    let (b, tb) = person(&db, "female").await;
    sqlx::query("UPDATE academic.enrollment_verification SET grade='2026',college='示例学院' WHERE account=$1").bind(b).execute(&db).await.unwrap();
    let (_, tc) = person(&db, "male").await;
    let status = request(&db, &ta, "GET", "status", Value::Null, 200).await;
    assert_eq!(status["eligible"], true);
    let round = status["roundId"].as_str().unwrap();
    let reg = format!("rounds/{round}/registration");
    let result = format!("rounds/{round}/result");
    for (t, mode, target) in [(&ta, "combined", "female"), (&tb, "partner", "male")] {
        let mut card = request(&db, t, "GET", "profile", Value::Null, 200).await;
        if t == &tb {
            use base64::{Engine, engine::general_purpose::STANDARD};
            for invalid in [
                "https://example.org/photo.jpg",
                "data:image/jpeg;base64,AAAA",
            ] {
                card["avatar"] = json!(invalid);
                request(&db, t, "PUT", "profile", card.clone(), 400).await;
            }
            let mut photo = Vec::new();
            image::codecs::jpeg::JpegEncoder::new(&mut photo)
                .encode_image(&image::RgbImage::new(128, 128))
                .unwrap();
            photo.extend_from_slice(b"private-marker");
            card["avatar"] = json!(format!("data:image/jpeg;base64,{}", STANDARD.encode(photo)));
        }
        card["nickname"] = json!("未审核名字");
        card["intro"] = json!("未审核介绍");
        card["showGrade"] = json!(true);
        card["showCollege"] = json!(true);
        card["gender"] = json!("male");
        request(&db, t, "PUT", "profile", card.clone(), 400).await;
        card.as_object_mut().unwrap().remove("gender");
        request(&db, t, "PUT", "profile", card, 200).await;
        if t == &tb {
            use base64::{Engine, engine::general_purpose::STANDARD};
            let mine = request(&db, t, "GET", "profile", Value::Null, 200).await;
            let jpeg = mine["avatar"]
                .as_str()
                .unwrap()
                .strip_prefix("data:image/jpeg;base64,")
                .unwrap();
            assert!(!STANDARD.decode(jpeg).unwrap().ends_with(b"private-marker"));
            let pending:Value=sqlx::query_scalar("SELECT content FROM friendship.review WHERE account=$1 AND kind='card' AND state='pending'")
                .bind(b).fetch_one(&db).await.unwrap();
            assert_eq!(pending["avatar"], mine["avatar"]);
        }
        let c = request(&db, t, "GET", "questions", Value::Null, 200).await;
        assert_eq!(c["items"].as_array().unwrap().len(), 12);
        request(
            &db,
            t,
            "PUT",
            "answers",
            json!({"version":c["version"],"answers":{"q1":0,"q3":1}}),
            200,
        )
        .await;
        request(
            &db,
            t,
            "PUT",
            "activities",
            json!({"activities":[{"id":"badminton","slots":["6:afternoon"],"level":2,
       "desiredLevel":2,"frequency":2,"goal":"共同进步","longTerm":true,"note":"未审核补充"}]}),
            200,
        )
        .await;
        request(
            &db,
            t,
            "POST",
            "portrait/generate",
            json!({"consent":false}),
            403,
        )
        .await;
        request(
            &db,
            t,
            "PUT",
            "portrait",
            json!({"friendship":{"values":["恶意标签"]}}),
            400,
        )
        .await;
        request(
            &db,
            t,
            "PUT",
            "portrait",
            json!({"friendship":{"values":["真诚"]},"sourceCategories":["journal"]}),
            200,
        )
        .await;
        let body = json!({"mode":mode,"targetGender":target,"allowLowerScore":false,"activityIds":["badminton"],
        "profileRevision":2,"portraitRevision":1,"weeklyAnswer":"未审核回答","confirmDisplay":true});
        for _ in 0..2 {
            request(&db, t, "PUT", &reg, body.clone(), 200).await;
        }
        assert_eq!(request(&db, t, "GET", &reg, Value::Null, 200).await, body);
    }
    request(
        &db,
        &ta,
        "PUT",
        "portrait",
        json!({"revision":1,"friendship":{"values":["真诚"]},"sourceCategories":["journal"]}),
        200,
    )
    .await;
    assert_eq!(
        request(&db, &ta, "GET", &reg, Value::Null, 200).await["portraitRevision"],
        2
    );
    let snapshot: i64 = sqlx::query_scalar(
        "SELECT revision FROM friendship.registration WHERE account=$1 AND round_id=$2::text::date",
    )
    .bind(a)
    .bind(round)
    .fetch_one(&db)
    .await
    .unwrap();
    assert_eq!(snapshot, 2);
    request(&db, &ta, "GET", &result, Value::Null, 404).await;
    sqlx::query("UPDATE friendship.round SET cutoff=now()-interval '1 hour',reveal_at=now()+interval '1 minute' WHERE id=$1::text::date")
    .bind(round).execute(&db).await.unwrap();
    let (one, two) = tokio::join!(rounds::tick(&db), rounds::tick(&db));
    one.unwrap();
    two.unwrap();
    request(&db, &ta, "GET", &result, Value::Null, 404).await;
    sqlx::query("UPDATE friendship.round SET reveal_at=now() WHERE id=$1::text::date")
        .bind(round)
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("UPDATE friendship.match SET reveal_at=now() WHERE round_id=$1::text::date")
        .bind(round)
        .execute(&db)
        .await
        .unwrap();
    // 截止后、揭晓前校方修正性别，原组合不再满足双方偏好。
    sqlx::query("UPDATE academic.enrollment_verification SET gender='male' WHERE account=$1")
        .bind(b)
        .execute(&db)
        .await
        .unwrap();
    rounds::tick(&db).await.unwrap();
    request(&db, &ta, "GET", &result, Value::Null, 404).await;
    request(&db, &tb, "GET", &result, Value::Null, 404).await;
    // 复用同一组虚构数据继续验证正常揭晓。
    sqlx::query("UPDATE academic.enrollment_verification SET gender='female' WHERE account=$1")
        .bind(b)
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("UPDATE friendship.match SET void=false WHERE a=$1 AND b=$2")
        .bind(a)
        .bind(b)
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("UPDATE friendship.round SET state='ready' WHERE id=$1::text::date")
        .bind(round)
        .execute(&db)
        .await
        .unwrap();
    rounds::tick(&db).await.unwrap();
    request(&db, &tc, "GET", "profile", Value::Null, 200).await;
    request(
        &db,
        &tc,
        "PUT",
        "portrait",
        json!({"friendship":{"values":["真诚"]},"sourceCategories":["journal"]}),
        200,
    )
    .await;
    request(
        &db,
        &tc,
        "PUT",
        "portrait",
        json!({"revision":1,"sourceCategories":["journal"]}),
        200,
    )
    .await;
    let empty = request(&db, &tc, "GET", "portrait", Value::Null, 200).await;
    assert_eq!(empty["sourceCategories"], json!([]));
    assert_eq!(empty["revision"], 2);
    let next = request(&db, &tc, "GET", "status", Value::Null, 200).await;
    let nextpath = format!("rounds/{}/registration", next["roundId"].as_str().unwrap());
    request(&db,&tc,"PUT",&nextpath,json!({"mode":"friendship","targetGender":"any","allowLowerScore":false,"profileRevision":1,"portraitRevision":2,"activityIds":[],"weeklyAnswer":"","confirmDisplay":true}),400).await;
    request(&db, &tc, "GET", &result, Value::Null, 404).await;
    let card = request(&db, &ta, "GET", &result, Value::Null, 200).await;
    assert_eq!(card["peer"]["gender"], "female");
    assert_eq!(card["peer"]["avatar"], "avatar_01");
    sqlx::query("UPDATE friendship.profile SET avatar=draft->>'avatar' WHERE account=$1")
        .bind(b)
        .execute(&db)
        .await
        .unwrap();
    let approved = request(&db, &ta, "GET", &result, Value::Null, 200).await;
    assert!(
        approved["peer"]["avatar"]
            .as_str()
            .unwrap()
            .starts_with("data:image/jpeg;base64,")
    );
    assert_eq!(card["resultMode"], "partner");
    assert!(!card.to_string().contains("未审核"));
    assert!(!card.to_string().contains("真诚"));
    assert_eq!(card["peer"]["college"], "示例学院");
    assert_eq!(card["peer"]["grade"], "2026");
    let mut hidden = request(&db, &tb, "GET", "profile", Value::Null, 200).await;
    hidden["showGrade"] = json!(false);
    hidden["showCollege"] = json!(false);
    hidden["avatar"] = json!("avatar_03");
    request(&db, &tb, "PUT", "profile", hidden, 200).await;
    let redacted = request(&db, &ta, "GET", &result, Value::Null, 200).await;
    assert_eq!(redacted["peer"]["avatar"], "avatar_03");
    assert!(redacted["peer"]["college"].is_null() && redacted["peer"]["grade"].is_null());
    assert_eq!(redacted["peer"]["gender"], "female");
    let decision = format!("matches/{}/decision", card["matchId"].as_str().unwrap());
    sqlx::query("UPDATE friendship.match SET expires=now() WHERE a=$1 AND b=$2")
        .bind(a)
        .bind(b)
        .execute(&db)
        .await
        .unwrap();
    request(&db, &ta, "GET", &result, Value::Null, 404).await;
    sqlx::query(
        "UPDATE friendship.match SET expires=now()+interval '72 hours' WHERE a=$1 AND b=$2",
    )
    .bind(a)
    .bind(b)
    .execute(&db)
    .await
    .unwrap();
    request(
        &db,
        &ta,
        "PUT",
        &decision,
        json!({"decision":"decline"}),
        200,
    )
    .await;
    request(&db, &ta, "GET", &result, Value::Null, 404).await;
    // 重置虚构决定，用同一对成员覆盖另一条互选路径。
    sqlx::query("UPDATE friendship.match_member SET decision='pending' WHERE account=$1")
        .bind(a)
        .execute(&db)
        .await
        .unwrap();
    let yes = json!({"decision":"accept"});
    request(&db, &tc, "PUT", &decision, yes.clone(), 404).await;
    request(&db, &ta, "PUT", &decision, yes.clone(), 200).await;
    assert_eq!(
        request(&db, &tb, "GET", &result, Value::Null, 200).await["decision"],
        "pending"
    );
    request(&db, &tb, "PUT", &decision, yes.clone(), 200).await;
    request(&db, &tb, "PUT", &decision, yes, 200).await;
    assert_eq!(
        request(&db, &ta, "GET", "history", Value::Null, 200).await["items"][0]["state"],
        "matched"
    );
    let peer = card["peer"]["publicId"].as_str().unwrap();
    request(
        &db,
        &ta,
        "POST",
        "feedback",
        json!({"rating":5,"matchId":card["matchId"]}),
        200,
    )
    .await;
    request(
        &db,
        &ta,
        "POST",
        "reports",
        json!({"reason":"测试","peer":peer}),
        200,
    )
    .await;
    let relation = format!("relationships/{}", card["matchId"].as_str().unwrap());
    request(&db, &ta, "PUT", &relation, json!({"action":"close"}), 200).await;
    request(&db, &tb, "GET", &result, Value::Null, 404).await;
    assert_eq!(
        request(&db, &ta, "GET", "history", Value::Null, 200).await["items"][0]["state"],
        "expired"
    );
    request(
        &db,
        &ta,
        "PUT",
        &format!("blocks/{peer}"),
        json!({"blocked":true}),
        200,
    )
    .await;
    request(&db, &tb, "GET", &result, Value::Null, 404).await;
    assert!(
        !sqlx::query_scalar::<_, bool>(
            "SELECT active FROM friendship.relationship WHERE a=$1 AND b=$2"
        )
        .bind(a)
        .bind(b)
        .fetch_one(&db)
        .await
        .unwrap()
    );
    sqlx::query("UPDATE academic.enrollment_verification SET valid_until=now() WHERE account=$1")
        .bind(a)
        .execute(&db)
        .await
        .unwrap();
    request(&db, &ta, "GET", "history", Value::Null, 403).await;
    request(&db, &ta, "DELETE", "profile", Value::Null, 200).await;
}
