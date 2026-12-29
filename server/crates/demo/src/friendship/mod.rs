mod chat;
mod events;
mod matching;
mod moderation;
mod portrait;
mod profile;
pub(crate) use profile::clean_avatar;
mod rounds;
mod social;
#[cfg(test)]
mod social_tests;
#[cfg(test)]
mod tests;

use crate::{
    auth::{Reply, bearer},
    market::Market,
};
use axum::{
    Json, Router,
    extract::{DefaultBodyLimit, Path, State},
    http::{HeaderMap, StatusCode},
    routing::{get, post, put},
};
use serde_json::{Value, json};
use sqlx::{PgPool, Postgres, Transaction};
use uuid::Uuid;

type Tx<'a> = Transaction<'a, Postgres>;
type Api<T> = Result<T, StatusCode>;
const INVALID: StatusCode = StatusCode::BAD_REQUEST;
const CONFLICT: StatusCode = StatusCode::CONFLICT;
const FORBIDDEN: StatusCode = StatusCode::FORBIDDEN;
const MISSING: StatusCode = StatusCode::NOT_FOUND;
fn db_error(e: sqlx::Error) -> StatusCode {
    if matches!(e, sqlx::Error::PoolTimedOut) {
        return StatusCode::SERVICE_UNAVAILABLE;
    }
    if let sqlx::Error::Database(ref err) = e {
        if err.is_unique_violation() {
            return CONFLICT;
        }
        eprintln!("friendship db state {:?}", err.code());
    }
    StatusCode::INTERNAL_SERVER_ERROR
}
fn ok() -> Reply {
    Ok(Json(json!({"ok":true})))
}

pub async fn init(db: &PgPool) -> Result<(), sqlx::Error> {
    let mut tx = db.begin().await?;
    sqlx::query("SELECT pg_advisory_xact_lock(710019)")
        .execute(&mut *tx)
        .await?;
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('friendship.profile') IS NOT NULL")
        .fetch_one(&mut *tx)
        .await?
    {
        sqlx::raw_sql(include_str!("../../../../migrations/019_friendship.sql"))
            .execute(&mut *tx)
            .await?;
        sqlx::raw_sql(include_str!(
            "../../../../migrations/020_friendship_chat.sql"
        ))
        .execute(&mut *tx)
        .await?;
    }
    if !sqlx::query_scalar::<_, bool>(
        "SELECT to_regclass('friendship.available_match') IS NOT NULL",
    )
    .fetch_one(&mut *tx)
    .await?
    {
        sqlx::raw_sql(include_str!(
            "../../../../migrations/030_friendship_candidates.sql"
        ))
        .execute(&mut *tx)
        .await?;
    }
    if !sqlx::query_scalar::<_, bool>(
        "SELECT to_regclass('friendship.registration_history') IS NOT NULL",
    )
    .fetch_one(&mut *tx)
    .await?
    {
        sqlx::raw_sql(include_str!("../../../../migrations/051_friendship_v2.sql"))
            .execute(&mut *tx)
            .await?;
    }
    tx.commit().await
}

pub fn start(s: Market) {
    events::start(&s);
    tokio::spawn(async move {
        loop {
            if chat::sweep(&s).await.is_err() {
                eprintln!("friendship cleanup pending");
            }
            tokio::time::sleep(std::time::Duration::from_secs(60)).await;
        }
    });
}
pub fn routes(s: Market) -> Router {
    let api = Router::new()
        .route("/status", get(rounds::status))
        .route(
            "/profile",
            get(profile::get_card)
                .put(profile::save_card)
                .delete(moderation::exit),
        )
        .route("/questions", get(profile::questions))
        .route("/answers", get(profile::answers).put(profile::save_answers))
        .route(
            "/activities",
            get(profile::activities).put(profile::save_activities),
        )
        .route("/portrait", get(portrait::read).put(portrait::save))
        .route("/portrait/generate", post(portrait::generate))
        .route(
            "/rounds/{id}/registration",
            get(rounds::registered)
                .put(rounds::register)
                .delete(rounds::cancel),
        )
        .route("/rounds/{id}/result", get(rounds::result))
        .route("/rounds/{id}/candidates", get(rounds::candidates))
        .route("/matches/{id}/seen", post(rounds::seen))
        .route("/matches/{id}/decision", put(rounds::decide))
        .route("/history", get(rounds::history))
        .route("/blocks", get(moderation::blocks))
        .route("/blocks/{id}", put(moderation::block))
        .route(
            "/reports",
            get(moderation::reports).post(moderation::report),
        )
        .route("/reports/{id}", put(moderation::appeal))
        .route("/feedback", post(moderation::feedback))
        .merge(social::routes())
        .layer(DefaultBodyLimit::max(65536))
        .with_state(s.clone());
    Router::new()
        .nest("/api/v1/friendship", api)
        .merge(events::live_routes().with_state(s))
}

pub(crate) async fn account(db: &PgPool, h: &HeaderMap) -> Api<i64> {
    sqlx::query_scalar(
        "SELECT a.id FROM app_session s JOIN app_account a ON a.id=s.account_id
    WHERE s.digest=$1 AND s.expires_at>now() AND NOT a.disabled",
    )
    .bind(bearer(h)?)
    .fetch_optional(db)
    .await
    .map_err(db_error)?
    .ok_or(StatusCode::UNAUTHORIZED)
}
async fn session(db: &PgPool, h: &HeaderMap) -> Api<i64> {
    let id = account(db, h).await?;
    sqlx::query_scalar("SELECT account FROM friendship.people WHERE account=$1")
        .bind(id)
        .fetch_optional(db)
        .await
        .map_err(db_error)?
        .ok_or(FORBIDDEN)
}
async fn member(db: &PgPool, h: &HeaderMap) -> Api<i64> {
    let id = account(db, h).await?;
    sqlx::query("INSERT INTO friendship.profile(account) SELECT account FROM friendship.identity WHERE account=$1 ON CONFLICT DO NOTHING")
    .bind(id).execute(db).await.map_err(db_error)?;
    sqlx::query_scalar(
        "SELECT p.account FROM friendship.profile p JOIN friendship.identity USING(account)
      WHERE account=$1 AND NOT suspended",
    )
    .bind(id)
    .fetch_optional(db)
    .await
    .map_err(db_error)?
    .ok_or(FORBIDDEN)
}
fn field<'a>(v: &'a Value, key: &str, max: usize) -> Api<&'a str> {
    v[key]
        .as_str()
        .map(str::trim)
        .filter(|s| s.chars().count() <= max)
        .ok_or(INVALID)
}
fn valid_keys(v: &Value, keys: &[&str]) -> Api<()> {
    v.as_object()
        .filter(|m| m.keys().all(|k| keys.contains(&k.as_str())))
        .map(|_| ())
        .ok_or(INVALID)
}

pub fn worker(db: PgPool) {
    tokio::spawn(async move {
        loop {
            if rounds::tick(&db).await.is_err() {
                eprintln!("friendship batch pending retry");
            }
            tokio::time::sleep(std::time::Duration::from_secs(10)).await;
        }
    });
}
#[cfg(test)]
mod load;
