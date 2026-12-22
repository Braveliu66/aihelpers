use axum::{
    Router,
    body::Bytes,
    extract::{Query, State},
    http::{HeaderMap, StatusCode, header},
    response::{IntoResponse, Response},
    routing::get,
};
use campus::{Channel, Section};
use chrono::{DateTime, Utc};
use serde::{Deserialize, Serialize};
use std::{
    hash::{DefaultHasher, Hash, Hasher},
    sync::{Arc, Mutex, RwLock},
    time::{Duration, Instant},
};

#[derive(Default)]
struct Slot {
    section: Section,
    until: Option<DateTime<Utc>>,
}

#[derive(Serialize)]
struct Feed {
    notices: Section,
    lectures: Section,
}

struct Cache {
    slots: [Slot; 2],
    bytes: Bytes,
    etag: String,
}

impl Cache {
    fn rebuild(&mut self) {
        let head = |slot: &Slot| Section {
            status: slot.section.status,
            last_success: slot.section.last_success,
            items: slot.section.items.iter().take(20).cloned().collect(),
            total: slot.section.total,
        };
        self.bytes = serde_json::to_vec(&Feed {
            notices: head(&self.slots[0]),
            lectures: head(&self.slots[1]),
        })
        .unwrap()
        .into();
        let mut h = DefaultHasher::new();
        self.bytes.hash(&mut h);
        self.etag = format!("\"{:x}\"", h.finish());
    }
    fn valid(&self) -> bool {
        let now = Utc::now();
        self.slots
            .iter()
            .all(|slot| slot.until.is_none_or(|d| d > now))
    }
}

pub struct Snapshot {
    cache: RwLock<Cache>,
    window: Mutex<(Instant, u32)>,
}

impl Default for Snapshot {
    fn default() -> Self {
        let mut cache = Cache {
            slots: Default::default(),
            bytes: Bytes::new(),
            etag: String::new(),
        };
        cache.rebuild();
        Self {
            cache: RwLock::new(cache),
            window: Mutex::new((Instant::now(), 0)),
        }
    }
}

impl Snapshot {
    pub fn status(&self, c: Channel) -> (campus::Status, Option<DateTime<Utc>>, usize) {
        let cache = self.current();
        let part = &cache.slots[c as usize].section;
        (part.status, part.last_success, part.total)
    }
    pub fn publish(&self, c: Channel, section: Section, until: Option<DateTime<Utc>>) {
        let mut cache = self.cache.write().unwrap();
        cache.slots[c as usize] = Slot { section, until };
        cache.rebuild();
    }
    fn admit(&self) -> bool {
        let mut w = self.window.lock().unwrap();
        if w.0.elapsed() >= Duration::from_secs(1) {
            *w = (Instant::now(), 0)
        }
        w.1 += 1;
        w.1 <= 5000
    }
    fn current(&self) -> std::sync::RwLockReadGuard<'_, Cache> {
        let guard = self.cache.read().unwrap();
        if guard.valid() {
            return guard;
        }
        drop(guard);
        let mut cache = self.cache.write().unwrap();
        for s in &mut cache.slots {
            if s.until.is_some_and(|until| until <= Utc::now()) {
                *s = Slot::default()
            }
        }
        cache.rebuild();
        drop(cache);
        self.cache.read().unwrap()
    }
}

async fn feed(State(state): State<Arc<Snapshot>>, headers: HeaderMap) -> Response {
    if !state.admit() {
        return StatusCode::TOO_MANY_REQUESTS.into_response();
    }
    let cache = state.current();
    let mut response = if headers
        .get(header::IF_NONE_MATCH)
        .is_some_and(|tag| tag.as_bytes() == cache.etag.as_bytes())
    {
        StatusCode::NOT_MODIFIED.into_response()
    } else {
        (
            [(header::CONTENT_TYPE, "application/json")],
            cache.bytes.clone(),
        )
            .into_response()
    };
    response
        .headers_mut()
        .insert(header::ETAG, cache.etag.parse().unwrap());
    response.headers_mut().insert(
        header::CACHE_CONTROL,
        "private, no-cache, must-revalidate".parse().unwrap(),
    );
    response
}

#[derive(Deserialize)]
struct Page {
    page: Option<i32>,
    size: Option<i32>,
}

fn list(state: Arc<Snapshot>, q: Page, c: Channel) -> Response {
    if !state.admit() {
        return StatusCode::TOO_MANY_REQUESTS.into_response();
    }
    let (page, size) = (q.page.unwrap_or(1), q.size.unwrap_or(20));
    if page < 1 || !(1..=100).contains(&size) {
        return StatusCode::BAD_REQUEST.into_response();
    }
    let cache = state.current();
    let data = &cache.slots[c as usize].section;
    let start = (page as usize - 1).saturating_mul(size as usize);
    let items = data
        .items
        .iter()
        .skip(start)
        .take(size as usize)
        .cloned()
        .collect();
    (
        [(header::CACHE_CONTROL, "no-store")],
        axum::Json(Section {
            status: data.status,
            last_success: data.last_success,
            items,
            total: data.total,
        }),
    )
        .into_response()
}

pub fn router(state: Arc<Snapshot>) -> Router {
    Router::new()
        .route(
            "/health",
            get(|| async { axum::Json(serde_json::json!({"status":"ok"})) }),
        )
        .route("/api/v1/feed", get(feed))
        .route(
            "/api/v1/notices",
            get(|State(s), Query(q)| async move { list(s, q, Channel::Notices) }),
        )
        .route(
            "/api/v1/lectures",
            get(|State(s), Query(q)| async move { list(s, q, Channel::Lectures) }),
        )
        .with_state(state)
}
