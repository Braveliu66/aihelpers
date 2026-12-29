use super::*;
use crate::moderation::tests::call;

async fn filtered_pages(app: &Router, db: &PgPool, account: i64, token: &str) {
    // 插入多个较新的不匹配项，确保关键词过滤先于 LIMIT。第 22 条在 30 天以外。
    sqlx::query(
        "INSERT INTO sharing.post(school,author,tab,category,title,cents,price_type,link,place,body,tried,created_at,hidden)
         SELECT 'moderation-test',$1,'goods','Book','Pick' || CASE
            WHEN n=-1 THEN 'SecretContact@x'
            WHEN n<0 THEN 'abc+'
            ELSE '%_+' END || chr(39) || n,100,'item','','','HiddenBody',true,
            now()-greatest(n,0)*interval '24 hours',n=21
         FROM generate_series(-22,32) n WHERE n<=21 OR n=32",
    )
    .bind(account)
    .execute(db)
    .await
    .unwrap();
    for invalid in ["days=0", "days=14", "days=-7", "days=all", "q=%00", "q=%0A"] {
        call(
            app,
            &format!("posts?kind=share&{invalid}"),
            token,
            None,
            BAD,
        )
        .await;
    }
    call(
        app,
        &format!("posts?kind=share&q={}", "a".repeat(81)),
        token,
        None,
        BAD,
    )
    .await;
    let search = "posts?kind=share&q=+pICk%25_%2B%27+";
    for (query, count, first, more) in [
        ("&days=7", 7, 0, false),
        ("&days=30", 20, 0, true),
        ("&days=30&page=2", 1, 20, false),
        ("&page=2", 2, 20, false),
    ] {
        let page = call(app, &format!("{search}{query}"), token, None, Code::OK).await;
        assert_eq!(page["items"].as_array().unwrap().len(), count);
        assert_eq!(page["items"][0]["title"], format!("Pick%_+'{first}"));
        assert_eq!(page["hasMore"], more);
    }
    for path in [
        "posts?kind=share&q=SecretContact",
        "posts?kind=share&q=HiddenBody",
        "posts?kind=market&q=Pick%25_%2B%27",
    ] {
        assert_eq!(
            call(app, path, token, None, Code::OK).await["items"],
            json!([])
        );
    }
    sqlx::query("DELETE FROM sharing.post WHERE author=$1 AND body='HiddenBody'")
        .bind(account)
        .execute(db)
        .await
        .unwrap();
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn both_mobile_roles_remove_only_current_published_posts() {
    let _guard = crate::feedback_tests::FEEDBACK_LOCK.lock().await;
    let db = crate::library_tests::database().await;
    let app = routes(db.clone());
    let (account, student) = crate::library_tests::account(&db).await;
    call(
        &app,
        "posts?kind=event&q=test&days=7",
        &student,
        None,
        DENIED,
    )
    .await;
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
    let id = Uuid::new_v4();
    let help = Uuid::new_v4();
    sqlx::raw_sql(&format!(r#"
        INSERT INTO sharing.member(account) VALUES({account});
        INSERT INTO sharing.post(id,school,author,tab,category,title,cents,price_type,link,place,body,tried)
            VALUES('{id}','moderation-test',{account},'goods','其他','测试分享',100,'item','sensitive','','sensitive',true);
        INSERT INTO experience.member(account) VALUES({account});
        INSERT INTO experience.post(id,author,school,kind,campus_wide) VALUES
            ('{id}',{account},'moderation-test','story',true),('{help}',{account},'moderation-test','help',true);
        INSERT INTO experience.post_version(post,title,body,state) VALUES
            ('{id}','测试经验','sensitive','published'),('{help}','测试求助','sensitive','published');
        INSERT INTO campus.event(id,author) VALUES('{id}',{account});
        INSERT INTO campus.event_revision(event,version,state,data)
            VALUES('{id}',1,'published','{{"title":"测试活动","link":"sensitive","sessions":[{{"start":"2098-01-01 08:00"}}]}}');
        INSERT INTO campus.event_revision(event,version,state,data)
            SELECT event,2,'rejected',data FROM campus.event_revision WHERE event='{id}';
        INSERT INTO teams.person(id,account,subject) VALUES('{id}',{account},sha256('subject'));
        INSERT INTO teams.room(id,leader,colleges,info,finish) VALUES('{id}','{id}','{{}}',
            '{{"title":"测试组队","deadline":4000000000,"capacity":3,"note":"sensitive"}}',4102444800);
        INSERT INTO market.profile(account_id) VALUES({account});
        INSERT INTO market.grp(id,seller,school) VALUES('{id}',{account},'hitwh');
        INSERT INTO market.item(id,scope,title,price,category,condition,description,place)
            VALUES('{id}','campus','测试商品',100,'sensitive','sensitive','sensitive','sensitive');
    "#)).execute(&db).await.unwrap();
    call(&app, "posts?kind=profile", &token, None, BAD).await;
    call(&app, "posts?kind=share&page=0", &token, None, BAD).await;
    let all = call(
        &app,
        "posts?kind=all&q=%E6%B5%8B%E8%AF%95&days=7",
        &token,
        None,
        Code::OK,
    )
    .await;
    let hits = all["items"].as_array().unwrap();
    for kind in ["event", "story", "help", "team", "share", "market"] {
        if kind == "team" {
            sqlx::query("UPDATE management.mobile_admin SET role='super_admin' WHERE id=$1")
                .bind(admin)
                .execute(&db)
                .await
                .unwrap();
        }
        let path = format!("posts?kind={kind}&page=1");
        let page = call(&app, &path, &token, None, Code::OK).await;
        let key = if kind == "help" { help } else { id };
        let row = page["items"]
            .as_array()
            .unwrap()
            .iter()
            .find(|r| r["id"] == key.to_string())
            .unwrap();
        assert_eq!(row["kind"], kind);
        assert!(hits.contains(row), "missing {kind} in combined search");
        assert_eq!(row.as_object().unwrap().len(), 6);
        assert!(!row.to_string().contains("sensitive"));
        for text in [&row["title"], &row["summary"]] {
            let query = url::form_urlencoded::Serializer::new(String::new())
                .append_pair("q", text.as_str().unwrap())
                .finish();
            let filtered = call(
                &app,
                &format!("{path}&days=7&{query}"),
                &token,
                None,
                Code::OK,
            )
            .await;
            assert!(filtered["items"].as_array().unwrap().contains(row));
        }
        let mut remove = json!({"kind":kind,"id":key,"version":"stale","reason":"合成测试"});
        call(&app, "posts/remove", &token, Some(remove.clone()), STALE).await;
        remove["version"] = row["version"].clone();
        call(&app, "posts/remove", &token, Some(remove.clone()), Code::OK).await;
        call(&app, "posts/remove", &token, Some(remove), STALE).await;
        assert!(
            !call(&app, &path, &token, None, Code::OK)
                .await
                .to_string()
                .contains(&key.to_string())
        );
    }
    let cancelled: i64 = sqlx::query_scalar(
        "SELECT count(*) FROM campus.event_revision WHERE event=$1 AND state='cancelled' AND NOT public_cancelled",
    )
    .bind(id)
    .fetch_one(&db)
    .await
    .unwrap();
    assert_eq!(cancelled, 2);
    let audited:i64=sqlx::query_scalar("SELECT count(*) FROM management.audit WHERE action='moderation/remove' AND target LIKE $1 AND success")
        .bind(format!("{device} %")).fetch_one(&db).await.unwrap();
    assert_eq!(audited, 6);
    filtered_pages(&app, &db, account, &token).await;
    sqlx::query("UPDATE management.review_device SET revoked=now() WHERE id=$1")
        .bind(device)
        .execute(&db)
        .await
        .unwrap();
    call(
        &app,
        "posts?kind=share&q=Book&days=30",
        &token,
        None,
        DENIED,
    )
    .await;
    call(
        &app,
        "posts/remove",
        &token,
        Some(json!({"kind":"share","id":id,"version":"1","reason":"测试"})),
        DENIED,
    )
    .await;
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
