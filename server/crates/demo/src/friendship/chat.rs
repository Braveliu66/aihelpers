use super::{
    db_error, session,
    social::{conversation, ok, touch},
};
use crate::{
    auth::Reply,
    market::Market,
    recalls::{Chat, Thread},
};
use axum::{
    Json, Router,
    extract::{Path, Query, State},
    http::{HeaderMap, StatusCode},
    routing::{get, post},
};
use serde::Deserialize;
use serde_json::{Value, json};
use std::collections::HashMap;
use uuid::Uuid;

pub(super) fn routes() -> Router<Market> {
    Router::new()
        .route("/conversations/{id}/messages", post(send))
        .route(
            "/conversations/{id}/messages/{message}/recall",
            post(recall),
        )
        .route("/recalls", get(recalls))
        .route("/messages/pending", get(pending))
        .route("/messages/ack", post(ack))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SendText {
    client_id: Uuid,
    text: String,
}

async fn recalls(State(s): State<Market>, h: HeaderMap, Query(q): Query<Thread>) -> Reply {
    let owner = session(&s.db, &h).await?;
    let mut tx = s.db.begin().await.map_err(db_error)?;
    conversation(&mut tx, owner, q.thread).await?;
    Chat::Friend.list(&mut tx, q.thread, owner).await
}
async fn recall(
    State(s): State<Market>,
    h: HeaderMap,
    Path((thread, id)): Path<(Uuid, Uuid)>,
) -> Reply {
    let owner = session(&s.db, &h).await?;
    let mut tx = s.db.begin().await.map_err(db_error)?;
    let (peer, _) = conversation(&mut tx, owner, thread).await?;
    if Chat::Friend.apply(&mut tx, thread, owner, id).await? {
        sqlx::query(
            "INSERT INTO friendship.event(account,kind,ref,message_id)
            SELECT account,'recall',$2,$3 FROM unnest($1::bigint[]) account ORDER BY account",
        )
        .bind([owner, peer])
        .bind(thread)
        .bind(id)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    }
    tx.commit().await.map_err(db_error)?;
    let _ = purge(&s, Some(peer)).await;
    ok()
}

async fn send(
    State(s): State<Market>,
    h: HeaderMap,
    Path(thread): Path<Uuid>,
    Json(msg): Json<SendText>,
) -> Reply {
    let sender = session(&s.db, &h).await?;
    let text = msg.text.trim();
    if text.is_empty() || text.chars().count() > 1000 || text.contains('\0') {
        return Err(StatusCode::BAD_REQUEST);
    }
    let mut tx = s.db.begin().await.map_err(db_error)?;
    let (peer, school) = conversation(&mut tx, sender, thread).await?;
    if let Some((id, at, recalled)) = sqlx::query_as::<_, (Uuid, i64, bool)>(
        "SELECT id,floor(extract(epoch FROM sent_at)*1000)::bigint,recalled_at IS NOT NULL
         FROM friendship.delivery WHERE sender=$1 AND client_id=$2 AND thread=$3",
    )
    .bind(sender)
    .bind(msg.client_id)
    .bind(thread)
    .fetch_optional(&mut *tx)
    .await
    .map_err(db_error)?
    {
        return Ok(Json(
            json!({"id":id,"thread":thread,"at":at,"clientId":msg.client_id,"recalled":recalled}),
        ));
    }
    let (id, at): (Uuid, i64) = sqlx::query_as(
        "INSERT INTO friendship.delivery(thread,sender,recipient,client_id) VALUES($1,$2,$3,$4)
         ON CONFLICT DO NOTHING RETURNING id,floor(extract(epoch FROM sent_at)*1000)::bigint",
    )
    .bind(thread)
    .bind(sender)
    .bind(peer)
    .bind(msg.client_id)
    .fetch_optional(&mut *tx)
    .await
    .map_err(db_error)?
    .ok_or(StatusCode::CONFLICT)?;
    // 中转先行。主库失败时孤件只能等中转库清理，没有投递引用可供读取。
    s.relays
        .put(&school, id, thread, sender, peer, text)
        .await?;
    touch(&mut tx, thread, peer, "message", Some(id)).await?;
    tx.commit().await.map_err(db_error)?;
    Ok(Json(
        json!({"id":id,"thread":thread,"at":at,"clientId":msg.client_id,"recalled":false}),
    ))
}

#[derive(Deserialize)]
struct Pending {
    thread: Option<Uuid>,
    after: Option<Uuid>,
}

async fn pending(State(s): State<Market>, h: HeaderMap, Query(query): Query<Pending>) -> Reply {
    let owner = session(&s.db, &h).await?;
    let mut batch: Vec<(Uuid, String, bool)> = sqlx::query_as(
        "SELECT d.id,t.school,d.status='waiting' AND d.sent_at>now()-interval '72 hours'
         FROM friendship.delivery d JOIN friendship.active_thread t ON t.id=d.thread
         WHERE recipient=$1 AND status IN ('waiting','expired')
         AND ($2::uuid IS NULL OR d.thread=$2) AND ($3::uuid IS NULL OR d.id>$3)
         ORDER BY d.id LIMIT 101",
    )
    .bind(owner)
    .bind(query.thread)
    .bind(query.after)
    .fetch_all(&s.db)
    .await
    .map_err(db_error)?;
    let more = batch.len() > 100;
    batch.truncate(100);
    let mut groups: HashMap<&str, Vec<Uuid>> = HashMap::new();
    for (id, school, waiting) in &batch {
        if *waiting {
            groups.entry(school).or_default().push(*id);
        }
    }
    let mut bodies = HashMap::new();
    for (school, ids) in groups {
        bodies.extend(s.relays.get(school, owner, &ids).await?);
    }
    // 中转读取过程中关系或授权可能失效，返回前重新过滤。
    let rows: Vec<(Uuid, Uuid, Uuid, i64, bool)> = sqlx::query_as(
        "SELECT d.id,d.thread,d.client_id,floor(extract(epoch FROM d.sent_at)*1000)::bigint,
          d.status='waiting' AND d.sent_at>clock_timestamp()-interval '72 hours'
         FROM friendship.delivery d JOIN friendship.active_thread t ON t.id=d.thread
         WHERE recipient=$1 AND status IN ('waiting','expired') AND d.id=ANY($2) ORDER BY d.id",
    )
    .bind(owner)
    .bind(batch.iter().map(|r| r.0).collect::<Vec<_>>())
    .fetch_all(&s.db)
    .await
    .map_err(db_error)?;
    let mut messages: Vec<Value> = vec![];
    let mut expired: Vec<Value> = vec![];
    for (id, thread, client, at, waiting) in rows {
        if waiting {
            let text = bodies.get(&id).ok_or(StatusCode::SERVICE_UNAVAILABLE)?;
            messages.push(json!({"id":id,"thread":thread,"at":at,"text":text,"clientId":client}));
        } else {
            expired.push(json!({"id":id,"thread":thread,"at":at}));
        }
    }
    Ok(Json(
        json!({"messages":messages,"expired":expired,"more":more}),
    ))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Ack {
    ids: Vec<Uuid>,
}

async fn ack(State(s): State<Market>, h: HeaderMap, Json(receipt): Json<Ack>) -> Reply {
    let owner = session(&s.db, &h).await?;
    if receipt.ids.is_empty() || receipt.ids.len() > 100 {
        return Err(StatusCode::BAD_REQUEST);
    }
    sqlx::query("UPDATE friendship.delivery SET
        status=CASE WHEN status='expired' OR sent_at<=now()-interval '72 hours' THEN 'expired_ack' ELSE 'purge' END,
        seen=seen OR sent_at<=now()-interval '72 hours'
        WHERE recipient=$1 AND id=ANY($2) AND status IN ('waiting','expired')")
        .bind(owner).bind(receipt.ids).execute(&s.db).await.map_err(db_error)?;
    // 主库已禁止再次收取，密文删除失败由后台继续重试。
    let _ = purge(&s, Some(owner)).await;
    ok()
}

async fn purge(s: &Market, owner: Option<i64>) -> Result<(), StatusCode> {
    let batches: Vec<(String, Vec<Uuid>)> = sqlx::query_as(
        "SELECT c.school,array_agg(d.id) FROM friendship.delivery d
         JOIN friendship.conversation c ON d.thread=c.id
         WHERE d.status IN ('purge','cancelled') AND ($1::bigint IS NULL OR d.recipient=$1)
         GROUP BY c.school",
    )
    .bind(owner)
    .fetch_all(&s.db)
    .await
    .map_err(db_error)?;
    for (school, ids) in batches {
        s.relays.remove(&school, &ids).await?;
        sqlx::query("UPDATE friendship.delivery SET status=CASE WHEN status='purge' THEN 'done' ELSE 'removed' END
            WHERE id=ANY($1) AND status IN ('purge','cancelled')")
            .bind(ids).execute(&s.db).await.map_err(db_error)?;
    }
    Ok(())
}

pub(crate) async fn sweep(s: &Market) -> Result<(), StatusCode> {
    // 中转库已有独立清扫器，这里只维护交友的投递引用及补删。
    sqlx::query(
        "UPDATE friendship.delivery SET status='expired',seen=true
            WHERE status='waiting' AND sent_at<=now()-interval '72 hours'",
    )
    .execute(&s.db)
    .await
    .map_err(db_error)?;
    purge(s, None).await
}
