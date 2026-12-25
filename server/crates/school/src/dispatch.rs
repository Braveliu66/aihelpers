//! 教务浏览器有独立租约。排队、浏览器占用和校方操作分别计时。
use crate::academic::Result;
use sha2::{Digest, Sha256};
use sqlx::PgPool;
use std::{future::Future, time::Duration};
use tokio::time::{sleep, timeout};

const BUSY: &str = "school_busy";
const DB: &str = "queue_database";
const LOST: &str = "lease_lost";
const PAUSED: &str = "school_paused";
#[derive(Clone)]
struct Lane {
    db: PgPool,
    id: i64,
}
tokio::task_local! { static ACTIVE: Lane; }

// 只在有排队者时考虑第二个窗口。降容不打断已开始的验证。
fn capacity(free: u64, isolated: bool) -> i64 {
    if !isolated && free >= 2 * 1024 * 1024 * 1024 {
        2
    } else {
        1
    }
}

fn browser_limit() -> i64 {
    static SAMPLE: std::sync::Mutex<Option<(std::time::Instant, i64)>> =
        std::sync::Mutex::new(None);
    let Ok(mut sample) = SAMPLE.lock() else {
        return 1;
    };
    if let Some((at, n)) = *sample
        && at.elapsed() < Duration::from_secs(10)
    {
        return n;
    }
    let mut sys = sysinfo::System::new();
    sys.refresh_memory();
    let n = capacity(
        sys.available_memory(),
        std::env::var_os("YOUPU_CHROME_TESTING_ONCE").is_some(),
    );
    *sample = Some((std::time::Instant::now(), n));
    n
}

async fn checked_tx(db: &PgPool) -> Result<sqlx::Transaction<'_, sqlx::Postgres>> {
    let mut tx = db.begin().await.map_err(|_| DB)?;
    let paused:bool=sqlx::query_scalar("SELECT coalesce(paused_until>now(),false) FROM academic.school_health WHERE school='hitwh' FOR UPDATE")
        .fetch_one(&mut *tx).await.map_err(|_|DB)?;
    if paused {
        return Err(PAUSED);
    }
    Ok(tx)
}

impl Lane {
    // 空主体只用于独占式命令行和定时任务，不能与任何手机配置共用。
    async fn register(db: &PgPool, student: Option<&str>, priority: i16) -> Result<Self> {
        let mut tx = checked_tx(db).await?;
        sqlx::query("DELETE FROM academic.school_lane WHERE expires<=now()")
            .execute(&mut *tx)
            .await
            .map_err(|_| DB)?;
        let (all, waiting): (i64, i64) = sqlx::query_as(
            "SELECT count(*),count(*) FILTER(WHERE NOT active) FROM academic.school_lane",
        )
        .fetch_one(&mut *tx)
        .await
        .map_err(|_| DB)?;
        if student.is_none() && all > 0 {
            return Err(BUSY);
        }
        if waiting >= 128 {
            return Err("queue_full");
        }
        let subject = student
            .map(|s| Sha256::digest(format!("hitwh:{s}")).to_vec())
            .unwrap_or_default();
        let id = sqlx::query_scalar("INSERT INTO academic.school_lane(subject,priority,active,running) VALUES($1,$2,$3,$3) RETURNING id")
            .bind(subject).bind(priority).bind(student.is_none()).fetch_one(&mut *tx).await.map_err(|_|DB)?;
        tx.commit().await.map_err(|_| DB)?;
        Ok(Self { db: db.clone(), id })
    }

    async fn admit(&self, limit: i64) -> Result<i64> {
        let mut tx = checked_tx(&self.db).await?;
        // 排队期间续租，避免手机断开后永久占位。
        let renewed=sqlx::query("UPDATE academic.school_lane SET expires=now()+interval '45 seconds' WHERE id=$1 AND expires>now()")
            .bind(self.id).execute(&mut *tx).await.map_err(|_|DB)?;
        if renewed.rows_affected() != 1 {
            return Err(LOST);
        }
        sqlx::query("DELETE FROM academic.school_lane WHERE expires<=now()")
            .execute(&mut *tx)
            .await
            .map_err(|_| DB)?;
        let (position,next,available):(i64,Option<i64>,bool)=sqlx::query_as(
            "WITH waiting AS (SELECT id,subject,row_number() OVER(ORDER BY
              greatest(1,priority-floor(extract(epoch FROM now()-queued_at)/60)),id) pos
              FROM academic.school_lane WHERE NOT active)
             SELECT (SELECT pos FROM waiting WHERE id=$1),
             (SELECT id FROM waiting w WHERE NOT EXISTS(SELECT FROM academic.school_lane a
              WHERE a.active AND a.subject=w.subject) ORDER BY pos LIMIT 1),
             (SELECT count(*)<$2 AND NOT coalesce(bool_or(length(subject)=0),false) FROM academic.school_lane WHERE active)")
            .bind(self.id).bind(limit).fetch_one(&mut *tx).await.map_err(|_|DB)?;
        let start = available && next == Some(self.id);
        if start {
            sqlx::query("UPDATE academic.school_lane SET active=true WHERE id=$1")
                .bind(self.id)
                .execute(&mut *tx)
                .await
                .map_err(|_| DB)?;
        }
        tx.commit().await.map_err(|_| DB)?;
        Ok(if start { 0 } else { position })
    }

    async fn renew(&self) -> Result<()> {
        loop {
            sleep(Duration::from_secs(10)).await;
            let r = timeout(Duration::from_secs(8),sqlx::query("UPDATE academic.school_lane SET expires=now()+interval '45 seconds' WHERE id=$1 AND expires>now()")
                .bind(self.id).execute(&self.db)).await.map_err(|_|LOST)?.map_err(|_|LOST)?;
            if r.rows_affected() != 1 {
                return Err(LOST);
            }
        }
    }
    async fn release(&self) {
        let _ = sqlx::query("DELETE FROM academic.school_lane WHERE id=$1")
            .bind(self.id)
            .execute(&self.db)
            .await;
    }

    async fn give_back(&self, priority: i16, request: bool) -> Result<()> {
        let r = sqlx::query(
            "UPDATE academic.school_lane SET running=false,priority=$2,
             requested=CASE WHEN $3 THEN clock_timestamp() END WHERE id=$1 AND expires>now()",
        )
        .bind(self.id)
        .bind(priority)
        .bind(request)
        .execute(&self.db)
        .await
        .map_err(|_| DB)?;
        if r.rows_affected() != 1 {
            return Err(LOST);
        }
        Ok(())
    }

    async fn claim(&self) -> Result<bool> {
        let mut tx = checked_tx(&self.db).await?;
        sqlx::query("DELETE FROM academic.school_lane WHERE expires<=now()")
            .execute(&mut *tx)
            .await
            .map_err(|_| DB)?;
        let r=sqlx::query("UPDATE academic.school_lane SET running=true,requested=NULL
            WHERE id=$1 AND expires>now() AND NOT EXISTS(SELECT FROM academic.school_lane WHERE running)
            AND id=(SELECT id FROM academic.school_lane WHERE active AND requested IS NOT NULL AND expires>now()
               ORDER BY greatest(0,priority-floor(extract(epoch FROM now()-requested)/15)),requested,id LIMIT 1)")
            .bind(self.id).execute(&mut *tx).await.map_err(|_|DB)?;
        tx.commit().await.map_err(|_| DB)?;
        Ok(r.rows_affected() == 1)
    }
}

// 仅在独立的校方业务操作之间交接，保持同一浏览器和原有页面。
pub async fn checkpoint(priority: i16) -> Result<()> {
    let Ok(lane) = ACTIVE.try_with(Clone::clone) else {
        return Ok(());
    };
    lane.give_back(priority, true).await?;
    while !lane.claim().await? {
        sleep(Duration::from_millis(120)).await;
    }
    Ok(())
}

pub async fn input<T>(rx: &mut tokio::sync::mpsc::Receiver<T>) -> Result<Option<T>> {
    if let Ok(l) = ACTIVE.try_with(Clone::clone) {
        l.give_back(0, false).await?;
    }
    let action = rx.recv().await;
    if action.is_some() {
        checkpoint(0).await?;
    }
    Ok(action)
}

pub async fn exclusive<T>(db: &PgPool, run: impl Future<Output = Result<T>>) -> Result<T> {
    let lane = Lane::register(db, None, 4).await?;
    let result = tokio::select! {r=run=>r,r=lane.renew()=>Err(r.err().unwrap_or(LOST))};
    lane.release().await;
    result
}

pub async fn mobile<T>(
    db: &PgPool,
    student: &str,
    refresh: bool,
    tx: &tokio::sync::watch::Sender<crate::mobile::Stage>,
    run: impl Future<Output = Result<T>>,
) -> Result<T> {
    let priority = if refresh { 2 } else { 1 };
    let lane = Lane::register(db, Some(student), priority).await?;
    let wait = async {
        loop {
            let limit = browser_limit();
            let position = lane.admit(limit).await?;
            if position == 0 {
                return Ok(());
            }
            tx.send_replace(crate::mobile::Stage::Queued(position));
            sleep(Duration::from_millis(if position < 3 { 400 } else { 2500 })).await;
        }
    };
    let admitted = tokio::select! {_=tx.closed()=>Err("cancelled"), r=timeout(Duration::from_secs(600),wait)=>r.unwrap_or(Err("queue_timeout"))};
    let result = match admitted {
        Ok(()) => {
            tx.send_replace(crate::mobile::Stage::Login("browser"));
            let active = lane.clone();
            let work = ACTIVE.scope(active, async {
                tokio::select! {_=tx.closed()=>return Err("cancelled"),r=checkpoint(priority)=>r?}
                run.await
            });
            tokio::select! {r=work=>r,r=lane.renew()=>Err(r.err().unwrap_or(LOST))}
        }
        Err(e) => Err(e),
    };
    lane.release().await;
    result
}

// 管理后台通过监控或数据库读取同一状态。用户取消、验证码和用户凭据错误均不计入学校故障。
pub async fn report(db: &PgPool, error: Option<&str>) -> Result<()> {
    let class = match error {
        Some("school_rate_limited") => "rate",
        Some(
            "school_browser_error"
            | "school_http_404"
            | "portal_callback_404"
            | "home_failed"
            | "home_timeout"
            | "login_page_timeout"
            | "login_controls_timeout"
            | "jwts_unreachable"
            | "school_unavailable"
            | "load_timeout"
            | "navigation_timeout",
        ) => "unavailable",
        None => "ok",
        _ => return Ok(()),
    };
    let mut tx = db.begin().await.map_err(|_| DB)?;
    let paused: Option<bool> = sqlx::query_scalar(
        "UPDATE academic.school_health SET failures=CASE WHEN $1='ok' THEN 0 ELSE failures+1 END,
        reason=CASE WHEN $1='ok' THEN NULL ELSE $1 END, paused_until=CASE
        WHEN $1='ok' THEN NULL WHEN $1='rate' OR failures>=2 THEN now()+interval '5 minutes' END
        WHERE school='hitwh' AND (paused_until IS NULL OR paused_until<=now())
        RETURNING paused_until IS NOT NULL",
    )
    .bind(class)
    .fetch_optional(&mut *tx)
    .await
    .map_err(|_| DB)?;
    if paused == Some(true) {
        sqlx::query("INSERT INTO management.alert(key,level,started) VALUES('school_access','critical',now()) ON CONFLICT DO NOTHING")
            .execute(&mut *tx).await.map_err(|_|DB)?;
    } else if paused == Some(false) && error.is_none() {
        sqlx::query("UPDATE management.alert SET resolved=now() WHERE key='school_access' AND resolved IS NULL")
            .execute(&mut *tx).await.map_err(|_|DB)?;
    }
    tx.commit().await.map_err(|_| DB)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn browser_budget_shrinks_without_eviction() {
        assert_eq!(capacity(3 << 30, false), 2);
        assert_eq!(capacity(1 << 30, false), 1);
        assert_eq!(capacity(4 << 30, true), 1);
    }
    #[tokio::test]
    #[ignore = "requires isolated aihelper_test"]
    async fn two_identities_share_one_school_operation_and_alert_recovers() {
        let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
            .await
            .unwrap();
        assert_eq!(
            sqlx::query_scalar::<_, String>("select current_database()")
                .fetch_one(&db)
                .await
                .unwrap(),
            "aihelper_test"
        );
        crate::sync::init(&db).await.unwrap();
        let a = Lane::register(&db, Some("fixture-a"), 1).await.unwrap();
        assert_eq!(a.admit(1).await.unwrap(), 0);
        a.give_back(1, true).await.unwrap();
        assert!(a.claim().await.unwrap());
        let b = Lane::register(&db, Some("fixture-b"), 1).await.unwrap();
        assert_eq!(b.admit(1).await.unwrap(), 1);
        assert_eq!(b.admit(2).await.unwrap(), 0);
        b.give_back(1, true).await.unwrap();
        assert!(!b.claim().await.unwrap());
        a.give_back(0, false).await.unwrap();
        assert!(b.claim().await.unwrap());
        a.give_back(0, true).await.unwrap();
        b.give_back(3, true).await.unwrap();
        assert!(!b.claim().await.unwrap());
        assert!(a.claim().await.unwrap());
        b.release().await;
        let next = Lane::register(&db, Some("fixture-a"), 1).await.unwrap();
        assert_eq!(next.admit(2).await.unwrap(), 1);
        sqlx::query("UPDATE academic.school_lane SET expires=now() WHERE id=$1")
            .bind(a.id)
            .execute(&db)
            .await
            .unwrap();
        assert_eq!(next.admit(1).await.unwrap(), 0);
        assert_eq!(a.give_back(1, true).await, Err(LOST));
        next.release().await;
        report(&db, Some("cancelled")).await.unwrap();
        for _ in 0..3 {
            report(&db, Some("login_page_timeout")).await.unwrap();
        }
        assert!(matches!(
            Lane::register(&db, Some("fixture-a"), 1).await,
            Err(PAUSED)
        ));
        let alerts = || {
            sqlx::query_scalar::<_,i64>("SELECT count(*) FROM management.alert WHERE key='school_access' AND resolved IS NULL").fetch_one(&db)
        };
        assert_eq!(alerts().await.unwrap(), 1);
        sqlx::query("UPDATE academic.school_health SET paused_until=now() WHERE school='hitwh'")
            .execute(&db)
            .await
            .unwrap();
        report(&db, None).await.unwrap();
        assert_eq!(alerts().await.unwrap(), 0);
    }
}
