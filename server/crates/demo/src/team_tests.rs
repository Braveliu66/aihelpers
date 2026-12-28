use super::*;

#[tokio::test]
async fn teams_require_auth() {
    let db = PgPool::connect_lazy("postgres://localhost/aihelper_test").unwrap();
    call(&db, "teams", None, "", 401).await;
}
#[tokio::test]
#[ignore = "isolated database"]
async fn teams_lifecycle() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let mut tokens = vec![];
    for i in 0..4 {
        let user = format!("fixture-team-{i}");
        let token = crate::auth::token();
        let id: i64 =
            sqlx::query_scalar("INSERT INTO app_account(username) VALUES($1) RETURNING id")
                .bind(&user)
                .fetch_one(&db)
                .await
                .unwrap();
        sqlx::query("INSERT INTO app_session(digest,account_id) VALUES($1,$2)")
            .bind(crate::auth::digest(&token))
            .bind(id)
            .execute(&db)
            .await
            .unwrap();
        sqlx::query("INSERT INTO school_identity(school,student,profile_id,account_id) VALUES('hitwh',$1,uuidv7(),$2)").bind(&user).bind(id).execute(&db).await.unwrap();
        call(&db, "teams", None, &token, 403).await;
        sqlx::query("INSERT INTO academic.enrollment_verification(account,subject,checked_at,valid_until,enrolled,college,grade) SELECT account,subject,now(),now()+interval '1 hour',true,$2,'2025' FROM academic.verification_subject WHERE account=$1").bind(id).bind(if i==3{"丙"}else{"甲"}).execute(&db).await.unwrap();
        tokens.push(token)
    }
    let x = "teams";
    let captain = &tokens[0];
    let profile = json!({"nickname":"小树","avatar":""});
    let make = json!({"op":"create","colleges":[],"profile":profile,"info":{"kind":"运动","fields":["羽毛球","体育馆","进阶","休闲","自带装备"],"capacity":2,"start":2100000000,"deadline":2099999000,"end":2100003000,"custom":"","note":""}});
    let team = call(&db, x, Some(make.clone()), captain, 200).await;
    let id = &team["id"];
    let path = format!("teams?id={}", id.as_str().unwrap());
    let chat = format!("{path}&view=chat");
    for kind in ["chat", "board", "pin"] {
        let msg = json!({"op":kind,"id":id,"body":"集合地点","nonce":uuid::Uuid::new_v4()});
        for _ in 0..2 {
            call(&db, x, Some(msg.clone()), captain, 200).await;
        }
    }
    let apply = json!({"op":"apply","id":id,"profile":profile,"consent":true,"role":"接应","experience":"有","note":"准备好了"});
    for token in &tokens[1..3] {
        let view = call(&db, &path, None, token, 200).await;
        assert!(view["team"]["members"].is_null() && view["pin"].is_null());
        call(&db, x, Some(apply.clone()), token, 200).await;
        call(&db, x, Some(apply.clone()), token, 409).await;
    }
    let view = call(&db, &path, None, captain, 200).await;
    let queue = call(
        &db,
        &format!("{path}&view=requests&offset=1"),
        None,
        captain,
        200,
    )
    .await;
    assert_eq!(queue["team"]["requests"].as_array().unwrap().len(), 1);
    assert_eq!(queue["team"]["waiting"], 2);
    let quiet = call(&db, &format!("{path}&view=board"), None, captain, 200).await;
    assert!(quiet["team"]["requests"].is_null());
    let req = &view["team"]["requests"];
    assert_eq!(req[0]["grade"], "2025");
    let accept = |i: usize| json!({"op":"accept","id":id,"target":req[i]["id"]});
    let post = |i| {
        let v = accept(i);
        let api = api(db.clone());
        async move {
            api.oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/teams")
                    .header("content-type", "application/json")
                    .header("authorization", format!("Bearer {captain}"))
                    .body(Body::from(v.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap()
            .status()
            .as_u16()
        }
    };
    let (a, b) = tokio::join!(post(0), post(1));
    assert!(matches!((a, b), (200, 409) | (409, 200)));
    let (win, other) = if a == 200 { (1, 2) } else { (2, 1) };
    let who = &tokens[win];
    assert_eq!(call(&db, &chat, None, who, 200).await["posts"], json!([]));
    let members = call(&db, &format!("{path}&view=members"), None, who, 200).await;
    assert_eq!(members["team"]["members"][0]["nickname"], "小树");
    let board = call(&db, &path, None, who, 200).await;
    assert_eq!(board["posts"].as_array().unwrap().len(), 1);
    assert_eq!(board["pin"]["body"], "集合地点");
    call(
        &db,
        x,
        Some(json!({"op":"chat","id":id,"nonce":uuid::Uuid::new_v4(),"body":"新的消息"})),
        captain,
        200,
    )
    .await;
    assert_eq!(
        call(&db, &chat, None, who, 200).await["posts"][0]["body"],
        "新的消息"
    );
    call(&db, x, Some(json!({"op":"leave","id":id})), who, 200).await;
    assert!(call(&db, &path, None, who, 200).await["pin"].is_null());
    call(&db, x, Some(accept(other - 1)), captain, 200).await;
    call(&db, x, Some(json!({"op":"end","id":id})), captain, 200).await;
    call(&db, &path, None, who, 404).await;
    call(&db, &path, None, &tokens[other], 200).await;
    call(
        &db,
        x,
        Some(json!({"op":"board","id":id,"nonce":uuid::Uuid::new_v4(),"body":"已关闭"})),
        captain,
        409,
    )
    .await;
    sqlx::query("UPDATE teams.room SET finish=0 WHERE id=$1::text::uuid")
        .bind(id.as_str().unwrap())
        .execute(&db)
        .await
        .unwrap();
    call(&db, &path, None, captain, 404).await;
    let mut custom = make;
    call(&db, "teams?view=mine", None, captain, 200).await;
    call(&db, "teams?view=setup", None, captain, 200).await;
    call(&db, "teams?view=alerts", None, captain, 200).await;
    custom["info"]["note"] = json!("周末约球");
    let pending = call(&db, x, Some(custom), captain, 200).await;
    let url = format!("teams?id={}", pending["id"].as_str().unwrap());
    call(&db, &url, None, who, 404).await;
    let ok: bool = sqlx::query_scalar(
        "SELECT teams.moderate(version,'approve','ok') FROM teams.room WHERE id=$1::text::uuid",
    )
    .bind(pending["id"].as_str().unwrap())
    .fetch_one(&db)
    .await
    .unwrap();
    assert!(ok);
    call(&db, &url, None, who, 200).await;
    let team_id = pending["id"].as_str().unwrap();
    let mut course = json!({"op":"create","colleges":["组队甲","组队乙"],"profile":profile,"info":{"kind":"课设","fields":["软件工程","前端","线上协作","不限专业"],"capacity":3,"deadline":2099900000,"start":2100000000,"end":2100001000,"note":"","custom":""}});
    sqlx::raw_sql("WITH sc AS (INSERT INTO campus.campuses(school,name) VALUES('hitwh','组队测试校区') RETURNING id)
      INSERT INTO campus.colleges(campus,name) SELECT id,unnest(ARRAY['组队甲','组队乙']) FROM sc;
      UPDATE academic.enrollment_verification v SET college=CASE WHEN a.username='fixture-team-3' THEN '组队丙' ELSE '组队甲' END FROM app_account a WHERE a.id=v.account AND a.username LIKE 'fixture-team-%';")
      .execute(&db).await.unwrap();
    let scoped = call(&db, x, Some(course.clone()), captain, 200).await;
    let room = scoped["id"].as_str().unwrap();
    let lookup = format!("teams?id={room}");
    call(&db, &lookup, None, who, 200).await;
    let outsider = &tokens[3];
    call(&db, &lookup, None, outsider, 404).await;
    let list = call(&db, "teams?kind=课设", None, who, 200).await;
    assert_eq!(list["items"][0]["id"], room);
    assert_eq!(
        call(&db, "teams?kind=课设", None, outsider, 200).await["items"],
        json!([])
    );
    let mut join = apply.clone();
    join["id"] = json!(room);
    call(&db, x, Some(join.clone()), outsider, 409).await;
    call(&db, x, Some(join.clone()), who, 200).await;
    let request = call(&db, &lookup, None, who, 200).await["team"]["requested"].clone();
    call(
        &db,
        x,
        Some(json!({"op":"withdraw","id":room,"target":request})),
        who,
        200,
    )
    .await;
    call(
        &db,
        x,
        Some(json!({"op":"accept","id":room,"target":request})),
        captain,
        409,
    )
    .await;
    course["colleges"] = json!([]);
    course["info"]["kind"] = json!("拼车");
    course["info"]["fields"] = json!(["学校", "威海站", "轻装", "准时出发"]);
    let ride = call(&db, x, Some(course), captain, 200).await;
    let ride_id = ride["id"].as_str().unwrap();
    let ride_url = format!("teams?id={ride_id}");
    join["id"] = json!(ride_id);
    call(&db, x, Some(join), who, 200).await;
    let request = call(&db, &ride_url, None, who, 200).await["team"]["requested"].clone();
    call(
        &db,
        x,
        Some(json!({"op":"accept","id":ride_id,"target":request})),
        captain,
        200,
    )
    .await;
    call(
        &db,
        x,
        Some(json!({"op":"pin","id":ride_id,"nonce":uuid::Uuid::new_v4(),"body":"集合点专用测试"})),
        captain,
        200,
    )
    .await;
    assert!(
        !call(&db, &ride_url, None, outsider, 200)
            .await
            .to_string()
            .contains("集合点专用测试")
    );
    let inside = call(&db, &ride_url, None, who, 200).await;
    let seq = &inside["pin"]["seq"];
    call(
        &db,
        x,
        Some(json!({"op":"confirm","seq":seq,"id":ride_id})),
        who,
        200,
    )
    .await;
    call(&db, x, Some(json!({"op":"mute","id":ride_id})), who, 200).await;
    call(
        &db,
        x,
        Some(json!({"op":"report","id":ride_id,"seq":seq,"reason":"测试举报"})),
        who,
        200,
    )
    .await;
    let inside = call(&db, &ride_url, None, who, 200).await;
    assert_eq!(inside["team"]["muted"], true);
    assert_eq!(inside["team"]["confirmed"], true);
    call(
        &db,
        x,
        Some(json!({"op":"transfer","id":ride_id,"target":inside["me"]})),
        captain,
        200,
    )
    .await;
    call(
        &db,
        x,
        Some(json!({"op":"handover","id":ride_id})),
        who,
        200,
    )
    .await;
    let outside = call(&db, &ride_url, None, captain, 200).await;
    assert_eq!(outside["team"]["leader"], false);
    call(
        &db,
        x,
        Some(json!({"op":"remove","id":ride_id,"target":outside["me"]})),
        who,
        200,
    )
    .await;
    assert!(call(&db, &ride_url, None, captain, 200).await["pin"].is_null());
    let reports: Vec<Value> = sqlx::query_scalar(include_str!("../../admin/src/teams.sql"))
        .bind("reports")
        .bind(0i64)
        .fetch_all(&db)
        .await
        .unwrap();
    assert_eq!(reports[0]["body"], "集合点专用测试");
    let ok: bool = sqlx::query_scalar("SELECT teams.moderate($1::text::uuid,'hide','测试')")
        .bind(reports[0]["id"].as_str().unwrap())
        .fetch_one(&db)
        .await
        .unwrap();
    assert!(ok);
    call(&db, &ride_url, None, who, 404).await;
    sqlx::query("UPDATE academic.enrollment_verification SET valid_until=now() WHERE account=(SELECT account_id FROM app_session WHERE digest=$1)").bind(crate::auth::digest(who)).execute(&db).await.unwrap();
    call(&db, &lookup, None, who, 403).await;
    call(&db, &format!("teams?id={team_id}"), None, who, 403).await;
}
