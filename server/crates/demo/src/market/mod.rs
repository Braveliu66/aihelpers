mod chat;
mod listings;
pub(crate) mod relay;
#[cfg(test)]
mod tests;

use crate::auth::{Reply, bearer};
use axum::{
    Json, Router,
    extract::{DefaultBodyLimit, Path, Query, State, rejection::JsonRejection},
    http::{HeaderMap, StatusCode},
    routing::{get, post},
};
use base64::{Engine, engine::general_purpose::STANDARD};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::{PgPool, types::Json as DbJson};
use std::time::Duration;
use uuid::Uuid;

const INVALID: StatusCode = StatusCode::BAD_REQUEST;
const DENIED: StatusCode = StatusCode::FORBIDDEN;
const CONFLICT: StatusCode = StatusCode::CONFLICT;
type ResultCode<T> = Result<T, StatusCode>;
fn db_error(_: sqlx::Error) -> StatusCode {
    StatusCode::INTERNAL_SERVER_ERROR
}

pub async fn init(db: &PgPool) -> Result<(), sqlx::Error> {
    let mut tx = db.begin().await?;
    sqlx::query("SELECT pg_advisory_xact_lock(710014)")
        .execute(&mut *tx)
        .await?;
    let ready: bool = sqlx::query_scalar("SELECT to_regclass('market.delivery') IS NOT NULL")
        .fetch_one(&mut *tx)
        .await?;
    if !ready {
        sqlx::raw_sql(include_str!("../../../../migrations/014_market.sql"))
            .execute(&mut *tx)
            .await?;
        sqlx::raw_sql(include_str!("listings.sql"))
            .execute(&mut *tx)
            .await?;
    }
    tx.commit().await
}

#[derive(Clone)]
pub struct Market {
    pub(crate) db: PgPool,
    pub(crate) relays: relay::Relays,
}

impl Market {
    pub async fn start(db: PgPool) -> Result<Self, String> {
        let relays = relay::Relays::from_env(&db)?;
        if relays.init().await.is_err() {
            eprintln!("market relay unavailable; will retry");
        }
        let service = Self { db, relays };
        let worker = service.clone();
        tokio::spawn(async move {
            loop {
                if chat::sweep(&worker).await.is_err() {
                    eprintln!("market delivery cleanup pending");
                }
                tokio::time::sleep(Duration::from_secs(60)).await;
            }
        });
        Ok(service)
    }

    pub fn offline(db: PgPool) -> Self {
        Self {
            db,
            relays: Default::default(),
        }
    }

    pub fn routes(self) -> Router {
        Router::new()
            .route("/api/v1/market/items", get(items))
            .route("/api/v1/market/photo/{id}", get(photo))
            .route("/api/v1/market/inbox", get(inbox))
            .route("/api/v1/market/pending", get(pending))
            .route("/api/v1/market/recalls", get(chat::recalls))
            .route(
                "/api/v1/market/action",
                post(action).layer(DefaultBodyLimit::max(768 * 1024)),
            )
            .with_state(self)
    }
}

struct User {
    id: i64,
    public_id: Uuid,
    school: Option<String>,
}

async fn user(db: &PgPool, id: i64) -> ResultCode<User> {
    sqlx::query("INSERT INTO market.profile(account_id) VALUES($1) ON CONFLICT DO NOTHING")
        .bind(id)
        .execute(db)
        .await
        .map_err(db_error)?;
    let (public_id, school) =
        sqlx::query_as("SELECT public_id,school FROM market.people WHERE account_id=$1")
            .bind(id)
            .fetch_one(db)
            .await
            .map_err(db_error)?;
    Ok(User {
        id,
        public_id,
        school,
    })
}
async fn session(db: &PgPool, headers: &HeaderMap) -> ResultCode<User> {
    let id = sqlx::query_scalar(
        "SELECT a.id FROM app_session s JOIN app_account a ON a.id=s.account_id
        WHERE s.digest=$1 AND s.expires_at>now() AND NOT a.disabled",
    )
    .bind(bearer(headers)?)
    .fetch_optional(db)
    .await
    .map_err(db_error)?
    .ok_or(StatusCode::UNAUTHORIZED)?;
    user(db, id).await
}

fn uuid(v: &Value) -> ResultCode<Uuid> {
    v.as_str()
        .and_then(|s| Uuid::parse_str(s).ok())
        .ok_or(INVALID)
}

#[derive(Deserialize)]
struct Scope {
    scope: String,
}
async fn items(
    State(m): State<Market>,
    h: HeaderMap,
    Query(q): Query<Scope>,
    cache: Option<axum::Extension<std::sync::Arc<crate::browse::Browse>>>,
) -> Reply {
    let me = session(&m.db, &h).await?;
    listings::list_cached(
        &m.db,
        &me,
        &q.scope,
        cache.as_ref().map(|ext| ext.0.as_ref()),
    )
    .await
}
async fn photo(
    State(m): State<Market>,
    h: HeaderMap,
    Path(id): Path<Uuid>,
    cache: Option<axum::Extension<std::sync::Arc<crate::browse::Browse>>>,
) -> crate::appearance::PhotoReply {
    let me = session(&m.db, &h).await?;
    sqlx::query("SELECT FROM market.visible_items($1,$2) WHERE id=$3")
        .bind(me.id)
        .bind(&me.school)
        .bind(id)
        .fetch_optional(&m.db)
        .await
        .map_err(db_error)?
        .ok_or(StatusCode::NOT_FOUND)?;
    crate::appearance::photo_json(
        cache.as_ref().map(|ext| ext.0.as_ref()),
        format!("market:{id}"),
        listings::photo(&m.db, &me, id),
    )
    .await
}

async fn inbox(State(m): State<Market>, h: HeaderMap) -> Reply {
    let me = session(&m.db, &h).await?;
    let DbJson(profile): DbJson<Value> = sqlx::query_scalar(
        "SELECT market.publisher(p,school,campus.byline(p.account_id,NULL)) ||
      jsonb_build_object('showGender',show_gender,'gender',
        CASE WHEN school IS NOT NULL AND NOT temporary THEN coalesce(gender,'') ELSE '' END)
        FROM market.people p WHERE account_id=$1",
    )
    .bind(me.id)
    .fetch_one(&m.db)
    .await
    .map_err(db_error)?;
    let relations: Vec<DbJson<Value>> = sqlx::query_scalar(
        "SELECT jsonb_build_object('peer',market.publisher(p,$2,campus.signature(a,NULL)),'mode',r.mode)
        FROM market.relation r JOIN market.people p ON p.account_id=r.peer
        JOIN campus.appearance a ON a.account=p.account_id WHERE r.owner=$1",
    )
    .bind(me.id)
    .bind(&me.school)
    .fetch_all(&m.db)
    .await
    .map_err(db_error)?;
    let threads: Vec<DbJson<Value>> = sqlx::query_scalar(include_str!("inbox.sql"))
        .bind(me.id)
        .bind(&me.school)
        .fetch_all(&m.db)
        .await
        .map_err(db_error)?;
    Ok(Json(
        json!({"me":profile,"relations":relations,"threads":threads,
        "schoolsReady":m.relays.enabled(me.school.as_deref().unwrap_or("hitwh"))}),
    ))
}
#[derive(Deserialize)]
struct Pending {
    #[serde(default)]
    images: bool,
    thread: Option<Uuid>,
    after: Option<Uuid>,
}

async fn pending(State(m): State<Market>, h: HeaderMap, Query(query): Query<Pending>) -> Reply {
    let me = session(&m.db, &h).await?;
    chat::pending(&m, me.id, query).await
}
async fn action(
    State(m): State<Market>,
    h: HeaderMap,
    input: Result<Json<Value>, JsonRejection>,
) -> Reply {
    let me = session(&m.db, &h).await?;
    let Json(body) = input.map_err(|_| INVALID)?;
    let op = body["op"].as_str().ok_or(INVALID)?;
    match op {
        "profile" => {
            if body.get("name").is_some() {
                return Err(INVALID);
            }
            let show = body["showGender"].as_bool().ok_or(INVALID)?;
            sqlx::query("UPDATE market.profile SET show_gender=$2 WHERE public_id=$1")
                .bind(me.public_id)
                .bind(show)
                .execute(&m.db)
                .await
                .map_err(db_error)?;
            Ok(Json(json!({"ok":true})))
        }
        "ask" | "send" | "recall" | "read" | "ack" | "finish" | "relation" | "accept" | "ignore" => {
            chat::action(&m, &me, op, &body).await
        }
        "publish" if me.school.is_none() => Err(DENIED),
        "publish" | "reserve" | "release" | "sold" | "withdraw" | "favorite" | "report" => {
            listings::action(&m.db, &me, &body).await
        }
        _ => Err(INVALID),
    }
}
