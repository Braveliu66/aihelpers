use crate::auth::{Accounts, Reply, bearer};
use axum::{
    Json, Router,
    body::Bytes,
    extract::{DefaultBodyLimit, Path, State, rejection::JsonRejection},
    http::{HeaderMap, StatusCode as Code, header},
    routing::get,
};
use base64::{Engine, engine::general_purpose::STANDARD};
use serde::Deserialize;
use serde_json::Value;
use sqlx::PgConnection;
use uuid::Uuid;

#[path = "public_cards.rs"]
pub(crate) mod cards;
#[cfg(test)]
#[path = "appearance_tests.rs"]
mod tests;

pub fn routes() -> Router<Accounts> {
    Router::new()
        .route("/api/v1/me/appearance", get(read).put(submit))
        .route("/api/v1/avatars/{version}", get(avatar))
        .layer(DefaultBodyLimit::max(40 * 1024))
}

fn fail(_: sqlx::Error) -> Code {
    Code::INTERNAL_SERVER_ERROR
}

pub(crate) async fn organization(
    db: &mut PgConnection,
    org: Uuid,
    account: i64,
) -> Result<String, Code> {
    sqlx::query_scalar(
        "SELECT name FROM campus.event_org WHERE id=$1 AND account=$2 AND active FOR SHARE",
    )
    .bind(org)
    .bind(account)
    .fetch_optional(db)
    .await
    .map_err(fail)?
    .ok_or(Code::FORBIDDEN)
}

async fn current(db: &mut PgConnection, key: &[u8]) -> Reply {
    let data:Value=sqlx::query_scalar(
        "SELECT jsonb_build_object('nickname',a.nickname,'avatar',a.avatar,'version',a.version,
          'draft',CASE WHEN p.id IS NOT NULL THEN jsonb_build_object('nickname',p.nickname,
             'avatar',p.avatar,'version',p.id,'state',p.state,'reason',p.reason) END)
        FROM app_session s JOIN app_account u ON u.id=s.account_id
        JOIN campus.appearance a ON a.account=u.id
        LEFT JOIN campus.profile_revision p ON p.account=a.account AND p.state IN ('pending','rejected')
        WHERE s.digest=$1 AND s.expires_at>now() AND NOT u.disabled")
        .bind(key).fetch_optional(db).await.map_err(fail)?.ok_or(Code::UNAUTHORIZED)?;
    Ok(Json(data))
}

async fn read(State(state): State<Accounts>, headers: HeaderMap) -> Reply {
    let key = bearer(&headers)?;
    let mut conn = state.db.acquire().await.map_err(fail)?;
    current(&mut conn, &key).await
}

pub(crate) type PhotoReply = Result<([(header::HeaderName, &'static str); 1], Bytes), Code>;

// The caller resolves access against the current post before consulting either
// cache. Only immutable, published image versions are eligible for reuse.
pub(crate) async fn photo_json(
    cache: Option<&crate::browse::Browse>,
    key: String,
    load: impl Future<Output = Result<Vec<u8>, Code>>,
) -> PhotoReply {
    let payload = async {
        let bytes = load.await?;
        let encoded = format!(r#"{{"jpeg":"{}"}}"#, STANDARD.encode(bytes));
        Ok((Bytes::from(encoded), i64::MAX))
    };
    let bytes = match cache {
        Some(cache) => cache.page(key, payload).await?,
        None => payload.await?.0,
    };
    Ok(([(header::CONTENT_TYPE, "application/json")], bytes))
}

async fn avatar(
    State(state): State<Accounts>,
    headers: HeaderMap,
    Path(version): Path<Uuid>,
) -> PhotoReply {
    let row:bool=sqlx::query_scalar(
        "SELECT EXISTS(SELECT FROM campus.profile_revision WHERE id=$2 AND state='approved' AND avatar<>''
            UNION ALL SELECT FROM campus.event_org WHERE avatar_version=$2 AND avatar<>'')
        FROM app_session s JOIN app_account u ON u.id=s.account_id
        WHERE s.digest=$1 AND s.expires_at>now() AND NOT u.disabled")
        .bind(bearer(&headers)?).bind(version).fetch_optional(&state.db).await.map_err(fail)?.ok_or(Code::UNAUTHORIZED)?;
    if !row {
        return Err(Code::NOT_FOUND);
    }
    photo_json(Some(&state.browse), format!("avatar:{version}"), async {
        sqlx::query_scalar(
            "SELECT decode(split_part(avatar,',',2),'base64') FROM campus.profile_revision
                WHERE id=$1 AND state='approved' AND avatar<>''
             UNION ALL SELECT decode(split_part(avatar,',',2),'base64') FROM campus.event_org
                WHERE avatar_version=$1 AND avatar<>''",
        )
        .bind(version)
        .fetch_optional(&state.db)
        .await
        .map_err(fail)?
        .ok_or(Code::NOT_FOUND)
    })
    .await
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Change {
    nickname: String,
    avatar: Option<String>,
    version: Option<Uuid>,
}

async fn submit(
    State(state): State<Accounts>,
    headers: HeaderMap,
    input: Result<Json<Change>, JsonRejection>,
) -> Reply {
    let key = bearer(&headers)?;
    let Json(change) = input.map_err(|_| Code::BAD_REQUEST)?;
    let name = change.nickname.trim();
    if name.encode_utf16().count() > 20
        || name
            .chars()
            .any(|c| c.is_control() || matches!(c,'\u{2028}'..='\u{202e}'|'\u{2066}'..='\u{2069}'))
    {
        return Err(Code::BAD_REQUEST);
    }
    let photo = match change.avatar {
        Some(value) if value.len() > 32768 => return Err(Code::BAD_REQUEST),
        Some(value) if !value.is_empty() => Some(crate::friendship::clean_avatar(&value)?),
        value => value,
    };
    let mut tx = state.db.begin().await.map_err(fail)?;
    let (who, private): (i64, bool) = sqlx::query_as(
        "SELECT a.id, lower(a.username)=lower($2)
            OR coalesce(a.school_subject=sha256(convert_to('hitwh:'||$2,'UTF8')),false) OR EXISTS (
            SELECT FROM school_identity i LEFT JOIN academic.students u ON u.owner=i.id
            WHERE (i.account_id=a.id OR (i.school='hitwh' AND i.browse_subject=a.school_subject))
            AND $2 IN (i.student,u.name,u.student_no))
         FROM app_session s JOIN app_account a ON a.id=s.account_id
         WHERE s.digest=$1 AND s.expires_at>now() AND NOT a.disabled FOR UPDATE OF a",
    )
    .bind(&key)
    .bind(name)
    .fetch_optional(&mut *tx)
    .await
    .map_err(fail)?
    .ok_or(Code::UNAUTHORIZED)?;
    if private && !name.is_empty() {
        return Err(Code::BAD_REQUEST);
    }
    let (latest,approved):(Option<Uuid>,String)=sqlx::query_as(
        "SELECT coalesce(d.id,a.version),a.avatar FROM campus.appearance a
         LEFT JOIN campus.profile_revision d ON d.account=a.account AND d.state IN ('pending','rejected')
         WHERE a.account=$1")
        .bind(who).fetch_one(&mut *tx).await.map_err(fail)?;
    if latest != change.version {
        return Err(Code::CONFLICT);
    }
    sqlx::query("UPDATE campus.profile_revision SET state='old',avatar='' WHERE account=$1 AND state IN ('pending','rejected')")
        .bind(who).execute(&mut *tx).await.map_err(fail)?;
    sqlx::query("INSERT INTO campus.profile_revision(account,nickname,avatar) VALUES($1,coalesce(nullif($2,''),'校园同学'),$3)")
        .bind(who).bind(name).bind(photo.unwrap_or(approved)).execute(&mut *tx).await.map_err(fail)?;
    let value = current(&mut tx, &key).await?;
    tx.commit().await.map_err(fail)?;
    Ok(value)
}
