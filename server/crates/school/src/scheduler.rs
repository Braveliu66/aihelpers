//! 服务与采集相互独立。仅在本机开发库显式启用，按校方身份恢复浏览器。
use crate::{
    academic::{Result, profile, string},
    browser::Profile,
    entry, rooms,
    sync::{claim_rooms, due},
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

async fn execute(db: &PgPool, owner: i64, profile_id: &str, rooms_only: bool) -> Result<()> {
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
        if rooms_only{rooms::collect(db,&tab).await}
        else {
            crate::verification::refresh_requested(db,session.browser(),string(&person["学号"])?).await;
            drain(&Worker{db,page:&tab,id:owner},&person).await
        }
    }.await;
    session.close().await?;
    result
}

pub async fn tick(db: &PgPool, room_profile: Option<&str>) -> Result<()> {
    let mut lock = db.begin().await.map_err(|_| "lock")?;
    if !sqlx::query_scalar::<_, bool>("SELECT pg_try_advisory_xact_lock(710013)")
        .fetch_one(&mut *lock)
        .await
        .map_err(|_| "lock")?
    {
        return Ok(());
    }
    let local: String = sqlx::query_scalar("SELECT (now() AT TIME ZONE 'Asia/Shanghai')::text")
        .fetch_one(db)
        .await
        .map_err(|_| "clock")?;
    if let Some(alias) = room_profile {
        let raw = std::fs::read_to_string(
            Path::new(".local/school-walk").join(format!("{alias}.profile")),
        )
        .map_err(|_| "room_profile_missing")?;
        let id = raw
            .trim()
            .parse::<uuid::Uuid>()
            .map_err(|_| "room_profile_invalid")?
            .to_string();
        let owner: Option<i64> = sqlx::query_scalar(
            "SELECT id FROM school_identity WHERE profile_id=$1::uuid AND active",
        )
        .bind(&id)
        .fetch_optional(db)
        .await
        .map_err(|_| "room_identity")?;
        if let Some(owner) = owner
            && claim_rooms(db, &local).await?
        {
            let status = execute(db, owner, &id, true).await;
            let reason = status.err().unwrap_or("done");
            sqlx::query("UPDATE school_room_run SET state=$1 WHERE school='hitwh' AND run_date=$2::timestamp::date").bind(reason).bind(&local).execute(db).await.map_err(|_|"room_status")?;
            if status.is_err() {
                eprintln!("ROOMS_MAINTENANCE_REQUIRED {reason}")
            }
        }
    }
    // 独占锁保证没有仍在运行的采集进程。中断的任务只重新排队，完整旧版本不动。
    sqlx::query("UPDATE school_job j SET state='cancelled',reason='permission_expired' FROM school_identity i WHERE i.id=j.owner AND state IN ('queued','running','partial') AND reason IS NULL AND (NOT active OR (periodic AND (background_until IS NULL OR background_until<=now())))").execute(db).await.map_err(|_|"job_revoke")?;
    sqlx::query("UPDATE school_job SET state='queued' WHERE structured AND state IN ('running','partial') AND reason IS NULL").execute(db).await.map_err(|_|"job_recovery")?;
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
    let next:Option<(i64,String)>=sqlx::query_as("SELECT owner,profile_id::text FROM school_job j JOIN school_identity i ON i.id=owner WHERE structured AND state='queued' AND active ORDER BY j.id LIMIT 1")
 .fetch_optional(db).await.map_err(|_|"queue")?;
    if let Some((owner, id)) = next
        && let Err(e) = execute(db, owner, &id, false).await
    {
        let state = if matches!(
            e,
            "verification" | "jwts_check_student_page" | "identity_mismatch"
        ) {
            "verification"
        } else {
            "failed"
        };
        sqlx::query("UPDATE school_job SET state=$2,reason=$3,updated_at=now() WHERE owner=$1 AND state IN ('queued','running','partial') AND reason IS NULL")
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
    let rooms = std::env::var("YOUPU_ROOM_PROFILE")
        .ok()
        .filter(|v| !v.is_empty() && v.chars().all(|c| c.is_ascii_alphanumeric() || c == '-'));
    loop {
        if let Err(e) = tick(&db, rooms.as_deref()).await {
            eprintln!("ACADEMIC_WORKER {e}")
        }
        tokio::time::sleep(Duration::from_secs(15)).await;
    }
}
