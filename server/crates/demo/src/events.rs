use crate::appearance::organization;
use crate::auth::{Accounts, Reply, bearer};
use axum::{Extension, body::Bytes};
use axum::{
    Json, Router,
    extract::{DefaultBodyLimit, FromRequestParts, Path, Query, State, rejection::JsonRejection},
    http::{HeaderMap, StatusCode as Code, header, request::Parts},
    routing::get,
};
use chrono::{Datelike, NaiveDate, NaiveDateTime};
use moka::sync::Cache;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use sqlx::{PgConnection, PgPool};
use std::{collections::HashSet, sync::Arc, time::Duration};
use tokio::sync::Semaphore;
use uuid::Uuid;

#[path = "organizations.rs"]
mod organizations;
#[cfg(test)]
#[path = "events_tests.rs"]
mod tests;

type ResultCode<T> = Result<T, Code>;
const BAD: Code = Code::BAD_REQUEST;
const DENIED: Code = Code::FORBIDDEN;
const GONE: Code = Code::NOT_FOUND;
const STALE: Code = Code::CONFLICT;
const DOWN: Code = Code::INTERNAL_SERVER_ERROR;

fn fail(_err: sqlx::Error) -> Code {
    #[cfg(test)]
    eprintln!("{_err}");
    DOWN
}

#[derive(Clone, PartialEq, Eq, Hash)]
struct PageKey {
    session: Vec<u8>,
    from: Option<String>,
    to: Option<String>,
    offset: u32,
}

struct Pages {
    entries: Cache<PageKey, (String, Bytes)>,
    reads: Semaphore,
}

pub fn routes() -> Router<Accounts> {
    let pages = Pages {
        entries: Cache::builder()
            .max_capacity(
                if std::env::var("YOUPU_BROWSE_CACHE").as_deref() == Ok("0") {
                    0
                } else {
                    32 * 1024 * 1024
                },
            )
            .weigher(|_: &PageKey, v: &(String, Bytes)| v.1.len() as u32 + 256)
            .time_to_live(Duration::from_secs(90))
            .build(),
        // Leave pool capacity for logins and writes during bursts of list reads.
        reads: Semaphore::new(8),
    };
    Router::new()
        .route("/api/v1/campus/events", get(feed).post(write))
        .layer(Extension(Arc::new(pages)))
        .route("/api/v1/campus/events/photos/{id}", get(photo))
        .route("/api/v1/campus/events/marks", get(marks))
        .route(
            "/api/v1/campus/events/organizations",
            get(organizations::list).post(organizations::apply),
        )
        .layer(DefaultBodyLimit::max(3 * 1024 * 1024))
}

// Keep authorization identical for every use of an event, including image IDs and sync.
macro_rules! catalog {
    ($query:expr) => {
        concat!(include_str!("events_visible.sql"), "\n", $query)
    };
}

fn authorized<T>(row: Option<(bool, Option<T>)>) -> ResultCode<T> {
    match row {
        None => Err(Code::UNAUTHORIZED),
        Some((false, _)) => Err(DENIED),
        Some((true, item)) => item.ok_or(GONE),
    }
}

#[derive(Default, Deserialize)]
#[serde(default, deny_unknown_fields)]
struct Filter {
    from: Option<String>,
    to: Option<String>,
    id: Option<Uuid>,
    mine: bool,
    offset: u32,
    version: String,
}

fn day(s: &str) -> ResultCode<NaiveDate> {
    let day = NaiveDate::parse_from_str(s, "%Y-%m-%d").map_err(|_| BAD)?;
    if day.year() < 1 || day.to_string() != s {
        return Err(BAD);
    }
    Ok(day)
}

// Only non-publishers can share a date window. Their scope is part of the
// SQL version. Personal profile fields are merged after reading the cards.
async fn calendar(
    db: &PgPool, page: &PageKey, id: Option<Uuid>, mine: bool, version: &str,
    cached: Option<&str>, probe: bool,
) -> ResultCode<(String, String, bool)> {
    let (ok,body,tag,shared):(bool,Option<String>,Option<String>,bool) =
        sqlx::query_as(catalog!(include_str!("events_feed.sql")))
            .bind(&page.session).bind(&page.from).bind(&page.to).bind(id).bind(mine)
            .bind(i64::from(page.offset)).bind(version).bind(cached).bind(probe)
            .fetch_optional(db).await.map_err(fail)?.ok_or(Code::UNAUTHORIZED)?;
    Ok((authorized(Some((ok,body)))?,tag.ok_or(DOWN)?,shared))
}

async fn feed(
    State(state): State<Accounts>,
    Extension(pages): Extension<Arc<Pages>>,
    h: HeaderMap,
    Query(q): Query<Filter>,
) -> ResultCode<([(header::HeaderName, &'static str); 1], Bytes)> {
    let key = bearer(&h)?;
    if q.version.len() > 128 || q.version.contains('\0') || (q.id.is_some() && q.offset != 0) {
        return Err(BAD);
    }
    match (&q.from, &q.to) {
        (None, None) => (),
        (Some(start), Some(end)) if (0..62).contains(&(day(end)? - day(start)?).num_days()) => (),
        _ => return Err(BAD),
    }
    let _permit = tokio::time::timeout(Duration::from_secs(5), pages.reads.acquire())
        .await
        .map_err(|_| Code::SERVICE_UNAVAILABLE)?
        .map_err(|_| DOWN)?;
    // A hit still requires the database to reauthorize the session and match the
    // scope, date, version, and expiry. Drafts, marks and pictures never enter it.
    let page = PageKey {
        session: key,
        from: q.from,
        to: q.to,
        offset: q.offset,
    };
    let cached = if q.mine || q.id.is_some() {
        None
    } else {
        pages.entries.get(&page)
    };
    let (body,tag,shared) = calendar(&state.db,&page,q.id,q.mine,&q.version,
        cached.as_ref().map(|v|v.0.as_str()),true).await?;
    let bytes = if body.is_empty() {
        cached.as_ref().ok_or(DOWN)?.1.clone()
    } else if shared && tag != q.version {
        let cards = state.browse.page(format!("events:{tag}"), async {
            let (full,current,allowed) = calendar(&state.db,&page,None,false,"",None,false).await?;
            if !allowed || current != tag { return Err(STALE); }
            let mut value:Value=serde_json::from_str(&full).map_err(|_| DOWN)?;
            let fields = value.as_object_mut().ok_or(DOWN)?;
            fields.remove("me");
            fields.remove("version");
            Ok((Bytes::from(value.to_string()),i64::MAX))
        }).await?;
        // The cached object contains items and more only. Avoid reparsing every
        // card on a read by joining the two serialized JSON objects.
        let cards = std::str::from_utf8(&cards).map_err(|_| DOWN)?;
        let fields = cards.strip_prefix('{').ok_or(DOWN)?;
        Bytes::from(format!(r#"{{"me":{body},"version":"{tag}",{fields}"#))
    } else {
        Bytes::from(body)
    };
    if !q.mine && q.id.is_none() && tag != q.version && cached.as_ref().is_none_or(|v| v.0!=tag) {
        pages.entries.insert(page, (tag, bytes.clone()));
    }
    Ok(([(header::CONTENT_TYPE, "application/json")], bytes))
}

async fn photo(
    State(state): State<Accounts>,
    h: HeaderMap,
    Path(id): Path<Uuid>,
) -> ResultCode<([(header::HeaderName, &'static str); 1], Vec<u8>)> {
    let row = sqlx::query_as(catalog!(
        "SELECT v.account IS NOT NULL, (
        SELECT f.bytes FROM campus.event_photo f WHERE f.id=$2
        AND EXISTS(SELECT FROM catalog c WHERE c.id=f.event
            AND c.source<>'school' AND (c.mine OR c.shown)
            AND f.id::text IN (c.data->>'avatar',c.data->>'poster',c.data->>'qr')))
        FROM viewer v"
    ))
    .bind(bearer(&h)?)
    .bind(id)
    .fetch_optional(&state.db)
    .await
    .map_err(fail)?;
    Ok(([(header::CONTENT_TYPE, "image/jpeg")], authorized(row)?))
}

async fn marks(State(state): State<Accounts>, h: HeaderMap) -> Reply {
    let row=sqlx::query_as(catalog!("SELECT v.account IS NOT NULL,jsonb_build_object('items',ARRAY(
        SELECT jsonb_build_object('id',m.event,'session',m.session,'followed',m.followed,'registered',m.registered)
        FROM campus.event_mark m JOIN catalog c ON c.id=m.event AND c.shown
        WHERE m.account=v.account AND EXISTS(SELECT FROM jsonb_array_elements(c.data->'sessions') s
            WHERE s->>'id'=m.session)
        ORDER BY m.event,m.session)) FROM viewer v"))
        .bind(bearer(&h)?).fetch_optional(&state.db).await.map_err(fail)?;
    Ok(Json(authorized(row)?))
}

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "lowercase", deny_unknown_fields)]
enum Operation {
    Submit(Box<Draft>),
    Cancel {
        id: Uuid,
        version: i32,
    },
    Report {
        id: Uuid,
        version: i32,
        note: String,
    },
    Mark {
        id: Uuid,
        session: String,
        followed: bool,
        registered: bool,
    },
}

#[derive(Serialize, Deserialize, Clone)]
#[serde(deny_unknown_fields)]
struct Scope {
    colleges: Vec<String>,
    grades: Vec<String>,
}
impl Scope {
    fn valid(&self) -> bool {
        self.colleges
            .iter()
            .chain(&self.grades)
            .all(|s| !s.trim().is_empty())
    }
}

#[derive(Default, Serialize, Deserialize)]
#[serde(deny_unknown_fields, default)]
struct Session {
    id: String,
    start: String,
    end: String,
    place: String,
    limit: i32,
    full: bool,
    opens: String,
    deadline: String,
    signup: String,
    instructions: String,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Benefit {
    #[serde(rename = "type")]
    kind: String,
    #[serde(default)]
    amount: String,
    #[serde(default)]
    unit: String,
    #[serde(default)]
    label: String,
    #[serde(default)]
    condition: String,
    scope: Option<Scope>,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct Draft {
    #[serde(skip_serializing)]
    id: Option<Uuid>,
    #[serde(skip_serializing)]
    version: Option<i32>,
    #[serde(default, skip_serializing)]
    org_id: String,
    #[serde(default)]
    nickname: String,
    title: String,
    #[serde(default)]
    summary: String,
    kind: String,
    #[serde(default)]
    host: String,
    #[serde(default)]
    link: String,
    visible: Scope,
    eligible: Scope,
    sessions: Vec<Session>,
    #[serde(default)]
    benefits: Vec<Benefit>,
    #[serde(skip_serializing)]
    poster: Option<String>,
    #[serde(skip_serializing)]
    qr: Option<String>,
}

fn text(s: &str, max: usize) -> bool {
    !s.trim().is_empty() && !s.contains('\0') && s.chars().count() <= max
}

fn link(s: &str) -> bool {
    s.is_empty()
        || (s.chars().count() <= 2048
            && !s.contains(['\\', '\0'])
            && !s.contains(char::is_whitespace)
            && s.split_once("://").is_some_and(|(scheme, host)| {
                matches!(scheme.to_ascii_lowercase().as_str(), "http" | "https")
                    && !host.starts_with('/')
            })
            && url::Url::parse(s)
                .is_ok_and(|u| u.has_host() && u.username().is_empty() && u.password().is_none()))
}

fn minute(s: &str) -> bool {
    NaiveDateTime::parse_from_str(s, "%Y-%m-%dT%H:%M")
        .is_ok_and(|t| t.year() > 0 && t.format("%Y-%m-%dT%H:%M").to_string() == s)
}

impl Draft {
    fn validate(&mut self) -> ResultCode<()> {
        if self.id.is_some() != self.version.is_some()
            || self.version.is_some_and(|v| v < 1)
            || !text(&self.title, 100)
            || self.summary.chars().count() > 3000
            || self.host.chars().count() > 100
            || self.nickname.chars().count() > 30
            || !matches!(
                self.kind.as_str(),
                "学术讲座"
                    | "文化艺术"
                    | "创新创业"
                    | "竞赛"
                    | "志愿服务"
                    | "体育运动"
                    | "社团活动"
                    | "实践交流"
                    | "其他"
            )
            || !link(&self.link)
            || !self.visible.valid()
            || !self.eligible.valid()
            || !(1..=20).contains(&self.sessions.len())
            || self.benefits.len() > 10
        {
            return Err(BAD);
        }
        let mut ids = HashSet::new();
        for s in &self.sessions {
            let end = if s.end.is_empty() { &s.start } else { &s.end };
            if !text(&s.id, 64)
                || !ids.insert(&s.id)
                || !minute(&s.start)
                || (!s.end.is_empty() && (!minute(&s.end) || s.end <= s.start))
                || [&s.opens, &s.deadline]
                    .into_iter()
                    .any(|t| !t.is_empty() && (!minute(t) || t > end))
                || (!s.deadline.is_empty() && s.opens > s.deadline)
                || !link(&s.signup)
                || s.limit < 0
            {
                return Err(BAD);
            }
        }
        for benefit in &mut self.benefits {
            if !matches!(
                benefit.kind.as_str(),
                "culture" | "innovation" | "volunteer" | "other"
            ) || !benefit
                .scope
                .get_or_insert_with(|| self.eligible.clone())
                .valid()
            {
                return Err(BAD);
            }
        }
        let content = serde_json::to_string(self).map_err(|_| BAD)?;
        if content.len() > 64 * 1024 || content.contains("\\u0000") {
            return Err(BAD);
        }
        Ok(())
    }
}

// Authenticate before accepting the upload. No database connection is held while
// waiting for the body or decoding an image.
struct Writer {
    db: PgPool,
    key: Vec<u8>,
    account: i64,
}

impl FromRequestParts<Accounts> for Writer {
    type Rejection = Code;
    async fn from_request_parts(parts: &mut Parts, state: &Accounts) -> ResultCode<Self> {
        let key = bearer(&parts.headers)?;
        let row = sqlx::query_as(catalog!("SELECT account IS NOT NULL,account FROM viewer"))
            .bind(&key)
            .fetch_optional(&state.db)
            .await
            .map_err(fail)?;
        Ok(Self {
            db: state.db.clone(),
            key,
            account: authorized(row)?,
        })
    }
}

type Photos = Vec<(&'static str, Vec<u8>)>;
async fn clean(draft: &mut Draft) -> ResultCode<Photos> {
    static DECODERS: Semaphore = Semaphore::const_new(2);
    let fields = [
        ("poster", draft.poster.take(), 1024 * 1024),
        ("qr", draft.qr.take(), 1024 * 1024),
    ];
    if fields.iter().all(|(_, f, _)| f.is_none()) {
        return Ok(vec![]);
    }
    let permit = DECODERS
        .try_acquire()
        .map_err(|_| Code::TOO_MANY_REQUESTS)?;
    tokio::task::spawn_blocking(move || {
        let _permit = permit;
        let mut images = vec![];
        for (name, field, limit) in fields {
            if let Some(raw) = field {
                let data = if raw.is_empty() {
                    vec![]
                } else {
                    crate::shares::clean_photo_limited(&raw, limit)?
                };
                images.push((name, data));
            }
        }
        Ok(images)
    })
    .await
    .map_err(|_| DOWN)?
}

// Lock the parent first, then read the latest revision using a fresh statement
// snapshot. Two simultaneous edits to the same revision cannot both succeed.
async fn current(
    db: &mut PgConnection,
    id: Uuid,
    account: i64,
    version: i32,
) -> ResultCode<(Option<Uuid>, Option<String>, Value)> {
    let (author, org): (i64, Option<Uuid>) =
        sqlx::query_as("SELECT author,org FROM campus.event WHERE id=$1 FOR UPDATE")
            .bind(id)
            .fetch_optional(&mut *db)
            .await
            .map_err(fail)?
            .ok_or(GONE)?;
    let name = match org {
        Some(org) => Some(organization(db, org, account).await?),
        None if author == account => None,
        None => return Err(DENIED),
    };
    let data = sqlx::query_scalar(
        "SELECT data FROM campus.event_revision r WHERE event=$1 AND version=$2
        AND state NOT IN ('cancelled','old') AND NOT EXISTS(
            SELECT FROM campus.event_revision WHERE event=r.event AND version>r.version)",
    )
    .bind(id)
    .bind(version)
    .fetch_optional(db)
    .await
    .map_err(fail)?
    .ok_or(STALE)?;
    Ok((org, name, data))
}

async fn submit(
    db: &mut PgConnection,
    account: i64,
    mut draft: Draft,
    images: Photos,
) -> ResultCode<Value> {
    let org = if draft.org_id.is_empty() {
        None
    } else {
        Some(Uuid::parse_str(&draft.org_id).map_err(|_| BAD)?)
    };
    let (id, name, old) = if let (Some(id), Some(version)) = (draft.id, draft.version) {
        let (original, name, old) = current(db, id, account, version).await?;
        if original != org {
            return Err(DENIED);
        }
        sqlx::query(
            "UPDATE campus.event_revision SET state='old'
            WHERE event=$1 AND (state IN ('pending','rejected') OR ($2 AND state='published'))",
        )
        .bind(id)
        .bind(org.is_some())
        .execute(&mut *db)
        .await
        .map_err(fail)?;
        (id, name, old)
    } else {
        let name = if let Some(id) = org {
            Some(organization(db, id, account).await?)
        } else {
            None
        };
        let id =
            sqlx::query_scalar("INSERT INTO campus.event(author,org) VALUES($1,$2) RETURNING id")
                .bind(account)
                .bind(org)
                .fetch_one(&mut *db)
                .await
                .map_err(fail)?;
        (id, name, Value::Null)
    };
    let state = if let Some(name) = name {
        draft.nickname = name;
        "published"
    } else {
        draft.nickname = if let Some(original) = old["nickname"].as_str() {
            original.to_owned()
        } else {
            sqlx::query_scalar("SELECT nickname FROM campus.appearance WHERE account=$1")
                .bind(account)
                .fetch_one(&mut *db)
                .await
                .map_err(fail)?
        };
        "pending"
    };
    let version = draft.version.unwrap_or_default() + 1;
    let mut data = serde_json::to_value(draft).map_err(|_| BAD)?;
    for name in ["avatar", "poster", "qr"] {
        data[name] = json!(old[name].as_str().unwrap_or_default());
    }
    for (name, bytes) in images {
        data[name] = if bytes.is_empty() {
            json!("")
        } else {
            let key: Uuid = sqlx::query_scalar(
                "INSERT INTO campus.event_photo(event,bytes) VALUES($1,$2) RETURNING id",
            )
            .bind(id)
            .bind(bytes)
            .fetch_one(&mut *db)
            .await
            .map_err(fail)?;
            json!(key)
        };
    }
    sqlx::query("INSERT INTO campus.event_revision(event,version,state,data) VALUES($1,$2,$3,$4)")
        .bind(id)
        .bind(version)
        .bind(state)
        .bind(data)
        .execute(db)
        .await
        .map_err(fail)?;
    Ok(json!({"id":id,"state":state,"version":version}))
}

async fn published(
    db: &mut PgConnection,
    key: &[u8],
    id: Uuid,
    session: &str,
) -> ResultCode<(i32, bool)> {
    sqlx::query("SELECT id FROM campus.event WHERE id=$1 FOR SHARE")
        .bind(id)
        .execute(&mut *db)
        .await
        .map_err(fail)?;
    sqlx::query_as(catalog!(
        "SELECT c.version, EXISTS(
        SELECT FROM jsonb_array_elements(c.data->'sessions') s WHERE s->>'id'=$3)
        FROM catalog c WHERE c.id=$2 AND c.shown"
    ))
    .bind(key)
    .bind(id)
    .bind(session)
    .fetch_optional(db)
    .await
    .map_err(fail)?
    .ok_or(GONE)
}

async fn write(writer: Writer, body: Result<Json<Operation>, JsonRejection>) -> Reply {
    let Json(mut op) = body.map_err(|_| BAD)?;
    let images = if let Operation::Submit(draft) = &mut op {
        draft.validate()?;
        clean(draft).await?
    } else {
        vec![]
    };
    let mut tx = writer.db.begin().await.map_err(fail)?;
    let account = writer.account;
    let row = sqlx::query_as(catalog!("SELECT account IS NOT NULL,account FROM viewer"))
        .bind(&writer.key)
        .fetch_optional(&mut *tx)
        .await
        .map_err(fail)?;
    if authorized::<i64>(row)? != account {
        return Err(DENIED);
    }
    let mut result = json!({});
    match op {
        Operation::Submit(draft) => result = submit(&mut tx, account, *draft, images).await?,
        Operation::Cancel { id, version } => {
            current(&mut tx, id, account, version).await?;
            sqlx::query("UPDATE campus.event_revision SET public_cancelled=(state='published'),state='cancelled'
                WHERE event=$1 AND (state IN ('published','pending') OR version=$2)")
                .bind(id).bind(version).execute(&mut *tx).await.map_err(fail)?;
        }
        Operation::Report { id, version, note } => {
            if !text(&note, 1000) {
                return Err(BAD);
            }
            if published(&mut tx, &writer.key, id, "").await?.0 != version {
                return Err(STALE);
            }
            sqlx::query(
                "INSERT INTO campus.event_report(event,version,reporter,note) VALUES($1,$2,$3,$4)
                ON CONFLICT(event,version,reporter) DO NOTHING",
            )
            .bind(id)
            .bind(version)
            .bind(account)
            .bind(note)
            .execute(&mut *tx)
            .await
            .map_err(fail)?;
        }
        Operation::Mark {
            id,
            session,
            followed,
            registered,
        } => {
            if !text(&session, 64) {
                return Err(BAD);
            }
            if !followed && !registered {
                sqlx::query(
                    "DELETE FROM campus.event_mark WHERE account=$1 AND event=$2 AND session=$3",
                )
                .bind(account)
                .bind(id)
                .bind(session)
                .execute(&mut *tx)
                .await
                .map_err(fail)?;
            } else {
                if !published(&mut tx, &writer.key, id, &session).await?.1 {
                    return Err(BAD);
                }
                sqlx::query(
                    "INSERT INTO campus.event_mark(account,event,session,followed,registered)
                    VALUES($1,$2,$3,$4,$5) ON CONFLICT(account,event,session) DO UPDATE
                    SET followed=excluded.followed,registered=excluded.registered,updated=now()",
                )
                .bind(account)
                .bind(id)
                .bind(session)
                .bind(followed)
                .bind(registered)
                .execute(&mut *tx)
                .await
                .map_err(fail)?;
            }
        }
    }
    tx.commit().await.map_err(fail)?;
    Ok(Json(result))
}
