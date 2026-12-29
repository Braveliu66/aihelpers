use crate::auth::{Accounts, Reply, bearer};
use axum::{
    Json,
    extract::{Path, State, rejection::JsonRejection},
    http::{HeaderMap, StatusCode},
};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::PgPool;

const ERROR: StatusCode = StatusCode::INTERNAL_SERVER_ERROR;
const INVALID: StatusCode = StatusCode::BAD_REQUEST;
type Input<T> = Result<Json<T>, JsonRejection>;

// No school flow token or client-supplied user id can select another reader.
async fn account(db: &PgPool, headers: &HeaderMap) -> Result<i64, StatusCode> {
    sqlx::query_scalar("SELECT account_id FROM app_session WHERE digest=$1 AND expires_at>now()")
        .bind(bearer(headers)?)
        .fetch_optional(db)
        .await
        .map_err(|_| ERROR)?
        .ok_or(StatusCode::UNAUTHORIZED)
}

// Only the scheduler may contact the upstream. A due or failed issue is not
// served as current while its revalidation is in progress.
pub async fn run(db: PgPool) {
    loop {
        let due = sqlx::query_scalar::<_, bool>(
            "SELECT enabled AND next_check<=now() AND
             (now() AT TIME ZONE 'Asia/Shanghai')::time>=time '08:30' FROM ai_daily_source",
        )
        .fetch_one(&db)
        .await;
        if matches!(due, Ok(true)) {
            let _ = youpu_school::daily::latest(&db).await;
        }
        tokio::time::sleep(std::time::Duration::from_secs(15)).await;
    }
}

async fn snapshot(db: &PgPool) -> Result<Value, StatusCode> {
    let data: sqlx::types::Json<Value> = sqlx::query_scalar(
        "SELECT jsonb_build_object('state',state,'report',CASE WHEN state='ready' THEN report END)
           FROM (SELECT CASE WHEN NOT enabled THEN 'disabled'
             WHEN last_error IS NOT NULL THEN 'failed'
             WHEN checked_at IS NULL OR next_check<=now() OR report IS NULL
               OR issue_date IS DISTINCT FROM (now() AT TIME ZONE 'Asia/Shanghai')::date THEN 'pending'
             ELSE 'ready' END state,report FROM ai_daily_source) snapshot",
    ).fetch_one(db).await.map_err(|_| ERROR)?;
    Ok(data.0)
}

pub async fn latest(State(s): State<Accounts>, headers: HeaderMap) -> Reply {
    account(&s.db, &headers).await?;
    snapshot(&s.db).await.map(Json)
}

async fn reader(db: &PgPool, id: i64) -> Reply {
    let raw: String = sqlx::query_scalar(
        "SELECT jsonb_build_object('subscribed',coalesce(r.subscribed,false),
         'readDate',r.read_date,'date',d.issue_date,'ready',d.issue_date IS NOT NULL)::text
         FROM (SELECT CASE WHEN enabled AND last_error IS NULL AND checked_at IS NOT NULL AND next_check>now() AND report IS NOT NULL
             AND issue_date=(now() AT TIME ZONE 'Asia/Shanghai')::date THEN issue_date END AS issue_date
             FROM ai_daily_source) d LEFT JOIN ai_daily_reader r ON r.account_id=$1",
    )
    .bind(id)
    .fetch_one(db)
    .await
    .map_err(|_| ERROR)?;
    Ok(Json(serde_json::from_str(&raw).map_err(|_| ERROR)?))
}

pub async fn subscription(State(s): State<Accounts>, headers: HeaderMap) -> Reply {
    let id = account(&s.db, &headers).await?;
    reader(&s.db, id).await
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Subscription {
    subscribed: bool,
}

pub async fn subscribe(
    State(s): State<Accounts>,
    headers: HeaderMap,
    input: Input<Subscription>,
) -> Reply {
    let id = account(&s.db, &headers).await?;
    let Json(value) = input.map_err(|_| INVALID)?;
    sqlx::query(
        "INSERT INTO ai_daily_reader(account_id,subscribed) VALUES($1,$2)
        ON CONFLICT(account_id) DO UPDATE SET subscribed=excluded.subscribed",
    )
    .bind(id)
    .bind(value.subscribed)
    .execute(&s.db)
    .await
    .map_err(|_| ERROR)?;
    reader(&s.db, id).await
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Finished {
    date: String,
}

pub async fn finish(
    State(s): State<Accounts>,
    headers: HeaderMap,
    input: Input<Finished>,
) -> Reply {
    let id = account(&s.db, &headers).await?;
    let Json(value) = input.map_err(|_| INVALID)?;
    let date = value
        .date
        .parse::<chrono::NaiveDate>()
        .map_err(|_| INVALID)?;
    if date.to_string() != value.date || value.date.len() != 10 || value.date.starts_with("0000") {
        return Err(INVALID);
    }
    // Yesterday's offline completion must not hide a new issue or undo today's completion.
    let result = sqlx::query("INSERT INTO ai_daily_reader(account_id,read_date)
        SELECT $1,$2::text::date FROM ai_daily_source WHERE $2::text::date<=issue_date
        ON CONFLICT(account_id) DO UPDATE SET read_date=greatest(ai_daily_reader.read_date,excluded.read_date)")
        .bind(id).bind(value.date).execute(&s.db).await.map_err(|_|ERROR)?;
    if result.rows_affected() == 0 {
        return Err(INVALID);
    }
    reader(&s.db, id).await
}

pub async fn favorites(State(s): State<Accounts>, headers: HeaderMap) -> Reply {
    let id = account(&s.db, &headers).await?;
    let raw:String = sqlx::query_scalar("SELECT coalesce(jsonb_agg(jsonb_build_object(
        'id',item_id,'title',title,'source',source,'url',url,'original',original,'withdrawn',withdrawn)
        ORDER BY saved_at DESC,item_id),'[]')::text FROM ai_daily_favorite WHERE account_id=$1")
        .bind(id).fetch_one(&s.db).await.map_err(|_|ERROR)?;
    let items: Value = serde_json::from_str(&raw).map_err(|_| ERROR)?;
    Ok(Json(json!({"items":items})))
}

pub async fn save(
    State(s): State<Accounts>,
    headers: HeaderMap,
    Path(item): Path<String>,
) -> Reply {
    let id = account(&s.db, &headers).await?;
    let current = snapshot(&s.db).await?;
    if current["report"].is_null() {
        return Err(StatusCode::SERVICE_UNAVAILABLE);
    }
    // Lock the published version while copying its bookmark, never accept links from clients.
    let exists:bool=sqlx::query_scalar("WITH edition AS (
        SELECT issue_date, report FROM ai_daily_source WHERE enabled AND last_error IS NULL
          AND next_check>now() AND issue_date=(now() AT TIME ZONE 'Asia/Shanghai')::date FOR SHARE
    ), selected AS (
        SELECT issue_date,it FROM edition CROSS JOIN LATERAL jsonb_array_elements(report->'items') it
        WHERE it->>'id'=$2 LIMIT 1
    ), saved AS (
        INSERT INTO ai_daily_favorite(account_id,item_id,issue_date,title,source,url,original)
        SELECT $1,$2,issue_date,it->>'title',it->>'source',it->>'url',it->>'original' FROM selected
        ON CONFLICT(account_id,item_id) DO NOTHING
    ) SELECT EXISTS(SELECT FROM selected)")
        .bind(id).bind(item).fetch_one(&s.db).await.map_err(|_|ERROR)?;
    if !exists {
        return Err(StatusCode::NOT_FOUND);
    }
    Ok(Json(json!({"ok":true})))
}

pub async fn remove(
    State(s): State<Accounts>,
    headers: HeaderMap,
    Path(item): Path<String>,
) -> Reply {
    let id = account(&s.db, &headers).await?;
    sqlx::query("DELETE FROM ai_daily_favorite WHERE account_id=$1 AND item_id=$2")
        .bind(id)
        .bind(item)
        .execute(&s.db)
        .await
        .map_err(|_| ERROR)?;
    Ok(Json(json!({"ok":true})))
}
