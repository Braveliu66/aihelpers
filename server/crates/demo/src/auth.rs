use argon2::{Argon2, PasswordHash, PasswordHasher, PasswordVerifier, password_hash::SaltString};
use axum::{
    Json,
    extract::{State, rejection::JsonRejection},
    http::{HeaderMap, StatusCode},
};
use rand::{RngCore, rngs::OsRng};
use serde::Deserialize;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use sqlx::PgPool;
use std::{
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};
use tokio::sync::Semaphore;

pub type Reply = Result<Json<Value>, StatusCode>;
type Input<T> = Result<Json<T>, JsonRejection>;
const SERVER: StatusCode = StatusCode::INTERNAL_SERVER_ERROR;
const DENIED: StatusCode = StatusCode::UNAUTHORIZED;
const LIMIT: StatusCode = StatusCode::TOO_MANY_REQUESTS;
const INVALID: StatusCode = StatusCode::BAD_REQUEST;

#[derive(Clone)]
pub struct Accounts {
    pub(crate) db: PgPool,
    pub(crate) mobile: crate::mobile::Sessions,
    pub(crate) usb: bool,
    attempts: Arc<Mutex<(Instant, u32)>>,
}

impl Accounts {
    pub fn new(db: PgPool) -> Self {
        Self {
            db,
            mobile: Default::default(),
            usb: std::env::var("YOUPU_USB").as_deref() == Ok("1"),
            attempts: Arc::new(Mutex::new((Instant::now(), 0))),
        }
    }
    pub(crate) fn limit(&self) -> Result<(), StatusCode> {
        let mut counter = self.attempts.lock().map_err(|_| SERVER)?;
        if counter.0.elapsed() >= Duration::from_secs(60) {
            *counter = (Instant::now(), 0);
        }
        counter.1 += 1;
        if counter.1 > 30 {
            return Err(LIMIT);
        }
        Ok(())
    }
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Credentials {
    username: String,
    password: String,
}

pub(crate) fn token() -> String {
    let mut bytes = [0u8; 32];
    OsRng.fill_bytes(&mut bytes);
    hex::encode(bytes)
}
pub(crate) fn digest(token: &str) -> Vec<u8> {
    Sha256::digest(token.as_bytes()).to_vec()
}
pub(crate) fn bearer(headers: &HeaderMap) -> Result<Vec<u8>, StatusCode> {
    headers
        .get("authorization")
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.strip_prefix("Bearer "))
        .filter(|s| s.len() == 64)
        .map(digest)
        .ok_or(DENIED)
}

pub async fn register(State(state): State<Accounts>, body: Input<Credentials>) -> Reply {
    password_auth(state, body, true).await
}
pub async fn login(State(state): State<Accounts>, body: Input<Credentials>) -> Reply {
    password_auth(state, body, false).await
}
async fn password_auth(state: Accounts, body: Input<Credentials>, new: bool) -> Reply {
    static HASHERS: Semaphore = Semaphore::const_new(3);
    let Json(Credentials { username, password }) = body.map_err(|_| INVALID)?;
    let username = username.trim().to_lowercase();
    if !(3..=32).contains(&username.chars().count())
        || !username
            .chars()
            .all(|c| c.is_alphanumeric() || c == '_' || c == '-')
        || !(8..=128).contains(&password.chars().count())
        || password.trim().is_empty()
    {
        return Err(INVALID);
    }
    state.limit()?;
    let stored: Option<(i64, String)> =
        sqlx::query_as("SELECT id,password_hash FROM app_account WHERE username=$1")
            .bind(&username)
            .fetch_optional(&state.db)
            .await
            .map_err(|_| SERVER)?;
    let permit = HASHERS.try_acquire().map_err(|_| LIMIT)?;
    let saved = tokio::task::spawn_blocking(move || {
        let _permit = permit;
        let argon = Argon2::default();
        if let Some((id, hash)) = stored {
            if new {
                return Err(StatusCode::CONFLICT);
            }
            let parsed = PasswordHash::new(&hash).map_err(|_| SERVER)?;
            argon
                .verify_password(password.as_bytes(), &parsed)
                .map_err(|_| DENIED)?;
            return Ok((Some(id), String::new()));
        }
        let hash = argon
            .hash_password(password.as_bytes(), &SaltString::generate(&mut OsRng))
            .map_err(|_| SERVER)?
            .to_string();
        if !new {
            return Err(DENIED);
        }
        Ok((None, hash))
    })
    .await
    .map_err(|_| SERVER)??;
    let mut tx = state.db.begin().await.map_err(|_| SERVER)?;
    let id=match saved.0{
        Some(id)=>id,
        None=>sqlx::query_scalar("INSERT INTO app_account(username,password_hash) VALUES($1,$2) ON CONFLICT DO NOTHING RETURNING id")
            .bind(&username).bind(saved.1).fetch_optional(&mut *tx).await.map_err(|_|SERVER)?.ok_or(StatusCode::CONFLICT)?
    };
    let secret = token();
    sqlx::query("DELETE FROM app_session WHERE expires_at<=now()")
        .execute(&mut *tx)
        .await
        .map_err(|_| SERVER)?;
    sqlx::query("INSERT INTO app_session(digest,account_id) VALUES($1,$2)")
        .bind(digest(&secret))
        .bind(id)
        .execute(&mut *tx)
        .await
        .map_err(|_| SERVER)?;
    tx.commit().await.map_err(|_| SERVER)?;
    Ok(Json(json!({"token":secret,"username":username})))
}

pub async fn me(State(state): State<Accounts>, headers: HeaderMap) -> Reply {
    let key = bearer(&headers)?;
    let name:String=sqlx::query_scalar("SELECT username FROM app_account JOIN app_session s ON account_id=id WHERE digest=$1 AND expires_at>now()")
        .bind(key).fetch_optional(&state.db).await.map_err(|_|SERVER)?.ok_or(DENIED)?;
    Ok(Json(json!({"username":name})))
}

pub async fn logout(State(state): State<Accounts>, headers: HeaderMap) -> Reply {
    let key = bearer(&headers)?;
    state.mobile.lock().map_err(|_| SERVER)?.remove(&key);
    sqlx::query("DELETE FROM app_session WHERE digest=$1")
        .bind(key)
        .execute(&state.db)
        .await
        .map_err(|_| SERVER)?;
    Ok(Json(json!({"ok":true})))
}
