//! 服务与采集相互独立。仅在本机开发库显式启用，按校方身份恢复浏览器。
use crate::{
    academic::{Result, profile, string},
    browser::Profile,
    entry, rooms,
    sync::due,
    worker::{Worker, drain},
};
use sqlx::PgPool;
use std::{path::Path, time::Duration};

async fn minimize(page: &chromiumoxide::Page) -> Result<()> {
    use chromiumoxide::cdp::browser_protocol::browser::{
        Bounds, GetWindowForTargetParams, SetWindowBoundsParams, WindowState,
    };
    let window = page
        .execute(GetWindowForTargetParams::default())
        .await
        .map_err(|_| "window_query")?
        .result;
    let bounds = Bounds {
        window_state: Some(WindowState::Minimized),
        ..Default::default()
    };
    page.execute(SetWindowBoundsParams::new(window.window_id, bounds))
        .await
        .map_err(|_| "window_minimize")?;
    Ok(())
}

async fn execute(db: &PgPool, owner: i64, profile_id: &str) -> Result<()> {
    let key = profile_id.parse().map_err(|_| "invalid_profile")?;
    let p = Profile::for_identity(Path::new(".local/school-walk"), key);
    // 本机身份在普通窗口登录。实测同一配置切换无头后，访问门户时认证票据消失。
    let session = p.launch_walk(true).await?;
    let result = async {
        let _portal=entry::restore_portal(session.browser()).await?;
        let tab=entry::resume(session.browser()).await?;
        minimize(&tab).await?;
        let person=profile(&tab).await?;
        let verified=sqlx::query_scalar::<_,bool>(
            "SELECT EXISTS(SELECT 1 FROM school_identity WHERE id=$1 AND active AND student=$2 AND profile_id=$3::uuid)"
        ).bind(owner).bind(string(&person["学号"])?).bind(profile_id)
            .fetch_one(db).await.map_err(|_|"identity_read")?;
        if !verified{return Err("identity_mismatch")}
        {
            crate::verification::refresh_requested(db,session.browser(),string(&person["学号"])?).await;
            drain(&Worker{db,browser:session.browser(),page:&tab,id:owner,mobile_week:None},&person).await
        }
    }.await;
    session.close().await?;
    result
}

const COLLECTOR_DB: &str = "collector_db";
// 使用公共账号时仅取学号核实主体，后续只允许进入空教室。
async fn public_session(
    db: &PgPool,
    key: uuid::Uuid,
    revision: i64,
    verify: bool,
    registered: bool,
    check_only: bool,
) -> Result<()> {
    use crate::academic::{call, open};
    let p = Profile::for_identity(Path::new(rooms::PROFILE_ROOT), key);
    if verify {
        p.finish_walk(false)?;
    }
    let secret: Option<Vec<u8>> =
        sqlx::query_scalar("SELECT sealed FROM management.collector_login WHERE profile=$1::uuid")
            .bind(key.to_string())
            .fetch_optional(db)
            .await
            .map_err(|_| COLLECTOR_DB)?;
    let session = if secret.is_some() {
        p.launch_mobile(false).await?
    } else {
        p.launch_walk(true).await?
    };
    let b = session.browser();
    let run = async {
        let mut expected = None;
        let tab = if let Some(data) = &secret {
            let (tab, student) = tokio::time::timeout(
                Duration::from_secs(960),
                crate::collector::login(db, key, revision, data, b),
            )
            .await
            .map_err(|_| "login_timeout")??;
            expected = Some(student);
            tab
        } else if verify {
            let portal = entry::login_page(b).await?;
            entry::remember(&portal).await?;
            portal.bring_to_front().await.map_err(|_| "focus_failed")?;
            // 凭据、多因子验证和设备信任均由持有人在校方窗口完成。
            loop {
                tokio::time::sleep(Duration::from_secs(1)).await;
                if !b
                    .pages()
                    .await
                    .is_ok_and(|tabs| tabs.iter().any(|t| t.target_id() == portal.target_id()))
                {
                    return Err("login_closed");
                }
                match entry::observe(&portal).await {
                    Ok("PORTAL_READY") => break,
                    Err(e @ ("school_http_404" | "school_browser_error")) => return Err(e),
                    _ => (),
                }
            }
            entry::academic_login(b, &portal).await?
        } else {
            entry::restore_portal(b).await?;
            let t = entry::resume(b).await?;
            minimize(&t).await?;
            t
        };
        open(&tab, "个人信息").await?;
        let student = call(&tab, "profile", serde_json::Value::Null, &["学号"]).await?;
        let number = string(&student["学号"])?;
        if expected.as_deref().is_some_and(|id| id != number) {
            return Err("identity_mismatch");
        }
        rooms::verify_profile(db, key, number, verify && !registered).await?;
        if secret.is_some() {
            sqlx::query("UPDATE management.collector_login l SET verified_at=now() FROM management.public_collector p
                WHERE p.profile=l.profile AND p.profile=$1::uuid AND revision=$2 AND ($3 OR verified_at IS NULL OR verified_at<=now()-interval '7 days')")
                .bind(key.to_string()).bind(revision).bind(verify).execute(db).await.map_err(|_|COLLECTOR_DB)?;
        }
        if verify || check_only {
            Ok(())
        } else {
            rooms::collect(db, &tab, (key, revision)).await
        }
    };
    let revoked = async {
        loop {
            tokio::time::sleep(Duration::from_secs(2)).await;
            let valid=sqlx::query_scalar::<_,bool>("SELECT EXISTS(SELECT FROM management.public_collector WHERE profile=$1::uuid AND revision=$2)")
                .bind(key.to_string()).bind(revision).fetch_one(db).await.map_err(|_|COLLECTOR_DB)?;
            if !valid {
                return Err("permission_changed");
            }
        }
    };
    let outcome = tokio::select! {
        result=run=>result, result=revoked=>result,
        _=tokio::time::sleep(Duration::from_secs(900)),if verify && secret.is_none()=>Err("login_timeout")
    };
    let close = session.close().await;
    p.finish_walk(close.is_ok() && (outcome.is_ok() || outcome == Err("permission_changed")))?;
    close?;
    outcome
}

// 在校方独占锁内重新读配置，避免旧指令重复开窗。首次启用允许 05:00 前完成首采。
const PENDING:&str="WITH jobs AS (SELECT p.*,local_time,
    (checked_at IS NULL OR local_time::time>=time '05:00')
    AND EXISTS(SELECT FROM campus.feed_term WHERE school='hitwh' AND local_time::date BETWEEN starts AND ends)
    AND NOT EXISTS(SELECT FROM school_room_run WHERE school='hitwh' AND run_date=local_time::date) AS collect_due,
    l.verified_at<=now()-interval '7 days' AS check_due
    FROM management.public_collector p LEFT JOIN management.collector_login l USING(profile)
    CROSS JOIN (SELECT now() AT TIME ZONE 'Asia/Shanghai' local_time) clock)
    SELECT profile::text,revision,state,registered,changed_at>now()-interval '2 minutes',
    local_time::date::text,NOT collect_due FROM jobs
    WHERE state IN ('removing','verifying') OR (state='enabled' AND (collect_due OR check_due))
    ORDER BY state='removing' DESC,state='verifying' DESC,id LIMIT 1";

const CLAIM:&str="INSERT INTO school_room_run(school,run_date,state)
            SELECT school,$3::date,'running' FROM management.public_collector WHERE profile=$1::uuid AND revision=$2 AND state='enabled'
            ON CONFLICT DO NOTHING";

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn public_collector_claims_once_after_five() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::sync::init(&db).await.unwrap();
    let mut tx = db.begin().await.unwrap();
    // 行变更随事务回滚，测试不打开浏览器。
    sqlx::query("DELETE FROM management.public_collector")
        .execute(&mut *tx)
        .await
        .unwrap();
    sqlx::query(
        "UPDATE campus.feed_term SET starts='2026-08-31',ends='2027-01-10' WHERE school='hitwh'",
    )
    .execute(&mut *tx)
    .await
    .unwrap();
    let profile:String=sqlx::query_scalar("INSERT INTO management.public_collector(alias,state,checked_at) VALUES('test-five','enabled',now()) RETURNING profile::text").fetch_one(&mut *tx).await.unwrap();
    let pending = |time: &str| {
        PENDING.replace(
            "now() AT TIME ZONE 'Asia/Shanghai'",
            &format!("timestamp '2026-09-20 {time}'"),
        )
    };
    assert!(
        sqlx::query(&pending("04:59"))
            .fetch_optional(&mut *tx)
            .await
            .unwrap()
            .is_none()
    );
    assert!(
        sqlx::query(&pending("05:00"))
            .fetch_optional(&mut *tx)
            .await
            .unwrap()
            .is_some()
    );
    for (rev, count) in [(2_i64, 0), (1, 1), (1, 0)] {
        assert_eq!(
            sqlx::query(CLAIM)
                .bind(&profile)
                .bind(rev)
                .bind("2026-09-20")
                .execute(&mut *tx)
                .await
                .unwrap()
                .rows_affected(),
            count
        );
    }
    sqlx::query("INSERT INTO management.collector_login(profile,sealed,verified_at) VALUES($1::uuid,'test',now()-interval '7 days')")
        .bind(&profile).execute(&mut *tx).await.unwrap();
    let check: (String, i64, String, bool, bool, String, bool) = sqlx::query_as(&pending("05:01"))
        .fetch_one(&mut *tx)
        .await
        .unwrap();
    assert!(check.6);
    sqlx::query("UPDATE management.collector_login SET verified_at=now()-interval '6 days' WHERE profile=$1::uuid")
        .bind(&profile).execute(&mut *tx).await.unwrap();
    assert!(
        sqlx::query(&pending("05:01"))
            .fetch_optional(&mut *tx)
            .await
            .unwrap()
            .is_none()
    );
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn public_collector_expired_verification_stays_offline() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::sync::init(&db).await.unwrap();
    sqlx::query(
        "INSERT INTO management.public_collector(alias,state,changed_at)
        VALUES('expired-rooms','verifying',now()-interval '20 minutes')",
    )
    .execute(&db)
    .await
    .unwrap();
    public_tick(&db).await.unwrap();
    let result:(String,String)=sqlx::query_as("DELETE FROM management.public_collector WHERE alias='expired-rooms' RETURNING state,last_error")
        .fetch_one(&db).await.unwrap();
    assert_eq!(result, ("new".into(), "verification_expired".into()));
}

async fn public_tick(db: &PgPool) -> Result<()> {
    let job: Option<(String, i64, String, bool, bool, String, bool)> = sqlx::query_as(PENDING)
        .fetch_optional(db)
        .await
        .map_err(|_| COLLECTOR_DB)?;
    let Some((profile, revision, state, registered, recent, date, check_only)) = job else {
        return Ok(());
    };
    let key = profile.parse().map_err(|_| "invalid_profile")?;
    let Some(_lock) = crate::collector::lock(key)? else {
        return Ok(());
    };
    crate::collector::clear(db, &profile).await?;
    if state == "removing" {
        crate::collector::forget(key)?;
        Profile::for_identity(Path::new(rooms::PROFILE_ROOT), key).finish_walk(false)?;
        let file = Path::new(rooms::PROFILE_ROOT)
            .join(&profile)
            .join("room-owner");
        if let Err(e) = std::fs::remove_file(file)
            && e.kind() != std::io::ErrorKind::NotFound
        {
            return Err("room_identity");
        }
        sqlx::query(
            "DELETE FROM management.public_collector WHERE profile=$1::uuid AND state='removing'",
        )
        .bind(&profile)
        .execute(db)
        .await
        .map_err(|_| COLLECTOR_DB)?;
        return Ok(());
    }
    let verify = state == "verifying";
    if !verify && !check_only {
        let claim = sqlx::query(CLAIM)
            .bind(&profile)
            .bind(revision)
            .bind(&date)
            .execute(db)
            .await
            .map_err(|_| COLLECTOR_DB)?;
        if claim.rows_affected() == 0 {
            return Ok(());
        }
    }
    let status = if verify && !recent {
        Err("verification_expired")
    } else {
        public_session(db, key, revision, verify, registered, check_only).await
    };
    crate::collector::clear(db, &profile).await?;
    if !verify && !check_only {
        sqlx::query(
            "UPDATE school_room_run SET state=$1 WHERE school='hitwh' AND run_date=$2::date",
        )
        .bind(status.err().unwrap_or("done"))
        .bind(&date)
        .execute(db)
        .await
        .map_err(|_| COLLECTOR_DB)?;
    }
    sqlx::query("UPDATE management.public_collector SET
        state=CASE WHEN $3::text IS NOT NULL THEN 'new' WHEN state='verifying' THEN 'ready' ELSE state END,
        registered=registered OR $3 IS NULL,last_error=$3 WHERE profile=$1::uuid AND revision=$2")
        .bind(&profile).bind(revision).bind(status.err()).execute(db).await.map_err(|_|COLLECTOR_DB)?;
    crate::dispatch::report(db, status.err()).await
}

async fn tick(db: &PgPool, personal: bool) -> Result<()> {
    crate::collector::expire(db).await?;
    let pending = sqlx::query(PENDING)
        .fetch_optional(db)
        .await
        .map_err(|_| COLLECTOR_DB)?
        .is_some();
    if !pending && !personal {
        return Ok(());
    }
    match crate::dispatch::exclusive(db, async {
        if pending {
            public_tick(db).await?;
        }
        if personal {
            tick_owned(db).await?;
        }
        Ok(())
    })
    .await
    {
        Err("school_busy" | "school_paused") => Ok(()),
        other => other,
    }
}

async fn tick_owned(db: &PgPool) -> Result<()> {
    // 独占锁保证没有仍在运行的采集进程。中断的任务只重新排队，完整旧版本不动。
    sqlx::query("UPDATE school_job j SET state='cancelled',reason='permission_expired' FROM school_identity i WHERE i.id=j.owner AND state IN ('queued','running','partial') AND reason IS NULL AND (NOT active OR (periodic AND (background_until IS NULL OR background_until<=now())))").execute(db).await.map_err(|_|"job_revoke")?;
    sqlx::query("UPDATE school_job SET state='queued' WHERE structured AND scope NOT LIKE 'mobile:%' AND state IN ('running','partial') AND reason IS NULL").execute(db).await.map_err(|_|"job_recovery")?;
    let ids: Vec<i64> = sqlx::query_scalar(
        "SELECT id FROM school_identity WHERE active AND background_until>now()",
    )
    .fetch_all(db)
    .await
    .map_err(|_| "identities")?;
    for id in ids {
        due(db, id).await?;
    }
    sqlx::query("UPDATE school_job j SET state='cancelled',reason='permission_expired'
        WHERE j.section='profile' AND j.scope='enrollment' AND state='queued' AND NOT EXISTS (
          SELECT 1 FROM academic.verification_subject s JOIN academic.enrollment_verification v USING(account,subject)
          WHERE s.owner=j.owner AND requested_at>now()-interval '15 minutes')")
        .execute(db).await.map_err(|_|"verification_expiry")?;
    let next:Option<(i64,String)>=sqlx::query_as("SELECT owner,profile_id::text FROM school_job j JOIN school_identity i ON i.id=owner WHERE structured AND j.scope NOT LIKE 'mobile:%' AND state='queued' AND active ORDER BY j.id LIMIT 1")
 .fetch_optional(db).await.map_err(|_|"queue")?;
    if let Some((owner, id)) = next {
        let status = execute(db, owner, &id).await;
        crate::dispatch::report(db, status.err()).await?;
        let Err(e) = status else { return Ok(()) };
        let state = if matches!(
            e,
            "verification" | "jwts_check_student_page" | "identity_mismatch"
        ) {
            "verification"
        } else {
            "failed"
        };
        sqlx::query("UPDATE school_job SET state=$2,reason=$3,updated_at=now() WHERE owner=$1 AND scope NOT LIKE 'mobile:%' AND state IN ('queued','running','partial') AND reason IS NULL")
 .bind(owner).bind(state).bind(e).execute(db).await.map_err(|_|"queue_status")?;
        eprintln!("PERSONAL_SYNC {state} {e}");
    }
    Ok(())
}

pub async fn run(db: PgPool) {
    let name = sqlx::query_scalar::<_, String>("SELECT current_database()")
        .fetch_one(&db)
        .await;
    if name.as_deref().ok() != Some("youpu_campus") {
        return;
    }
    let personal = std::env::var("YOUPU_ACADEMIC_WORKER").as_deref() == Ok("1");
    loop {
        if let Err(e) = tick(&db, personal).await {
            eprintln!("ACADEMIC_WORKER {e}")
        }
        tokio::time::sleep(Duration::from_secs(15)).await;
    }
}
