//! 服务与采集相互独立。仅在本机开发库显式启用，按校方身份恢复浏览器。
use crate::{
    academic::{Result, string, student_identity},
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
        let person=student_identity(&tab).await?;
        let verified=sqlx::query_scalar::<_,bool>(
            "SELECT EXISTS(SELECT 1 FROM school_identity WHERE id=$1 AND active AND student=$2 AND profile_id=$3::uuid)"
        ).bind(owner).bind(string(&person["学号"])?).bind(profile_id)
            .fetch_one(db).await.map_err(|_|"identity_read")?;
        if !verified{return Err("identity_mismatch")}
        run_personal(db,&tab,&person,owner).await
    }.await;
    session.close().await?;
    result
}

const COLLECTOR_DB: &str = "collector_db";
async fn run_personal(
    db: &PgPool,
    tab: &chromiumoxide::Page,
    student: &serde_json::Value,
    owner: i64,
) -> Result<()> {
    crate::verification::refresh_requested(db, tab, string(&student["学号"])?, true).await;
    drain(
        &Worker {
            db,
            page: tab,
            id: owner,
            mobile_week: None,
        },
        student,
    )
    .await
}

// 历史配置仅允许本机明确移除。调度器不再读取密码、打开公共浏览器或发起校方验证。
async fn clean_retired(db: &PgPool) -> Result<()> {
    let Some(profile) = sqlx::query_scalar::<_, String>(
        "SELECT profile::text FROM management.public_collector WHERE state='removing' ORDER BY id LIMIT 1"
    ).fetch_optional(db).await.map_err(|_| COLLECTOR_DB)? else {
        return Ok(());
    };
    let key = profile.parse().map_err(|_| "invalid_profile")?;
    let Some(_lock) = crate::collector::lock(key)? else {
        return Ok(());
    };
    crate::collector::clear(db, &profile).await?;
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
    Ok(())
}

async fn tick(db: &PgPool, personal: bool) -> Result<()> {
    crate::collector::expire(db).await?;
    clean_retired(db).await?;
    if !personal {
        return Ok(());
    }
    match crate::dispatch::exclusive(db, async {
        prepare_owned(db).await?;
        tick_owned(db).await
    })
    .await
    {
        Err("school_busy" | "school_paused") => Ok(()),
        other => other,
    }
}

async fn prepare_owned(db: &PgPool) -> Result<()> {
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
    Ok(())
}

async fn tick_owned(db: &PgPool) -> Result<()> {
    let next:Option<(i64,String)>=sqlx::query_as("SELECT owner,profile_id::text FROM school_job j JOIN school_identity i ON i.id=owner WHERE structured AND j.scope NOT LIKE 'mobile:%' AND state='queued' AND active AND (NOT periodic OR background_until>now()) ORDER BY j.periodic,j.id LIMIT 1")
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
