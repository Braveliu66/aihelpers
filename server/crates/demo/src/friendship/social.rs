use super::{chat, db_error, events, session};
use crate::{auth::Reply, market::Market};
use axum::{
    Json, Router,
    extract::{Path, State},
    http::{HeaderMap, StatusCode},
    routing::{get, post, put},
};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::{Postgres, Transaction};
use uuid::Uuid;

type Tx<'a> = Transaction<'a, Postgres>;
const DENIED: StatusCode = StatusCode::FORBIDDEN;
const INVALID: StatusCode = StatusCode::BAD_REQUEST;
const CONFLICT: StatusCode = StatusCode::CONFLICT;

pub(super) fn routes() -> Router<Market> {
    Router::new()
        .route("/relationships", get(list))
        .route("/relationships/{id}", put(action))
        .route("/conversations", get(list))
        .route("/invitations", post(invite))
        .route("/invitations/{id}", put(respond))
        .merge(chat::routes())
        .merge(events::routes())
}

pub(super) fn ok() -> Reply {
    Ok(Json(json!({"ok":true})))
}

// 此函数与最后一次同意在同一事务内调用。重复确认不会重复发通知。
pub(super) async fn connect(tx: &mut Tx<'_>, id: Uuid, a: i64, b: i64) -> Result<(), StatusCode> {
    let changed = sqlx::query(
        "INSERT INTO friendship.relationship(id,a,b)
        SELECT id,a,b FROM friendship.match WHERE id=$1 AND a=$2 AND b=$3 AND NOT void
        AND reveal_at<=now() AND expires>now()
        AND (SELECT count(*) FROM friendship.match_member mm
            WHERE mm.match_id=$1 AND mm.account IN ($2,$3) AND decision='accept')=2
        ON CONFLICT(id) DO NOTHING",
    )
    .bind(id)
    .bind(a)
    .bind(b)
    .execute(&mut **tx)
    .await
    .map_err(db_error)?;
    if changed.rows_affected() == 0 {
        let existing: bool = sqlx::query_scalar(
            "SELECT EXISTS(SELECT FROM friendship.active_thread WHERE id=$1 AND a=$2 AND b=$3)",
        )
        .bind(id)
        .bind(a)
        .bind(b)
        .fetch_one(&mut **tx)
        .await
        .map_err(db_error)?;
        return if existing { Ok(()) } else { Err(CONFLICT) };
    }
    sqlx::query(
        "INSERT INTO friendship.conversation(id,school)
        SELECT $1,school FROM friendship.people WHERE account=$2",
    )
    .bind(id)
    .bind(a)
    .execute(&mut **tx)
    .await
    .map_err(db_error)?;
    conversation(tx, a, id).await?;
    sqlx::query(
        "INSERT INTO friendship.event(account,kind,ref) VALUES ($1,'mutual',$3),($2,'mutual',$3)",
    )
    .bind(a)
    .bind(b)
    .bind(id)
    .execute(&mut **tx)
    .await
    .map_err(db_error)?;
    Ok(())
}

// 所有写操作与解除关系、拉黑共用关系行锁。等锁后再用最新快照校验身份和权限。
pub(super) async fn conversation(
    tx: &mut Tx<'_>,
    owner: i64,
    id: Uuid,
) -> Result<(i64, String), StatusCode> {
    sqlx::query(
        "SELECT id FROM friendship.relationship WHERE active AND id=$1 AND $2 IN (a,b) FOR UPDATE",
    )
    .bind(id)
    .bind(owner)
    .fetch_optional(&mut **tx)
    .await
    .map_err(db_error)?
    .ok_or(DENIED)?;
    sqlx::query_as("SELECT CASE WHEN a=$1 THEN b ELSE a END,school FROM friendship.active_thread WHERE id=$2 AND $1 IN(a,b)")
        .bind(owner).bind(id).fetch_optional(&mut **tx).await.map_err(db_error)?.ok_or(DENIED)
}

pub(super) async fn touch(
    tx: &mut Tx<'_>,
    thread: Uuid,
    peer: i64,
    kind: &str,
    message_id: Option<Uuid>,
) -> Result<(), StatusCode> {
    sqlx::query("UPDATE friendship.conversation SET touched=clock_timestamp() WHERE id=$1")
        .bind(thread)
        .execute(&mut **tx)
        .await
        .map_err(db_error)?;
    sqlx::query("INSERT INTO friendship.event(account,kind,ref,message_id) VALUES($1,$2,$3,$4)")
        .bind(peer)
        .bind(kind)
        .bind(thread)
        .bind(message_id)
        .execute(&mut **tx)
        .await
        .map_err(db_error)?;
    Ok(())
}

async fn list(State(s): State<Market>, h: HeaderMap) -> Reply {
    let owner = session(&s.db, &h).await?;
    let items:Vec<Value>=sqlx::query_scalar(
        "SELECT jsonb_build_object(
          'id',t.id,'at',floor(extract(epoch FROM t.touched)*1000)::bigint,
          'peer',jsonb_build_object('id',p.public_id,'nickname',p.nickname,'avatarVersion',p.avatar_version,
              'gender',p.gender,'authenticated',true,'interests',coalesce(reg.card->'interests','[]')),
          'resultMode',m.result->'resultMode',
          'commonActivities',coalesce(m.result->'commonActivities','[]'),
          'reasons',coalesce(m.result->'reasons','[]'),
          'weeklyQuestion',coalesce(r.config->>'weeklyQuestion',''),
          'weeklyAnswer',coalesce(reg.card->>'weeklyAnswer',''),
          'recallVersion',(SELECT count(*) FROM friendship.delivery d WHERE d.thread=t.id AND d.recalled_at IS NOT NULL),
          'lastChatAt',coalesce((SELECT floor(extract(epoch FROM max(d.sent_at))*1000)::bigint
              FROM friendship.delivery d WHERE d.thread=t.id AND d.recalled_at IS NULL
              AND d.status IN ('waiting','purge','done')),0),
          'unread',(SELECT count(*) FROM friendship.delivery d WHERE d.thread=t.id AND d.recipient=$1
              AND NOT d.seen AND d.status IN ('waiting','purge','done')),
          'friendship',coalesce(k.state->>'friendship','none'),
          'partner',coalesce(k.state->>'partner','none'),
          'invitations',coalesce((SELECT jsonb_agg(jsonb_build_object('id',i.id,'thread',t.id,
              'activity',i.activity,'place',i.place,'revision',i.revision,'state',i.state,'mine',i.proposer=$1,
              'at',floor(extract(epoch FROM i.starts_at)*1000)::bigint,
              'end',floor(extract(epoch FROM i.ends_at)*1000)::bigint)
              ORDER BY i.starts_at DESC) FROM friendship.invitation i WHERE i.thread=t.id),'[]'))
         FROM friendship.active_thread t JOIN friendship.match m ON t.id=m.id
         JOIN friendship.people p ON p.account=CASE WHEN t.a=$1 THEN t.b ELSE t.a END
         JOIN friendship.round r ON r.id=m.round_id
         LEFT JOIN friendship.registration reg ON reg.account=p.account AND reg.round_id=r.id
         LEFT JOIN LATERAL (SELECT jsonb_object_agg(kind,CASE WHEN accepted THEN 'accepted'
             WHEN proposer=$1 THEN 'sent' ELSE 'received' END) AS state FROM friendship.connection_kind
             WHERE thread=t.id) k ON true
         WHERE $1 IN (t.a,t.b) ORDER BY t.touched DESC,t.id")
        .bind(owner).fetch_all(&s.db).await.map_err(db_error)?;
    Ok(Json(json!({"items":items})))
}

async fn action(
    State(s): State<Market>,
    h: HeaderMap,
    Path(thread): Path<Uuid>,
    Json(body): Json<Value>,
) -> Reply {
    let owner = session(&s.db, &h).await?;
    let mut tx = s.db.begin().await.map_err(db_error)?;
    let action = body["action"].as_str().ok_or(INVALID)?;
    if action == "close" {
        let active: bool = sqlx::query_scalar(
            "SELECT active FROM friendship.relationship WHERE id=$1 AND $2 IN (a,b) FOR UPDATE",
        )
        .bind(thread)
        .bind(owner)
        .fetch_optional(&mut *tx)
        .await
        .map_err(db_error)?
        .ok_or(DENIED)?;
        if !active {
            return ok();
        }
    }
    let (peer, _) = conversation(&mut tx, owner, thread).await?;
    match action {
        "read" => {
            let last: Uuid = serde_json::from_value(body["lastId"].clone()).map_err(|_| INVALID)?;
            sqlx::query("UPDATE friendship.delivery SET seen=true WHERE thread=$1 AND recipient=$2 AND id<=$3
               AND EXISTS(SELECT FROM friendship.delivery WHERE thread=$1 AND id=$3 AND recipient=$2)")
                .bind(thread).bind(owner).bind(last).execute(&mut *tx).await.map_err(db_error)?;
        }
        "close" => {
            sqlx::query("UPDATE friendship.relationship SET active=false WHERE id=$1")
                .bind(thread)
                .execute(&mut *tx)
                .await
                .map_err(db_error)?;
        }
        "request" | "accept" | "decline" => {
            let kind = body["kind"]
                .as_str()
                .filter(|k| matches!(*k, "friendship" | "partner"))
                .ok_or(INVALID)?;
            let current:Option<(i64,bool)>=sqlx::query_as("SELECT proposer,accepted FROM friendship.connection_kind WHERE thread=$1 AND kind=$2")
                .bind(thread).bind(kind).fetch_optional(&mut *tx).await.map_err(db_error)?;
            let query = match (action, current) {
                ("request", None) => {
                    "INSERT INTO friendship.connection_kind(thread,kind,proposer) VALUES($1,$2,$3)"
                }
                ("accept", Some((id, false))) if id == peer => {
                    "UPDATE friendship.connection_kind SET accepted=true WHERE thread=$1 AND kind=$2 AND proposer<>$3"
                }
                ("decline", Some((id, false))) if id == peer => {
                    "DELETE FROM friendship.connection_kind WHERE thread=$1 AND kind=$2 AND proposer<>$3"
                }
                ("request", Some((id, _))) if id == owner => return ok(),
                ("accept", Some((_, true))) | ("decline", None) => return ok(),
                _ => return Err(CONFLICT),
            };
            sqlx::query(query)
                .bind(thread)
                .bind(kind)
                .bind(owner)
                .execute(&mut *tx)
                .await
                .map_err(db_error)?;
            touch(&mut tx, thread, peer, "relationship", None).await?;
        }
        _ => return Err(INVALID),
    }
    tx.commit().await.map_err(db_error)?;
    ok()
}

#[derive(Deserialize)]
struct Plan {
    at: i64,
    end: i64,
    place: String,
}
impl Plan {
    fn validate(&self) -> Result<(), StatusCode> {
        if !(1..=253402300799999i64).contains(&self.end)
            || self.at <= 0
            || self.end <= self.at
            || self.place.trim().is_empty()
            || self.place.chars().count() > 100
            || self.place.contains('\0')
        {
            return Err(INVALID);
        }
        Ok(())
    }
}
#[derive(Deserialize)]
struct Invite {
    id: Uuid,
    thread: Uuid,
    activity: String,
    #[serde(flatten)]
    plan: Plan,
}

async fn invite(State(s): State<Market>, h: HeaderMap, Json(body): Json<Invite>) -> Reply {
    let owner = session(&s.db, &h).await?;
    let mut tx = s.db.begin().await.map_err(db_error)?;
    let (peer, _) = conversation(&mut tx, owner, body.thread).await?;
    body.plan.validate()?;
    let created=sqlx::query("INSERT INTO friendship.invitation(id,thread,creator,proposer,activity,starts_at,ends_at,place)
       SELECT $1,$2,$3,$3,$4,to_timestamp($5::bigint/1000.0),to_timestamp($6::bigint/1000.0),$7
       FROM friendship.match m WHERE m.id=$2 AND m.result->>'resultMode' IN ('combined','partner')
         AND EXISTS(SELECT FROM jsonb_array_elements(m.result->'commonActivities') item WHERE item->>'id'=$4)
         AND to_timestamp($5::bigint/1000.0)>now() ON CONFLICT(id) DO NOTHING")
        .bind(body.id).bind(body.thread).bind(owner).bind(&body.activity)
        .bind(body.plan.at).bind(body.plan.end).bind(body.plan.place.trim())
        .execute(&mut *tx).await.map_err(db_error)?;
    if created.rows_affected() == 0 {
        let retry:bool=sqlx::query_scalar("SELECT EXISTS(SELECT FROM friendship.invitation WHERE id=$1 AND thread=$2 AND creator=$3 AND activity=$4)")
            .bind(body.id).bind(body.thread).bind(owner).bind(&body.activity)
            .fetch_one(&mut *tx).await.map_err(db_error)?;
        return if retry { ok() } else { Err(CONFLICT) };
    }
    touch(&mut tx, body.thread, peer, "invitation", None).await?;
    tx.commit().await.map_err(db_error)?;
    ok()
}

async fn respond(
    State(s): State<Market>,
    h: HeaderMap,
    Path(id): Path<Uuid>,
    Json(body): Json<Value>,
) -> Reply {
    let owner = session(&s.db, &h).await?;
    let revision = body["revision"]
        .as_i64()
        .and_then(|v| i32::try_from(v).ok())
        .filter(|v| *v > 0)
        .ok_or(INVALID)?;
    let action = body["action"].as_str().ok_or(INVALID)?;
    let mut tx = s.db.begin().await.map_err(db_error)?;
    let thread: Uuid = sqlx::query_scalar("SELECT thread FROM friendship.invitation WHERE id=$1")
        .bind(id)
        .fetch_optional(&mut *tx)
        .await
        .map_err(db_error)?
        .ok_or(DENIED)?;
    let (peer, _) = conversation(&mut tx, owner, thread).await?;
    let updated=match action{
        "edit"=>{
            let p:Plan=serde_json::from_value(body.clone()).map_err(|_|INVALID)?;
            p.validate()?;
            sqlx::query("UPDATE friendship.invitation SET proposer=$2,starts_at=to_timestamp($3::bigint/1000.0),
               ends_at=to_timestamp($4::bigint/1000.0),place=$5,revision=revision+1,state='pending'
               WHERE id=$1 AND revision=$6 AND state<>'declined' AND starts_at>now() AND to_timestamp($3::bigint/1000.0)>now()")
                .bind(id).bind(owner).bind(p.at).bind(p.end).bind(p.place.trim()).bind(revision).execute(&mut *tx).await
        },
        "accept"|"decline"=>{
            sqlx::query("UPDATE friendship.invitation SET state=$3,revision=revision+1
               WHERE id=$1 AND proposer<>$2 AND revision=$4 AND state='pending' AND starts_at>now()")
                .bind(id).bind(owner).bind(if action=="accept" {"accepted"} else {"declined"})
                .bind(revision).execute(&mut *tx).await
        },
        _=>return Err(INVALID)
    }.map_err(db_error)?;
    if updated.rows_affected() == 0 {
        let retry:bool=sqlx::query_scalar("SELECT EXISTS(SELECT FROM friendship.invitation WHERE id=$1 AND revision::bigint=$2::bigint+1 AND
        CASE WHEN $3='edit' THEN proposer=$4 AND state='pending' AND place=$5
            AND floor(extract(epoch FROM starts_at)*1000)::bigint=$6 AND floor(extract(epoch FROM ends_at)*1000)::bigint=$7
            ELSE proposer<>$4 AND state=CASE WHEN $3='accept' THEN 'accepted' ELSE 'declined' END END)")
            .bind(id).bind(i64::from(revision)).bind(action).bind(owner).bind(body["place"].as_str().map(str::trim))
            .bind(body["at"].as_i64()).bind(body["end"].as_i64()).fetch_one(&mut *tx).await.map_err(db_error)?;
        return if retry { ok() } else { Err(CONFLICT) };
    }
    touch(&mut tx, thread, peer, "invitation", None).await?;
    tx.commit().await.map_err(db_error)?;
    ok()
}
