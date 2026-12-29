//! 已停用的公共采集账号只保留本地清理，不再读取或保存凭据。
use crate::academic::Result;
use sqlx::PgPool;
use std::fs;
use uuid::Uuid;

const DB: &str = "collector_db";
const KEY: &str = "collector_key";

// 历史配置移除时与可能仍在使用目录的进程互斥。
pub(crate) fn lock(id: Uuid) -> Result<Option<fs::File>> {
    let dir = std::path::Path::new(crate::rooms::PROFILE_ROOT).join(id.to_string());
    fs::create_dir_all(&dir).map_err(|_| "collector_lock")?;
    let lock = fs::OpenOptions::new()
        .create(true)
        .truncate(false)
        .write(true)
        .open(dir.join("collector.lock"))
        .map_err(|_| "collector_lock")?;
    match lock.try_lock() {
        Ok(()) => Ok(Some(lock)),
        Err(std::fs::TryLockError::WouldBlock) => Ok(None),
        Err(_) => Err("collector_lock"),
    }
}

fn path(id: Uuid) -> std::path::PathBuf {
    std::path::Path::new(".local/collector-keys").join(id.to_string())
}
pub fn forget(id: Uuid) -> Result<()> {
    match fs::remove_file(path(id)) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
        _ => Err(KEY),
    }
}

pub(crate) async fn clear(db: &PgPool, profile: &str) -> Result<()> {
    let notice: Option<String> = sqlx::query_scalar(
        "DELETE FROM management.collector_challenge WHERE profile=$1::uuid RETURNING notice::text",
    )
    .bind(profile)
    .fetch_optional(db)
    .await
    .map_err(|_| DB)?;
    if let Some(n) = notice {
        forget(n.parse().map_err(|_| KEY)?)?;
    }
    Ok(())
}
pub(crate) async fn expire(db: &PgPool) -> Result<()> {
    let expired: Vec<String> = sqlx::query_scalar(
        "DELETE FROM management.collector_challenge WHERE expires<=now() RETURNING notice::text",
    )
    .fetch_all(db)
    .await
    .map_err(|_| DB)?;
    for n in expired {
        forget(n.parse().map_err(|_| KEY)?)?;
    }
    Ok(())
}
