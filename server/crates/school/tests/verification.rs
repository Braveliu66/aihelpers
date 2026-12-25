use sqlx::PgPool;
use youpu_school::sync;

#[tokio::test]
#[ignore = "isolated postgres"]
async fn verified_enrollment_is_bound_to_authorized_identity() {
    let pool = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    let name: String = sqlx::query_scalar("SELECT current_database()")
        .fetch_one(&pool)
        .await
        .unwrap();
    assert_eq!(name, "aihelper_test");
    sync::init(&pool).await.unwrap();
    let mut tx = pool.begin().await.unwrap();
    let direct:i64=sqlx::query_scalar("INSERT INTO app_account(username,school_subject) VALUES('test:identity:direct',sha256('hitwh:student-verify')) RETURNING id").fetch_one(&mut *tx).await.unwrap();
    let bound:i64=sqlx::query_scalar("INSERT INTO app_account(username,password_hash) VALUES('test:identity:bound','demo') RETURNING id").fetch_one(&mut *tx).await.unwrap();
    let visible = "SELECT account FROM academic.friendship_identity WHERE account IN ($1,$2)";
    let seed = "INSERT INTO academic.enrollment_verification(account,subject,checked_at,valid_until,gender,enrolled)
        SELECT account,subject,now(),now()+interval '1 day','female',true FROM academic.verification_subject WHERE account=$1";
    let access = || {
        sqlx::query_scalar::<_, i64>(visible)
            .bind(direct)
            .bind(bound)
    };
    assert!(access().fetch_all(&mut *tx).await.unwrap().is_empty());
    sqlx::query(seed)
        .bind(direct)
        .execute(&mut *tx)
        .await
        .unwrap();
    assert_eq!(access().fetch_all(&mut *tx).await.unwrap(), vec![direct]);
    sqlx::query(
        "INSERT INTO school_identity(school,student,profile_id,account_id)
      VALUES('hitwh','student-verify',gen_random_uuid(),$1)",
    )
    .bind(bound)
    .execute(&mut *tx)
    .await
    .unwrap();
    assert!(access().fetch_all(&mut *tx).await.unwrap().is_empty());
    sqlx::query(seed)
        .bind(bound)
        .execute(&mut *tx)
        .await
        .unwrap();
    assert_eq!(access().fetch_all(&mut *tx).await.unwrap(), vec![bound]);
    for change in [
        "gender=null",
        "gender='female',enrolled=false",
        "enrolled=true,valid_until=now()",
    ] {
        sqlx::query(&format!(
            "UPDATE academic.enrollment_verification SET {change} WHERE account=$1"
        ))
        .bind(bound)
        .execute(&mut *tx)
        .await
        .unwrap();
        assert!(access().fetch_all(&mut *tx).await.unwrap().is_empty());
    }
    sqlx::query("UPDATE academic.enrollment_verification SET valid_until=now()+interval '1 day' WHERE account=$1").bind(bound).execute(&mut *tx).await.unwrap();
    assert_eq!(access().fetch_all(&mut *tx).await.unwrap(), vec![bound]);
    sqlx::query("UPDATE school_identity SET active=false WHERE account_id=$1")
        .bind(bound)
        .execute(&mut *tx)
        .await
        .unwrap();
    assert!(access().fetch_all(&mut *tx).await.unwrap().is_empty());
    tx.rollback().await.unwrap();
}
