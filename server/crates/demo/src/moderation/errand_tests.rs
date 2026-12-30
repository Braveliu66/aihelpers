use super::tests::call;
use super::*;

async fn pending(db: &PgPool, owner: i64) -> (Uuid, String, i64) {
    sqlx::query_as(
        "INSERT INTO errands.job(owner,subject,nonce,category,title,area,body,reward,budget,instant,deadline)
         SELECT id,school_subject,uuidv7(),'代购','ErrandBook','教学区','代买笔记本',120,3500,false,
                extract(epoch FROM now())::bigint + 3600 FROM app_account WHERE id=$1
         RETURNING id,version::text,deadline",
    )
    .bind(owner)
    .fetch_one(db)
    .await
    .unwrap()
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn errands_are_pre_reviewed_private_and_compatible_with_older_devices() {
    let _guard = crate::feedback_tests::FEEDBACK_LOCK.lock().await;
    let db = crate::library_tests::database().await;
    let old = routes(db.clone());
    let app = old.clone().layer(axum::middleware::map_request(
        |mut req: axum::extract::Request| async move {
            req.headers_mut()
                .insert("x-youpu-review-kinds", "errand".parse().unwrap());
            req
        },
    ));
    let token = Uuid::new_v4().simple().to_string().repeat(2);
    let (device, admin): (Uuid, Uuid) = sqlx::query_as(
        "WITH a AS (INSERT INTO management.mobile_admin(name) VALUES(uuidv7()::text) RETURNING id)
         INSERT INTO management.review_device(actor,label,paired,token_digest,admin_id)
         SELECT 'test','合成设备',now(),sha256(convert_to($1,'UTF8')),id FROM a RETURNING id,admin_id",
    )
    .bind(&token)
    .fetch_one(&db)
    .await
    .unwrap();
    let owner: i64 = sqlx::query_scalar(
        "INSERT INTO app_account(username,school_subject)
         VALUES(uuidv7()::text,sha256(convert_to(uuidv7()::text,'UTF8'))) RETURNING id",
    )
    .fetch_one(&db)
    .await
    .unwrap();
    let (id, version, deadline) = pending(&db, owner).await;
    sqlx::query("UPDATE errands.job SET capacity=3 WHERE id=$1")
        .bind(id)
        .execute(&db)
        .await
        .unwrap();
    let key = json!({"kind":"errand","id":id,"version":version});
    let queue = call(&app, "queue", &token, None, Code::OK).await;
    assert!(queue.to_string().contains(&id.to_string()));
    assert!(!queue.to_string().contains("ErrandBook"));
    assert!(
        !call(&old, "queue", &token, None, Code::OK)
            .await
            .to_string()
            .contains("errand")
    );
    let detail = call(&app, "detail", &token, Some(key.clone()), Code::OK).await;
    assert_eq!(
        detail,
        json!({"data":{"category":"代购","title":"ErrandBook","body":"代买笔记本",
        "area":"教学区","capacity":3,"reward":120,"budget":3500,"instant":false,"deadline":deadline}})
    );
    let search = "posts?kind=all&q=ErrandBook";
    let visible = |rows: Value| {
        rows["items"]
            .as_array()
            .unwrap()
            .iter()
            .any(|row| row["id"] == json!(id))
    };
    assert!(!visible(call(&app, search, &token, None, Code::OK).await));
    let decide = |body, status| call(&app, "decision", &token, Some(body), status);
    let mut approve =
        json!({"kind":"errand","id":id,"version":"old","action":"approve","reason":"内部备注"});
    decide(approve.clone(), STALE).await;
    approve["version"] = json!(version);
    decide(approve.clone(), Code::OK).await;
    decide(approve, STALE).await;
    call(&app, "detail", &token, Some(key.clone()), STALE).await;
    assert_eq!(
        call(&old, "results", &token, None, Code::OK).await["items"],
        json!([])
    );
    assert_eq!(
        call(&app, "results", &token, None, Code::OK).await["items"][0]["id"],
        json!(id)
    );
    assert!(!visible(call(&old, search, &token, None, Code::OK).await));
    let page = call(&app, search, &token, None, Code::OK).await;
    assert!(!page.to_string().contains("代买笔记本"));
    assert!(visible(page));
    assert!(visible(
        call(
            &app,
            "posts?kind=errand&q=ErrandBook",
            &token,
            None,
            Code::OK
        )
        .await
    ));

    let (reporter, _) = crate::library_tests::account(&db).await;
    sqlx::query(
        "INSERT INTO errands.application(job,account,subject,note)
                 VALUES($1,$2,sha256('applicant'),'private application')",
    )
    .bind(id)
    .bind(reporter)
    .execute(&db)
    .await
    .unwrap();
    let report_id: Uuid = sqlx::query_scalar(
        "INSERT INTO errands.report(job,account,reason,post_version) VALUES($1,$2,'不实内容',$3) RETURNING id",
    )
    .bind(id)
    .bind(reporter)
    .bind(&version)
    .fetch_one(&db)
    .await
    .unwrap();
    call(&app, "reports?kind=errand", &token, None, Code::FORBIDDEN).await;
    sqlx::query("UPDATE management.mobile_admin SET role='super_admin' WHERE id=$1")
        .bind(admin)
        .execute(&db)
        .await
        .unwrap();
    let latest = call(&app, "queue", &token, None, Code::OK).await;
    let legacy = call(&old, "queue", &token, None, Code::OK).await;
    assert_ne!(latest["reports"], legacy["reports"]);
    assert!(!latest.to_string().contains("不实内容"));
    assert!(
        !call(&old, "reports", &token, None, Code::OK)
            .await
            .to_string()
            .contains("errand")
    );
    let reports = call(&app, "reports?kind=errand", &token, None, Code::OK).await;
    assert!(!reports.to_string().contains("private application"));
    let report = reports["items"]
        .as_array()
        .unwrap()
        .iter()
        .find(|r| r["id"] == json!(report_id))
        .unwrap();
    assert!(report["title"].as_str().unwrap().contains("ErrandBook"));
    assert_eq!(report["post"]["version"], json!(version));
    assert!(report.get("account").is_none());
    let resolve =
        json!({"kind":"errand","id":report_id,"version":report["version"],"reason":"已核实"});
    call(
        &app,
        "reports/resolve",
        &token,
        Some(resolve.clone()),
        Code::OK,
    )
    .await;
    call(&app, "reports/resolve", &token, Some(resolve), STALE).await;
    assert!(visible(call(&app, search, &token, None, Code::OK).await));

    let mut removal = key;
    removal["reason"] = json!("内部下架原因");
    removal["version"] = json!("old");
    call(&app, "posts/remove", &token, Some(removal.clone()), STALE).await;
    removal["version"] = json!(version);
    call(&app, "posts/remove", &token, Some(removal), Code::OK).await;
    assert!(!visible(call(&app, search, &token, None, Code::OK).await));
    let removed: bool = sqlx::query_scalar(
        "SELECT j.state='removed' AND j.reason='' AND a.state='declined'
        FROM errands.job j JOIN errands.application a ON a.job=j.id WHERE j.id=$1",
    )
    .bind(id)
    .fetch_one(&db)
    .await
    .unwrap();
    assert!(removed);

    // 未满员的委托下架只结束招募，保留已经建立的履约关系。
    let (partial, version, _) = pending(&db, owner).await;
    sqlx::query("UPDATE errands.job SET capacity=3,state='open' WHERE id=$1")
        .bind(partial)
        .execute(&db)
        .await
        .unwrap();
    sqlx::query(
        "INSERT INTO errands.application(job,account,subject,state,progress)
        VALUES($1,$2,sha256('applicant'),'accepted','active')",
    )
    .bind(partial)
    .bind(reporter)
    .execute(&db)
    .await
    .unwrap();
    call(
        &app,
        "posts/remove",
        &token,
        Some(json!({"kind":"errand","id":partial,"version":version,
        "reason":"停止继续招募"})),
        Code::OK,
    )
    .await;
    let retained: bool = sqlx::query_scalar(
        "SELECT j.state='active' AND j.unlisted AND a.state='accepted' FROM errands.job j
        JOIN errands.application a ON a.job=j.id WHERE j.id=$1",
    )
    .bind(partial)
    .fetch_one(&db)
    .await
    .unwrap();
    assert!(retained);
    let (other, version, _) = pending(&db, owner).await;
    let mut reject =
        json!({"kind":"errand","id":other,"version":version,"action":"return","reason":""});
    decide(reject.clone(), BAD).await;
    reject["reason"] = json!("请移除联系方式");
    decide(reject, Code::OK).await;
    let returned: bool = sqlx::query_scalar(
        "SELECT state='rejected' AND reason='请移除联系方式' FROM errands.job WHERE id=$1",
    )
    .bind(other)
    .fetch_one(&db)
    .await
    .unwrap();
    assert!(returned);
    let (pending_id, version, _) = pending(&db, owner).await;
    let stale =
        json!({"kind":"errand","id":pending_id,"version":version,"action":"approve","reason":""});
    sqlx::query("UPDATE errands.job SET deadline=extract(epoch FROM now())::bigint-1 WHERE id=$1")
        .bind(pending_id)
        .execute(&db)
        .await
        .unwrap();
    decide(stale, STALE).await;
    let (pending_id, version, _) = pending(&db, owner).await;
    sqlx::query("UPDATE app_account SET school_subject=sha256(convert_to(uuidv7()::text,'UTF8')) WHERE id=$1")
        .bind(owner).execute(&db).await.unwrap();
    let stale =
        json!({"kind":"errand","id":pending_id,"version":version,"action":"approve","reason":""});
    call(&app, "detail", &token, Some(stale.clone()), STALE).await;
    decide(stale, STALE).await;
    let audited: i64 = sqlx::query_scalar("SELECT count(DISTINCT action) FROM management.audit
        WHERE success AND target LIKE $1 AND action IN ('moderation/approve','moderation/return','moderation/remove','moderation/resolve')")
        .bind(format!("{device} %errand %")).fetch_one(&db).await.unwrap();
    assert_eq!(audited, 4);
    sqlx::query("UPDATE management.review_device SET revoked=now(),admin_id=NULL WHERE id=$1")
        .bind(device)
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("DELETE FROM management.mobile_admin WHERE id=$1")
        .bind(admin)
        .execute(&db)
        .await
        .unwrap();
}
