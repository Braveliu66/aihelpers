use super::*;

#[tokio::test]
async fn events_require_admin_session_and_same_origin() {
    let s = Arc::new(Service {
        endpoints: monitor::Endpoints::new(false),
        db: PgPool::connect_lazy("postgres://localhost/aihelper_test").unwrap(),
        auth: Mutex::new(auth::Auth::default()),
        key: [0; 32],
        samples: RwLock::new(Value::Null),
        last_view: RwLock::new(None),
        alerts: RwLock::new(Value::Null),
        http: reqwest::Client::new(),
        metrics_password: String::new(),
    });
    let path = || Path("events".to_owned());
    let mut headers = HeaderMap::new();
    for resource in ["events", "feedback"] {
        assert!(matches!(
            crate::read(
                State(s.clone()),
                headers.clone(),
                Path(resource.into()),
                Query(Filter::default())
            )
            .await,
            Err(Error(Code::UNAUTHORIZED, _))
        ));
    }
    let request = || Json(json!({"action":"invite","name":"合成组织","reason":"测试"}));
    assert!(matches!(
        write(State(s.clone()), headers.clone(), path(), request()).await,
        Err(Error(Code::FORBIDDEN, _))
    ));
    headers.insert(header::ORIGIN, ORIGIN.parse().unwrap());
    assert!(matches!(
        write(State(s), headers, path(), request()).await,
        Err(Error(Code::UNAUTHORIZED, _))
    ));
}

async fn queue(db: &PgPool, kind: &str, id: &str, q: &str) -> Vec<Value> {
    let filter = Filter {
        kind: kind.into(),
        id: id.into(),
        q: q.into(),
        ..Default::default()
    };
    let Ok(data) = read(db, "events", filter).await else {
        panic!("read {kind}")
    };
    data["items"].as_array().unwrap().clone()
}

async fn act(db: &PgPool, input: Value) -> Code {
    match change(db, "test", "events", &input).await {
        Ok(_) => Code::OK,
        Err(Error(code, _)) => code,
    }
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn events_moderation_is_version_bound_and_audited() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    youpu_school::sync::init(&db).await.unwrap();
    let accounts: Vec<i64> = sqlx::query_scalar(
        "INSERT INTO app_account(username,school_subject)
         SELECT uuidv7()::text,sha256(convert_to(uuidv7()::text,'UTF8')) FROM generate_series(1,2)
         RETURNING id",
    )
    .fetch_all(&db)
    .await
    .unwrap();
    let (student, other) = (accounts[0], accounts[1]);
    let name = format!("合成社团{student}");
    let grant =
        json!({"action":"grant","name":name,"account":student.to_string(),"reason":"已核实"});
    assert_ne!(act(&db, grant).await, Code::OK);
    let invite = json!({"action":"invite","name":name,"reason":"已核实"});
    let result = change(&db, "test", "events", &invite).await.ok().unwrap();
    let code = result["code"].as_str().unwrap();
    assert_eq!(code.len(), 32);
    assert_eq!(act(&db, invite.clone()).await, Code::CONFLICT);
    let pending = queue(&db, "invites", "", &name).await;
    assert!(!json!(pending).to_string().contains(code));
    let cancel = json!({"action":"cancelInvite","id":pending[0]["id"],"reason":"测试"});
    assert_eq!(act(&db, cancel.clone()).await, Code::OK);
    assert_eq!(act(&db, cancel).await, Code::CONFLICT);
    sqlx::query("INSERT INTO campus.event_org(name,account) VALUES($1,$2)")
        .bind(&name)
        .bind(student)
        .execute(&db)
        .await
        .unwrap();
    assert_eq!(act(&db, invite).await, Code::CONFLICT);
    let org = queue(&db, "orgs", "", &name).await.remove(0);
    let oid = org["id"].as_str().unwrap();
    sqlx::query("INSERT INTO experience.member(account) VALUES($1) ON CONFLICT DO NOTHING")
        .bind(student)
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("INSERT INTO experience.post(author,school,kind,campus_wide,org) VALUES($1,'hitwh','story',true,$2::text::uuid)")
        .bind(student).bind(oid).execute(&db).await.unwrap();
    let transfer = json!({"action":"transfer","id":oid,"updated":org["updated"],"account":other.to_string(),"reason":"已交接"});
    assert_eq!(act(&db, transfer).await, Code::OK);
    assert_eq!(
        sqlx::query_scalar::<_, i64>("SELECT author FROM experience.post WHERE org=$1::text::uuid")
            .bind(oid)
            .fetch_one(&db)
            .await
            .unwrap(),
        other
    );
    let mut revoke = json!({"action":"revoke","id":oid,"updated":org["updated"],"reason":"到期"});
    assert_eq!(act(&db, revoke.clone()).await, Code::CONFLICT);
    let org = queue(&db, "orgs", oid, "").await.remove(0);
    assert_eq!(org["account"], other.to_string());
    let org_event: String = sqlx::query_scalar(
        "INSERT INTO campus.event(author,org) VALUES($1,$2::text::uuid) RETURNING id::text",
    )
    .bind(other)
    .bind(oid)
    .fetch_one(&db)
    .await
    .unwrap();
    let body = json!({"title":name,"summary":"仅详情可见","sessions":[{"id":"one","start":"2097-05-03T09:00"}],"benefits":[{"type":"innovation"}]});
    let insert = "INSERT INTO campus.event_revision(event,version,state,data) VALUES($1::text::uuid,$2,$3,$4)";
    sqlx::query(insert)
        .bind(&org_event)
        .bind(1)
        .bind("published")
        .bind(&body)
        .execute(&db)
        .await
        .unwrap();
    let verify = json!({"action":"verify","id":org_event,"version":1,"reason":"测试依据"});
    assert_eq!(act(&db, verify.clone()).await, Code::OK);
    assert_eq!(
        queue(&db, "published", &org_event, "").await[0]["creditVerified"],
        true
    );
    assert_eq!(act(&db, verify.clone()).await, Code::CONFLICT);
    revoke["updated"] = org["updated"].clone();
    assert_eq!(act(&db, revoke).await, Code::OK);
    assert_eq!(queue(&db, "orgs", oid, "").await[0]["active"], false);
    let mut unverify = verify.clone();
    unverify["action"] = json!("unverify");
    assert_eq!(act(&db, unverify).await, Code::OK);
    assert_eq!(act(&db, verify).await, Code::CONFLICT);

    let event: String =
        sqlx::query_scalar("INSERT INTO campus.event(author) VALUES($1) RETURNING id::text")
            .bind(student)
            .fetch_one(&db)
            .await
            .unwrap();
    let photo:String=sqlx::query_scalar("INSERT INTO campus.event_photo(event,bytes) VALUES($1::text::uuid,decode('010203','hex')) RETURNING id::text")
        .bind(&event).fetch_one(&db).await.unwrap();
    let mut body = body;
    body["poster"] = json!(photo);
    for (version, state) in [(1, "published"), (2, "pending")] {
        sqlx::query(insert)
            .bind(&event)
            .bind(version)
            .bind(state)
            .bind(&body)
            .execute(&db)
            .await
            .unwrap();
    }
    let list = queue(&db, "pending", "", &name).await;
    assert_eq!(list[0]["version"], 2);
    assert!(list[0]["data"].is_null() && list[0]["photos"].is_null());
    let detail = queue(&db, "pending", &event, "").await;
    assert_eq!(detail[0]["data"]["summary"], "仅详情可见");
    assert_eq!(detail[0]["photos"]["poster"], "AQID");
    let decision = |action: &str, version: i32| json!({"action":action,"id":event,"version":version,"reason":"核实"});
    assert_eq!(act(&db, decision("approve", 1)).await, Code::CONFLICT);
    assert_eq!(act(&db, decision("verify", 2)).await, Code::CONFLICT);
    assert_eq!(act(&db, decision("verify", 1)).await, Code::OK);
    assert_eq!(act(&db, decision("return", 2)).await, Code::OK);
    assert_eq!(queue(&db, "published", &event, "").await[0]["version"], 1);
    assert_eq!(act(&db, decision("approve", 2)).await, Code::CONFLICT);
    sqlx::query(insert)
        .bind(&event)
        .bind(3)
        .bind("pending")
        .bind(&body)
        .execute(&db)
        .await
        .unwrap();
    assert_eq!(act(&db, decision("approve", 3)).await, Code::OK);
    assert_eq!(act(&db, decision("approve", 3)).await, Code::CONFLICT);
    assert_eq!(
        queue(&db, "published", &event, "").await[0]["creditVerified"],
        false
    );
    assert_eq!(act(&db, decision("verify", 1)).await, Code::CONFLICT);
    assert_eq!(act(&db, decision("verify", 3)).await, Code::OK);
    assert_eq!(
        queue(&db, "published", &event, "").await[0]["creditVerified"],
        true
    );
    assert_eq!(act(&db, decision("unverify", 3)).await, Code::OK);
    assert_eq!(act(&db, decision("hide", 1)).await, Code::CONFLICT);
    assert_eq!(queue(&db, "published", &event, "").await[0]["version"], 3);
    let report_sql = "INSERT INTO campus.event_report(event,version,reporter,note)
         VALUES ($1::text::uuid,$2,$3,'请复核') RETURNING id::text";
    let report: String = sqlx::query_scalar(report_sql)
        .bind(&event)
        .bind(3)
        .bind(other)
        .fetch_one(&db)
        .await
        .unwrap();
    let details = queue(&db, "reports", &report, "").await;
    assert_eq!(details[0]["reason"], "请复核");
    assert!(details[0].get("reporter").is_none());
    sqlx::query(insert)
        .bind(&event)
        .bind(4)
        .bind("pending")
        .bind(&body)
        .execute(&db)
        .await
        .unwrap();
    let mut hide = decision("hide", 3);
    hide["report"] = json!(report);
    assert_eq!(act(&db, hide).await, Code::OK);
    assert!(queue(&db, "reports", &report, "").await.is_empty());
    assert!(queue(&db, "published", &event, "").await.is_empty());
    assert!(queue(&db, "pending", &event, "").await.is_empty());
    assert_eq!(act(&db, decision("approve", 4)).await, Code::CONFLICT);
    let count: i64 = sqlx::query_scalar(
        "SELECT count(*) FROM management.audit WHERE action='events'
          AND success AND strpos(target,$1)>0 AND strpos(target,$2)>0",
    )
    .bind(&event)
    .bind(&report)
    .fetch_one(&db)
    .await
    .unwrap();
    assert_eq!(count, 1);

    // 学校原文已过期时仅保留纠错说明，管理员仍可结案。
    let gone: String = sqlx::query_scalar("SELECT uuidv7()::text")
        .fetch_one(&db)
        .await
        .unwrap();
    let school: String = sqlx::query_scalar(report_sql)
        .bind(&gone)
        .bind(1)
        .bind(other)
        .fetch_one(&db)
        .await
        .unwrap();
    let item = queue(&db, "reports", &school, "").await.remove(0);
    assert_eq!(item["source"], "school");
    assert!(item["data"].is_null());
    let resolve = json!({"action":"resolve","id":school,"version":1,"reason":"复核"});
    assert_eq!(act(&db, resolve.clone()).await, Code::OK);
    assert_eq!(act(&db, resolve).await, Code::CONFLICT);
    assert_eq!(
        act(
            &db,
            json!({"action":"hide","id":org_event,"version":1,"reason":"结束"})
        )
        .await,
        Code::OK
    );
}
