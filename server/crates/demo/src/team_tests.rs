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
        call(&db, "teams", None, &token, 403).await;
        sqlx::query("INSERT INTO school_identity(school,student,profile_id,account_id) VALUES('hitwh',$1,uuidv7(),$2)").bind(&user).bind(id).execute(&db).await.unwrap();
        let home = call(&db, "teams?view=home", None, &token, 200).await;
        assert_eq!(home["templates"].as_object().unwrap().len(), 4);
        assert_eq!(home["mine"]["waiting"], 0);
        assert!(home.get("posts").is_none() && home.get("requests").is_none());
        sqlx::query("INSERT INTO academic.students(owner,scope,item,data) SELECT id,'profile','profile',jsonb_build_object('学院',$2::text,'年级','2025') FROM school_identity WHERE account_id=$1")
            .bind(id).bind(if i==3{"组队丙"}else{"组队甲"}).execute(&db).await.unwrap();
        tokens.push(token)
    }
    let x = "teams";
    let captain = &tokens[0];
    let make = json!({"op":"create","colleges":[],"info":{"kind":"运动","fields":["羽毛球","体育馆","进阶","休闲","自带装备"],"capacity":2,"start":2100000000,"deadline":2099999000,"end":2100003000,"custom":"","note":""}});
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
    let apply = json!({"op":"apply","id":id,"consent":true,"role":"接应","experience":"有","note":"准备好了"});
    for token in &tokens[1..3] {
        let view = call(&db, &path, None, token, 200).await;
        assert!(view["team"]["members"].is_null() && view["pin"].is_null());
        call(&db, x, Some(apply.clone()), token, 200).await;
        call(&db, x, Some(apply.clone()), token, 409).await;
    }
    let home = call(&db, "teams?view=home", None, captain, 200).await;
    assert_eq!(home["mine"]["waiting"], 2);
    assert_eq!(home["items"][0]["byline"]["nickname"], "校园同学");
    assert!(home["items"][0].get("captain").is_none());
    assert!(!home.to_string().contains("集合地点"));
    let other = call(&db, "teams?view=home", None, &tokens[1], 200).await;
    assert_eq!(other["mine"]["waiting"], 0);
    assert_eq!(home["items"], other["items"]);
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
    assert_eq!(members["team"]["members"][0]["nickname"], "校园同学");
    let board = call(&db, &path, None, who, 200).await;
    assert_eq!(board["posts"].as_array().unwrap().len(), 1);
    assert_eq!(board["posts"][0]["byline"]["nickname"], "校园同学");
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
    let org:uuid::Uuid=sqlx::query_scalar("INSERT INTO campus.event_org(name,account) SELECT '组队测试组织',id FROM app_account WHERE username='fixture-team-0' RETURNING id").fetch_one(&db).await.unwrap();
    let mut official = custom.clone();
    official["orgId"] = json!(org);
    call(&db, x, Some(official.clone()), who, 403).await;
    let posted = call(&db, x, Some(official.clone()), captain, 200).await;
    assert_eq!(posted["pending"], false);
    let org_url = format!("teams?id={}", posted["id"].as_str().unwrap());
    assert_eq!(
        call(&db, &org_url, None, who, 200).await["team"]["byline"]["orgVerified"],
        true
    );
    sqlx::query("UPDATE campus.event_org SET active=false WHERE id=$1")
        .bind(org)
        .execute(&db)
        .await
        .unwrap();
    call(&db, x, Some(official.clone()), captain, 403).await;
    official["op"] = json!("edit");
    official["id"] = posted["id"].clone();
    official.as_object_mut().unwrap().remove("orgId");
    call(&db, x, Some(official), captain, 403).await;
    let old = call(&db, &org_url, None, who, 200).await;
    assert_eq!(old["team"]["byline"]["nickname"], "组队测试组织");
    assert_eq!(old["team"]["byline"]["orgVerified"], false);
    let pending = call(&db, x, Some(custom), captain, 200).await;
    assert_eq!(pending["pending"], true);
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
    let mut course = json!({"op":"create","colleges":["组队甲","组队乙"],"info":{"kind":"课设","fields":["软件工程","前端","线上协作","不限专业"],"capacity":3,"deadline":2099900000,"start":2100000000,"end":2100001000,"note":"","custom":""}});
    sqlx::raw_sql("INSERT INTO campus.schools(code,name) VALUES('hitwh','哈尔滨工业大学（威海）') ON CONFLICT DO NOTHING; WITH sc AS (INSERT INTO campus.campuses(school,name) VALUES('hitwh','组队测试校区') RETURNING id)
      INSERT INTO campus.colleges(campus,name) SELECT id,unnest(ARRAY['组队甲','组队乙']) FROM sc;")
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
    sqlx::query("UPDATE school_identity SET active=false WHERE account_id=(SELECT account_id FROM app_session WHERE digest=$1)").bind(crate::auth::digest(who)).execute(&db).await.unwrap();
    call(&db, &lookup, None, who, 403).await;
    call(&db, &format!("teams?id={team_id}"), None, who, 403).await;
}
