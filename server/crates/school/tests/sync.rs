use serde_json::json;
use youpu_school::sync::*;

#[tokio::test]
#[ignore = "isolated postgres"]
async fn cumulative_gpa_history_only_tracks_personal_metric_changes() {
    let db = sqlx::PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(
        sqlx::query_scalar::<_, String>("select current_database()")
            .fetch_one(&db)
            .await
            .unwrap(),
        "aihelper_test"
    );
    init(&db).await.unwrap();
    let id = bind(&db, &uuid::Uuid::new_v4().to_string(), "test-history", None)
        .await
        .unwrap();
    let other = bind(
        &db,
        &uuid::Uuid::new_v4().to_string(),
        "test-history-b",
        None,
    )
    .await
    .unwrap();
    let job = enqueue(&db, id, "gpa", "refresh").await.unwrap();
    let summary = |value: &str, rank: i32, total: i32| {
        record(
            "cumulative",
            "summary",
            json!({"average_text":value,"rank":[rank,total],"exam_points":303}),
        )
    };
    let base = summary("80.00", 8, 30);
    save(&db, id, job, "gpa", &[base]).await.unwrap();
    let first = filtered(&db, id, "gpa", Some("cumulative"), None)
        .await
        .unwrap();
    assert_eq!(first[0]["history"][0]["checkedAt"], first[0]["checkedAt"]);
    for point in [
        summary("80.00", 8, 30),
        summary("80.0", 8, 30),
        summary("81.00", 8, 30),
        summary("81.00", 7, 30),
        summary("81.00", 7, 31),
        summary("80.00", 8, 30),
        record(
            "semester",
            "T",
            json!({"average_text":"84.00","rank":[4,30]}),
        ),
    ] {
        save(&db, id, job, "gpa", &[point]).await.unwrap();
    }
    let all = results(&db, id, "gpa").await.unwrap();
    assert!(all[1].get("history").is_none());
    let history = all[0]["history"].as_array().unwrap();
    assert_eq!(history.len(), 5);
    assert_eq!(history[0], first[0]["history"][0]);
    assert_eq!(
        history[0]["data"],
        json!({"average_text":"80.00","average":80.0,"rank":[8,30]})
    );
    assert_eq!(history[1]["data"]["average_text"], "81.00");
    assert_eq!(history[2]["data"]["rank"], json!([7, 30]));
    assert_eq!(history[3]["data"]["rank"], json!([7, 31]));
    assert_eq!(history[4]["data"], history[0]["data"]);
    let job_b = enqueue(&db, other, "gpa", "refresh").await.unwrap();
    save(&db, other, job_b, "gpa", &[summary("75.00", 12, 20)])
        .await
        .unwrap();
    let theirs = results(&db, other, "gpa").await.unwrap();
    assert_eq!(theirs[0]["history"].as_array().unwrap().len(), 1);
    assert_eq!(theirs[0]["history"][0]["data"]["rank"], json!([12, 20]));
    sqlx::query("DELETE FROM school_identity WHERE id=$1")
        .bind(id)
        .execute(&db)
        .await
        .unwrap();
    assert_eq!(
        sqlx::query_scalar::<_, i64>("SELECT count(*) FROM academic.gpa_history WHERE owner=$1")
            .bind(id)
            .fetch_one(&db)
            .await
            .unwrap(),
        0
    );
}

#[tokio::test]
#[ignore = "isolated postgres"]
async fn scoped_jobs_and_atomic_versions() {
    let pool = sqlx::PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(
        sqlx::query_scalar::<_, String>("select current_database()")
            .fetch_one(&pool)
            .await
            .unwrap(),
        "aihelper_test"
    );
    init(&pool).await.unwrap();
    let id = bind(
        &pool,
        &uuid::Uuid::new_v4().to_string(),
        "test-student",
        None,
    )
    .await
    .unwrap();
    let (a, b) = tokio::join!(
        enqueue(&pool, id, "scores", "all"),
        enqueue(&pool, id, "scores", "all")
    );
    let job = a.unwrap();
    assert_eq!(job, b.unwrap());
    let other = bind(&pool, &uuid::Uuid::new_v4().to_string(), "test-other", None)
        .await
        .unwrap();
    assert!(!cancel(&pool, other, job).await.unwrap());
    let data = vec![record("all", "a", json!({"mark":"1"}))];
    assert_eq!(
        save(&pool, id, job, "scores", &data).await.unwrap(),
        [1, 0, 0]
    );
    assert_eq!(
        save(&pool, id, job, "scores", &data).await.unwrap(),
        [0, 0, 1]
    );
    assert_eq!(
        save(
            &pool,
            id,
            job,
            "scores",
            &[record("all", "a", json!({"mark":"2"}))]
        )
        .await
        .unwrap(),
        [0, 1, 0]
    );
    assert!(save(&pool, id, job, "scores", &[]).await.is_err());
    assert_eq!(results(&pool, other, "scores").await.unwrap(), json!([]));
    assert_eq!(
        results(&pool, id, "scores").await.unwrap()[0]["data"]["mark"],
        "2"
    );
    assert!(cancel(&pool, id, job).await.unwrap());
    assert!(save(&pool, id, job, "scores", &data).await.is_err());
    let g = enqueue(&pool, id, "gpa", "all").await.unwrap();
    let s = enqueue(&pool, id, "scores", "all").await.unwrap();
    let course = json!({"kind":"期末成绩查询","course":{"课程代码":"X","课程名称":"example","开课院系":"Y"}});
    save(
        &pool,
        id,
        g,
        "gpa",
        &[record(
            "courses",
            "key",
            json!({"term":"T","code":"X","name":"example","department":"Y"}),
        )],
    )
    .await
    .unwrap();
    save(
        &pool,
        id,
        s,
        "scores",
        &[record("T", "attempt1", course.clone())],
    )
    .await
    .unwrap();
    assert_eq!(
        results(&pool, id, "gpa").await.unwrap()[0]["scoreKey"],
        "attempt1"
    );
    save(&pool, id, s, "scores", &[record("T", "attempt2", course)])
        .await
        .unwrap();
    assert!(results(&pool, id, "gpa").await.unwrap()[0]["scoreKey"].is_null());
}

#[tokio::test]
#[ignore = "isolated postgres"]
async fn daily_rooms_and_personal_cycle() {
    let pool = sqlx::PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(
        sqlx::query_scalar::<_, String>("select current_database()")
            .fetch_one(&pool)
            .await
            .unwrap(),
        "aihelper_test"
    );
    init(&pool).await.unwrap();
    let id = bind(&pool, &uuid::Uuid::new_v4().to_string(), "test-cycle", None)
        .await
        .unwrap();
    assert_eq!(due(&pool, id).await.unwrap(), 0);
    sqlx::query("update school_identity set background_until=now()+interval '2 days' where id=$1")
        .bind(id)
        .execute(&pool)
        .await
        .unwrap();
    assert_eq!(due(&pool, id).await.unwrap(), 4);
    assert_eq!(due(&pool, id).await.unwrap(), 0);
    sqlx::query("UPDATE school_job SET state='done',created_at=now()-interval '1 day',updated_at=now()-interval '1 day' WHERE owner=$1")
        .bind(id).execute(&pool).await.unwrap();
    sqlx::query("UPDATE school_identity SET score_daily_until=(now() AT TIME ZONE 'Asia/Shanghai')::date WHERE id=$1")
        .bind(id).execute(&pool).await.unwrap();
    assert_eq!(due(&pool, id).await.unwrap(), 2);
    let daily: Vec<String> = sqlx::query_scalar(
        "SELECT section FROM school_job WHERE owner=$1 AND state='queued' ORDER BY section",
    )
    .bind(id)
    .fetch_all(&pool)
    .await
    .unwrap();
    assert_eq!(daily, ["gpa", "scores"]);
    sqlx::query(
        "UPDATE school_job SET state='failed',updated_at=now()-interval '2 hours'
        WHERE owner=$1 AND state='queued' AND section='scores'",
    )
    .bind(id)
    .execute(&pool)
    .await
    .unwrap();
    assert_eq!(due(&pool, id).await.unwrap(), 1);
    assert_eq!(due(&pool, id).await.unwrap(), 0);
    sqlx::query("UPDATE school_identity SET cet_release=(now() AT TIME ZONE 'Asia/Shanghai')::date WHERE id=$1").bind(id).execute(&pool).await.unwrap();
    assert_eq!(due(&pool, id).await.unwrap(), 1);
    assert_eq!(due(&pool, id).await.unwrap(), 0);
    sqlx::query("UPDATE school_identity SET background_until=now() WHERE id=$1")
        .bind(id)
        .execute(&pool)
        .await
        .unwrap();
    let job = sqlx::query_scalar("SELECT id FROM school_job WHERE owner=$1 AND section='cet'")
        .bind(id)
        .fetch_one(&pool)
        .await
        .unwrap();
    assert!(
        save(
            &pool,
            id,
            job,
            "cet",
            &[record("T", "score", json!({"score":1}))]
        )
        .await
        .is_err()
    );
    // 北京时间跨日即允许首个教务会话领取。非教学日和同日后续会话不触发查询。
    let (before, first, later, next): (String, String, String, String) = sqlx::query_as(
        "SELECT (starts::timestamp-interval '1 second')::text,starts::timestamp::text,
            (starts::timestamp+interval '5 hours 1 minute')::text,(starts+1)::timestamp::text
         FROM campus.feed_term WHERE school='hitwh'",
    )
    .fetch_one(&pool)
    .await
    .unwrap();
    assert!(!claim_rooms(&pool, &before).await.unwrap());
    let (one, two) = tokio::join!(claim_rooms(&pool, &first), claim_rooms(&pool, &first));
    assert_ne!(one.unwrap(), two.unwrap());
    assert!(!claim_rooms(&pool, &later).await.unwrap());
    assert!(claim_rooms(&pool, &next).await.unwrap());
}

#[tokio::test]
#[ignore = "isolated postgres"]
async fn validated_empty_first_sections_do_not_repeat() {
    let db = sqlx::PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    init(&db).await.unwrap();
    let id = bind(&db, &uuid::Uuid::new_v4().to_string(), "zero-cycle", None)
        .await
        .unwrap();
    sqlx::query("INSERT INTO school_job(owner,section,scope,state)
        SELECT $1,section,'mobile:all','done' FROM unnest(ARRAY['scores','innovation','exams','cet']) section")
        .bind(id).execute(&db).await.unwrap();
    youpu_school::worker::first(&db, id).await.unwrap();
    let repeated: i64 = sqlx::query_scalar(
        "SELECT count(*) FROM school_job WHERE owner=$1 AND state='queued'
        AND section IN ('scores','innovation','exams','cet')",
    )
    .bind(id)
    .fetch_one(&db)
    .await
    .unwrap();
    assert_eq!(repeated, 0);
}

#[tokio::test]
#[ignore = "isolated postgres"]
async fn first_collection_ignores_legacy_rows_and_resumes_by_scope() {
    use youpu_school::worker::first;
    let db = sqlx::PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(
        sqlx::query_scalar::<_, String>("select current_database()")
            .fetch_one(&db)
            .await
            .unwrap(),
        "aihelper_test"
    );
    init(&db).await.unwrap();
    let id = bind(&db, &uuid::Uuid::new_v4().to_string(), "school-test", None)
        .await
        .unwrap();
    sqlx::query("insert into school_record(owner,section,scope,item,data) values($1,'scores','T','old','{}')").bind(id).execute(&db).await.unwrap();
    let old = enqueue(&db, id, "scores", "all").await.unwrap();
    sqlx::query("update school_job set state='done', structured=false where id=$1")
        .bind(old)
        .execute(&db)
        .await
        .unwrap();
    assert_eq!(results(&db, id, "scores").await.unwrap(), json!([]));
    first(&db, id).await.unwrap();
    first(&db, id).await.unwrap();
    let jobs = sqlx::query_as::<_, (i64, String, String)>(
        "select id,section,scope from school_job where owner=$1 and state='queued' order by id",
    )
    .bind(id)
    .fetch_all(&db)
    .await
    .unwrap();
    assert_eq!(jobs.len(), 10);
    assert_eq!(jobs[0].1, "profile");
    let profile = json!({"学号":"school-test","学校":"测试学校","校区":"A","姓名":"甲","性别":"女","学院":"X","专业":"Y","年级":"Z","班级":"B"});
    save(
        &db,
        id,
        jobs[0].0,
        "profile",
        &[record("current", "profile", profile.clone())],
    )
    .await
    .unwrap();
    assert_eq!(
        sqlx::query_scalar::<_, String>(
            "select major from academic.student_directory where owner=$1"
        )
        .bind(id)
        .fetch_one(&db)
        .await
        .unwrap(),
        "Y"
    );
    let mut changed = profile;
    changed["专业"] = json!("Z");
    save(
        &db,
        id,
        jobs[0].0,
        "profile",
        &[record("current", "profile", changed.clone())],
    )
    .await
    .unwrap();
    changed["学号"] = json!("other");
    assert!(
        save(
            &db,
            id,
            jobs[0].0,
            "profile",
            &[record("current", "profile", changed)]
        )
        .await
        .is_err()
    );
    assert_eq!(
        sqlx::query_scalar::<_, i64>("select count(*) from academic.enrollments where owner=$1")
            .bind(id)
            .fetch_one(&db)
            .await
            .unwrap(),
        2
    );
    let mut invalid = results(&db, id, "profile").await.unwrap()[0]["data"].clone();
    invalid["性别"] = json!(null);
    assert_eq!(
        save(
            &db,
            id,
            jobs[0].0,
            "profile",
            &[record("current", "profile", invalid)]
        )
        .await,
        Err("gender_unverified")
    );
    assert_eq!(
        results(&db, id, "profile").await.unwrap()[0]["data"]["性别"],
        "女"
    );
    assert_eq!(
        sqlx::query_scalar::<_, String>(
            "select major from academic.student_directory where owner=$1"
        )
        .bind(id)
        .fetch_one(&db)
        .await
        .unwrap(),
        "Z"
    );
    let grade = |v: &str| {
        record(
            "T",
            "k",
            json!({"kind":"期末成绩查询","course":{"课程代码":"X","课程名称":"Y","开课院系":"Z","最终成绩":v}}),
        )
    };
    for value in ["10", "11"] {
        save(&db, id, jobs[5].0, "scores", &[grade(value)])
            .await
            .unwrap();
    }
    assert_eq!(
        sqlx::query_scalar::<_, String>("select final_grade from academic.grades where owner=$1")
            .bind(id)
            .fetch_one(&db)
            .await
            .unwrap(),
        "11"
    );
    assert_eq!(
        filtered(&db, id, "scores", Some("T"), None)
            .await
            .unwrap()
            .as_array()
            .unwrap()
            .len(),
        1
    );
    assert_eq!(
        filtered(&db, id, "scores", Some("T2"), None).await.unwrap(),
        json!([])
    );
    let gpa = vec![
        record(
            "cumulative",
            "summary",
            json!({"average_text":"1.23","rank":[1,2]}),
        ),
        record("courses", "a", json!({"code":"X"})),
    ];
    assert_eq!(
        save(&db, id, jobs[3].0, "gpa", &gpa).await.unwrap(),
        [2, 0, 0]
    );
    assert_eq!(
        filtered(&db, id, "gpa", Some("cumulative"), None)
            .await
            .unwrap()
            .as_array()
            .unwrap()
            .len(),
        1
    );
    assert_eq!(
        sqlx::query_scalar::<_, i64>("select count(*) from school_history where owner=$1")
            .bind(id)
            .fetch_one(&db)
            .await
            .unwrap(),
        0
    );
    assert_eq!(
        sqlx::query_scalar::<_, i64>(
            "select count(*) from academic.course_enrollments where owner=$1"
        )
        .bind(id)
        .fetch_one(&db)
        .await
        .unwrap(),
        1
    );
    sqlx::query("update school_job set state=case when section in ('profile','scores') then 'done' else 'failed' end where owner=$1").bind(id).execute(&db).await.unwrap();
    first(&db, id).await.unwrap();
    assert_eq!(
        sqlx::query_scalar::<_, i64>(
            "select count(*) from school_job where owner=$1 and state='queued'"
        )
        .bind(id)
        .fetch_one(&db)
        .await
        .unwrap(),
        8
    );
}
