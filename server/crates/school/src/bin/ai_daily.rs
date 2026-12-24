use sqlx::PgPool;
use std::process::ExitCode;
use youpu_school::daily;

#[tokio::main(flavor = "current_thread")]
async fn main() -> Result<ExitCode, &'static str> {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").map_err(|_| "database_url")?)
        .await
        .map_err(|_| "daily_db")?;
    // 与 API 共用初始化结果，不在每次任务中重复迁移。
    let started: bool =
        sqlx::query_scalar("SELECT (now() AT TIME ZONE 'Asia/Shanghai')::time >= time '08:30'")
            .fetch_one(&db)
            .await
            .map_err(|_| "daily_db")?;
    if !started {
        println!("not_due");
        return Ok(ExitCode::SUCCESS);
    }
    let snapshot = daily::latest(&db).await?;
    let state = snapshot["state"].as_str().ok_or("daily_state")?;
    let issue = snapshot["report"]["date"].as_str().unwrap_or("-");
    println!("aihot {state} {issue}");
    Ok(if matches!(state, "ready" | "disabled") {
        ExitCode::SUCCESS
    } else {
        ExitCode::from(2)
    })
}
