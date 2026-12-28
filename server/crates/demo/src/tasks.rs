use crate::{
    auth::{Accounts, Reply},
    friendship::account,
};
use axum::{
    Json, Router,
    extract::{DefaultBodyLimit, State},
    http::{HeaderMap, StatusCode},
    routing::post,
};
use base64::{Engine, engine::general_purpose::STANDARD};
use rand::{RngCore, rngs::OsRng};
use ring::aead::{AES_256_GCM, Aad, LessSafeKey, Nonce, UnboundKey};
use serde::Deserialize;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use sqlx::{PgConnection, PgPool};
use std::collections::HashMap;
use uuid::Uuid;

type ResultCode<T> = Result<T, StatusCode>;
const BAD: StatusCode = StatusCode::BAD_REQUEST;
const DOWN: StatusCode = StatusCode::SERVICE_UNAVAILABLE;
const CONFLICT: StatusCode = StatusCode::CONFLICT;
const DENIED: StatusCode = StatusCode::FORBIDDEN;
const CHUNK: usize = 512 * 1024;
const LIMIT: i64 = 256 * 1024 * 1024;
fn db_error(_: sqlx::Error) -> StatusCode {
    DOWN
}

pub fn routes() -> Router<Accounts> {
    Router::new()
        .route("/api/v1/tasks/sync/preview", post(preview))
        .route("/api/v1/tasks/sync/settings", post(settings))
        .route("/api/v1/tasks/changes", post(changes))
        .route("/api/v1/tasks/mutations", post(mutate))
        .route("/api/v1/tasks/attachments", post(attachment))
        .layer(DefaultBodyLimit::max(1024 * 1024))
}

// A dedicated key is supplied by the operator. Missing keys must never fall back to plaintext.
pub(crate) struct Vault(LessSafeKey);
impl Vault {
    pub(crate) fn load() -> ResultCode<Self> {
        let mut key = [0; 32];
        hex::decode_to_slice(std::env::var("YOUPU_TASK_KEY").map_err(|_| DOWN)?, &mut key)
            .map_err(|_| DOWN)?;
        Ok(Self(LessSafeKey::new(
            UnboundKey::new(&AES_256_GCM, &key).map_err(|_| DOWN)?,
        )))
    }
    pub(crate) fn seal(&self, context: String, mut data: Vec<u8>) -> ResultCode<Vec<u8>> {
        let mut nonce = [0; 12];
        OsRng.fill_bytes(&mut nonce);
        self.0
            .seal_in_place_append_tag(
                Nonce::assume_unique_for_key(nonce),
                Aad::from(context.as_bytes()),
                &mut data,
            )
            .map_err(|_| DOWN)?;
        data.extend_from_slice(&nonce);
        Ok(data)
    }
    pub(crate) fn open(&self, context: String, mut data: Vec<u8>) -> ResultCode<Vec<u8>> {
        if data.len() < 28 {
            return Err(DOWN);
        }
        let end = data.len() - 12;
        let (bytes, nonce) = data.split_at_mut(end);
        Ok(self
            .0
            .open_in_place(
                Nonce::try_assume_unique_for_key(nonce).map_err(|_| DOWN)?,
                Aad::from(context.as_bytes()),
                bytes,
            )
            .map_err(|_| DOWN)?
            .to_vec())
    }
}
fn acyclic(graph: &HashMap<String, Vec<String>>) -> bool {
    let mut pending = HashMap::new();
    let mut children: HashMap<&str, Vec<&str>> = HashMap::new();
    let mut ready = Vec::new();
    for (id, parents) in graph {
        let mut count = 0;
        for p in parents.iter().filter(|p| graph.contains_key(*p)) {
            children.entry(p).or_default().push(id);
            count += 1;
        }
        if count == 0 {
            ready.push(id.as_str())
        }
        pending.insert(id.as_str(), count);
    }
    while let Some(id) = ready.pop() {
        pending.remove(id);
        for child in children.remove(id).unwrap_or_default() {
            if let Some(n) = pending.get_mut(child) {
                *n -= 1;
                if *n == 0 {
                    ready.push(child)
                }
            }
        }
    }
    pending.is_empty()
}

#[derive(Deserialize)]
struct Device {
    device: Uuid,
    #[serde(default)]
    after: i64,
    enabled: Option<bool>,
    #[serde(default)]
    files: bool,
}
async fn totals(db: &PgPool, owner: i64, device: Uuid) -> Reply {
    let (tasks,files,used):(i64,i64,i64)=sqlx::query_as("SELECT count(*) FILTER(WHERE NOT folder),coalesce(sum(cardinality(hashes)),0)::bigint,(SELECT coalesce(sum(size),0)::bigint FROM planner.blob WHERE owner=$1) FROM planner.item WHERE owner=$1 AND NOT purged")
 .bind(owner).fetch_one(db).await.map_err(db_error)?;
    let grant: Option<bool> =
        sqlx::query_scalar("SELECT files FROM planner.device WHERE owner=$1 AND device=$2")
            .bind(owner)
            .bind(device)
            .fetch_optional(db)
            .await
            .map_err(db_error)?;
    Ok(Json(
        json!({"tasks":tasks,"attachments":files,"used":used,"limit":LIMIT,"enabled":grant.is_some(),"files":grant.unwrap_or(false)}),
    ))
}
async fn preview(State(s): State<Accounts>, h: HeaderMap, Json(d): Json<Device>) -> Reply {
    let owner = account(&s.db, &h).await?;
    Vault::load()?;
    totals(&s.db, owner, d.device).await
}
async fn settings(State(s): State<Accounts>, h: HeaderMap, Json(d): Json<Device>) -> Reply {
    let owner = account(&s.db, &h).await?;
    if d.enabled.ok_or(BAD)? {
        Vault::load()?;
        sqlx::query("INSERT INTO planner.space(owner) VALUES ($1) ON CONFLICT DO NOTHING")
            .bind(owner)
            .execute(&s.db)
            .await
            .map_err(db_error)?;
        sqlx::query("INSERT INTO planner.device VALUES($1,$2,$3) ON CONFLICT(owner,device) DO UPDATE SET files=excluded.files").bind(owner).bind(d.device).bind(d.files).execute(&s.db).await.map_err(db_error)?;
    } else {
        sqlx::query("DELETE FROM planner.device WHERE owner=$1 AND device=$2")
            .bind(owner)
            .bind(d.device)
            .execute(&s.db)
            .await
            .map_err(db_error)?;
    }
    totals(&s.db, owner, d.device).await
}
async fn authorize(c: &mut PgConnection, o: i64, d: Uuid, files: bool) -> ResultCode<i64> {
    let (rev,allowed):(i64,bool)=sqlx::query_as("SELECT rev,files FROM planner.space JOIN planner.device USING(owner) WHERE owner=$1 AND device=$2 FOR UPDATE")
 .bind(o).bind(d).fetch_optional(c).await.map_err(db_error)?.ok_or(DENIED)?;
    if files && !allowed {
        return Err(DENIED);
    }
    Ok(rev)
}
async fn signal(c: &mut PgConnection, o: i64, rev: i64) -> ResultCode<()> {
    sqlx::query("UPDATE planner.space SET rev=$2 WHERE owner=$1")
        .bind(o)
        .bind(rev)
        .execute(&mut *c)
        .await
        .map_err(db_error)?;
    sqlx::query("SELECT pg_notify('youpu_live',$1)")
        .bind(format!("{o}:tasks"))
        .execute(c)
        .await
        .map_err(db_error)?;
    Ok(())
}
async fn clean(c: &mut PgConnection, o: i64) -> ResultCode<()> {
    for table in ["part", "blob"] {
        sqlx::query(&format!("DELETE FROM planner.{table} b WHERE owner=$1 AND NOT EXISTS(SELECT 1 FROM planner.item i WHERE i.owner=$1 AND b.hash=ANY(i.hashes))")).bind(o).execute(&mut *c).await.map_err(db_error)?;
    }
    Ok(())
}
async fn changes(State(s): State<Accounts>, h: HeaderMap, Json(d): Json<Device>) -> Reply {
    let o = account(&s.db, &h).await?;
    let key = Vault::load()?;
    let mut tx = s.db.begin().await.map_err(db_error)?;
    let mut rev = authorize(&mut tx, o, d.device, false).await?;
    let expired:Vec<String>=sqlx::query_scalar("SELECT id FROM planner.item WHERE owner=$1 AND removed<=now()-interval '30 days' AND NOT purged").bind(o).fetch_all(&mut *tx).await.map_err(db_error)?;
    if !expired.is_empty() {
        for id in expired {
            rev += 1;
            sqlx::query("UPDATE planner.item SET rev=$3,body=''::bytea,purged=true,parents='{}',hashes='{}' WHERE owner=$1 AND id=$2").bind(o).bind(id).bind(rev).execute(&mut *tx).await.map_err(db_error)?;
        }
        clean(&mut tx, o).await?;
        signal(&mut tx, o, rev).await?;
    }
    let reset = d.after > rev;
    let mut next = if reset { 0 } else { d.after };
    let rows:Vec<(String,i64,Vec<u8>,bool)>=sqlx::query_as("SELECT id,rev,body,purged FROM planner.item WHERE owner=$1 AND rev>$2 ORDER BY rev LIMIT 50").bind(o).bind(next).fetch_all(&mut *tx).await.map_err(db_error)?;
    tx.commit().await.map_err(db_error)?;
    let mut items = Vec::new();
    let mut size = 0;
    for (id, v, body, purged) in rows {
        if size > 768 * 1024 {
            break;
        }
        size += body.len();
        let doc = if purged {
            json!({"id":id,"purged":true})
        } else {
            serde_json::from_slice(&key.open(format!("{o}:item:{id}"), body)?).map_err(|_| DOWN)?
        };
        items.push(json!({"rev":v,"doc":doc}));
        next = v;
    }
    Ok(Json(json!({"items":items,"next":next,"more":next<rev,"reset":reset})))
}

#[derive(Deserialize)]
struct Change {
    device: Uuid,
    operation: Uuid,
    base: i64,
    doc: Value,
}
fn valid_hash(h: &str) -> bool {
    h.len() == 64
        && h.bytes()
            .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
}
// The same local calendar fields are restored when undoing a recurrence.
fn valid_date(s: &str) -> bool {
    s.len() == 10
        && chrono::NaiveDate::parse_from_str(s, "%Y-%m-%d").is_ok_and(|d| d.to_string() == s)
}

fn valid_period(doc: &Value) -> bool {
    ["available", "deadline", "start", "end"].iter().all(|k| {
        doc.get(*k).is_none_or(|v| {
            v.as_str().is_some_and(|s| {
                let Some((day, time)) = s.split_once('T') else {
                    return valid_date(s);
                };
                if !valid_date(day) {
                    return false;
                }
                let (clock, fraction) = time.split_once('.').unwrap_or((time, ""));
                let format = match clock.len() {
                    5 if time == clock => "%H:%M",
                    8 if !clock.ends_with(":60") => "%H:%M:%S",
                    _ => return false,
                };
                (time == clock
                    || ((1..=9).contains(&fraction.len())
                        && fraction.bytes().all(|b| b.is_ascii_digit())))
                    && chrono::NaiveTime::parse_from_str(clock, format)
                        .is_ok_and(|t| t.format(format).to_string() == clock)
            })
        })
    })
}

fn valid_doc(doc: &Value) -> bool {
    let list = |key: &str, test: fn(&Value) -> bool| {
        doc.get(key)
            .is_none_or(|v| v.as_array().is_some_and(|a| a.iter().all(test)))
    };
    if !valid_period(doc)
        || doc
            .get("until")
            .is_some_and(|v| !v.as_str().is_some_and(valid_date))
    {
        return false;
    }
    if !list("tags", Value::is_string)
        || !list("parents", Value::is_string)
        || !list("alerts", |n| {
            n.as_u64().is_some_and(|v| v <= i32::MAX as u64)
        })
        || !list("attachments", |a| {
            a["name"].is_string() && a["size"].as_u64().is_some_and(|s| s <= 32 * 1024 * 1024)
        })
        || !list("history", |h| {
            h["at"].is_i64() && h["date"].as_str().is_some_and(valid_date) && valid_period(h)
        })
    {
        return false;
    }
    for k in [
        "title",
        "notes",
        "folder",
        "goal",
        "course",
        "repeat",
        "exceptions",
        "source",
        "icon",
        "color",
    ] {
        if doc.get(k).is_some_and(|v| !v.is_string()) {
            return false;
        }
    }
    doc.get("kind").is_none_or(|v| v == "folder")
        && doc["title"].as_str().is_some_and(|t| !t.trim().is_empty())
        && (doc["kind"] == "folder"
            || (doc["date"].as_str().is_some_and(valid_date) && doc["done"].is_boolean()))
}

async fn mutate(State(s): State<Accounts>, h: HeaderMap, Json(m): Json<Change>) -> Reply {
    let o = account(&s.db, &h).await?;
    let key = Vault::load()?;
    let doc = &m.doc;
    let id = doc["id"]
        .as_str()
        .filter(|v| {
            !v.is_empty()
                && v.len() <= 128
                && !matches!(*v, "__proto__" | "constructor" | "prototype")
        })
        .ok_or(BAD)?;
    let purged = doc["purged"] == true;
    let folder = doc["kind"] == "folder";
    if !purged && !valid_doc(doc) {
        return Err(BAD);
    }
    let mut parents: Vec<String> = if doc["parents"].is_null() {
        vec![]
    } else {
        serde_json::from_value(doc["parents"].clone()).map_err(|_| BAD)?
    };
    if let Some(f) = doc["folder"].as_str().filter(|f| !f.is_empty()) {
        parents.push(f.into())
    }
    let hashes = doc["attachments"]
        .as_array()
        .into_iter()
        .flatten()
        .map(|f| {
            f["hash"]
                .as_str()
                .filter(|v| valid_hash(v))
                .map(str::to_owned)
                .ok_or(BAD)
        })
        .collect::<ResultCode<Vec<_>>>()?;
    let raw = serde_json::to_vec(doc).map_err(|_| BAD)?;
    if raw.len() > 256 * 1024 {
        return Err(StatusCode::PAYLOAD_TOO_LARGE);
    }
    let digest = Sha256::new()
        .chain_update(m.base.to_be_bytes())
        .chain_update(&raw)
        .finalize()
        .to_vec();
    let mut tx = s.db.begin().await.map_err(db_error)?;
    let rev = authorize(&mut tx, o, m.device, false).await? + 1;
    if let Some((prev, v)) = sqlx::query_as::<_, (Vec<u8>, i64)>(
        "SELECT digest,rev FROM planner.receipt WHERE owner=$1 AND operation=$2",
    )
    .bind(o)
    .bind(m.operation)
    .fetch_optional(&mut *tx)
    .await
    .map_err(db_error)?
    {
        if prev != digest {
            return Err(CONFLICT);
        }
        return Ok(Json(json!({"rev":v})));
    }
    let old: Option<(i64, bool, bool, bool)> = sqlx::query_as(
        "SELECT rev,purged,removed IS NOT NULL,folder FROM planner.item WHERE owner=$1 AND id=$2",
    )
    .bind(o)
    .bind(id)
    .fetch_optional(&mut *tx)
    .await
    .map_err(db_error)?;
    if old.is_some_and(|x| x.1)
        || old.map_or(0, |x| x.0) != m.base
        || purged && !old.is_some_and(|x| x.2)
        || !purged && old.is_some_and(|x| x.3 != folder)
    {
        return Err(CONFLICT);
    }
    let body = if purged {
        parents.clear();
        vec![]
    } else {
        if !parents.is_empty() {
            let rows: Vec<(String, Vec<String>)> =
                sqlx::query_as("SELECT id,parents FROM planner.item WHERE owner=$1 AND NOT purged")
                    .bind(o)
                    .fetch_all(&mut *tx)
                    .await
                    .map_err(db_error)?;
            let mut graph = HashMap::from_iter(rows);
            graph.insert(id.to_string(), parents.clone());
            if !acyclic(&graph) {
                return Err(StatusCode::UNPROCESSABLE_ENTITY);
            }
        }
        key.seal(format!("{o}:item:{id}"), raw)?
    };
    sqlx::query("INSERT INTO planner.item AS t(owner,id,rev,body,parents,hashes,folder,removed,purged) VALUES($1,$2,$3,$4,$5,$6,$7,CASE WHEN $8 THEN now() END,$9)
 ON CONFLICT(owner,id) DO UPDATE SET rev=$3,body=$4,parents=$5,hashes=$6,removed=CASE WHEN $8 THEN coalesce(t.removed,now()) END,purged=$9")
 .bind(o).bind(id).bind(rev).bind(body).bind(parents).bind(if purged{vec![]}else{hashes}).bind(folder).bind(purged||doc["removed"].as_i64().is_some_and(|n|n>0)).bind(purged).execute(&mut *tx).await.map_err(db_error)?;
    if old.is_some() {
        clean(&mut tx, o).await?
    }
    sqlx::query("INSERT INTO planner.receipt(owner,operation,digest,rev) VALUES($1,$2,$3,$4)")
        .bind(o)
        .bind(m.operation)
        .bind(digest)
        .bind(rev)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    signal(&mut tx, o, rev).await?;
    tx.commit().await.map_err(db_error)?;
    Ok(Json(json!({"rev":rev})))
}

#[derive(Deserialize)]
struct Part {
    device: Uuid,
    hash: String,
    part: i32,
    data: Option<String>,
    #[serde(default)]
    last: bool,
}
async fn attachment(State(s): State<Accounts>, h: HeaderMap, Json(p): Json<Part>) -> Reply {
    let o = account(&s.db, &h).await?;
    let key = Vault::load()?;
    let hash = &p.hash;
    if !valid_hash(hash) || !(0..64).contains(&p.part) {
        return Err(BAD);
    }
    let mut tx = s.db.begin().await.map_err(db_error)?;
    authorize(&mut tx, o, p.device, true).await?;
    if !sqlx::query_scalar::<_, bool>(
        "SELECT EXISTS(SELECT 1 FROM planner.item WHERE owner=$1 AND $2=ANY(hashes))",
    )
    .bind(o)
    .bind(hash)
    .fetch_one(&mut *tx)
    .await
    .map_err(db_error)?
    {
        return Err(DENIED);
    }
    let context = format!("{o}:file:{hash}");
    if let Some(body) =
        sqlx::query_scalar::<_, Vec<u8>>("SELECT body FROM planner.blob WHERE owner=$1 AND hash=$2")
            .bind(o)
            .bind(hash)
            .fetch_optional(&mut *tx)
            .await
            .map_err(db_error)?
    {
        if p.data.is_some() {
            return Ok(Json(json!({"ready":true})));
        }
        let bytes = key.open(context, body)?;
        let start = p.part as usize * CHUNK;
        let chunk = bytes.get(start..).ok_or(BAD)?;
        return Ok(Json(
            json!({"ready":true,"data":STANDARD.encode(&chunk[..chunk.len().min(CHUNK)]),"last":chunk.len()<=CHUNK}),
        ));
    }
    let Some(data) = p.data else {
        return Ok(Json(json!({"ready":false})));
    };
    let bytes = STANDARD.decode(data).map_err(|_| BAD)?;
    if bytes.len() > CHUNK || !p.last && bytes.len() != CHUNK {
        return Err(BAD);
    }
    sqlx::query("DELETE FROM planner.part WHERE owner=$1 AND created<now()-interval '24 hours'")
        .bind(o)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    let used:i64=sqlx::query_scalar("SELECT (coalesce((SELECT sum(size) FROM planner.blob WHERE owner=$1),0)+coalesce((SELECT sum(size) FROM planner.part WHERE owner=$1 AND (hash<>$2 OR part<>$3)),0))::bigint").bind(o).bind(hash).bind(p.part).fetch_one(&mut *tx).await.map_err(db_error)?;
    if used + bytes.len() as i64 > LIMIT {
        return Err(StatusCode::INSUFFICIENT_STORAGE);
    }
    sqlx::query("INSERT INTO planner.part(owner,hash,part,size,body) VALUES($1,$2,$3,$4,$5) ON CONFLICT(owner,hash,part) DO UPDATE SET body=$5,size=$4,created=now()").bind(o).bind(hash).bind(p.part).bind(bytes.len() as i32).bind(key.seal(format!("{context}:{}",p.part),bytes)?).execute(&mut *tx).await.map_err(db_error)?;
    if p.last {
        let parts: Vec<(i32, Vec<u8>)> = sqlx::query_as(
            "SELECT part,body FROM planner.part WHERE owner=$1 AND hash=$2 ORDER BY part",
        )
        .bind(o)
        .bind(hash)
        .fetch_all(&mut *tx)
        .await
        .map_err(db_error)?;
        let mut all = Vec::new();
        if parts.len() != p.part as usize + 1 {
            return Err(CONFLICT);
        }
        for (i, (part, b)) in parts.into_iter().enumerate() {
            if part as usize != i {
                return Err(CONFLICT);
            }
            all.extend(key.open(format!("{context}:{part}"), b)?)
        }
        if hex::encode(Sha256::digest(&all)) != *hash {
            return Err(BAD);
        }
        sqlx::query("INSERT INTO planner.blob VALUES($1,$2,$3,$4)")
            .bind(o)
            .bind(hash)
            .bind(all.len() as i32)
            .bind(key.seal(context, all)?)
            .execute(&mut *tx)
            .await
            .map_err(db_error)?;
        sqlx::query("DELETE FROM planner.part WHERE owner=$1 AND hash=$2")
            .bind(o)
            .bind(hash)
            .execute(&mut *tx)
            .await
            .map_err(db_error)?;
    }
    tx.commit().await.map_err(db_error)?;
    Ok(Json(json!({"ready":p.last})))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn recurrence_history_uses_the_same_local_dates_as_tasks() {
        let mut doc = json!({"title":"report","date":"2028-03-01","done":false,
            "history":[{"date":"2028-02-29","at":1,"deadline":"2028-02-29T16:30",
                "available":"2028-02-28","start":"2028-02-29T14:30:00","end":"2028-02-29T15:00:00.125"}]});
        assert!(valid_doc(&doc));
        for key in ["date", "deadline", "available", "start", "end"] {
            let original = doc["history"][0][key].take();
            for bad in [json!("2027-02-29"), json!("2028-02-29T24:01"), json!(42)] {
                doc["history"][0][key] = bad;
                assert!(!valid_doc(&doc));
            }
            doc["history"][0][key] = original;
        }
    }

    #[test]
    fn dependencies_are_acyclic() {
        let mut graph = HashMap::from([
            ("a".to_string(), vec!["b".to_string()]),
            ("b".to_string(), vec!["c".to_string()]),
        ]);
        assert!(acyclic(&graph));
        graph.insert("c".into(), vec!["a".into()]);
        assert!(!acyclic(&graph));
        assert!(!acyclic(&HashMap::from([("a".into(), vec!["a".into()])])));
    }

    #[tokio::test]
    #[ignore = "requires isolated aihelper_test"]
    async fn two_devices_and_another_owner() {
        use crate::library_tests::{account, database, request};
        let db = database().await;
        let (owner, a) = account(&db).await;
        let (_, b) = account(&db).await;
        let d = Uuid::new_v4();
        let e = Uuid::new_v4();
        let call = |path, body, status| request(&db, &a, "POST", path, body, status);
        let info = json!({"device":d});
        call("tasks/changes", info.clone(), 403).await;
        call("tasks/sync/preview", info.clone(), 200).await;
        for dev in [d, e] {
            call(
                "tasks/sync/settings",
                json!({"device":dev,"enabled":true,"files":dev==d}),
                200,
            )
            .await;
        }
        let hash = hex::encode(Sha256::digest(b"report"));
        let doc = json!({"id":"task","date":"2026-12-27","done":false,"title":"course report","attachments":[{"hash":hash,"size":6,"name":"report","type":"text/plain"}]});
        let change = |doc: Value, base: i64| json!({"device":d,"base":base,"operation":Uuid::new_v4(),"doc":doc});
        let first = change(doc.clone(), 0);
        for _ in 0..2 {
            assert_eq!(call("tasks/mutations", first.clone(), 200).await["rev"], 1)
        }
        call("tasks/mutations", change(doc.clone(), 0), 409).await;
        call(
            "tasks/mutations",
            change(json!({"id":"task","kind":"folder","title":"folder"}), 1),
            409,
        )
        .await;
        let mut bad = doc.clone();
        bad["parents"] = json!(["task"]);
        call("tasks/mutations", change(bad, 1), 422).await;
        let raw: Vec<u8> = sqlx::query_scalar("SELECT body FROM planner.item WHERE owner=$1")
            .bind(owner)
            .fetch_one(&db)
            .await
            .unwrap();
        assert!(!raw.windows(6).any(|w| w == b"report"));
        let items = call("tasks/changes", json!({"device":e}), 200).await;
        assert_eq!(items["items"][0]["doc"], doc);
        assert_eq!(items["reset"], false);
        let reset = call("tasks/changes", json!({"device":e,"after":999}), 200).await;
        assert_eq!(reset["reset"], true);
        assert_eq!(reset["items"], items["items"]);
        request(&db, &b, "POST", "tasks/changes", info.clone(), 403).await;
        let part =
            json!({"device":d,"hash":hash,"part":0,"data":STANDARD.encode(b"report"),"last":true});
        call("tasks/attachments", part.clone(), 200).await;
        call("tasks/attachments", part.clone(), 200).await;
        call(
            "tasks/attachments",
            json!({"device":e,"hash":hash,"part":0}),
            403,
        )
        .await;
        let raw = call(
            "tasks/attachments",
            json!({"device":d,"hash":hash,"part":0}),
            200,
        )
        .await;
        assert_eq!(raw["data"], part["data"]);
        assert_eq!(
            call("tasks/sync/preview", info.clone(), 200).await["used"],
            6
        );
        let mut removed = doc.clone();
        removed["removed"] = json!(100);
        call("tasks/mutations", change(removed, 1), 200).await;
        call(
            "tasks/mutations",
            change(json!({"id":"task","purged":true}), 2),
            200,
        )
        .await;
        call("tasks/mutations", change(doc, 3), 409).await;
        let folder = json!({"id":"group","kind":"folder","title":"folder","removed":100});
        call("tasks/mutations", change(folder, 0), 200).await;
        call(
            "tasks/mutations",
            change(
                json!({"id":"group","title":"task","date":"2028-01-01","done":false}),
                4,
            ),
            409,
        )
        .await;
        call(
            "tasks/mutations",
            change(json!({"id":"group","purged":true}), 4),
            200,
        )
        .await;
        assert_eq!(
            call("tasks/sync/preview", info.clone(), 200).await["used"],
            0
        );
        call(
            "tasks/sync/settings",
            json!({"device":d,"enabled":false}),
            200,
        )
        .await;
        call("tasks/changes", info, 403).await;
    }
}
