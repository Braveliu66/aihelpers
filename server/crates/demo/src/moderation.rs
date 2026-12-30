//! 仅挂在显式开启的 HTTPS 入口。绝不接受学生令牌、后台 cookie 或管理员密码。
#[cfg(test)]
mod errand_tests;
mod history;
mod overview;
mod posts;
mod reports;
mod resources;
#[cfg(test)]
#[path = "moderation/reports_tests.rs"]
mod reports_tests;
#[path = "../../admin/src/review.rs"]
mod review;
#[cfg(test)]
#[path = "moderation_tests.rs"]
mod tests;

use axum::{
    Json, Router,
    extract::{
        DefaultBodyLimit, Query, State,
        rejection::{JsonRejection, QueryRejection},
    },
    http::{HeaderMap, StatusCode as Code, header},
    response::{
        IntoResponse, Response,
        sse::{Event, KeepAlive, Sse},
    },
    routing::{get, post},
};
use futures_util::stream;
use rand::{RngCore, rngs::OsRng};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use sqlx::{PgPool, Postgres, Transaction, postgres::PgListener};
use std::{
    collections::{BTreeMap, BTreeSet},
    convert::Infallible,
    time::Duration,
};
use tokio::sync::watch;
use uuid::Uuid;

type Reply = Result<Json<Value>, Code>;
type Tx = Transaction<'static, Postgres>;
const DENIED: Code = Code::UNAUTHORIZED;
const BAD: Code = Code::BAD_REQUEST;
const STALE: Code = Code::CONFLICT;

#[derive(Clone)]
struct Service {
    db: PgPool,
    changes: watch::Receiver<()>,
    monitor: Option<overview::Monitor>,
}

pub fn routes(db: PgPool) -> Router {
    let monitor = overview::start(db.clone());
    routes_with_monitor(db, monitor)
}

fn routes_with_monitor(db: PgPool, monitor: Option<overview::Monitor>) -> Router {
    let (tx, changes) = watch::channel(());
    tokio::spawn(listen(db.clone(), tx));
    let routes = Router::new()
        .route("/pair", post(pair))
        .route("/queue", get(queue))
        .route("/stream", get(live))
        .route("/resources", get(resources::snapshot))
        .route("/resources/overview", get(overview::get))
        .route("/feedback", get(feedback))
        .route("/feedback/read", post(mark_feedback_read))
        .route("/posts", get(posts::list))
        .route("/posts/remove", post(posts::remove))
        .route("/reports", get(reports::list))
        .route("/reports/resolve", post(reports::resolve))
        .route("/detail", post(detail))
        .route("/decision", post(decide))
        .route("/results", get(results))
        .layer(DefaultBodyLimit::max(2048))
        .layer(axum::middleware::map_response(
            |mut r: Response| async move {
                r.headers_mut()
                    .insert(header::CACHE_CONTROL, "no-store".parse().unwrap());
                r
            },
        ))
        .with_state(Service {
            db,
            changes,
            monitor,
        });
    Router::new().nest("/api/v1/moderation", routes)
}

fn unavailable(_: sqlx::Error) -> Code {
    Code::SERVICE_UNAVAILABLE
}

fn digest(raw: &str, length: usize) -> Result<Vec<u8>, Code> {
    if raw.len() != length || !raw.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(DENIED);
    }
    Ok(Sha256::digest(raw).to_vec())
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Pair {
    code: String,
}

async fn pair(State(s): State<Service>, Json(v): Json<Pair>) -> Reply {
    let code = digest(&v.code, 32)?;
    let mut bytes = [0u8; 32];
    OsRng.fill_bytes(&mut bytes);
    let token = hex::encode(bytes);
    let mut tx = s.db.begin().await.map_err(unavailable)?;
    let (device, actor): (Uuid, String) = sqlx::query_as(
        "UPDATE management.review_device SET paired=now(),pair_digest=NULL,token_digest=$2
         WHERE pair_digest=$1 AND revoked IS NULL AND created>now()-interval '5 minutes'
         RETURNING id,actor",
    )
    .bind(code)
    .bind(Sha256::digest(&token).to_vec())
    .fetch_optional(&mut *tx)
    .await
    .map_err(unavailable)?
    .ok_or(DENIED)?;
    sqlx::query(
        "INSERT INTO management.audit(actor,action,target,reason,success)
        VALUES($1,'moderation/pair',$2,'审核设备已配对',true)",
    )
    .bind(actor)
    .bind(device.to_string())
    .execute(&mut *tx)
    .await
    .map_err(unavailable)?;
    tx.commit().await.map_err(unavailable)?;
    Ok(Json(json!({"token":token})))
}

fn credential(h: &HeaderMap) -> Result<Vec<u8>, Code> {
    digest(
        h.get(header::AUTHORIZATION)
            .and_then(|v| v.to_str().ok())
            .and_then(|v| v.strip_prefix("Bearer "))
            .ok_or(DENIED)?,
        64,
    )
}

// 0.3 及更早的审核端按固定映射显示类别，混合列表不能直接加入陌生类型。
fn supports_errands(h: &HeaderMap) -> bool {
    h.get("x-youpu-review-kinds").is_some_and(|v| v == "errand")
}

struct Device {
    id: Uuid,
    actor: String,
    role: String,
}

// 锁住设备及其管理员账号直至事务结束，撤销、改绑、降级都与当前操作排序。
async fn authorize(db: &PgPool, token: &[u8]) -> Result<(Tx, Device), Code> {
    let mut tx = db.begin().await.map_err(unavailable)?;
    let (id, issuer, admin): (Uuid, String, Option<Uuid>) = sqlx::query_as(
        "SELECT id,actor,admin_id FROM management.review_device
        WHERE token_digest=$1 AND revoked IS NULL FOR SHARE",
    )
    .bind(token)
    .fetch_optional(&mut *tx)
    .await
    .map_err(unavailable)?
    .ok_or(DENIED)?;
    let (actor, role) = match admin {
        Some(admin) => {
            sqlx::query_as("SELECT name,role FROM management.mobile_admin WHERE id=$1 FOR SHARE")
                .bind(admin)
                .fetch_optional(&mut *tx)
                .await
                .map_err(unavailable)?
                .ok_or(DENIED)?
        }
        None => (issuer, "admin".into()),
    };
    Ok((tx, Device { id, actor, role }))
}

#[derive(Deserialize, Serialize, PartialEq, Eq, Ord, PartialOrd)]
struct Key {
    kind: String,
    id: Uuid,
    version: String,
}

#[derive(Serialize, PartialEq, Eq, Ord, PartialOrd)]
struct Item {
    created: i64,
    #[serde(flatten)]
    key: Key,
}
#[derive(PartialEq)]
struct Snapshot {
    items: BTreeSet<Item>,
    role: String,
    feedback: Option<Value>,
    reports: Option<Value>,
}

async fn snapshot(db: &PgPool, token: &[u8], errands: bool) -> Result<Snapshot, Code> {
    let (mut tx, device) = authorize(db, token).await?;
    let items: Vec<(i64, String, Uuid, String)> = sqlx::query_as(
        "SELECT extract(epoch FROM created)::bigint,kind,id,version
         FROM management.mobile_review_queue WHERE $1 OR kind<>'errand'",
    )
    .bind(errands)
    .fetch_all(&mut *tx)
    .await
    .map_err(unavailable)?;
    let feedback = if device.role == "super_admin" {
        Some(sqlx::query_scalar(
            "SELECT jsonb_build_object('total', count(*), 'unread', count(*) FILTER (WHERE r.device IS NULL),
             'latestId', (SELECT id FROM management.feedback ORDER BY id DESC LIMIT 1))
             FROM management.feedback f LEFT JOIN management.feedback_read r
             ON r.device=$1 AND r.feedback=f.id",
        )
        .bind(device.id)
        .fetch_one(&mut *tx)
        .await
        .map_err(unavailable)?)
    } else {
        None
    };
    let reports = if device.role == "super_admin" {
        Some(reports::summary(&mut tx, errands).await?)
    } else {
        None
    };
    tx.commit().await.map_err(unavailable)?;
    let items = items
        .into_iter()
        .map(|(created, kind, id, version)| Item {
            created,
            key: Key { kind, id, version },
        })
        .collect();
    Ok(Snapshot {
        items,
        role: device.role,
        feedback,
        reports,
    })
}

fn update(current: &Snapshot, previous: Option<&Snapshot>) -> Value {
    let items = &current.items;
    let mut counts = BTreeMap::<&str, usize>::new();
    for item in items {
        *counts.entry(&item.key.kind).or_default() += 1;
    }
    let mut packet = match previous {
        None => json!({"counts":counts,"reset":true,"items":items}),
        Some(old) => json!({"counts":counts,"reset":false,
            "items":items.difference(&old.items).collect::<Vec<_>>(),
            "removed":old.items.difference(items).collect::<Vec<_>>()}),
    };
    packet["role"] = json!(current.role);
    if let Some(summary) = &current.feedback {
        packet["feedback"] = summary.clone();
    }
    if let Some(summary) = &current.reports {
        packet["reports"] = summary.clone();
    }
    packet
}

async fn queue(State(s): State<Service>, h: HeaderMap) -> Reply {
    Ok(Json(update(
        &snapshot(&s.db, &credential(&h)?, supports_errands(&h)).await?,
        None,
    )))
}

// 每个服务实例共用一个通知监听，手机空闲等待时不占用查询连接。
async fn listen(db: PgPool, tx: watch::Sender<()>) {
    while !db.is_closed() && !tx.is_closed() {
        if let Ok(mut listener) = PgListener::connect_with(&db).await
            && listener.listen("youpu_review").await.is_ok()
        {
            tx.send_replace(());
            loop {
                tokio::select! {
                    _ = tx.closed() => return,
                    next = listener.try_recv() => {
                        if !matches!(next, Ok(Some(_))) { break; }
                        tx.send_replace(());
                    }
                }
            }
        }
        tokio::time::sleep(Duration::from_secs(3)).await;
    }
}

async fn live(State(mut s): State<Service>, h: HeaderMap) -> Result<impl IntoResponse, Code> {
    let token = credential(&h)?;
    s.changes.borrow_and_update();
    let errands = supports_errands(&h);
    let first = snapshot(&s.db, &token, errands).await?;
    let stream = stream::unfold(
        (s, token, first, true),
        move |(mut s, token, mut items, first)| async move {
            let packet = if first {
                update(&items, None)
            } else {
                loop {
                    // 自然过期不产生数据库写入。超时复核也覆盖监听中断和撤权。
                    if matches!(
                        tokio::time::timeout(Duration::from_secs(60), s.changes.changed()).await,
                        Ok(Err(_))
                    ) {
                        return None;
                    }
                    let next = snapshot(&s.db, &token, errands).await.ok()?;
                    if next != items {
                        let diff = update(&next, Some(&items));
                        items = next;
                        break diff;
                    }
                }
            };
            Some((
                Ok::<_, Infallible>(Event::default().data(packet.to_string())),
                (s, token, items, false),
            ))
        },
    );
    Ok((
        [("x-accel-buffering", "no")],
        Sse::new(stream).keep_alive(KeepAlive::default()),
    ))
}

async fn super_admin(db: &PgPool, h: &HeaderMap) -> Result<(Tx, Device), Code> {
    let (tx, device) = authorize(db, &credential(h)?).await?;
    if device.role != "super_admin" {
        return Err(Code::FORBIDDEN);
    }
    Ok((tx, device))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct FeedbackPage {
    before: Option<Uuid>,
}

async fn feedback(
    State(s): State<Service>,
    h: HeaderMap,
    query: Result<Query<FeedbackPage>, QueryRejection>,
) -> Reply {
    let (mut tx, device) = super_admin(&s.db, &h).await?;
    let Query(page) = query.map_err(|_| BAD)?;
    let mut items: Vec<Value> = sqlx::query_scalar(
        "SELECT jsonb_build_object('id',f.id,'category',f.category,'content',f.content,
         'platform',f.platform,'version',f.version,'created',floor(extract(epoch FROM f.created))::bigint,
         'unread',r.device IS NULL)
         FROM management.feedback f LEFT JOIN management.feedback_read r ON r.device=$1 AND r.feedback=f.id
         WHERE $2::uuid IS NULL OR f.id<$2 ORDER BY f.id DESC LIMIT 21",
    )
    .bind(device.id)
    .bind(page.before)
    .fetch_all(&mut *tx)
    .await
    .map_err(unavailable)?;
    tx.commit().await.map_err(unavailable)?;
    let more = items.len() > 20;
    items.truncate(20);
    Ok(Json(json!({"items":items,"hasMore":more})))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct FeedbackRead {
    ids: Vec<Uuid>,
}

async fn mark_feedback_read(
    State(s): State<Service>,
    h: HeaderMap,
    body: Result<Json<FeedbackRead>, JsonRejection>,
) -> Reply {
    let (mut tx, device) = super_admin(&s.db, &h).await?;
    let Json(input) = body.map_err(|_| BAD)?;
    if !(1..=20).contains(&input.ids.len()) {
        return Err(BAD);
    }
    sqlx::query(
        "INSERT INTO management.feedback_read(device,feedback)
         SELECT $1,id FROM management.feedback WHERE id=ANY($2) ORDER BY id FOR KEY SHARE
         ON CONFLICT DO NOTHING",
    )
    .bind(device.id)
    .bind(input.ids)
    .execute(&mut *tx)
    .await
    .map_err(unavailable)?;
    tx.commit().await.map_err(unavailable)?;
    Ok(Json(json!({"ok":true})))
}

async fn detail(State(s): State<Service>, h: HeaderMap, Json(key): Json<Key>) -> Reply {
    let (mut tx, _) = authorize(&s.db, &credential(&h)?).await?;
    // 同一快照匹配编号和版本，只读取正在审核的公开字段及该版图片。
    let v: Option<Value> = sqlx::query_scalar("SELECT CASE q.kind
        WHEN 'event' THEN (SELECT jsonb_build_object('data',r.data - ARRAY['avatar','poster','qr'],
            'photos',ARRAY(SELECT encode(p.bytes,'base64') FROM unnest(ARRAY['avatar','poster','qr']) AS k
                JOIN campus.event_photo p ON p.event=q.id AND p.id::text=r.data->>k))
            FROM campus.event_revision r WHERE r.event=q.id AND r.version::text=q.version)
        WHEN 'team' THEN (SELECT jsonb_build_object('data',t.draft||jsonb_build_object('colleges',t.colleges))
            FROM teams.room t WHERE t.id=q.id)
        WHEN 'errand' THEN (SELECT jsonb_build_object('data',jsonb_build_object(
            'category',category,'title',title,'body',body,'area',area,'reward',reward,
            'capacity',capacity,'budget',budget,'instant',instant,'deadline',deadline)) FROM errands.job WHERE id=q.id)
        WHEN 'friendship' THEN (SELECT jsonb_build_object('data',r.content-'avatar','photos',
            CASE WHEN r.content->>'avatar' LIKE 'data:image/jpeg;base64,%'
            THEN jsonb_build_array(r.content->>'avatar') ELSE '[]'::jsonb END)
            FROM friendship.review r WHERE r.id=q.id)
        WHEN 'profile' THEN (SELECT jsonb_build_object('data',jsonb_build_object('nickname',nickname),
            'photos',CASE WHEN avatar<>'' THEN jsonb_build_array(avatar) ELSE '[]'::jsonb END)
            FROM campus.profile_revision WHERE id=q.id)
        ELSE (SELECT jsonb_build_object('data',jsonb_build_object('title',v.title,'body',v.body,
            'categories',ARRAY(SELECT category FROM experience.post_category WHERE version=v.id)),
            'photos',ARRAY(SELECT encode(jpeg,'base64') FROM experience.photo WHERE version=v.id ORDER BY position))
            FROM experience.post_version v WHERE v.id::text=q.version)
        END FROM management.mobile_review_queue q WHERE kind=$1 AND id=$2 AND version=$3")
        .bind(key.kind).bind(key.id).bind(key.version).fetch_optional(&mut *tx).await.map_err(unavailable)?;
    tx.commit().await.map_err(unavailable)?;
    Ok(Json(v.ok_or(STALE)?))
}

#[derive(Deserialize)]
struct Decision {
    #[serde(flatten)]
    key: Key,
    action: String,
    reason: String,
}

// 与学生端共用任务行锁。等待申请或撤回提交后，下一条语句再按当前时刻核验截止时间。
async fn lock_errand(tx: &mut Tx, id: Uuid, version: &str) -> Result<(), Code> {
    sqlx::query("SELECT FROM errands.job WHERE id=$1 AND version::text=$2 FOR UPDATE")
        .bind(id)
        .bind(version)
        .fetch_optional(&mut **tx)
        .await
        .map_err(unavailable)?
        .ok_or(STALE)?;
    Ok(())
}

async fn decide(State(s): State<Service>, h: HeaderMap, Json(v): Json<Decision>) -> Reply {
    let (
        mut tx,
        Device {
            id: device, actor, ..
        },
    ) = authorize(&s.db, &credential(&h)?).await?;
    let action = v.action.as_str();
    let approve = match action {
        "approve" => true,
        "return" => false,
        _ => return Err(BAD),
    };
    let reason = v.reason.trim();
    if (!approve && reason.is_empty()) || reason.chars().count() > 150 || reason.contains('\0') {
        return Err(BAD);
    }
    let Key { kind, id, version } = v.key;
    let pending: bool = sqlx::query_scalar(
        "SELECT EXISTS(SELECT FROM management.mobile_review_queue
        WHERE kind=$1 AND id=$2 AND version=$3)",
    )
    .bind(&kind)
    .bind(id)
    .bind(&version)
    .fetch_one(&mut *tx)
    .await
    .map_err(unavailable)?;
    if !pending {
        return Err(STALE);
    }
    let ok = match kind.as_str() {
        "event" => {
            review::event(
                &mut tx,
                &id.to_string(),
                version.parse().map_err(|_| BAD)?,
                approve,
                reason,
            )
            .await
        }
        "friendship" => review::friendship(&mut tx, &id.to_string(), approve).await,
        "story" | "help" => {
            sqlx::query_scalar("SELECT experience.moderate($1::text::uuid,$2,$3,$4)")
                .bind(&version)
                .bind(action)
                .bind(&actor)
                .bind(reason)
                .fetch_one(&mut *tx)
                .await
        }
        "team" => {
            sqlx::query_scalar("SELECT teams.moderate($1::text::uuid,$2,$3)")
                .bind(&version)
                .bind(action)
                .bind(reason)
                .fetch_one(&mut *tx)
                .await
        }
        "errand" => {
            lock_errand(&mut tx, id, &version).await?;
            sqlx::query(
                "UPDATE errands.job j SET state=CASE WHEN $2 THEN 'open' ELSE 'rejected' END,
                    reason=CASE WHEN $2 THEN '' ELSE $3 END
                 WHERE j.id=$1 AND j.state='pending' AND j.deadline>extract(epoch FROM statement_timestamp())
                   AND EXISTS(SELECT FROM academic.verification_subject v
                              WHERE v.account=j.owner AND v.subject=j.subject)",
            )
            .bind(id)
            .bind(approve)
            .bind(reason)
            .execute(&mut *tx)
            .await
            .map(|result| result.rows_affected() == 1)
        }
        "profile" => {
            sqlx::query_scalar("SELECT campus.review_profile($1,$2,$3,$4)")
                .bind(id)
                .bind(version.parse::<i64>().map_err(|_| BAD)?)
                .bind(approve)
                .bind(reason)
                .fetch_one(&mut *tx)
                .await
        }
        _ => return Err(BAD),
    }
    .map_err(unavailable)?;
    if !ok {
        return Err(STALE);
    }
    sqlx::query("WITH a AS (INSERT INTO management.audit(actor,action,target,reason,success)
        VALUES($1,$2,$3,$4,true) RETURNING id)
        INSERT INTO management.review_result(device,kind,id,version,audit) SELECT $5,$6,$7,$8,id FROM a")
        .bind(actor).bind(format!("moderation/{action}")).bind(format!("{device} {kind} {id} v{version}"))
        .bind(reason).bind(device).bind(kind).bind(id).bind(version)
        .execute(&mut *tx).await.map_err(unavailable)?;
    tx.commit().await.map_err(unavailable)?;
    Ok(Json(json!({"action":action})))
}

async fn results(State(s): State<Service>, h: HeaderMap) -> Reply {
    let (mut tx, device) = authorize(&s.db, &credential(&h)?).await?;
    let items: Vec<Value> = sqlx::query_scalar(
        "SELECT jsonb_build_object('kind',r.kind,'id',r.id,
        'version',r.version,'action',split_part(a.action,'/',2),'reason',a.reason,
        'at',extract(epoch FROM a.at)::bigint)
        FROM management.review_result r JOIN management.audit a ON a.id=r.audit
        WHERE r.device=$1 AND ($2 OR r.kind<>'errand') ORDER BY r.audit DESC LIMIT 50",
    )
    .bind(device.id)
    .bind(supports_errands(&h))
    .fetch_all(&mut *tx)
    .await
    .map_err(unavailable)?;
    tx.commit().await.map_err(unavailable)?;
    Ok(Json(json!({"items":items})))
}
