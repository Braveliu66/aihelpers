use super::*;

#[tokio::test]
async fn errands_require_authorization() {
    let db = PgPool::connect_lazy("postgres://localhost/aihelper_test").unwrap();
    call(&db, "errands", None, "", 401).await;
}

async fn participants(suite: &str) -> (PgPool, Vec<(String, i64)>) {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::init(&db).await.unwrap();
    let mut people = vec![];
    let x = "errands";
    for i in 0..4 {
        let name = format!("fixture-{suite}-{i}");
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
    (db, people)
}

#[tokio::test]
#[ignore = "isolated database"]
async fn errands_from_offer_to_confirmation_and_simultaneous_claims() {
    let (db, people) = participants("errand").await;
    let x = "errands";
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

#[tokio::test]
#[ignore = "isolated database"]
async fn errand_capacity_is_atomic_and_progress_and_messages_are_per_application() {
    let (db, people) = participants("capacity").await;
    let [owner, a, b, c] = std::array::from_fn(|i| people[i].0.as_str());
    let x = "errands";
    let make = |capacity, instant| {
        json!({
            "op":"create","category":"代购","title":"帮忙带文具","area":"教学区","body":"需要签字笔",
            "reward":100000,"budget":2500,"instant":instant,"capacity":capacity,
            "deadline":std::time::UNIX_EPOCH.elapsed().unwrap().as_secs()+3600,
            "nonce":uuid::Uuid::new_v4()
        })
    };
    for n in [0, 11] {
        call(&db, x, Some(make(n, true)), owner, 400).await;
    }
    let offer = make(2, true);
    let id = call(&db, x, Some(offer.clone()), owner, 200).await["id"].clone();
    let mut changed = offer;
    changed["capacity"] = json!(3);
    call(&db, x, Some(changed), owner, 409).await;
    sqlx::query("UPDATE errands.job SET state='open' WHERE id=$1::text::uuid")
        .bind(id.as_str().unwrap())
        .execute(&db)
        .await
        .unwrap();
    let path = format!("errands?id={}", id.as_str().unwrap());
    let apply = json!({"op":"apply","id":id,"note":"第一份留言"});
    call(&db, x, Some(apply), a, 200).await;
    let partial = call(&db, &path, None, a, 200).await;
    assert_eq!(partial["state"], "open");
    assert_eq!(partial["capacity"], 2);
    assert_eq!(partial["filled"], 1);
    assert_eq!(partial["reward"], 100000);
    assert_eq!(partial["budget"], 2500);
    assert_eq!(partial["myApplication"]["canMessage"], true);
    let first = partial["myApplication"]["id"].as_str().unwrap();
    let chat_a = format!("{path}&target={first}");
    let nonce = uuid::Uuid::new_v4();
    let message = |target: &str, body: &str| json!({"op":"message","id":id,"target":target,"body":body,"nonce":nonce});
    call(&db, x, Some(message(first, "仅第一位")), owner, 200).await;
    let public = call(&db, &path, None, b, 200).await;
    assert!(public.get("applications").is_none() && public.get("helper").is_none());
    assert!(!public.to_string().contains("第一"));
    call(
        &db,
        x,
        Some(json!({"op":"cancel","id":id,"expectedState":"open"})),
        owner,
        409,
    )
    .await;
    let claim = |who: &str| {
        api(db.clone()).oneshot(
            Request::builder()
                .uri("/api/v1/errands")
                .method("POST")
                .header("content-type", "application/json")
                .header("authorization", format!("Bearer {who}"))
                .body(Body::from(json!({"op":"apply","id":id}).to_string()))
                .unwrap(),
        )
    };
    let (left, right) = tokio::join!(claim(b), claim(c));
    let left = left.unwrap().status().as_u16();
    let right = right.unwrap().status().as_u16();
    assert!(matches!((left, right), (200, 409) | (409, 200)));
    let winner = if left == 200 { b } else { c };
    let full = call(&db, &path, None, winner, 200).await;
    assert_eq!(full["filled"], 2);
    assert_eq!(full["state"], "active");
    assert!(full.get("messages").is_none());
    let second = full["myApplication"]["id"].as_str().unwrap();
    let chat_b = format!("{path}&target={second}");
    call(&db, &chat_a, None, winner, 403).await;
    call(&db, x, Some(message(first, "越权")), winner, 403).await;
    call(&db, x, Some(message(second, "仅第二位")), owner, 200).await;
    let history = call(&db, &chat_b, None, winner, 200).await;
    assert_eq!(history["messages"].as_array().unwrap().len(), 1);
    assert_eq!(history["messages"][0]["body"], "仅第二位");
    assert!(!history.to_string().contains("第一"));
    assert_eq!(
        call(&db, &chat_a, None, a, 200).await["messages"][0]["body"],
        "仅第一位"
    );
    call(&db, x, Some(json!({"op":"submit","id":id})), a, 400).await;
    call(
        &db,
        x,
        Some(json!({"op":"submit","id":id,"target":second})),
        a,
        403,
    )
    .await;
    call(
        &db,
        x,
        Some(json!({"op":"submit","id":id,"target":first})),
        a,
        200,
    )
    .await;
    let partial = call(&db, &path, None, owner, 200).await;
    assert_eq!(partial["state"], "active");
    assert_eq!(partial["applications"][0]["canComplete"], true);
    assert_eq!(partial["canCancel"], false);
    call(
        &db,
        x,
        Some(json!({"op":"cancel","id":id,"target":second,"expectedState":"active"})),
        winner,
        200,
    )
    .await;
    let summary = call(&db, &path, None, owner, 200).await;
    assert_eq!(summary["state"], "submitted");
    assert_eq!(summary["filled"], 1);
    assert_eq!(summary["applications"][1]["progress"], "cancelled");
    call(
        &db,
        x,
        Some(json!({"op":"complete","id":id,"target":first})),
        owner,
        200,
    )
    .await;
    let done = call(&db, &chat_a, None, a, 200).await;
    assert_eq!(done["state"], "done");
    assert_eq!(done["filled"], 1);
    assert_eq!(done["myApplication"]["progress"], "done");
    assert!(done.get("messages").is_none());
}

#[tokio::test]
#[ignore = "isolated database"]
async fn errand_partial_recruitment_stop_deadline_and_rebinding() {
    let (db, people) = participants("recruitment").await;
    let [owner, a, b, c] = std::array::from_fn(|i| people[i].0.as_str());
    let x = "errands";
    for stop in [true, false] {
        let offer = json!({
            "op":"create","category":"搬运","title":"整理书架","area":"图书馆","body":"需要帮忙",
            "reward":0,"capacity":10,"deadline":std::time::UNIX_EPOCH.elapsed().unwrap().as_secs()+3600,
            "nonce":uuid::Uuid::new_v4()
        });
        let job = call(&db, x, Some(offer), owner, 200).await;
        let id = job["id"].as_str().unwrap();
        sqlx::query("UPDATE errands.job SET state='open' WHERE id=$1::text::uuid")
            .bind(id)
            .execute(&db)
            .await
            .unwrap();
        let path = format!("errands?id={id}");
        let stop_at = |filled| json!({"op":"stop","id":id,"expectedFilled":filled});
        call(&db, x, Some(stop_at(0)), owner, 400).await;
        call(&db, x, Some(stop_at(1)), owner, 409).await;
        let mut targets = Vec::new();
        for who in [a, b, c] {
            call(
                &db,
                x,
                Some(json!({"op":"apply","id":id,"note":"私密说明"})),
                who,
                200,
            )
            .await;
            targets.push(call(&db, &path, None, who, 200).await["myApplication"]["id"].clone());
        }
        let accept = |i: usize| json!({"op":"accept","id":id,"target":targets[i]});
        let cancel = |i: usize, state: &str| json!({"op":"cancel","id":id,"target":targets[i],"expectedState":state});
        call(&db, x, Some(accept(0)), owner, 200).await;
        call(&db, x, Some(cancel(0, "active")), a, 200).await;
        let reopened = call(&db, &path, None, owner, 200).await;
        assert_eq!(reopened["state"], "open");
        assert_eq!(reopened["filled"], 0);
        let list = reopened["applications"].as_array().unwrap();
        assert_eq!(list[0]["note"], "");
        assert_ne!(list[0]["name"], list[1]["name"]);
        assert_eq!(list[1]["note"], "私密说明");
        call(&db, x, Some(accept(1)), owner, 200).await;
        if stop {
            call(&db, x, Some(stop_at(2)), owner, 409).await;
            call(&db, x, Some(stop_at(1)), b, 403).await;
            call(&db, x, Some(stop_at(1)), owner, 200).await;
            assert_eq!(
                call(&db, &path, None, c, 200).await["myApplication"]["state"],
                "declined"
            );
            sqlx::query("UPDATE errands.job SET unlisted=true WHERE id=$1::text::uuid")
                .bind(id)
                .execute(&db)
                .await
                .unwrap();
            call(&db, &path, None, c, 404).await;
            assert!(
                call(&db, "errands?scope=mine", None, c, 200).await["items"]
                    .as_array()
                    .unwrap()
                    .is_empty()
            );
            call(&db, &path, None, b, 200).await;
            call(&db, x, Some(cancel(1, "active")), owner, 200).await;
            assert_eq!(
                call(&db, &path, None, owner, 200).await["state"],
                "cancelled"
            );
        } else {
            sqlx::query("UPDATE errands.job SET deadline=1 WHERE id=$1::text::uuid")
                .bind(id)
                .execute(&db)
                .await
                .unwrap();
            assert_eq!(call(&db, &path, None, owner, 200).await["state"], "active");
            assert_eq!(
                call(&db, &path, None, c, 200).await["myApplication"]["state"],
                "declined"
            );
            call(&db, x, Some(accept(2)), owner, 409).await;
            call(
                &db,
                x,
                Some(json!({"op":"submit","id":id,"target":targets[1]})),
                b,
                200,
            )
            .await;
            sqlx::query("UPDATE school_identity SET student=uuidv7()::text WHERE account_id=$1")
                .bind(people[2].1)
                .execute(&db)
                .await
                .unwrap();
            let chat = format!("{path}&target={}", targets[1].as_str().unwrap());
            call(&db, &chat, None, b, 404).await;
            let masked = call(&db, &chat, None, owner, 200).await;
            let person = &masked["applications"][1];
            assert_eq!(person["name"], "身份已失效 · 2 号");
            assert_eq!(person["note"], "");
            assert_eq!(person["canMessage"], false);
            assert_eq!(person["canComplete"], false);
            assert_eq!(person["canCancel"], true);
            assert!(masked.get("messages").is_none());
            call(&db, x, Some(cancel(1, "submitted")), owner, 200).await;
        }
    }
}
