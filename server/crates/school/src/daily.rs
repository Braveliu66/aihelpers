//! AIHOT 的最新一期只缓存一份。请求完全不携带手机、学校或个人信息。
use chrono::NaiveDate;
use reqwest::{
    Client,
    header::{self, HeaderMap},
};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use sqlx::{PgPool, Row};
use std::{
    io::Read,
    time::{Duration, SystemTime},
};
use url::Url;

type Result<T> = std::result::Result<T, &'static str>;
const DB: &str = "daily_database";
const INVALID: &str = "invalid_report";
const ENDPOINT: &str = "https://aihot.news/api/v1/dailies/latest";

fn text(v: &Value) -> Result<&str> {
    v.as_str().filter(|s| !s.trim().is_empty()).ok_or(INVALID)
}

fn link(v: &Value) -> Result<&str> {
    let s = text(v)?;
    let u = Url::parse(s).map_err(|_| INVALID)?;
    if !matches!(u.scheme(), "http" | "https")
        || !u.has_host()
        || u.password().is_some()
        || !u.username().is_empty()
    {
        return Err(INVALID);
    }
    Ok(s)
}

fn parse(document: Value, today: &str) -> Result<Value> {
    let report = &document["report"];
    let date = text(&report["date"])?;
    if document["schemaVersion"] != 1
        || NaiveDate::parse_from_str(date, "%Y-%m-%d").is_err()
        || date > today
        || report.get("lead").is_none()
    {
        return Err(INVALID);
    }
    let mut items = Vec::new();
    let mut append = |section: &str, rows: &Value| -> Result<()> {
        for item in rows.as_array().ok_or(INVALID)? {
            let original = link(&item["links"]["original"])?;
            let url = match &item["links"]["aihot"] {
                Value::Null => "",
                v => link(v)?,
            };
            // 日报中 id 允许为空，同一条在快讯/看点/分栏中使用同一收藏键。
            let id = item["id"]
                .as_str()
                .filter(|s| {
                    !s.is_empty() && s.len() <= 64 && s.bytes().all(|b| b.is_ascii_alphanumeric())
                })
                .map(str::to_owned)
                .unwrap_or_else(|| format!("{:x}", Sha256::digest(original)));
            items.push(json!({
                "id":id,"title":text(&item["title"])?,"summary":item["summary"].as_str().unwrap_or(""),
                "section":section,"source":text(&item["source"]["name"])?,"url":url,"original":original,
                "attribution":item["attribution"],"publishedAt":item["publishedAt"]
            }));
        }
        Ok(())
    };
    for section in report["sections"].as_array().ok_or(INVALID)? {
        append(text(&section["label"])?, &section["items"])?;
    }
    append("快讯", &report["flashes"])?;
    if let Some(rows) = report.get("highlights") {
        append("今日看点", rows)?;
    }
    let lead = &report["lead"];
    Ok(json!({
        "date":date,"title":lead["title"].as_str().unwrap_or("AI 日报"),
        "summary":lead["leadParagraph"].as_str().unwrap_or(""),"url":link(&report["links"]["aihot"])?,
        "generatedAt":text(&report["generatedAt"])?,"windowStart":text(&report["windowStart"])?,
        "windowEnd":text(&report["windowEnd"])?,"attribution":report["attribution"],
        "notice":document["notice"],"items":items
    }))
}

fn cooldown(headers: &HeaderMap, status: u16) -> i64 {
    let cache = headers
        .get(header::CACHE_CONTROL)
        .and_then(|s| s.to_str().ok())
        .unwrap_or("");
    let seconds = cache
        .split(',')
        .filter_map(|part| {
            let (name, value) = part.trim().split_once('=')?;
            matches!(name, "max-age" | "s-maxage")
                .then(|| value.parse::<u32>().ok())
                .flatten()
        })
        .max()
        .unwrap_or(20);
    let retry = headers
        .get(header::RETRY_AFTER)
        .and_then(|s| s.to_str().ok())
        .and_then(|s| {
            s.parse::<u32>().ok().or_else(|| {
                httpdate::parse_http_date(s)
                    .ok()?
                    .duration_since(SystemTime::now())
                    .ok()?
                    .as_secs()
                    .saturating_add(1)
                    .try_into()
                    .ok()
            })
        })
        .unwrap_or_default();
    let min = match status {
        566 | 567 => 3600,
        200 | 304 => 1,
        _ => 60,
    };
    seconds.max(retry).max(min).into()
}

// 仅此来源主动请求 gzip，不更改校园来源的 HTTP 客户端默认行为。
async fn fetch(
    etag: Option<&str>,
    today: &str,
    delay: &mut i64,
) -> Result<Option<(Value, Option<String>)>> {
    let client = Client::builder()
        .user_agent("Youpu/0.8 (AI daily; campus education)")
        .redirect(reqwest::redirect::Policy::none())
        .timeout(Duration::from_secs(7))
        .build()
        .map_err(|_| "http_client")?;
    let mut request = client.get(ENDPOINT).header(header::ACCEPT_ENCODING, "gzip");
    if let Some(v) = etag {
        request = request.header(header::IF_NONE_MATCH, v);
    }
    let mut response = request.send().await.map_err(|_| "network")?;
    let code = response.status().as_u16();
    *delay = cooldown(response.headers(), code);
    match code {
        304 if etag.is_some() => return Ok(None),
        200 => (),
        429 | 566 | 567 => return Err("rate_limited"),
        _ => return Err("source_unavailable"),
    }
    let tag = response
        .headers()
        .get(header::ETAG)
        .and_then(|v| v.to_str().ok())
        .map(str::to_owned);
    let gzip = response
        .headers()
        .get(header::CONTENT_ENCODING)
        .is_some_and(|v| v == "gzip");
    const LIMIT: usize = 2 * 1024 * 1024;
    let mut bytes = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|_| "network")? {
        if bytes.len() + chunk.len() > LIMIT {
            return Err(INVALID);
        }
        bytes.extend_from_slice(&chunk);
    }
    if gzip {
        let mut body = Vec::new();
        flate2::read::GzDecoder::new(bytes.as_slice())
            .take(LIMIT as u64 + 1)
            .read_to_end(&mut body)
            .map_err(|_| INVALID)?;
        if body.len() > LIMIT {
            return Err(INVALID);
        }
        bytes = body;
    }
    let report = parse(serde_json::from_slice(&bytes).map_err(|_| INVALID)?, today)?;
    Ok(Some((report, tag)))
}

// 同一期更正时只更新该期收藏。换期不把旧期收藏判成撤稿。
async fn replace(db: &mut sqlx::PgConnection, report: &Value, tag: Option<String>) -> Result<()> {
    let raw = report.to_string();
    sqlx::query(
        "UPDATE ai_daily_source SET issue_date=($1::jsonb->>'date')::date,report=$1::jsonb,etag=$2",
    )
    .bind(&raw)
    .bind(tag)
    .execute(&mut *db)
    .await
    .map_err(|_| DB)?;
    sqlx::query(
        "WITH current_items AS (
           SELECT DISTINCT ON (item->>'id') item->>'id' id,item
           FROM jsonb_array_elements($1::jsonb->'items') item
         ), changes AS (
           SELECT f.account_id,f.item_id,c.item FROM ai_daily_favorite f
           LEFT JOIN current_items c ON c.id=f.item_id
           WHERE f.issue_date=($1::jsonb->>'date')::date
         )
         UPDATE ai_daily_favorite f SET withdrawn=c.item IS NULL,
           title=coalesce(c.item->>'title',''),source=coalesce(c.item->>'source',''),
           url=coalesce(c.item->>'url',''),original=coalesce(c.item->>'original','')
         FROM changes c WHERE c.account_id=f.account_id AND c.item_id=f.item_id",
    )
    .bind(raw)
    .execute(db)
    .await
    .map_err(|_| DB)?;
    Ok(())
}

/// 单进程先排队再拿连接。行锁合并计划任务和阅读请求，304 仅更新核实时间。
pub async fn latest(db: &PgPool) -> Result<Value> {
    static GATE: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());
    let _guard = GATE.lock().await;
    let mut tx = db.begin().await.map_err(|_| DB)?;
    let row = sqlx::query(
        "SELECT enabled,issue_date::text,report::text,etag,last_error,
            next_check<=clock_timestamp() due,
            (now() AT TIME ZONE 'Asia/Shanghai')::date::text today,
            (now() AT TIME ZONE 'Asia/Shanghai')::time >= time '08:30' started
         FROM ai_daily_source FOR UPDATE",
    )
    .fetch_one(&mut *tx)
    .await
    .map_err(|_| DB)?;
    if !row.get::<bool, _>("enabled") {
        return Ok(json!({"state":"disabled","report":null}));
    }
    let today = row.get::<&str, _>("today");
    if !row.get::<bool, _>("started") && row.get::<bool, _>("due") {
        return Ok(json!({"state":"pending","report":null}));
    }
    let mut report = row
        .get::<Option<&str>, _>("report")
        .map(serde_json::from_str::<Value>)
        .transpose()
        .map_err(|_| INVALID)?;
    let mut failed = row.get::<Option<&str>, _>("last_error").is_some();
    if row.get::<bool, _>("due") {
        let mut delay = 60;
        let result = fetch(row.get("etag"), today, &mut delay).await;
        let error = match result {
            Ok(Some((next, tag)))
                if report
                    .as_ref()
                    .is_none_or(|old| old["date"].as_str() <= next["date"].as_str()) =>
            {
                replace(&mut tx, &next, tag).await?;
                report = Some(next);
                None
            }
            Ok(None) if report.is_some() => None,
            Ok(_) => Some(INVALID),
            Err(reason) => Some(reason),
        };
        failed = error.is_some();
        if failed || report.as_ref().is_none_or(|v| v["date"] != today) {
            delay = delay.max(300);
        }
        sqlx::query(
            "UPDATE ai_daily_source SET last_error=$1,
             checked_at=CASE WHEN $1::text IS NULL THEN clock_timestamp() ELSE checked_at END,
             next_check=clock_timestamp()+$2::bigint*interval '1 second'",
        )
        .bind(error)
        .bind(delay)
        .execute(&mut *tx)
        .await
        .map_err(|_| DB)?;
    }
    tx.commit().await.map_err(|_| DB)?;
    // must-revalidate：失败保留数据库中最后一份，不能把未核验的旧缓存继续下发。
    if failed {
        return Ok(json!({"state":"failed","report":null}));
    }
    if report.as_ref().is_none_or(|v| v["date"] != today) {
        // 未出刊时的五分钟退避不延长上一期的缓存时效。
        return Ok(json!({"state":"pending","report":null}));
    }
    Ok(json!({"state":"ready","report":report}))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn sample() -> serde_json::Value {
        let item = json!({"id":null,"title":"一条资讯","summary":"摘要","source":{"name":"站点"},
            "links":{"aihot":null,"original":"https://example.org/1"}});
        json!({"schemaVersion":1, "report":{"date":"2026-12-24","lead":null,
            "generatedAt":"2026-12-24T00:00:00Z","windowStart":"2026-12-23T00:00:00Z",
            "windowEnd":"2026-12-24T00:00:00Z","links":{"aihot":"https://aihot.news/daily/2026-12-24"},
            "sections":[{"label":"工具","items":[item]}],"flashes":[], "highlights":[item]}})
    }

    #[test]
    fn same_news_has_one_bookmark_key_in_multiple_sections() {
        let report = parse(sample(), "2026-12-24").unwrap();
        let items = &report["items"];
        assert_eq!(items[0]["section"], "工具");
        assert_eq!(items[1]["section"], "今日看点");
        assert_eq!(items[0]["id"], items[1]["id"]);
        assert!(items[0]["id"].as_str().unwrap().len() >= 16);
        assert_eq!(items[0]["source"], "站点");
        assert_eq!(items[0]["original"], "https://example.org/1");
    }

    #[test]
    fn validate_issue_before_replacing_snapshot() {
        assert!(parse(sample(), "2026-12-23").is_err());
        let mut bad = sample();
        bad["report"]["sections"][0]["items"][0]["links"]["original"] = json!("javascript:wrong()");
        assert!(parse(bad, "2026-12-24").is_err());
        let mut empty = sample();
        empty["report"]["sections"] = json!([]);
        empty["report"]
            .as_object_mut()
            .unwrap()
            .remove("highlights");
        assert_eq!(parse(empty, "2026-12-24").unwrap()["items"], json!([]));
    }

    #[test]
    fn wait_for_source_and_rate_limits() {
        let mut headers = HeaderMap::new();
        headers.insert(
            header::CACHE_CONTROL,
            "public, must-revalidate, s-maxage=60".parse().unwrap(),
        );
        assert_eq!(cooldown(&headers, 304), 60);
        headers.insert(header::RETRY_AFTER, "900".parse().unwrap());
        assert_eq!(cooldown(&headers, 429), 900);
        assert_eq!(cooldown(&headers, 567), 3600);
    }

    #[tokio::test]
    #[ignore = "requires isolated aihelper_test"]
    async fn corrections_change_only_the_corresponding_issue() {
        let pool = sqlx::postgres::PgPoolOptions::new()
            .max_connections(1)
            .connect(&std::env::var("DATABASE_URL").unwrap())
            .await
            .unwrap();
        let db: String = sqlx::query_scalar("SELECT current_database()")
            .fetch_one(&pool)
            .await
            .unwrap();
        assert_eq!(db, "aihelper_test");
        // 独立临时表，快照永不触发真实网络请求。
        sqlx::raw_sql(
            "CREATE TEMP TABLE ai_daily_source (
            enabled boolean, issue_date date, report jsonb, etag text,
            next_check timestamptz, last_error text, checked_at timestamptz);
          INSERT INTO ai_daily_source (enabled,next_check) VALUES(false,'infinity');
          CREATE TEMP TABLE ai_daily_favorite (account_id bigint,item_id text,issue_date date,
            title text,source text,url text,original text,withdrawn boolean DEFAULT false);
          INSERT INTO ai_daily_favorite(account_id,item_id,issue_date,title)
            VALUES (1,'one','2026-12-24','旧标题'), (2,'two','2026-12-24','已撤稿'),
                   (2,'old','2026-12-23','上一期');",
        )
        .execute(&pool)
        .await
        .unwrap();
        assert_eq!(latest(&pool).await.unwrap()["state"], "disabled");
        let mut report = parse(sample(), "2026-12-24").unwrap();
        report["items"][0]["id"] = json!("one");
        let mut tx = pool.begin().await.unwrap();
        replace(&mut tx, &report, Some("tag".into())).await.unwrap();
        sqlx::query("UPDATE ai_daily_source SET enabled=true")
            .execute(&mut *tx)
            .await
            .unwrap();
        tx.commit().await.unwrap();
        let today: String =
            sqlx::query_scalar("SELECT (now() AT TIME ZONE 'Asia/Shanghai')::date::text")
                .fetch_one(&pool)
                .await
                .unwrap();
        sqlx::query("UPDATE ai_daily_source SET issue_date='2000-01-01', report=report||jsonb_build_object('date','2000-01-01')")
            .execute(&pool).await.unwrap();
        assert_eq!(
            latest(&pool).await.unwrap(),
            json!({"state":"pending","report":null})
        );
        report["date"] = json!(today);
        sqlx::query(
            "UPDATE ai_daily_source SET report=$1::jsonb,issue_date=($1::jsonb->>'date')::date",
        )
        .bind(report.to_string())
        .execute(&pool)
        .await
        .unwrap();
        assert_eq!(latest(&pool).await.unwrap()["report"], report);
        let saved: Vec<(String, bool)> =
            sqlx::query_as("SELECT title,withdrawn FROM ai_daily_favorite ORDER BY item_id")
                .fetch_all(&pool)
                .await
                .unwrap();
        assert_eq!(
            saved,
            [
                ("上一期".to_string(), false),
                ("一条资讯".to_string(), false),
                (String::new(), true)
            ]
        );
        sqlx::query("UPDATE ai_daily_source SET last_error='network'")
            .execute(&pool)
            .await
            .unwrap();
        assert_eq!(
            latest(&pool).await.unwrap(),
            json!({"state":"failed","report":null})
        );
    }
}
