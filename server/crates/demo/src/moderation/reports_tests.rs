use super::tests::call;
use super::*;
use axum::{body::Body, http::Request};
use futures_util::StreamExt;
use tower::ServiceExt;

async fn next_summary(stream: &mut axum::body::BodyDataStream) -> Value {
    let data = tokio::time::timeout(Duration::from_secs(5), stream.next())
        .await
        .unwrap()
        .unwrap()
        .unwrap();
    let text = std::str::from_utf8(&data).unwrap();
    assert!(!text.contains("合成举报") && !text.contains("private"));
    let packet: Value = serde_json::from_str(text.trim().strip_prefix("data:").unwrap()).unwrap();
    assert_eq!(packet["reports"].as_object().unwrap().len(), 2);
    packet["reports"].clone()
}

fn row(page: &Value, reason: &str) -> Value {
    page["items"]
        .as_array()
        .unwrap()
        .iter()
        .find(|r| r["reason"] == reason)
        .unwrap()
        .clone()
}

fn resolve(row: &Value) -> Value {
    json!({"kind":row["kind"],"id":row["id"],"version":row["version"],"reason":"审核结论"})
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn mobile_reports_are_private_versioned_and_audited() {
    let _guard = crate::feedback_tests::FEEDBACK_LOCK.lock().await;
    let db = crate::library_tests::database().await;
    let app = routes(db.clone());
    let (account, student) = crate::library_tests::account(&db).await;
    call(&app, "reports", &student, None, DENIED).await;
    let token = Uuid::new_v4().simple().to_string().repeat(2);
    let admin: Uuid = sqlx::query_scalar(
        "INSERT INTO management.mobile_admin(name) VALUES(uuidv7()::text) RETURNING id",
    )
    .fetch_one(&db)
    .await
    .unwrap();
    let device: Uuid = sqlx::query_scalar(
        "INSERT INTO management.review_device(actor,label,paired,token_digest,admin_id)
         VALUES('test','合成手机',now(),sha256(convert_to($1,'UTF8')),$2) RETURNING id",
    )
    .bind(&token)
    .bind(admin)
    .fetch_one(&db)
    .await
    .unwrap();
    assert!(
        call(&app, "queue", &token, None, Code::OK)
            .await
            .get("reports")
            .is_none()
    );
    call(&app, "reports", &token, None, Code::FORBIDDEN).await;
    call(
        &app,
        "reports/resolve",
        &token,
        Some(json!({})),
        Code::FORBIDDEN,
    )
    .await;
    sqlx::query("UPDATE management.mobile_admin SET role='super_admin' WHERE id=$1")
        .bind(admin)
        .execute(&db)
        .await
        .unwrap();
    let mut stream = app
        .clone()
        .oneshot(
            Request::get("/api/v1/moderation/stream")
                .header("authorization", format!("Bearer {token}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap()
        .into_body()
        .into_data_stream();
    let initial = next_summary(&mut stream).await;
    let id = Uuid::new_v4();
    sqlx::raw_sql(&format!(r#"
        INSERT INTO campus.event(id,author) VALUES('{id}',{account});
        INSERT INTO campus.event_revision(event,version,state,data)
            VALUES('{id}',2,'published','{{"title":"活动","sessions":[{{"start":"2098-01-01 08:00"}}]}}');
        INSERT INTO campus.event_report(event,version,reporter,note)
            VALUES('{id}',1,{account},'合成举报旧版'),('{id}',2,{account},'合成举报活动');
        INSERT INTO experience.member(account) VALUES({account});
        INSERT INTO experience.post(id,author,school,kind,campus_wide) VALUES('{id}',{account},'test','story',true);
        INSERT INTO experience.post_version(post,title,body,state) VALUES('{id}','经验','private','published');
        INSERT INTO experience.reply(id,post,author,body) VALUES('{id}','{id}',{account},'private');
        INSERT INTO experience.report(post,reply,account,reason)
            VALUES('{id}',NULL,{account},'合成举报经验'),('{id}','{id}',{account},'合成举报评论');
        INSERT INTO teams.person(id,account,subject) VALUES('{id}',{account},sha256('report'));
        INSERT INTO teams.room(id,leader,colleges,info,finish) VALUES('{id}','{id}','{{}}',
            '{{"title":"队伍","deadline":4000000000,"capacity":3}}',4102444800);
        SELECT set_config('youpu.team_report_source','message',true);
        INSERT INTO teams.report(room,reason,evidence) VALUES('{id}','合成举报消息','private');
        SELECT set_config('youpu.team_report_source','recruit',true);
        INSERT INTO teams.report(room,reason,evidence) VALUES('{id}','合成举报招募','private');
        INSERT INTO friendship.profile(account,nickname) VALUES({account},'private');
        INSERT INTO friendship.report(id,account,peer,reason,evidence)
            VALUES('{id}',{account},{account},'合成举报交友','private-evidence');
        INSERT INTO sharing.member(account) VALUES({account});
        INSERT INTO sharing.post(id,school,author,tab,category,title,cents,price_type,link,place,body,tried)
            VALUES('{id}','test',{account},'goods','测试','好物',100,'item','','','private',true);
        INSERT INTO sharing.report(post,account,body) VALUES('{id}',{account},'合成举报好物');
        INSERT INTO market.profile(account_id) VALUES({account});
        INSERT INTO market.grp(id,seller,school) VALUES('{id}',{account},'test');
        INSERT INTO market.item(id,scope,title,price,category,condition,description,place)
            VALUES('{id}','campus','商品',100,'其他','全新','private','private');
        INSERT INTO market.report(reporter,target,item,reason)
            VALUES({account},{account},'{id}','合成举报商品'),({account},{account},NULL,'合成举报用户');
    "#)).execute(&db).await.unwrap();
    let added = next_summary(&mut stream).await;
    assert_ne!(added["version"], initial["version"]);
    let list = || call(&app, "reports", &token, None, Code::OK);
    let close = |body, status| call(&app, "reports/resolve", &token, Some(body), status);
    let page = list().await;
    assert_eq!(page["total"], added["total"]);
    assert!(!page.to_string().contains("private"));
    for reason in [
        "合成举报旧版",
        "合成举报评论",
        "合成举报消息",
        "合成举报用户",
        "合成举报交友",
    ] {
        assert!(row(&page, reason).get("post").is_none());
    }
    for (reason, kind) in [
        ("合成举报活动", "event"),
        ("合成举报经验", "story"),
        ("合成举报招募", "team"),
        ("合成举报好物", "share"),
        ("合成举报商品", "market"),
    ] {
        let r = row(&page, reason);
        assert_eq!(r["post"]["kind"], kind);
        assert_eq!(r["post"]["id"], json!(id));
        assert!(r["created"].as_i64().unwrap() > 0);
        assert!(!r.as_object().unwrap().keys().any(|k| matches!(
            k.as_str(),
            "account" | "reporter" | "target" | "nickname" | "evidence" | "peer"
        )));
    }
    for path in ["reports?kind=unknown", "reports?page=0", "reports?id=bad"] {
        call(&app, path, &token, None, BAD).await;
    }
    let share = resolve(&row(&page, "合成举报好物"));
    sqlx::query("UPDATE sharing.post SET title='更改' WHERE id=$1")
        .bind(id)
        .execute(&db)
        .await
        .unwrap();
    assert!(row(&list().await, "合成举报好物").get("post").is_none());
    sqlx::query("UPDATE sharing.report SET body='重新举报' WHERE post=$1")
        .bind(id)
        .execute(&db)
        .await
        .unwrap();
    let repeated = next_summary(&mut stream).await;
    assert_ne!(added["version"], repeated["version"]);
    assert_eq!(added["total"], repeated["total"]);
    close(share, STALE).await;
    let body = resolve(&row(&list().await, "重新举报"));
    close(body.clone(), Code::OK).await;
    close(body, STALE).await;
    sqlx::query("UPDATE sharing.report SET body='再次打开' WHERE post=$1")
        .bind(id)
        .execute(&db)
        .await
        .unwrap();
    let mut decision = resolve(&row(&page, "合成举报交友"));
    close(decision.clone(), BAD).await;
    decision["reply"] = json!("private-reply");
    close(decision.clone(), Code::OK).await;
    sqlx::query("UPDATE friendship.report SET state='appeal',appeal='private-appeal' WHERE id=$1")
        .bind(id)
        .execute(&db)
        .await
        .unwrap();
    close(decision.clone(), STALE).await;
    let appeal = list().await;
    assert!(!appeal.to_string().contains("private"));
    let details = call(
        &app,
        &format!("reports?kind=friendship&id={id}"),
        &token,
        None,
        Code::OK,
    )
    .await;
    let report = &details["items"][0];
    assert_eq!(report["state"], "appeal");
    assert_eq!(report["evidence"], "private-evidence");
    assert_eq!(report["appeal"], "private-appeal");
    assert_eq!(report["reply"], "private-reply");
    assert!(report.get("peer").is_none() && report.get("account").is_none());
    decision["version"] = report["version"].clone();
    close(decision, Code::OK).await;
    for reason in [
        "合成举报活动",
        "合成举报旧版",
        "合成举报招募",
        "合成举报消息",
        "合成举报经验",
        "合成举报评论",
        "合成举报商品",
        "合成举报用户",
        "再次打开",
    ] {
        let body = resolve(&row(&appeal, reason));
        assert_eq!(close(body.clone(), Code::OK).await, json!({"ok":true}));
        close(body, STALE).await;
    }
    let audited: i64 = sqlx::query_scalar(
        "SELECT count(*) FROM management.audit WHERE action='moderation/resolve'
        AND success AND target LIKE $1 AND reason='审核结论'",
    )
    .bind(format!("{device} %"))
    .fetch_one(&db)
    .await
    .unwrap();
    assert_eq!(audited, 12);
    let pending: bool = sqlx::query_scalar(
        "SELECT EXISTS(SELECT FROM management.report_queue WHERE reason LIKE '合成举报%')",
    )
    .fetch_one(&db)
    .await
    .unwrap();
    assert!(!pending);
    sqlx::query("UPDATE management.review_device SET revoked=now() WHERE id=$1")
        .bind(device)
        .execute(&db)
        .await
        .unwrap();
    call(&app, "reports", &token, None, DENIED).await;
    close(json!({}), DENIED).await;
    sqlx::query("DELETE FROM management.review_device WHERE id=$1")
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
