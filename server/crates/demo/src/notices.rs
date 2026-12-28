use crate::{
    auth::{Accounts, Reply},
    friendship::account,
};
use axum::{
    Json, Router,
    extract::{DefaultBodyLimit, State},
    http::{HeaderMap, StatusCode},
    routing::{get, post},
};
use serde::Deserialize;
use serde_json::{Value, json};
use uuid::Uuid;

const INVALID: StatusCode = StatusCode::BAD_REQUEST;
fn db_error(_: sqlx::Error) -> StatusCode {
    StatusCode::INTERNAL_SERVER_ERROR
}

pub fn routes() -> Router<Accounts> {
    Router::new()
        .route("/api/v1/notices", get(inbox))
        .route("/api/v1/notices/state", post(receipt))
        .route("/api/v1/notices/collector", post(collector))
        .route("/api/v1/message-states", get(states).post(sync))
        .layer(DefaultBodyLimit::max(48 * 1024))
}

#[derive(Deserialize)]
struct Verification {
    notice: Uuid,
    step: Option<String>,
    answer: Option<String>,
}
async fn collector(State(s): State<Accounts>, h: HeaderMap, Json(v): Json<Verification>) -> Reply {
    let owner = account(&s.db, &h).await?;
    let response = match (v.step.as_deref(), v.answer.as_deref()) {
        (Some(step), Some(answer)) => Some((step, answer)),
        (None, None) => None,
        _ => return Err(INVALID),
    };
    youpu_school::collector::challenge(&s.db, owner, v.notice, response)
        .await
        .map(Json)
        .map_err(|e| {
            if e == "permission_changed" {
                StatusCode::CONFLICT
            } else {
                StatusCode::SERVICE_UNAVAILABLE
            }
        })
}

async fn inbox(State(s): State<Accounts>, h: HeaderMap) -> Reply {
    let owner = account(&s.db, &h).await?;
    let mut tx = s.db.begin().await.map_err(db_error)?;
    sqlx::query("SELECT set_config('experience.viewer',$1,true)")
        .bind(owner.to_string())
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    let targeting: bool = sqlx::query_scalar(
        "SELECT NOT EXISTS(SELECT FROM management.notice_opt_out WHERE account=$1)",
    )
    .bind(owner)
    .fetch_one(&mut *tx)
    .await
    .map_err(db_error)?;
    let items:Vec<Value>=sqlx::query_scalar("SELECT jsonb_build_object('id',notice,'created',floor(extract(epoch FROM created)*1000)::bigint,
    'title',CASE WHEN deleted THEN '' ELSE title END,'body',CASE WHEN deleted THEN '' ELSE body END,
    'collector',EXISTS(SELECT FROM management.collector_challenge c WHERE c.notice=v.notice AND c.expires>now()),
    'read',opened IS NOT NULL,'delivered',delivered IS NOT NULL,'deleted',deleted,'favorite',favorite)
    FROM management.notice_visible v WHERE account=$1 ORDER BY created DESC, notice DESC")
    .bind(owner).fetch_all(&mut *tx).await.map_err(db_error)?;
    let activities: Vec<Value> = sqlx::query_scalar(include_str!("activities.sql"))
        .bind(owner)
        .fetch_all(&mut *tx)
        .await
        .map_err(db_error)?;
    tx.commit().await.map_err(db_error)?;
    Ok(Json(
        json!({"targeting":targeting,"items":items,"activities":activities}),
    ))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Receipt {
    ids: Vec<Uuid>,
    action: String,
}

async fn receipt(State(s): State<Accounts>, h: HeaderMap, Json(r): Json<Receipt>) -> Reply {
    let owner = account(&s.db, &h).await?;
    let mut tx = s.db.begin().await.map_err(db_error)?;
    let action = r.action.as_str();
    let changed=match action {
    "targeting-on"|"targeting-off" if r.ids.is_empty()=>{
        let sql=if action=="targeting-off" {"INSERT INTO management.notice_opt_out VALUES($1) ON CONFLICT DO NOTHING"}
            else {"DELETE FROM management.notice_opt_out WHERE account=$1"};
        sqlx::query(sql).bind(owner).execute(&mut *tx).await.map_err(db_error)?
    }
    "delivered"|"read"|"delete"|"favorite"|"unfavorite" if (1..=500).contains(&r.ids.len())=>{
        sqlx::query("UPDATE management.notice_recipient r SET
          delivered=CASE WHEN $3 IN ('delivered','read') THEN coalesce(r.delivered,now()) ELSE r.delivered END,
          opened=CASE WHEN $3='read' THEN now() ELSE r.opened END,deleted=$3='delete',
          favorite=CASE WHEN $3 IN ('favorite','unfavorite','delete') THEN $3='favorite' ELSE r.favorite END
         WHERE account=$1 AND notice=ANY($2) AND NOT deleted AND notice IN
          (SELECT notice FROM management.notice_visible WHERE account=$1 AND notice=ANY($2))
          AND CASE $3 WHEN 'delivered' THEN delivered IS NULL WHEN 'read' THEN opened IS NULL
           WHEN 'favorite' THEN NOT favorite WHEN 'unfavorite' THEN favorite ELSE true END")
         .bind(owner).bind(r.ids).bind(action).execute(&mut *tx).await.map_err(db_error)?
    }
    _=>return Err(INVALID),
 };
    if changed.rows_affected() > 0 && action != "delivered" {
        sqlx::query("SELECT pg_notify('youpu_live',$1)")
            .bind(format!("{owner}:notices"))
            .execute(&mut *tx)
            .await
            .map_err(db_error)?;
    }
    tx.commit().await.map_err(db_error)?;
    Ok(Json(json!({})))
}

async fn states(State(s): State<Accounts>, h: HeaderMap) -> Reply {
    let owner = account(&s.db, &h).await?;
    let items: Vec<Value> = sqlx::query_scalar(
        "SELECT jsonb_build_object('key',key,'read',opened,'deleted',deleted,'favorite',favorite)
   FROM management.message_state WHERE account=$1 ORDER BY key",
    )
    .bind(owner)
    .fetch_all(&s.db)
    .await
    .map_err(db_error)?;
    Ok(Json(json!({"items":items})))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Change {
    keys: Vec<String>,
    action: String,
}
async fn sync(State(s): State<Accounts>, h: HeaderMap, Json(c): Json<Change>) -> Reply {
    let owner = account(&s.db, &h).await?;
    if !(1..=500).contains(&c.keys.len())
        || !matches!(
            c.action.as_str(),
            "read" | "favorite" | "unfavorite" | "delete"
        )
        || c.keys.iter().any(|k| {
            k.len() != 64
                || !k
                    .bytes()
                    .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
        })
    {
        return Err(INVALID);
    }
    sqlx::query("WITH changed AS (
    INSERT INTO management.message_state AS m(account,key,opened,deleted,favorite)
    SELECT DISTINCT $1,k,$3='read',$3='delete',$3='favorite' FROM unnest($2::text[]) k ORDER BY k
    ON CONFLICT(account,key) DO UPDATE SET
     opened=m.opened OR excluded.opened,deleted=excluded.deleted,
     favorite=CASE WHEN $3='read' THEN m.favorite ELSE excluded.favorite END,updated=now()
    WHERE NOT m.deleted AND CASE $3 WHEN 'read' THEN NOT m.opened WHEN 'delete' THEN true ELSE m.favorite<>excluded.favorite END
    RETURNING account)
    SELECT pg_notify('youpu_live',account||':message-states') FROM changed LIMIT 1")
 .bind(owner).bind(c.keys).bind(c.action).execute(&s.db).await.map_err(db_error)?;
    Ok(Json(json!({})))
}
