use super::{db_error, session};
use crate::{auth::Reply, market::Market};
use axum::{
    Json, Router,
    extract::{Query, State},
    http::{HeaderMap, StatusCode},
    response::{
        IntoResponse,
        sse::{Event, KeepAlive, Sse},
    },
    routing::get,
};
use futures_util::stream;
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::{PgPool, postgres::PgListener};
use std::{
    collections::HashMap,
    convert::Infallible,
    sync::{LazyLock, Mutex},
    time::Duration,
};
use tokio::sync::watch;
use uuid::Uuid;

pub(super) fn routes() -> Router<Market> {
    Router::new()
        .route("/sync", get(sync))
        .route("/events", get(events))
}

// 全进程共享一个 PostgreSQL LISTEN，订阅不单独占用连接池。
// 仅唤醒收件人的在线设备。批量揭晓时不向每个连接广播所有学生的事件。
static CLIENTS: LazyLock<Mutex<HashMap<i64, watch::Sender<()>>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));

struct Subscription(i64, watch::Receiver<()>);

impl Subscription {
    fn open(owner: i64) -> Result<Self, StatusCode> {
        let mut clients = CLIENTS
            .lock()
            .map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?;
        let sender = clients.entry(owner).or_insert_with(|| watch::channel(()).0);
        Ok(Self(owner, sender.subscribe()))
    }
}
impl Drop for Subscription {
    fn drop(&mut self) {
        if let Ok(mut clients) = CLIENTS.lock()
            && clients
                .get(&self.0)
                .is_some_and(|s| s.receiver_count() == 1)
        {
            clients.remove(&self.0);
        }
    }
}

pub(crate) fn start(service: &Market) {
    let db = service.db.clone();
    tokio::spawn(async move {
        while !db.is_closed() {
            if let Ok(mut listener) = PgListener::connect_with(&db).await
                && listener.listen("friendship_changed").await.is_ok()
            {
                while let Ok(event) = listener.recv().await {
                    if let Ok(id) = event.payload().parse::<i64>()
                        && let Ok(clients) = CLIENTS.lock()
                        && let Some(sender) = clients.get(&id)
                    {
                        let _ = sender.send(());
                    }
                }
            }
            tokio::time::sleep(Duration::from_secs(3)).await;
        }
    });
}

#[derive(Deserialize)]
struct Cursor {
    #[serde(default)]
    after: i64,
}

type Update = (i64, String, Option<Uuid>);

async fn page(db: &PgPool, owner: i64, after: i64) -> Result<Vec<Update>, StatusCode> {
    sqlx::query_as(
        "SELECT id,kind,ref FROM friendship.event WHERE account=$1 AND id>$2 ORDER BY id LIMIT 101",
    )
    .bind(owner)
    .bind(after)
    .fetch_all(db)
    .await
    .map_err(db_error)
}

fn payload((id, kind, item): Update) -> Value {
    json!({"id":id,"type":kind,"ref":item})
}

async fn sync(State(s): State<Market>, h: HeaderMap, Query(q): Query<Cursor>) -> Reply {
    let owner = session(&s.db, &h).await?;
    let mut rows = page(&s.db, owner, q.after).await?;
    let more = rows.len() > 100;
    rows.truncate(100);
    let cursor = rows.last().map_or(q.after, |row| row.0);
    let events = rows.into_iter().map(payload).collect::<Vec<_>>();
    Ok(Json(json!({"events":events,"cursor":cursor,"more":more})))
}

async fn events(
    State(s): State<Market>,
    h: HeaderMap,
    Query(q): Query<Cursor>,
) -> Result<impl IntoResponse, StatusCode> {
    let owner = session(&s.db, &h).await?;
    let after = h
        .get("last-event-id")
        .and_then(|id| id.to_str().ok()?.parse::<i64>().ok())
        .unwrap_or(q.after);
    let db = s.db;
    let updates = stream::unfold(
        (Subscription::open(owner)?, after, Vec::new(), false),
        move |(mut rx, mut cursor, mut rows, mut idle)| {
            let db = db.clone();
            let h = h.clone();
            async move {
                while rows.is_empty() {
                    if idle {
                        // 通知延迟、接收端积压或数据库重连时定时补查，同时复核登录有效期。
                        let _ = tokio::time::timeout(Duration::from_secs(20), rx.1.changed()).await;
                    }
                    if session(&db, &h).await.ok() != Some(owner) {
                        return None;
                    }
                    rows = page(&db, owner, cursor).await.ok()?;
                    idle = rows.len() < 101;
                    rows.reverse();
                }
                let row = rows.pop()?;
                cursor = row.0;
                let event = Event::default()
                    .id(cursor.to_string())
                    .data(payload(row).to_string());
                Some((Ok::<_, Infallible>(event), (rx, cursor, rows, idle)))
            }
        },
    );
    Ok(Sse::new(updates).keep_alive(KeepAlive::default()))
}
