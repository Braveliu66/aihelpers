use super::*;

#[tokio::test]
async fn errands_require_authorization() {
    let db = PgPool::connect_lazy("postgres://localhost/aihelper_test").unwrap();
    call(&db, "errands", None, "", 401).await;
}

#[tokio::test]
#[ignore = "isolated database"]
async fn errands_from_offer_to_confirmation_and_simultaneous_claims() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let mut people = vec![];
    let x = "errands";
    for i in 0..4 {
        let name = format!("fixture-errand-{i}");
        let token = crate::auth::token();
        let id: i64 =
            sqlx::query_scalar("INSERT INTO app_account(username) VALUES($1) RETURNING id")
                .bind(&name)
                .fetch_one(&db)
                .await
                .unwrap();
        sqlx::query("INSERT INTO app_session(digest,account_id) VALUES($1,$2)")
            .bind(crate::auth::digest(&token))
            .bind(id)
            .execute(&db)
            .await
            .unwrap();
        call(&db, x, None, &token, 403).await;
        sqlx::query("INSERT INTO school_identity(school,student,profile_id,account_id) VALUES('hitwh',$1,uuidv7(),$2)").bind(name).bind(id).execute(&db).await.unwrap();
        people.push((token, id));
    }
    let [owner, a, b, visitor] = std::array::from_fn(|i| people[i].0.as_str());
    let make = |instant| json!({"op":"create","title":"代买一份午饭","body":"帮忙带份面","area":"食堂","category":"代购","reward":300,"budget":1500,"instant":instant,"nonce":uuid::Uuid::new_v4(),"deadline":std::time::UNIX_EPOCH.elapsed().unwrap().as_secs()+3600});
    let mut bad = make(true);
    bad["category"] = json!("辅导");
    call(&db, x, Some(bad), owner, 400).await;
    let create = make(false);
    let job = call(&db, x, Some(create.clone()), owner, 200).await;
    assert_eq!(
        call(&db, x, Some(create), owner, 200).await["id"],
        job["id"]
    );
    let id = job["id"].as_str().unwrap();
    let path = format!("errands?id={id}");
    let approve = |s: String| {
        let db = db.clone();
        async move {
            sqlx::query(
                "UPDATE errands.job SET state='open' WHERE id=$1::text::uuid AND state='pending'",
            )
            .bind(s)
            .execute(&db)
            .await
            .unwrap();
        }
    };
    assert_eq!(call(&db, &path, None, owner, 200).await["state"], "pending");
    call(&db, &path, None, a, 404).await;
    approve(id.to_string()).await;
    let apply = json!({"op":"apply","id":id,"note":"午休顺路"});
    call(&db, x, Some(apply.clone()), owner, 403).await;
    for token in [a, b] {
        call(&db, x, Some(apply.clone()), token, 200).await;
    }
    call(&db, x, Some(apply.clone()), a, 409).await;
    let public = call(&db, &path, None, visitor, 200).await;
    assert!(!public.to_string().contains("午休顺路"));
    assert_eq!(public["budget"], 1500);
    assert_eq!(public["reward"], 300);
    let application = call(&db, &path, None, a, 200).await["myApplication"]["id"].clone();
    assert!(application.is_string());
    let accept = json!({"op":"accept","target":application,"id":id});
    call(&db, x, Some(accept.clone()), b, 403).await;
    call(&db, x, Some(accept), owner, 200).await;
    let msg = json!({"op":"message","id":id,"body":"在食堂东门见","nonce":uuid::Uuid::new_v4()});
    call(&db, x, Some(msg.clone()), b, 403).await;
    for _ in 0..2 {
        call(&db, x, Some(msg.clone()), a, 200).await;
    }
    let detail = call(&db, &path, None, owner, 200).await;
    assert_eq!(detail["messages"].as_array().unwrap().len(), 1);
    assert_eq!(detail["messages"][0]["body"], "在食堂东门见");
    assert!(
        !call(&db, "errands?scope=mine", None, b, 200)
            .await
            .to_string()
            .contains("在食堂东门见")
    );
    let submit = json!({"op":"submit","id":id});
    let complete = json!({"op":"complete","id":id});
    call(&db, x, Some(complete.clone()), owner, 409).await;
    call(&db, x, Some(submit.clone()), owner, 403).await;
    call(&db, x, Some(submit), a, 200).await;
    call(&db, x, Some(complete), owner, 200).await;
    assert_eq!(call(&db, &path, None, a, 200).await["state"], "done");
    call(&db, x, Some(msg), a, 409).await;

    let fast = call(&db, x, Some(make(true)), owner, 200).await["id"]
        .as_str()
        .unwrap()
        .to_owned();
    approve(fast.clone()).await;
    let path = format!("errands?id={fast}");
    let open = call(&db, &path, None, owner, 200).await;
    assert_eq!(open["state"], "open");
    let cancel = json!({"op":"cancel","id":fast,"expectedState":open["state"]});
    let claim = |who: &str| {
        api(db.clone()).oneshot(
            Request::builder()
                .uri("/api/v1/errands")
                .method("POST")
                .header("content-type", "application/json")
                .header("authorization", format!("Bearer {who}"))
                .body(Body::from(json!({"op":"apply","id":fast}).to_string()))
                .unwrap(),
        )
    };
    let (left, right) = tokio::join!(claim(a), claim(b));
    let (left, right) = (
        left.unwrap().status().as_u16(),
        right.unwrap().status().as_u16(),
    );
    assert!(
        matches!((left, right), (200, 409) | (409, 200)),
        "{left}, {right}"
    );
    let win = if left == 200 { 1 } else { 2 };
    // 委托人打开取消弹窗后已有同学接单，旧确认不能取消新状态。
    call(&db, x, Some(cancel), owner, 409).await;
    call(&db, x, Some(json!({"op":"cancel","id":fast})), owner, 400).await;
    let invalid = json!({"op":"cancel","id":fast,"expectedState":"done"});
    call(&db, x, Some(invalid), owner, 400).await;
    let claimed = call(&db, &path, None, &people[win].0, 200).await;
    assert_eq!(claimed["state"], "active");
    assert_eq!(claimed["myApplication"]["state"], "accepted");
    sqlx::query("UPDATE school_identity SET active=false WHERE account_id=$1")
        .bind(people[win].1)
        .execute(&db)
        .await
        .unwrap();
    call(&db, &path, None, &people[win].0, 403).await;
    let detail = call(&db, &path, None, owner, 200).await;
    assert_eq!(detail["canMessage"], false);
    let cancel = json!({"op":"cancel","id":fast,"expectedState":detail["state"]});
    call(&db, x, Some(cancel), owner, 200).await;
}
