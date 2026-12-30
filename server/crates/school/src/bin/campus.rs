use sqlx::PgPool;
use youpu_school::{
    campus::{CHANNELS, Channel, refresh},
    sync,
};

#[tokio::main(flavor = "current_thread")]
async fn main() -> Result<(), &'static str> {
    let arg = std::env::args().nth(1).ok_or("expected_channel")?;
    let channels: &[Channel] = match arg.as_str() {
        "--all" => &CHANNELS,
        key => &[Channel::parse(key)?],
    };
    let db = PgPool::connect(&std::env::var("DATABASE_URL").map_err(|_| "database_url")?)
        .await
        .map_err(|_| "campus_db")?;
    // 正常采集不应反复重建服务视图和触发器。
    let ready: bool =
        sqlx::query_scalar("SELECT to_regprocedure('campus.feed_slot(timestamptz)') IS NOT NULL")
            .fetch_one(&db)
            .await
            .map_err(|_| "campus_db")?;
    if !ready {
        sync::init(&db).await?;
    }
    let result = if refresh(&db, channels).await? {
        "updated"
    } else {
        "not_due_or_disabled"
    };
    println!("{arg} {result}");
    Ok(())
}
