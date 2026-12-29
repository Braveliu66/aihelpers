use crate::auth::{Accounts, Reply, bearer};
use axum::{
    Json, Router,
    body::{Bytes, to_bytes},
    extract::{DefaultBodyLimit, Path, Query, Request, State, rejection::JsonRejection},
    http::{HeaderMap, StatusCode, header},
    routing::{get, post, put},
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use sqlx::{Executor, Postgres, Transaction};
use tokio::sync::Semaphore;
use uuid::Uuid;

mod pairing;

const MAX_FILE: usize = 32 * 1024 * 1024;
const SPACE: i64 = 256 * 1024 * 1024;
const INVALID: StatusCode = StatusCode::BAD_REQUEST;
const DENIED: StatusCode = StatusCode::UNAUTHORIZED;
const CONFLICT: StatusCode = StatusCode::CONFLICT;
const MISSING: StatusCode = StatusCode::NOT_FOUND;

fn db_error(_: sqlx::Error) -> StatusCode {
    StatusCode::INTERNAL_SERVER_ERROR
}

pub fn routes() -> Router<Accounts> {
    account_routes().merge(Router::new().route("/api/v1/library/connect", post(pairing::connect)))
}

pub fn account_routes() -> Router<Accounts> {
    let api = Router::new()
        .route("/pair", post(pairing::pair))
        .route("/revoke", post(pairing::revoke))
        .route("/disconnect", post(pairing::disconnect))
        .route("/changes", get(changes))
        .route("/items/{id}", put(save))
        .route("/items/{id}/file", get(download).put(upload))
        .layer(DefaultBodyLimit::max(256 * 1024));
    Router::new().nest("/api/v1/library", api)
}

// 电脑凭据只在知识库数据接口有效，不加入普通 app_session。
async fn viewer<'a>(
    db: impl Executor<'a, Database = Postgres>,
    headers: &HeaderMap,
) -> Result<i64, StatusCode> {
    sqlx::query_scalar(
        "SELECT a.id FROM app_account a JOIN (
        SELECT account_id FROM app_session WHERE digest=$1 AND expires_at>now()
        UNION ALL SELECT owner FROM library.desktop WHERE digest=$1 AND expires_at>now()
    ) s ON s.account_id=a.id WHERE NOT a.disabled",
    )
    .bind(bearer(headers)?)
    .fetch_optional(db)
    .await
    .map_err(db_error)?
    .ok_or(DENIED)
}

#[derive(Deserialize)]
struct Cursor {
    #[serde(default)]
    after: i64,
}

async fn changes(
    State(s): State<Accounts>,
    headers: HeaderMap,
    Query(cursor): Query<Cursor>,
) -> Reply {
    let owner = viewer(&s.db, &headers).await?;
    if cursor.after < 0 {
        return Err(INVALID);
    }
    let mut items: Vec<Value> = sqlx::query_scalar(
        "SELECT item FROM library.feed
        WHERE owner=$1 AND revision>$2 ORDER BY revision LIMIT 101",
    )
    .bind(owner)
    .bind(cursor.after)
    .fetch_all(&s.db)
    .await
    .map_err(db_error)?;
    let more = items.len() > 100;
    items.truncate(100);
    let next = items
        .last()
        .and_then(|v| v["revision"].as_i64())
        .unwrap_or(cursor.after);
    let used: i64 = sqlx::query_scalar("SELECT used_bytes FROM library.space WHERE owner=$1")
        .bind(owner)
        .fetch_optional(&s.db)
        .await
        .map_err(db_error)?
        .unwrap_or_default();
    Ok(Json(
        json!({"items":items,"next":next,"more":more,"usedBytes":used,"limitBytes":SPACE}),
    ))
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Edit {
    #[serde(skip_serializing)]
    base: i64,
    title: String,
    kind: String,
    url: String,
    note: String,
    tags: String,
    favorite: bool,
    file_name: String,
    size: i64,
    sha256: String,
    deleted: bool,
}

impl Edit {
    fn valid(&self) -> bool {
        let field = |v: &str, n| v.chars().count() <= n && !v.contains('\0');
        let file = self.kind == "file";
        let source = match self.kind.as_str() {
            "link" => {
                field(&self.url, 2048)
                    && !self.url.contains(char::is_whitespace)
                    && !self.url.contains(['\\', '\u{7f}'])
                    && self.url.split_once("://").is_some_and(|(scheme, _)| {
                        scheme.eq_ignore_ascii_case("https") || scheme.eq_ignore_ascii_case("http")
                    })
                    && url::Url::parse(&self.url).is_ok_and(|url| {
                        url.has_host() && url.username().is_empty() && url.password().is_none()
                    })
            }
            "note" | "file" => self.url.is_empty(),
            _ => false,
        };
        self.base >= 0
            && source
            && !self.title.trim().is_empty()
            && field(&self.title, 200)
            && field(&self.tags, 300)
            && field(&self.note, 32_000)
            && if file {
                field(&self.file_name, 255)
                    && !self.file_name.trim().is_empty()
                    && !matches!(self.file_name.as_str(), "." | "..")
                    && !self.file_name.contains(['/', '\\'])
                    && (1..=MAX_FILE as i64).contains(&self.size)
                    && self.sha256.len() == 64
                    && self
                        .sha256
                        .bytes()
                        .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
            } else {
                self.file_name.is_empty() && self.sha256.is_empty() && self.size == 0
            }
    }
}

type Tx<'a> = Transaction<'a, Postgres>;

async fn lock_item(tx: &mut Tx<'_>, owner: i64, id: Uuid) -> Result<Option<Value>, StatusCode> {
    sqlx::query("INSERT INTO library.space(owner) VALUES($1) ON CONFLICT DO NOTHING")
        .bind(owner)
        .execute(&mut **tx)
        .await
        .map_err(db_error)?;
    sqlx::query("SELECT owner FROM library.space WHERE owner=$1 FOR UPDATE")
        .bind(owner)
        .execute(&mut **tx)
        .await
        .map_err(db_error)?;
    sqlx::query_scalar("SELECT item FROM library.feed WHERE owner=$1 AND id=$2")
        .bind(owner)
        .bind(id)
        .fetch_optional(&mut **tx)
        .await
        .map_err(db_error)
}

async fn finish(mut tx: Tx<'_>, owner: i64, id: Uuid) -> Reply {
    let item = sqlx::query_scalar("SELECT item FROM library.feed WHERE owner=$1 AND id=$2")
        .bind(owner)
        .bind(id)
        .fetch_one(&mut *tx)
        .await
        .map_err(db_error)?;
    tx.commit().await.map_err(db_error)?;
    Ok(Json(item))
}

async fn save(
    State(s): State<Accounts>,
    headers: HeaderMap,
    Path(id): Path<Uuid>,
    body: Result<Json<Edit>, JsonRejection>,
) -> Reply {
    let owner = viewer(&s.db, &headers).await?;
    let Json(edit) = body.map_err(|error| match error.status() {
        StatusCode::UNPROCESSABLE_ENTITY => INVALID,
        status => status,
    })?;
    if !edit.valid() {
        return Err(INVALID);
    }
    let metadata = json!(edit);
    let mut tx = s.db.begin().await.map_err(db_error)?;
    let existing = lock_item(&mut tx, owner, id).await?;
    if viewer(&mut *tx, &headers).await? != owner {
        return Err(DENIED);
    }
    if let Some(old) = existing {
        if metadata
            .as_object()
            .unwrap()
            .iter()
            .all(|(k, v)| old[k] == *v)
        {
            return Ok(Json(old));
        }
        if old["revision"] != edit.base
            || ["kind", "sha256", "fileName", "size"]
                .iter()
                .any(|k| old[k] != metadata[k])
        {
            return Err(CONFLICT);
        }
    } else if edit.base != 0 {
        return Err(CONFLICT);
    }
    sqlx::query(
        "WITH tick AS (UPDATE library.space SET revision=revision+1 WHERE owner=$1 RETURNING revision)
        INSERT INTO library.item(owner,id,revision,metadata) SELECT $1,$2,revision,$3 FROM tick
        ON CONFLICT(owner,id) DO UPDATE SET revision=excluded.revision, metadata=excluded.metadata",
    )
    .bind(owner)
    .bind(id)
    .bind(metadata)
    .execute(&mut *tx).await.map_err(db_error)?;
    finish(tx, owner, id).await
}

#[derive(Deserialize)]
struct Version {
    base: i64,
}

async fn upload(
    State(s): State<Accounts>,
    Path(id): Path<Uuid>,
    Query(v): Query<Version>,
    req: Request,
) -> Reply {
    static UPLOADS: Semaphore = Semaphore::const_new(4);
    let (parts, body) = req.into_parts();
    let owner = viewer(&s.db, &parts.headers).await?;
    if parts
        .headers
        .get(header::CONTENT_TYPE)
        .is_none_or(|v| v != "application/octet-stream")
    {
        return Err(StatusCode::UNSUPPORTED_MEDIA_TYPE);
    }
    let _slot = UPLOADS
        .try_acquire()
        .map_err(|_| StatusCode::TOO_MANY_REQUESTS)?;
    let bytes = to_bytes(body, MAX_FILE)
        .await
        .map_err(|_| StatusCode::PAYLOAD_TOO_LARGE)?;
    let hash = hex::encode(Sha256::digest(&bytes));
    let mut tx = s.db.begin().await.map_err(db_error)?;
    let old = lock_item(&mut tx, owner, id).await?.ok_or(MISSING)?;
    if viewer(&mut *tx, &parts.headers).await? != owner {
        return Err(DENIED);
    }
    if old["deleted"] == true || old["kind"] != "file" {
        return Err(MISSING);
    }
    if old["size"] != bytes.len() || old["sha256"] != hash {
        return Err(INVALID);
    }
    if old["hasFile"] == true {
        return Ok(Json(old));
    }
    if old["revision"] != v.base {
        return Err(CONFLICT);
    }
    let (used, exists): (i64, bool) = sqlx::query_as(
        "SELECT used_bytes, EXISTS(SELECT FROM library.blob WHERE owner=$1 AND sha256=$2)
         FROM library.space WHERE owner=$1",
    )
    .bind(owner)
    .bind(&hash)
    .fetch_one(&mut *tx)
    .await
    .map_err(db_error)?;
    let cost = if exists { 0 } else { bytes.len() as i64 };
    if used + cost > SPACE {
        return Err(StatusCode::INSUFFICIENT_STORAGE);
    }
    if !exists {
        sqlx::query("INSERT INTO library.blob(owner,sha256,content) VALUES($1,$2,$3)")
            .bind(owner)
            .bind(&hash)
            .bind(&bytes[..])
            .execute(&mut *tx)
            .await
            .map_err(db_error)?;
    }
    sqlx::query(
        "WITH tick AS (
            UPDATE library.space SET revision=revision+1,used_bytes=used_bytes+$3 WHERE owner=$1 RETURNING revision
        ) UPDATE library.item SET attachment=$4, revision=tick.revision FROM tick WHERE owner=$1 AND id=$2",
    )
    .bind(owner).bind(id).bind(cost).bind(hash)
    .execute(&mut *tx).await.map_err(db_error)?;
    finish(tx, owner, id).await
}

async fn download(
    State(s): State<Accounts>,
    headers: HeaderMap,
    Path(id): Path<Uuid>,
) -> Result<Bytes, StatusCode> {
    let owner = viewer(&s.db, &headers).await?;
    let data: Vec<u8> = sqlx::query_scalar(
        "SELECT b.content FROM library.item i JOIN library.blob b
        ON b.owner=i.owner AND b.sha256=i.attachment
        WHERE i.owner=$1 AND i.id=$2 AND i.metadata->>'deleted'='false'",
    )
    .bind(owner)
    .bind(id)
    .fetch_optional(&s.db)
    .await
    .map_err(db_error)?
    .ok_or(MISSING)?;
    Ok(Bytes::from(data))
}
