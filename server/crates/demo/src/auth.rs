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

#[cfg(test)]
#[path = "session_tests.rs"]
mod session_tests;

pub type Reply = Result<Json<Value>, StatusCode>;
type Input<T> = Result<Json<T>, JsonRejection>;
const SERVER: StatusCode = StatusCode::INTERNAL_SERVER_ERROR;
const DENIED: StatusCode = StatusCode::UNAUTHORIZED;
const LIMIT: StatusCode = StatusCode::TOO_MANY_REQUESTS;
const INVALID: StatusCode = StatusCode::BAD_REQUEST;

#[derive(Clone)]
pub struct Accounts {
    pub(crate) browse: Arc<crate::browse::Browse>,
    pub(crate) db: PgPool,
    pub(crate) mobile: crate::mobile::Sessions,
    pub(crate) allow_mobile_login: bool,
    attempts: Arc<Mutex<(Instant, u32)>>,
    school_attempts: Arc<Mutex<(Instant, u32)>>,
}

impl Accounts {
    pub fn new(db: PgPool, allow_mobile_login: bool) -> Self {
        Self {
            browse: Arc::new(crate::browse::Browse::new()),
            db,
            mobile: Default::default(),
            allow_mobile_login,
            attempts: Arc::new(Mutex::new((Instant::now(), 0))),
            school_attempts: Arc::new(Mutex::new((Instant::now(), 0))),
        }
    }
    pub(crate) fn limit(&self, school: bool) -> Result<(), StatusCode> {
        let bucket = if school {
            &self.school_attempts
        } else {
            &self.attempts
        };
        let mut counter = bucket.lock().map_err(|_| SERVER)?;
        if counter.0.elapsed() >= Duration::from_secs(60) {
            *counter = (Instant::now(), 0);
        }
        counter.1 += 1;
        if counter.1 > if school { 128 } else { 30 } {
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
    state.limit(false)?;
    let stored: Option<(i64, String)> = sqlx::query_as(
        "SELECT id,password_hash FROM app_account WHERE username=$1 AND password_hash IS NOT NULL",
    )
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
    issue(tx, id, username, None).await
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct Refresh {
    refresh_token: String,
}

fn session(token: String, refresh: String, username: String, until: i64, school: bool, profile_version: Option<i32>) -> Reply {
    Ok(Json(
        json!({"token":token,"refreshToken":refresh,"username":username,
        "expiresAt":until,"schoolLogin":school,"authenticated":profile_version.is_some(),"profileVersion":profile_version}),
    ))
}

async fn issue(
    mut tx: sqlx::Transaction<'_, sqlx::Postgres>,
    id: i64,
    username: String,
    identity: Option<(Option<i64>, Vec<u8>, uuid::Uuid)>,
) -> Reply {
    let school = identity.is_some();
    let (owner, device, profile) = match identity {
        Some((owner, device, profile)) => (owner, Some(device), Some(profile)),
        None => (None, None, None),
    };
    // 与禁用事务串行，避免密码校验期间签出新会话。
    if !sqlx::query_scalar::<_, bool>("SELECT NOT disabled FROM app_account WHERE id=$1 FOR UPDATE")
        .bind(id)
        .fetch_one(&mut *tx)
        .await
        .map_err(|_| SERVER)?
    {
        return Err(DENIED);
    }
    let secret = token();
    let refresh = token();
    sqlx::query("DELETE FROM app_session WHERE coalesce(device_until,expires_at)<=now()")
        .execute(&mut *tx)
        .await
        .map_err(|_| SERVER)?;
    let (until, version) = sqlx::query_as(
        "INSERT INTO app_session(digest,account_id,refresh_digest,school_login,school_owner,school_device,school_profile,expires_at,device_until)
         VALUES($1,$2,$3,$4,$5,$6,$7,((now() AT TIME ZONE 'Asia/Shanghai')+interval '3 months') AT TIME ZONE 'Asia/Shanghai',((now() AT TIME ZONE 'Asia/Shanghai')+interval '12 months') AT TIME ZONE 'Asia/Shanghai')
         RETURNING floor(extract(epoch FROM device_until))::bigint,academic.profile_version(account_id)")
        .bind(digest(&secret))
        .bind(id)
        .bind(digest(&refresh))
        .bind(school).bind(owner).bind(device).bind(profile)
        .fetch_one(&mut *tx)
        .await
        .map_err(|_| SERVER)?;
    tx.commit().await.map_err(|_| SERVER)?;
    session(secret, refresh, username, until, school, version)
}

pub async fn refresh(State(state): State<Accounts>, body: Input<Refresh>) -> Reply {
    let Json(input) = body.map_err(|_| INVALID)?;
    if input.refresh_token.len() != 64 {
        return Err(DENIED);
    }
    let secret = token();
    let refresh = token();
    let (name, until, school, version) = sqlx::query_as(
        "UPDATE app_session s SET digest=$2, refresh_digest=$3,
         expires_at=least(device_until, ((now() AT TIME ZONE 'Asia/Shanghai')+interval '3 months') AT TIME ZONE 'Asia/Shanghai')
         FROM app_account a WHERE s.account_id=a.id AND NOT a.disabled AND refresh_digest=$1 AND device_until>now()
         RETURNING a.username,floor(extract(epoch FROM device_until))::bigint,school_login,academic.profile_version(a.id)",
    )
    .bind(digest(&input.refresh_token))
    .bind(digest(&secret))
    .bind(digest(&refresh))
    .fetch_optional(&state.db)
    .await
    .map_err(|_| SERVER)?
    .ok_or(DENIED)?;
    session(secret, refresh, name, until, school, version)
}

pub async fn school_session(State(state): State<Accounts>, headers: HeaderMap) -> Reply {
    let (student, device, profile) =
        crate::mobile::take_verified(&state, &bearer(&headers)?).ok_or(DENIED)?;
    let mut tx = state.db.begin().await.map_err(|_| SERVER)?;
    let bound: Option<(bool, Option<i64>, i64)> = sqlx::query_as(
        "SELECT active, account_id, id FROM school_identity WHERE school='hitwh' AND student=$1 FOR UPDATE")
        .bind(&student).fetch_optional(&mut *tx).await.map_err(|_| SERVER)?;
    let (id, name) = match bound {
        Some((false, _, _)) => return Err(DENIED),
        Some((true, Some(id), _)) => {
            sqlx::query_as("SELECT id,username FROM app_account WHERE id=$1")
                .bind(id)
                .fetch_one(&mut *tx)
                .await
                .map_err(|_| SERVER)?
        }
        _ => {
            // 保留名称包含冒号，普通注册无法占用。仅用校方已核实的主体，绝不按用户名猜测关联。
            sqlx::query_as(
                "INSERT INTO app_account(username,school_subject) VALUES($1,$2)
                 ON CONFLICT(school_subject) DO UPDATE SET school_subject=excluded.school_subject
                 RETURNING id,username",
            )
            .bind(format!("hitwh:{}", &token()[..32]))
            .bind(digest(&format!("hitwh:{student}")))
            .fetch_one(&mut *tx)
            .await
            .map_err(|_| SERVER)?
        }
    };
    issue(tx, id, name, Some((bound.map(|b| b.2), device, profile))).await
}

pub async fn me(State(state): State<Accounts>, headers: HeaderMap) -> Reply {
    let key = bearer(&headers)?;
    let (name, version):(String, Option<i32>)=sqlx::query_as("SELECT username,academic.profile_version(account_id) FROM app_account JOIN app_session s ON account_id=id WHERE digest=$1 AND NOT disabled AND expires_at>now()")
        .bind(key).fetch_optional(&state.db).await.map_err(|_|SERVER)?.ok_or(DENIED)?;
    Ok(Json(json!({"username":name,"authenticated":version.is_some(),"profileVersion":version})))
}

#[derive(Deserialize)]
pub struct Logout {
    #[serde(rename = "deviceKey")]
    device_key: Option<String>,
}

pub async fn logout(
    State(state): State<Accounts>,
    headers: HeaderMap,
    body: Option<Json<Logout>>,
) -> Reply {
    let key = bearer(&headers)?;
    state.mobile.lock().map_err(|_| SERVER)?.remove(&key);
    type Revoked = (Option<uuid::Uuid>, Option<Vec<u8>>, Option<String>);
    let removed: Option<Revoked> = sqlx::query_as(
        "DELETE FROM app_session s WHERE digest=$1 OR refresh_digest=$1
         RETURNING school_profile,school_device,(SELECT student FROM school_identity WHERE id=s.school_owner)")
        .bind(key).fetch_optional(&state.db).await.map_err(|_|SERVER)?;
    if let Some((profile, device, student)) = removed {
        let profile = profile.or_else(|| {
            // 旧版平台会话没有目录编号。只接受与已核验设备摘要一致的密钥。
            let supplied = body?.0.device_key?;
            if device? != digest(&supplied) {
                return None;
            }
            Some(youpu_school::mobile::mobile_id(&student?, &supplied))
        });
        if let Some(profile) = profile {
            crate::mobile::revoke_profile(&state, profile)?;
        }
    }
    Ok(Json(json!({"ok":true})))
}
