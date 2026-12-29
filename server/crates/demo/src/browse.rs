//! Only identical, school-wide representations may enter the two shared tiers.
//! All other pages use private HTTP revalidation after normal authorization.
use crate::{
    auth::{Accounts, bearer},
    campus, school,
};
use axum::{
    body::{Bytes, to_bytes},
    extract::{Request, State},
    http::{Method, StatusCode, header},
    middleware::Next,
    response::{IntoResponse, Response},
};
use moka::sync::Cache;
use redis::{AsyncCommands, aio::ConnectionManager};
use sha2::{Digest, Sha256};
use std::{
    sync::LazyLock,
    time::{Duration, Instant},
};
use tokio::{
    sync::{Mutex, OnceCell, Semaphore},
    time::timeout,
};
use uuid::Uuid;

pub fn conditional(p: &str) -> bool {
    matches!(
        p,
        "market/items"
            | "market/inbox"
            | "shares"
            | "teams"
            | "experiences"
            | "experiences/me"
            | "notices"
            | "message-states"
            | "ai-daily/latest"
            | "ai-daily/subscription"
            | "ai-daily/favorites"
            | "friendship/status"
            | "friendship/profile"
            | "friendship/activities"
            | "friendship/answers"
            | "friendship/portrait"
            | "friendship/questions"
            | "friendship/history"
            | "friendship/relationships"
            | "friendship/conversations"
            | "friendship/blocks"
            | "friendship/reports"
    ) || p.starts_with("campus/")
        || p.starts_with("friendship/rounds/")
        || (p.starts_with("shares/") && p.matches('/').count() == 1)
        || [
            "market/photo/",
            "shares/photos/",
            "experiences/photos/",
            "avatars/",
        ]
        .iter()
        .any(|v| p.starts_with(v))
        || (p.starts_with("school/") && p.matches('/').count() == 1 && p != "school/login")
}

static EVENTS: LazyLock<prometheus::IntCounterVec> = LazyLock::new(|| {
    prometheus::register_int_counter_vec!(
        "youpu_browse_total",
        "Shared browse cache outcomes",
        &["result"]
    )
    .unwrap()
});
static TIMING: LazyLock<prometheus::HistogramVec> = LazyLock::new(|| {
    prometheus::register_histogram_vec!(
        "youpu_browse_seconds",
        "Browse latency by stage",
        &["stage"]
    )
    .unwrap()
});
fn event(v: &str) {
    EVENTS.with_label_values(&[v]).inc();
}

#[cfg(test)]
pub(crate) fn count(outcome: &str) -> u64 {
    EVENTS.with_label_values(&[outcome]).get()
}

#[derive(Clone)]
struct Page {
    body: Bytes,
    tag: String,
    until: i64,
}
impl Page {
    fn new(body: Bytes, until: i64) -> Self {
        let tag = format!(r#""{:x}""#, Sha256::digest(&body));
        Self { body, tag, until }
    }
    fn response(self) -> Response {
        (
            [
                (header::CONTENT_TYPE, "application/json".to_owned()),
                (header::ETAG, self.tag),
            ],
            self.body,
        )
            .into_response()
    }
}

fn unix_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as i64
}

const WEEK_MS: i64 = 7 * 86_400_000;

pub struct Browse {
    memory: Cache<String, Page>,
    remote: Option<redis::Client>,
    connection: OnceCell<ConnectionManager>,
    retry: Mutex<Option<Instant>>,
    locks: [Mutex<()>; 128],
    queries: Semaphore,
    enabled: bool,
}
impl Browse {
    #[cfg(test)]
    pub(crate) fn disconnect_for_test(&mut self) {
        self.remote = Some(redis::Client::open("redis://127.0.0.1:0/").unwrap());
    }

    pub fn new() -> Self {
        Self {
            memory: Cache::builder()
                .max_capacity(32 * 1024 * 1024)
                .weigher(|_: &String, v: &Page| (v.body.len() + 256) as u32)
                .time_to_idle(Duration::from_secs(7 * 86400))
                .build(),
            remote: std::env::var("YOUPU_REDIS_URL")
                .ok()
                .and_then(|s| redis::Client::open(s).ok()),
            connection: OnceCell::new(),
            retry: Mutex::new(None),
            locks: std::array::from_fn(|_| Mutex::new(())),
            queries: Semaphore::new(6),
            enabled: std::env::var("YOUPU_BROWSE_CACHE").as_deref() != Ok("0"),
        }
    }

    // Callers authorize first and supply an immutable version. Never cache access
    // decisions or user-specific fields. The loader supplies the hard business cutoff.
    pub(crate) async fn page(
        &self,
        key: String,
        load: impl Future<Output = Result<(Bytes, i64), StatusCode>>,
    ) -> Result<Bytes, StatusCode> {
        if !self.enabled {
            return load.await.map(|(body, _)| body);
        }
        let digest = Sha256::digest(key);
        let key = format!("youpu:v2:cards:{digest:x}");
        let now = unix_ms;
        let fresh = |page: &Page| page.until > now();
        if let Some(page) = self.memory.get(&key).filter(fresh) {
            event("memory");
            return Ok(page.body);
        }
        let lock = &self.locks[usize::from(digest[0]) % self.locks.len()];
        let _guard = timeout(Duration::from_millis(500), lock.lock())
            .await
            .map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?;
        if let Some(page) = self.memory.get(&key).filter(fresh) {
            event("merged");
            return Ok(page.body);
        }
        if let Some(page) = self.redis(&key, None).await.filter(fresh) {
            event("redis");
            self.memory.insert(key, page.clone());
            return Ok(page.body);
        }
        let permit = timeout(Duration::from_millis(500), self.queries.acquire())
            .await
            .map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?
            .map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?;
        event("query");
        let (body, until) = load.await?;
        drop(permit);
        if body.len() <= 2 * 1024 * 1024
            && !body.is_empty()
            && body.as_ref() != b"null"
            && until > now()
        {
            let page = Page::new(body.clone(), until);
            self.memory.insert(key.clone(), page.clone());
            self.redis(&key, Some((&page, now()))).await;
        }
        Ok(body)
    }

    // Never wait on Redis with a database connection held.
    async fn redis(&self, key: &str, store: Option<(&Page, i64)>) -> Option<Page> {
        let client = self.remote.as_ref()?;
        if self.retry.lock().await.is_some_and(|t| Instant::now() < t) {
            return None;
        }
        let _timer = TIMING.with_label_values(&["redis"]).start_timer();
        // Establish the first socket separately from the normal command budget.
        let budget = if self.connection.initialized() {
            35
        } else {
            200
        };
        let result = timeout(Duration::from_millis(budget), async {
            let mut conn = self
                .connection
                .get_or_try_init(|| client.get_connection_manager())
                .await?
                .clone();
            if let Some((page, now)) = store {
                let mut raw = page.until.to_be_bytes().to_vec();
                raw.extend_from_slice(&page.body);
                conn.pset_ex::<_, _, ()>(key, raw, (page.until - now).clamp(1, WEEK_MS) as u64)
                    .await?;
                Ok::<_, redis::RedisError>(None)
            } else {
                let raw: Option<Vec<u8>> = conn.get(key).await?;
                let page = raw.filter(|v| v.len() > 8).and_then(|v| {
                    let until = i64::from_be_bytes(v[..8].try_into().ok()?);
                    let body = Bytes::from(v).slice(8..);
                    serde_json::from_slice::<serde_json::Value>(&body).ok()?;
                    Some(Page::new(body, until))
                });
                if let Some(page) = &page {
                    let remaining = page.until - unix_ms();
                    if remaining > 0 {
                        conn.pexpire::<_, ()>(key, remaining.min(WEEK_MS)).await?;
                    }
                }
                Ok(page)
            }
        })
        .await;
        if let Ok(Ok(page)) = result {
            page
        } else {
            event(if result.is_err() {
                "redis_timeout"
            } else {
                "redis_error"
            });
            *self.retry.lock().await = Some(Instant::now() + Duration::from_secs(5));
            None
        }
    }
}

// Content can leave the seven-month window at midnight without a write.
async fn deadline(db: &sqlx::PgPool, home: bool, stamp: Uuid, now: i64) -> Result<i64, StatusCode> {
    let bound: Option<i64> = sqlx::query_scalar(
        "WITH limits AS (
           SELECT ((now() AT TIME ZONE 'Asia/Shanghai')::date+1)::timestamp AT TIME ZONE 'Asia/Shanghai' AS t
           UNION ALL SELECT lease_until FROM campus.feed_source WHERE $2
           UNION ALL SELECT checked_at+interval '2 days' FROM campus.feed_source WHERE $2
           UNION ALL SELECT active_until AT TIME ZONE 'Asia/Shanghai' FROM campus.feed_article
             WHERE active_until>now() AT TIME ZONE 'Asia/Shanghai'
         ) SELECT floor(extract(epoch FROM min(t))*1000)::bigint FROM limits
           WHERE t>now() AND EXISTS(SELECT FROM campus.browse_version WHERE stamp=$1)")
        .bind(stamp).bind(home).fetch_one(db).await.map_err(|_|StatusCode::SERVICE_UNAVAILABLE)?;
    Ok(bound.unwrap_or(now))
}

pub async fn shared(
    State(s): State<Accounts>,
    req: Request,
    next: Next,
) -> Result<Response, StatusCode> {
    let p = req.uri().path().strip_prefix("/api/v1/").unwrap_or("");
    let rooms = p == "school/rooms";
    let home = p == "campus/sources"
        || (p == "campus/articles"
            && !url::form_urlencoded::parse(req.uri().query().unwrap_or("").as_bytes())
                .any(|(k, _)| k == "cursor"));
    let cache = &s.browse;
    if !cache.enabled
        || req.method() != Method::GET
        || !(rooms
            || matches!(
                p,
                "campus/articles"
                    | "campus/sources"
                    | "campus/article-versions"
                    | "campus/job-options"
            )
            || p.strip_prefix("campus/articles/")
                .is_some_and(|id| Uuid::parse_str(id).is_ok()))
        || url::form_urlencoded::parse(req.uri().query().unwrap_or("").as_bytes())
            .any(|(k, _)| k == "q")
    {
        return Ok(next.run(req).await);
    }
    let _timer = TIMING.with_label_values(&["total"]).start_timer();
    let begin = Instant::now();
    let headers = req.headers();
    let check = async {
        if rooms {
            let mut db =
                s.db.acquire()
                    .await
                    .map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?;
            let key = bearer(headers)?;
            school::schedule_identity(&mut db, &key, None).await?;
            sqlx::query_as::<_,(Uuid,i64)>("SELECT stamp,floor(extract(epoch FROM now())*1000)::bigint FROM campus.browse_version WHERE kind='rooms'")
                .fetch_one(&mut *db).await.map_err(|_|StatusCode::SERVICE_UNAVAILABLE)
        } else {
            campus::authorize(&s, headers, home).await
        }
    };
    let (stamp, now) = timeout(Duration::from_millis(500), check)
        .await
        .map_err(|_| StatusCode::SERVICE_UNAVAILABLE)??;
    TIMING
        .with_label_values(&["auth"])
        .observe(begin.elapsed().as_secs_f64());
    let digest = Sha256::digest(req.uri().path_and_query().unwrap().as_str());
    let key = format!("youpu:v2:hitwh:{stamp}:{digest:x}");
    let current = || now + begin.elapsed().as_millis() as i64;
    let fresh = |v: &Page| v.until > current();
    if let Some(page) = cache.memory.get(&key).filter(fresh) {
        event("memory");
        return Ok(page.response());
    }
    let lock = &cache.locks[usize::from(digest[0]) % cache.locks.len()];
    let _guard = timeout(Duration::from_millis(500), lock.lock())
        .await
        .map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?;
    if let Some(page) = cache.memory.get(&key).filter(fresh) {
        event("merged");
        return Ok(page.response());
    }
    let persist = p != "campus/sources";
    if persist && let Some(page) = cache.redis(&key, None).await.filter(fresh) {
        event("redis");
        cache.memory.insert(key, page.clone());
        return Ok(page.response());
    }
    let _permit = timeout(Duration::from_millis(500), cache.queries.acquire())
        .await
        .map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?
        .map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?;
    event("query");
    let until = if rooms {
        now + 86400000
    } else {
        deadline(&s.db, home, stamp, now).await?
    };
    let response = next.run(req).await;
    drop(_permit);
    if response.status() != StatusCode::OK || until <= current() {
        return Ok(response);
    }
    let bytes = to_bytes(response.into_body(), usize::MAX)
        .await
        .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?;
    let page = Page::new(bytes, until);
    if page.body.len() <= 2 * 1024 * 1024 && page.body.as_ref() != b"null" {
        cache.memory.insert(key.clone(), page.clone());
        if persist {
            cache.redis(&key, Some((&page, current()))).await;
        }
    }
    Ok(page.response())
}
