use super::*;

pub(crate) async fn review_db() -> PgPool {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    youpu_school::sync::init(&db).await.unwrap();
    let mut tx = db.begin().await.unwrap();
    sqlx::query("SELECT pg_advisory_xact_lock(710019)")
        .execute(&mut *tx)
        .await
        .unwrap();
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('friendship.profile') IS NOT NULL")
        .fetch_one(&mut *tx)
        .await
        .unwrap()
    {
        sqlx::raw_sql(include_str!("../../../migrations/019_friendship.sql"))
            .execute(&mut *tx)
            .await
            .unwrap();
        sqlx::raw_sql(include_str!("../../../migrations/020_friendship_chat.sql"))
            .execute(&mut *tx)
            .await
            .unwrap();
    }
    for (table, script) in [
        ("market.delivery", include_str!("../../../migrations/014_market.sql")),
        ("teams.room", include_str!("../../../migrations/033_teams.sql")),
        ("campus.profile_revision", include_str!("../../../migrations/039_appearance.sql")),
        ("teams.publisher", include_str!("../../../migrations/040_pairing.sql")),
        ("management.review_device", include_str!("../../../migrations/041_moderation.sql")),
        ("management.feedback_read", include_str!("../../../migrations/045_mobile_feedback.sql")),
    ] {
        if !sqlx::query_scalar::<_,bool>("SELECT to_regclass($1) IS NOT NULL")
            .bind(table).fetch_one(&mut *tx).await.unwrap() {
            sqlx::raw_sql(script).execute(&mut *tx).await.unwrap();
            if table == "market.delivery" {
                sqlx::raw_sql(include_str!("../../demo/src/market/listings.sql"))
                    .execute(&mut *tx).await.unwrap();
            }
        }
    }
    tx.commit().await.unwrap();
    db
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn friendship_review_version_privacy_and_controls() {
    let db = review_db().await;
    let mut tx = db.begin().await.unwrap();
    let (account,public_id):(i64,String)=sqlx::query_as(
     r#"WITH a AS (INSERT INTO app_account(username,school_subject)
       VALUES('fixture-friend-admin',sha256('test:friend-admin')) RETURNING id)
     INSERT INTO friendship.profile(account,draft) SELECT id,'{"nickname":"新版","intro":"简介","avatar":"data:image/jpeg;base64,AQID","hidden":"不应出现"}' FROM a RETURNING account,public_id::text"#)
        .fetch_one(&mut *tx).await.unwrap();
    let review: String = sqlx::query_scalar(
        r#"INSERT INTO friendship.review(account,kind,content)
       VALUES ($1,'card','{"nickname":"新版","intro":"简介","avatar":"data:image/jpeg;base64,AQID"}') RETURNING id::text"#,
    )
    .bind(account)
    .fetch_one(&mut *tx)
    .await
    .unwrap();
    let report: String = sqlx::query_scalar(
        "INSERT INTO friendship.report(account,peer,reason,evidence,state,appeal)
       VALUES ($1,$1,'测试','仅供详情展示','appeal','请复核') RETURNING id::text",
    )
    .bind(account)
    .fetch_one(&mut *tx)
    .await
    .unwrap();
    tx.commit().await.unwrap();

    for kind in ["rounds", "reports", "members", "reviews", "settings"] {
        let q = Filter {
            kind: kind.into(),
            ..Default::default()
        };
        let Ok(data) = read(&db, "friendship", q).await else {
            panic!("read {kind}")
        };
        assert!(!data.to_string().contains("不应出现"));
        assert!(!data.to_string().contains("仅供详情展示"));
        assert!(!data.to_string().contains("base64,AQID"));
    }
    let detail = Filter {
        kind: "reports".into(),
        id: report.clone(),
        ..Default::default()
    };
    let Ok(data) = read(&db, "friendship", detail).await else {
        panic!("read evidence")
    };
    assert_eq!(data["items"][0]["evidence"], "仅供详情展示");

    let approve = json!({"action":"approve","id":review,"reason":"test"});
    assert!(change(&db, "test", "friendship", &approve).await.is_ok());
    assert!(change(&db, "test", "friendship", &approve).await.is_err());
    let nickname: String =
        sqlx::query_scalar("SELECT nickname FROM friendship.profile WHERE account=$1")
            .bind(account)
            .fetch_one(&db)
            .await
            .unwrap();
    assert_eq!(nickname, "新版");
    let avatar: String =
        sqlx::query_scalar("SELECT avatar FROM friendship.profile WHERE account=$1")
            .bind(account)
            .fetch_one(&db)
            .await
            .unwrap();
    assert_eq!(avatar, "data:image/jpeg;base64,AQID");
    for action in ["suspend", "restore"] {
        let cmd = json!({"id":public_id,"action":action,"reason":"test"});
        assert!(change(&db, "test", "friendship", &cmd).await.is_ok());
        assert!(change(&db, "test", "friendship", &cmd).await.is_err());
    }
    let close = json!({"id":report,"action":"close","reason":"test","reply":"处理完成"});
    assert!(change(&db, "test", "friendship", &close).await.is_ok());
    assert!(change(&db, "test", "friendship", &close).await.is_err());
    let count:i64=sqlx::query_scalar("SELECT count(*) FROM management.audit WHERE action='friendship' AND target LIKE '%'||$1 AND success")
      .bind(review).fetch_one(&db).await.unwrap();
    assert_eq!(count, 1);

    // 模拟报名后重新提交回答。过期内容不能覆盖当前申请，已建批次配置不随后台修改。
    let mut tx = db.begin().await.unwrap();
    sqlx::query(
        "INSERT INTO friendship.round(id,cutoff,reveal_at,config)
        SELECT '2099-01-02',now(),now(),config FROM friendship.settings",
    )
    .execute(&mut *tx)
    .await
    .unwrap();
    sqlx::query(
        r#"INSERT INTO friendship.registration(account,round_id,data,card,revision)
        VALUES ($1,'2099-01-02','{"request":{"weeklyAnswer":"新版"}}','{}',1)"#,
    )
    .bind(account)
    .execute(&mut *tx)
    .await
    .unwrap();
    let id: String = sqlx::query_scalar(
        r#"INSERT INTO friendship.review(account,round_id,kind,content)
        VALUES ($1,'2099-01-02','weekly','{"weeklyAnswer":"旧版"}') RETURNING id::text"#,
    )
    .bind(account)
    .fetch_one(&mut *tx)
    .await
    .unwrap();
    let cmd = json!({"action":"approve","id":id});
    assert!(friendship::change(&mut tx, &cmd).await.is_err());
    sqlx::query(
        r#"UPDATE friendship.review SET content='{"weeklyAnswer":"新版"}' WHERE id::text=$1"#,
    )
    .bind(id)
    .execute(&mut *tx)
    .await
    .unwrap();
    assert!(friendship::change(&mut tx, &cmd).await.is_ok());
    let answer: String = sqlx::query_scalar(
        "SELECT card->>'weeklyAnswer' FROM friendship.registration
        WHERE account=$1 AND round_id='2099-01-02'",
    )
    .bind(account)
    .fetch_one(&mut *tx)
    .await
    .unwrap();
    assert_eq!(answer, "新版");
    let version: i32 =
        sqlx::query_scalar("SELECT (config->>'version')::integer FROM friendship.settings")
            .fetch_one(&mut *tx)
            .await
            .unwrap();
    let cmd = json!({"action":"config","version":version,"patch":{"threshold":90}});
    assert!(friendship::change(&mut tx, &cmd).await.is_ok());
    assert!(friendship::change(&mut tx, &cmd).await.is_err());
    let old: i32 = sqlx::query_scalar(
        "SELECT (config->>'version')::integer FROM friendship.round WHERE id='2099-01-02'",
    )
    .fetch_one(&mut *tx)
    .await
    .unwrap();
    assert_eq!(old, version);
    tx.rollback().await.unwrap();
}
