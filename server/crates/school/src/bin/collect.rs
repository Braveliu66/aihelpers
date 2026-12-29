//! 本机本人验证。仅接受独立配置别名，不接受学号、密码、票据或验证码。
use sha2::{Digest, Sha256};
use sqlx::PgPool;
use std::{io::IsTerminal, path::Path, time::Duration};
use youpu_school::{academic::*, browser::Profile, entry, sync::*, worker::*};

#[tokio::main(flavor = "current_thread")]
async fn main() -> Result<()> {
    let args: Vec<_> = std::env::args().skip(1).collect();
    let (alias, mode) = match args.as_slice() {
        [alias, mode] => (alias, mode),
        [school, alias, mode] if school == "hitwh" => (alias, mode),
        _ => {
            return Err(
                "collect [hitwh] <profile alias> <login|login-link|link|first|pending|refresh|section>",
            );
        }
    };
    if mode == "rooms" {
        return Err("use_admin_public_collectors");
    }
    if !matches!(
        mode.as_str(),
        "login" | "login-link" | "link" | "first" | "pending" | "refresh"
    ) && !SECTIONS.contains(&mode.as_str())
    {
        return Err("unknown_section");
    }
    if alias.is_empty() || !alias.chars().all(|c| c.is_ascii_alphanumeric() || c == '-') {
        return Err("alias");
    }
    let db = PgPool::connect(&std::env::var("DATABASE_URL").map_err(|_| "database_url")?)
        .await
        .map_err(|_| "database")?;
    let name: String = sqlx::query_scalar("select current_database()")
        .fetch_one(&db)
        .await
        .map_err(|_| "database")?;
    if name != "youpu_campus" {
        return Err("dev_only");
    }
    init(&db).await?;
    youpu_school::dispatch::exclusive(&db, collect(db.clone(), alias, mode)).await
}

async fn collect(db: PgPool, alias: &str, mode: &str) -> Result<()> {
    let root = Path::new(".local/school-walk");
    let path = root.join(format!("{alias}.profile"));
    let fresh = matches!(mode, "login" | "login-link") && !path.exists();
    let id = if fresh {
        uuid::Uuid::new_v4()
    } else {
        std::fs::read_to_string(&path)
            .map_err(|_| "profile_missing")?
            .trim()
            .parse::<uuid::Uuid>()
            .map_err(|_| "profile_bad")?
    };
    let profile = Profile::for_identity(root, id);
    let school_account = if matches!(mode, "link" | "login-link") {
        // 本人将短期有谱会话由管道送入，禁止交互回显、命令行和环境变量。
        let mut token = String::new();
        if std::io::stdin().is_terminal() {
            return Err("session_pipe_required");
        }
        std::io::stdin()
            .read_line(&mut token)
            .map_err(|_| "session_required")?;
        if token.trim().len() != 64 {
            return Err("session_required");
        }
        Some(Sha256::digest(token.trim().as_bytes()).to_vec())
    } else {
        None
    };
    let session = profile.launch_walk(true).await?;
    let mut logged_in = false;
    let run = async {
        let tab = match if fresh {
            Err("verification")
        } else {
            match entry::restore_portal(session.browser()).await {
                Ok(_) => entry::resume(session.browser()).await,
                Err(e) => Err(e),
            }
        } {
            Ok(tab) => tab,
            Err("verification" | "jwts_check_student_page" | "jwts_login_link_missing") => {
                let b = session.browser();
                let portal = entry::login_page(b).await?;
                entry::remember(&portal).await?;
                portal.bring_to_front().await.map_err(|_| "focus_failed")?;
                println!("REMEMBER_CHECKED VERIFY_IN_SCHOOL_WINDOW");
                let mut verification = youpu_school::mfa::Verification::new(None);
                tokio::time::timeout(Duration::from_secs(900), async {
                    loop {
                        tokio::time::sleep(Duration::from_secs(1)).await;
                        if !b.pages().await.is_ok_and(|tabs| {
                            tabs.iter().any(|t| t.target_id() == portal.target_id())
                        }) {
                            return Err("login_closed");
                        }
                        if let Ok(state) = entry::observe(&portal).await {
                            if state == "WAITING_LOGIN" {
                                entry::remember(&portal).await?;
                                continue;
                            }
                            if state == "PORTAL_READY" {
                                break Ok(());
                            }
                            verification.advance(&portal, state).await?;
                        }
                    }
                })
                .await
                .map_err(|_| "login_timeout")??;
                if fresh {
                    entry::academic_login(b, &portal).await?
                } else {
                    entry::resume(b).await?
                }
            }
            Err(e) => return Err(e),
        };
        println!("STUDENT_READY");
        let user = youpu_school::academic::student_identity(&tab).await?;
        let account = if let Some(digest) = school_account {
            Some(
                sqlx::query_scalar::<_, i64>(
                    "SELECT account_id FROM app_session WHERE digest=$1 AND expires_at>now()",
                )
                .bind(digest)
                .fetch_one(&db)
                .await
                .map_err(|_| "invalid_session")?,
            )
        } else {
            None
        };
        let owner = bind(&db, &id.to_string(), string(&user["学号"])?, account).await?;
        if fresh {
            std::fs::write(&path, id.to_string()).map_err(|_| "alias_save")?;
        }
        logged_in = true;
        let worker = Worker {
            db: &db,
            page: &tab,
            id: owner,
            mobile_week: None,
        };
        match mode {
            "login" | "login-link" | "first" => {
                first(&db, owner).await?;
                println!("HOME_READY");
            }
            "link" => {
                if !sqlx::query_scalar::<_, bool>(
                    "SELECT EXISTS(SELECT FROM academic.students WHERE owner=$1)",
                )
                .bind(owner)
                .fetch_one(&db)
                .await
                .map_err(|_| "profile_read")?
                {
                    enqueue(&db, owner, "profile", "all").await?;
                }
            }
            "pending" => {
                // 仅由本人重新验证后恢复尚未被同范围新任务替代的查询。
                sqlx::query("UPDATE school_job j SET state='queued',reason=NULL,updated_at=now()
                  WHERE owner=$1 AND structured AND scope NOT LIKE 'mobile:%' AND state='verification' AND NOT EXISTS(
                    SELECT 1 FROM school_job newer WHERE newer.owner=j.owner AND newer.section=j.section
                    AND newer.scope=j.scope AND newer.id>j.id)")
                  .bind(owner).execute(&db).await.map_err(|_|"resume_jobs")?;
            }
            "refresh" => {
                for s in ["exams", "scores", "gpa", "innovation"] {
                    enqueue(
                        &db,
                        owner,
                        s,
                        if matches!(s, "exams" | "innovation") {
                            "all"
                        } else {
                            "refresh"
                        },
                    )
                    .await?;
                }
            }
            s if SECTIONS.contains(&s) => {
                enqueue(
                    &db,
                    owner,
                    s,
                    if matches!(s, "schedule" | "scores" | "gpa") {
                        "refresh"
                    } else {
                        "all"
                    },
                )
                .await?;
            }
            _ => return Err("unknown_section"),
        }
        youpu_school::verification::refresh_requested(&db, &tab, string(&user["学号"])?, true)
            .await;
        drain(&worker, &user).await?;
        Ok(())
    };
    let outcome = tokio::select! {r=run=>r,_=tokio::signal::ctrl_c()=>Err("cancelled")};
    let closed = session.close().await;
    profile.finish_walk(
        logged_in
            && closed.is_ok()
            && !matches!(
                outcome,
                Err("cancelled" | "browser_closed" | "verification")
            ),
    )?;
    closed?;
    outcome
}
