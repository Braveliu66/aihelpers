use super::*;
use reqwest::{Client, RequestBuilder};
use sqlx::PgPool;
use std::{
    collections::{HashMap, HashSet},
    time::Duration,
};

const DB: &str = "campus_db";

struct Task<'a> {
    db: &'a PgPool,
    channel: Channel,
    lease: String,
    w: Window,
    gap: i32,
    client: Client,
}

impl Task<'_> {
    fn request(&self, page: usize) -> RequestBuilder {
        if let Some((dir, _)) = self.channel.directory() {
            let suffix = if page == 1 {
                String::new()
            } else {
                page.to_string()
            };
            return self.client.get(format!("{TODAY}/{dir}/list{suffix}.htm"));
        }
        let mut info = json!({"page":page,"pageSize":SIZE,"take":SIZE,"skip":(page-1)*SIZE,
            "dwmc":"","dwxzm":"","dwhym":"","lm1":"","lm2":"","lm3":"","lm4":"","lm5":"","lm6":""});
        let route = if self.channel == Channel::Fair {
            for k in ["xsxx", "zpksrq", "zpjsrq", "zpxq", "jbdd", "sfzt", "zplx"] {
                info[k] = json!("");
            }
            "getZczpList"
        } else {
            for k in [
                "zpxxmc",
                "gjc",
                "gzddm",
                "gzddshengm",
                "bkxlyq",
                "ssxlyq",
                "bsxlyq",
            ] {
                info[k] = json!("");
            }
            info["xxfl"] = json!(match self.channel {
                Channel::Job => 1,
                Channel::Internship => 2,
                Channel::Startup => 4,
                _ => unreachable!(),
            });
            "getZpxxList"
        };
        self.client
            .post(format!("{JOB}/{route}"))
            .form(&[("info", info.to_string())])
    }

    // 每次请求前检查授权和任务归属，不在等待学校时持有数据库连接。
    async fn check<'e>(&self, db: impl sqlx::PgExecutor<'e>) -> Result<()> {
        let n=sqlx::query("UPDATE campus.feed_source s SET heartbeat=now(),lease_until=now()+make_interval(secs=>s.request_gap+90)
          FROM campus.feed_access a WHERE a.channel=s.channel AND s.channel=$1 AND s.lease=$2::text::uuid
          AND a.permitted AND NOT s.paused AND a.starts=$3::text::date AND a.today=$4::text::date")
            .bind(self.channel.key()).bind(&self.lease).bind(self.w.start.to_string()).bind(self.w.end.to_string())
            .execute(db).await.map_err(|_|DB)?.rows_affected();
        if n == 1 {
            Ok(())
        } else {
            Err("authorization_changed")
        }
    }

    async fn collect<F, Fut>(&self, mut fetch: F) -> Result<()>
    where
        F: FnMut(RequestBuilder) -> Fut,
        Fut: Future<Output = Result<String>>,
    {
        // 列表仍需按页核对，置顶、专场举办日期均不能充当发布时间游标。
        let previous: Option<(i32, i32)> = sqlx::query_as(
            "SELECT last_page,list_total FROM campus.feed_access WHERE channel=$1 AND site='today'
             AND last_page IS NOT NULL AND list_total IS NOT NULL",
        )
        .bind(self.channel.key())
        .fetch_optional(self.db)
        .await
        .map_err(|_| DB)?;
        let mut gap = crate::RequestGap::new(Duration::from_secs(self.gap as u64));
        let mut last_page = 0;
        let mut seen = HashSet::new();
        let mut pages_seen = HashSet::new();
        let mut items = vec![];
        let mut expected = None;
        let mut count = 0;
        let mut n = 1;
        loop {
            gap.wait().await;
            self.check(self.db).await?;
            gap.started();
            let raw = fetch(self.request(n)).await?;
            let page = if self.channel.directory().is_some() {
                today(self.channel, &raw, &self.w, n)?
            } else {
                jobs(self.channel, &raw, &self.w, n)?
            };
            if page.pages > 10000
                || *expected.get_or_insert((page.pages, page.total)) != (page.pages, page.total)
                || !pages_seen.insert(page.keys.clone())
            {
                return Err("pagination_changed");
            }
            count += page.keys.len();
            if !page.items.is_empty() {
                last_page = n;
            }
            for item in page.items {
                if !seen.insert(item.key.clone()) {
                    continue;
                }
                items.push(item);
            }
            if n == page.pages {
                if count != page.total {
                    return Err("incomplete_list");
                }
                break;
            }
            // 今日工大按发布日期倒序。首次命中窗口后再跨两页核实边界，避免扫描历年归档。
            // 发布顺序不可靠的就业网始终扫描分页元数据。
            if let Some((last, total)) = previous {
                let extra = page
                    .total
                    .saturating_sub(total as usize)
                    .div_ceil(page.keys.len());
                if n >= last as usize + extra + 2 && n >= last_page + 2 {
                    break;
                }
            } else if self.channel.directory().is_some() && last_page > 0 && n >= last_page + 2 {
                break;
            }
            n += 1;
        }
        // 列表分页核对完成后才移除下架项。中途超时不能误删上次快照。
        let mut tx = self.db.begin().await.map_err(|_| DB)?;
        self.check(&mut *tx).await?;
        sqlx::query(
            "DELETE FROM campus.feed_article WHERE channel=$1 AND NOT (external_id=ANY($2))",
        )
        .bind(self.channel.key())
        .bind(seen.into_iter().collect::<Vec<_>>())
        .execute(&mut *tx)
        .await
        .map_err(|_| DB)?;
        tx.commit().await.map_err(|_| DB)?;
        if self.channel.directory().is_none() {
            let today = self.w.end.to_string();
            items.sort_by_key(|a| active_until(&a.facts).is_some_and(|d| d < today));
        }
        let total = expected.ok_or("pagination")?.1;
        println!("{} list_requests={n}", self.channel.key());
        self.enrich(items, last_page, total, &mut fetch, gap).await
    }

    async fn enrich<F, Fut>(
        &self,
        items: Vec<Article>,
        last_page: usize,
        total: usize,
        fetch: &mut F,
        mut gap: crate::RequestGap,
    ) -> Result<()>
    where
        F: FnMut(RequestBuilder) -> Fut,
        Fut: Future<Output = Result<String>>,
    {
        use sha2::{Digest, Sha256};
        let known: HashMap<String, String> = sqlx::query_as(
            "SELECT external_id,list_hash FROM campus.feed_article WHERE channel=$1
           AND expires>now() AND list_hash IS NOT NULL AND detail_checked>now()-interval '14 days'",
        )
        .bind(self.channel.key())
        .fetch_all(self.db)
        .await
        .map_err(|_| DB)?
        .into_iter()
        .collect();
        let mut reused = Vec::new();
        let mut rows = vec![];
        let mut failures = 0;
        let mut first_error = None;
        let mut calls = 0;
        let (mut added, mut changed) = (0, 0);
        for mut a in items {
            let hash = format!(
                "{:x}",
                Sha256::digest(
                    json!([
                        a.title,
                        a.published,
                        a.link,
                        a.publisher,
                        a.summary,
                        a.facts
                    ])
                    .to_string()
                )
            );
            if known.get(&a.key) == Some(&hash) {
                reused.push(a.key);
                continue;
            }
            gap.wait().await;
            self.check(self.db).await?;
            let result = if self.channel == Channel::Notice && a.key == "224273" {
                Ok(false)
            } else {
                calls += 1;
                let today = self.channel.directory().is_some();
                let req = if today {
                    self.client.get(&a.link)
                } else {
                    let (route, id) = if self.channel == Channel::Fair {
                        ("getZczphXqAndSetLlcsById", "zczphid")
                    } else {
                        ("getZpxxXqAndSetLlcsById", "zpxxid")
                    };
                    self.client
                        .post(format!("{JOB}/{route}"))
                        .form(&[("info", json!({(id):a.key}).to_string())])
                };
                gap.started();
                match fetch(req).await {
                    Ok(raw) if today => detail(&mut a, &raw),
                    Ok(raw) => employment_detail(self.channel, &mut a, &raw),
                    Err("restricted") => Ok(false),
                    Err(e) => Err(e),
                }
            };
            match result {
                Ok(false) => {
                    sqlx::query("DELETE FROM campus.feed_article a USING campus.feed_source s WHERE a.channel=s.channel AND a.channel=$1 AND a.external_id=$2 AND s.lease=$3::text::uuid AND s.enabled AND NOT s.paused")
                    .bind(self.channel.key()).bind(&a.key).bind(&self.lease).execute(self.db).await.map_err(|_|DB)?;
                    continue;
                }
                Err(e) => {
                    first_error.get_or_insert(e);
                    failures += 1;
                }
                Ok(true) => {}
            }
            rows.push(json!({"external_id":a.key,"published":a.published,"title":a.title,"link":a.link,
              "publisher":a.publisher,"summary":a.summary,"body":a.body,"facts":a.facts,"active_until":active_until(&a.facts),
              "list_hash":result.is_ok().then_some(hash)}));
            // 先提交已核实的小批次。后面的请求超时不应让已解析正文一直不可见。
            if rows.len() == 10 {
                let (new, updated) = self.save(std::mem::take(&mut rows), &[], None).await?;
                added += new;
                changed += updated;
            }
        }
        let (new, updated) = self
            .save(rows, &reused, Some((last_page, total, first_error)))
            .await?;
        added += new;
        changed += updated;
        println!(
            "{} detail_requests={calls} reused={} added={added} changed={changed} failed={failures}",
            self.channel.key(),
            reused.len()
        );
        sqlx::query("UPDATE campus.feed_run SET failed=$2 WHERE lease=$1::text::uuid")
            .bind(&self.lease)
            .bind(failures)
            .execute(self.db)
            .await
            .map_err(|_| DB)?;
        first_error.map_or(Ok(()), Err)
    }

    async fn save(
        &self,
        rows: Vec<Value>,
        reused: &[String],
        finish: Option<(usize, usize, Option<&str>)>,
    ) -> Result<(i64, i64)> {
        let mut tx = self.db.begin().await.map_err(|_| DB)?;
        if let Some((last_page, total, error)) = finish {
            let ok=sqlx::query("UPDATE campus.feed_source s SET checked_at=CASE WHEN $7::text IS NULL THEN now() ELSE s.checked_at END,heartbeat=now(),
            last_error=$7,lease=NULL,lease_until=NULL,last_page=$5,list_total=$6
            FROM campus.feed_access a WHERE s.channel=a.channel AND s.channel=$1 AND s.lease=$2::text::uuid
            AND a.permitted AND NOT s.paused AND a.starts=$3::text::date AND a.today=$4::text::date")
            .bind(self.channel.key()).bind(&self.lease).bind(self.w.start.to_string()).bind(self.w.end.to_string())
            .bind(last_page as i32).bind(total as i32).bind(error)
            .execute(&mut *tx).await.map_err(|_|DB)?.rows_affected();
            if ok != 1 {
                return Err("authorization_changed");
            }
        } else {
            self.check(&mut *tx).await?;
        }
        if !reused.is_empty() {
            sqlx::query("UPDATE campus.feed_article SET verified=now() WHERE channel=$1 AND external_id=ANY($2)")
            .bind(self.channel.key()).bind(reused).execute(&mut *tx).await.map_err(|_|DB)?;
        }
        let counts: (i64, i64) = sqlx::query_as(include_str!("upsert.sql"))
            .bind(self.channel.key())
            .bind(Value::Array(rows).to_string())
            .fetch_one(&mut *tx)
            .await
            .map_err(|_| DB)?;
        if finish.is_some() {
            sqlx::query("UPDATE campus.feed_source SET had_items=EXISTS(SELECT FROM campus.feed_visible WHERE channel=$1)
            WHERE channel=$1").bind(self.channel.key()).execute(&mut *tx).await.map_err(|_|DB)?;
        }
        sqlx::query("UPDATE campus.feed_run SET added=added+$2,changed=changed+$3 WHERE lease=$1::text::uuid")
            .bind(&self.lease).bind(counts.0).bind(counts.1).execute(&mut *tx).await.map_err(|_|DB)?;
        tx.commit().await.map_err(|_| DB)?;
        Ok(counts)
    }
}

// 校方部分分页和详情由同路径的动态页面提供。不得借跳转改变主机、文章或附带票据。
pub(super) fn same_page(from: &Url, to: &Url) -> bool {
    from.origin().ascii_serialization() == TODAY
        && from
            .as_str()
            .strip_suffix(".htm")
            .is_some_and(|prefix| to.as_str() == format!("{prefix}.psp"))
}

async fn reserve<'e>(
    db: impl sqlx::PgExecutor<'e>,
    channel: Channel,
) -> Result<Option<(String, String, i32)>> {
    // 领取时即预约下一整点。失败或重启不重复同一轮，慢栏目不推迟后面的整点。
    sqlx::query_as(
        "UPDATE campus.feed_source s SET attempt=now(),heartbeat=now(),lease=uuidv7(),lease_until=now()+interval '90 seconds',
           next_check=campus.feed_slot(date_trunc('hour',now(),'Asia/Shanghai')+interval '1 hour')
         FROM campus.feed_access a
         WHERE s.channel=$1 AND s.channel=a.channel AND a.permitted AND s.enabled AND NOT s.paused AND s.next_check<=now()
          AND (s.lease IS NULL OR s.lease_until<=now())
         RETURNING s.lease::text,a.today::text,s.request_gap")
        .bind(channel.key()).fetch_optional(db).await.map_err(|_|DB)
}

async fn claim(db: &PgPool, channel: Channel) -> Result<Option<Task<'_>>> {
    let Some((lease, today, gap)) = reserve(db, channel).await? else {
        return Ok(None);
    };
    // 每栏复用匿名 HTTPS 连接池，不启动浏览器、不加载教务会话，不自动重试。
    let client = Client::builder()
        .https_only(true)
        .no_proxy()
        .referer(false)
        .retry(reqwest::retry::never())
        .timeout(Duration::from_secs(25))
        .redirect(reqwest::redirect::Policy::custom(|attempt| {
            if let [from] = attempt.previous()
                && same_page(from, attempt.url())
            {
                attempt.follow()
            } else {
                attempt.stop()
            }
        }))
        .build()
        .map_err(|_| "http_client")?;
    Ok(Some(Task {
        db,
        channel,
        lease,
        w: Window::new(&today)?,
        gap,
        client,
    }))
}

async fn fetch(request: RequestBuilder, origin: &str) -> Result<String> {
    let (client, request) = request.build_split();
    let request = request.map_err(|_| "network")?;
    let url = request.url();
    if url.origin().ascii_serialization() != origin
        || !url.username().is_empty()
        || url.password().is_some()
        || request.headers().contains_key(reqwest::header::COOKIE)
        || request
            .headers()
            .contains_key(reqwest::header::AUTHORIZATION)
    {
        return Err("authorization_changed");
    }
    let mut response = client.execute(request).await.map_err(|_| "network")?;
    match response.status().as_u16() {
        200 => {}
        301 | 302 | 303 | 307 | 308 | 401 | 403 => return Err("restricted"),
        _ => return Err("http_status"),
    }
    let mut bytes = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|_| "network")? {
        if bytes.len() + chunk.len() > 4 * 1024 * 1024 {
            return Err("oversize");
        }
        bytes.extend_from_slice(&chunk);
    }
    String::from_utf8(bytes).map_err(|_| "encoding")
}

async fn cleanup(db: &PgPool) -> Result<()> {
    sqlx::query("DELETE FROM campus.feed_article WHERE expires<=now()")
        .execute(db)
        .await
        .map_err(|_| DB)?;
    Ok(())
}

async fn refresh_due(
    db: &PgPool,
    channel: Channel,
    deadline: tokio::time::Instant,
) -> Result<bool> {
    let Some(task) = claim(db, channel).await? else {
        return Ok(false);
    };
    let start = std::time::Instant::now();
    sqlx::query(
        "INSERT INTO campus.feed_run(lease,channel,started) VALUES($1::text::uuid,$2,now())",
    )
    .bind(&task.lease)
    .bind(channel.key())
    .execute(db)
    .await
    .map_err(|_| DB)?;
    let origin = if channel.directory().is_some() {
        TODAY
    } else {
        JOB_ORIGIN
    };
    let outcome = tokio::time::timeout_at(deadline, task.collect(|request| fetch(request, origin)))
        .await
        .unwrap_or(Err("collection_window_closed"));
    sqlx::query("UPDATE campus.feed_run SET finished=now(),error=$2 WHERE lease=$1::text::uuid")
        .bind(&task.lease)
        .bind(outcome.as_ref().err())
        .execute(db)
        .await
        .map_err(|_| DB)?;
    if let Err(e) = outcome {
        sqlx::query(
            "UPDATE campus.feed_source SET lease=NULL,lease_until=NULL,last_error=$3
            WHERE channel=$1 AND lease=$2::text::uuid",
        )
        .bind(channel.key())
        .bind(&task.lease)
        .bind(e)
        .execute(db)
        .await
        .map_err(|_| DB)?;
        return Err(e);
    }
    println!(
        "{} elapsed_ms={}",
        channel.key(),
        start.elapsed().as_millis()
    );
    Ok(true)
}

pub async fn refresh(db: &PgPool, channels: &[Channel]) -> Result<bool> {
    // 整轮只检查一次启动时段，让 20:00 的八个栏目仍能串行完成，最迟 21:00 停止。
    let start = tokio::time::Instant::now();
    let remaining: Option<i64> = sqlx::query_scalar(
        "SELECT floor(extract(epoch FROM (
             (((now() AT TIME ZONE 'Asia/Shanghai')::date + time '21:00') AT TIME ZONE 'Asia/Shanghai') - now()
         )))::bigint WHERE campus.feed_slot(now())<=now()",
    )
    .fetch_optional(db)
    .await
    .map_err(|_| DB)?;
    let Some(seconds) = remaining else {
        return Ok(false);
    };
    let deadline = start + Duration::from_secs(seconds as u64);
    let mut updated = false;
    let mut failed = None;
    for &channel in channels {
        if tokio::time::Instant::now() >= deadline {
            break;
        }
        match refresh_due(db, channel, deadline).await {
            Ok(changed) => updated |= changed,
            Err(e) => {
                eprintln!("campus {} {e}", channel.key());
                failed = Some(e);
            }
        }
    }
    failed.map_or(Ok(updated), Err)
}

pub async fn run(db: PgPool) {
    if std::env::var("YOUPU_CAMPUS_WORKER").as_deref() == Ok("1") {
        let pool = db.clone();
        tokio::spawn(async move {
            loop {
                if let Err(e) = refresh(&pool, &CHANNELS).await {
                    eprintln!("campus {e}");
                }
                let utc = std::time::UNIX_EPOCH
                    .elapsed()
                    .unwrap_or_default()
                    .as_secs();
                tokio::time::sleep(Duration::from_secs(60 - utc % 60)).await;
            }
        });
    }
    loop {
        let delay = match cleanup(&db).await {
            Ok(()) => {
                let utc = std::time::UNIX_EPOCH
                    .elapsed()
                    .unwrap_or_default()
                    .as_secs();
                86400 - (utc + 8 * 3600) % 86400
            }
            Err(e) => {
                eprintln!("campus cleanup {e}");
                60
            }
        };
        tokio::time::sleep(Duration::from_secs(delay)).await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    #[ignore = "isolated aihelper_test"]
    async fn public_feed_runs_hourly_in_beijing_and_skips_nights() {
        let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
            .await
            .unwrap();
        assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
        crate::sync::init(&db).await.unwrap();
        // 空栏目也会走工作进程和 CLI 共用的时段查询，不发起校方请求。
        assert!(!refresh(&db, &[]).await.unwrap());
        let mut tx = db.begin().await.unwrap();
        sqlx::query("SET LOCAL TIME ZONE 'America/New_York'")
            .execute(&mut *tx)
            .await
            .unwrap();
        for (at, expected, due) in [
            ("00:00", "2026-12-31 08:00", false),
            ("07:59:59", "2026-12-31 08:00", false),
            ("08:00", "2026-12-31 08:00", true),
            ("12:43", "2026-12-31 12:00", true),
            ("19:59:59", "2026-12-31 19:00", true),
            ("20:00:59", "2026-12-31 20:00", true),
            ("20:01", "2027-01-01 08:00", false),
            ("23:59:59", "2027-01-01 08:00", false),
        ] {
            let result: (String, bool) = sqlx::query_as(
                "SELECT to_char(campus.feed_slot(t) AT TIME ZONE 'Asia/Shanghai','YYYY-MM-DD HH24:MI'),
                        campus.feed_slot(t)<=t FROM (SELECT $1::text::timestamptz t) clock",
            )
            .bind(format!("2026-12-31 {at}+08"))
            .fetch_one(&mut *tx)
            .await
            .unwrap();
            assert_eq!(result, (expected.into(), due), "{at}");
        }
        let hours: Vec<(i32, i32)> = sqlx::query_as(
            "SELECT extract(hour FROM t AT TIME ZONE 'Asia/Shanghai')::int,
                    extract(epoch FROM (campus.feed_slot(t+interval '1 hour')-t))::int/3600
             FROM generate_series(timestamptz '2026-12-31 00:00+08',timestamptz '2026-12-31 23:00+08',
                  interval '1 hour') t WHERE campus.feed_slot(t)=t ORDER BY t",
        )
        .fetch_all(&mut *tx)
        .await
        .unwrap();
        let mut expected: Vec<_> = (8..20).map(|hour| (hour, 1)).collect();
        expected.push((20, 12));
        assert_eq!(hours, expected);
    }

    #[tokio::test]
    #[ignore = "isolated aihelper_test"]
    async fn public_feed_requires_only_due_enabled_sources() {
        let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
            .await
            .unwrap();
        assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
        crate::sync::init(&db).await.unwrap();
        let mut tx = db.begin().await.unwrap();
        // 正算过期零点与反推七个月的边界必须在月末和闰日同时成立。
        let consistent:bool=sqlx::query_scalar("SELECT bool_and(
            (expiry::date-interval '7 months')::date>published AND
            ((expiry::date-1)-interval '7 months')::date<=published)
            FROM (SELECT d::date published,campus.feed_expiry(d::date) AT TIME ZONE 'Asia/Shanghai' expiry
                FROM generate_series(timestamp '2023-01-01',timestamp '2027-12-31',interval '1 day') d) dates")
            .fetch_one(&mut *tx).await.unwrap();
        assert!(consistent);
        sqlx::raw_sql(
            "UPDATE campus.feed_term SET starts='2000-01-01',ends='2001-01-01';
            UPDATE campus.feed_source SET enabled=true,allowed_until=NULL,
              approval=NULL,paused=false,next_check=now()-interval '1 minute',lease=NULL,lease_until=NULL",
        )
        .execute(&mut *tx)
        .await
        .unwrap();
        // 不插入任何账号。暂停、未到期和停用均不能被领取。
        sqlx::raw_sql(
            "UPDATE campus.feed_source SET paused=true WHERE channel='job';
             UPDATE campus.feed_source SET next_check=now()+interval '1 day' WHERE channel='lecture';
             UPDATE campus.feed_source SET enabled=false WHERE channel='notice'",
        )
        .execute(&mut *tx)
        .await
        .unwrap();
        for channel in [Channel::Job, Channel::Lecture, Channel::Notice] {
            assert!(reserve(&mut *tx, channel).await.unwrap().is_none());
        }
        sqlx::query("UPDATE campus.feed_source SET enabled=true,paused=false,next_check=now()")
            .execute(&mut *tx)
            .await
            .unwrap();
        for channel in CHANNELS {
            assert!(reserve(&mut *tx, channel).await.unwrap().is_some());
            assert!(reserve(&mut *tx, channel).await.unwrap().is_none());
        }
    }

    #[tokio::test]
    async fn response_is_available_before_next_request_slot() {
        let server = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}/", server.local_addr().unwrap());

        let server = tokio::spawn(async move {
            use tokio::io::{AsyncReadExt, AsyncWriteExt};
            let mut readers = tokio::task::JoinSet::new();
            let mut completed = 0;
            loop {
                tokio::select! {
                    client=server.accept()=>{
                        let (mut conn,_)=client.unwrap();
                        readers.spawn(async move{
                            let mut buf=[0u8;4096];
                            let n=conn.read(&mut buf).await.unwrap();
                            if n==0 {return false}
                            let request=String::from_utf8_lossy(&buf[..n]).to_ascii_lowercase();
                            if request.starts_with("post /job ") {
                                assert!(request.contains("application/x-www-form-urlencoded"));
                            } else if request.starts_with("get /restricted ") {
                                conn.write_all(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").await.unwrap();
                                return true
                            } else { assert!(request.starts_with("get /public ")); }
                            assert!(!request.contains("cookie:"));
                            assert!(!request.contains("authorization:"));
                            conn.write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok").await.unwrap();
                            true
                        });
                    }
                    Some(result)=readers.join_next(),if !readers.is_empty()=>if result.unwrap(){completed+=1; if completed==3{break}}
                }
            }
        });
        let origin = url.trim_end_matches('/');
        let req = Client::builder()
            .no_proxy()
            .build()
            .unwrap()
            .get(format!("{origin}/public"));
        let mut gap = crate::RequestGap::new(Duration::from_secs(2));
        gap.before_request().await;
        let result = tokio::time::timeout(Duration::from_millis(800), fetch(req, origin)).await;
        assert_eq!(result.unwrap().unwrap(), "ok");
        assert!(
            tokio::time::timeout(Duration::from_millis(10), gap.wait())
                .await
                .is_err()
        );
        gap.next = tokio::time::Instant::now() - Duration::from_secs(1);
        tokio::time::timeout(Duration::from_millis(10), gap.wait())
            .await
            .unwrap();
        let client = Client::builder().no_proxy().build().unwrap();
        let form = client
            .post(format!("{origin}/job"))
            .form(&[("info", "公开职位")]);
        assert_eq!(fetch(form, origin).await.unwrap(), "ok");
        let restricted = client.get(format!("{origin}/restricted"));
        assert_eq!(fetch(restricted, origin).await, Err("restricted"));
        assert_eq!(
            fetch(client.get("https://example.invalid/"), origin).await,
            Err("authorization_changed")
        );
        for header in [reqwest::header::COOKIE, reqwest::header::AUTHORIZATION] {
            let request = client
                .get(format!("{origin}/public"))
                .header(header, "private");
            assert_eq!(fetch(request, origin).await, Err("authorization_changed"));
        }
        server.await.unwrap();
    }

    #[test]
    fn dynamic_page_stays_on_original_article() {
        let from = Url::parse("https://today.hitwh.edu.cn/1024/list11.htm").unwrap();
        assert!(same_page(&from, &from.join("list11.psp").unwrap()));
        for bad in [
            "list12.psp",
            "list11.psp?x=1",
            "list11.psp#x",
            "http://today.hitwh.edu.cn/1024/list11.psp",
            "https://other.example/1024/list11.psp",
        ] {
            assert!(!same_page(&from, &from.join(bad).unwrap()));
        }
    }
    #[tokio::test]
    #[ignore = "requires isolated aihelper_test"]
    async fn exclusive_refresh_out_of_order_pages_versions_and_revocation() {
        let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
            .await
            .unwrap();
        assert_eq!(
            sqlx::query_scalar::<_, String>("SELECT current_database()")
                .fetch_one(&db)
                .await
                .unwrap(),
            "aihelper_test"
        );
        crate::sync::init(&db).await.unwrap();
        let complete = json!({"speaker":["老师"],"eventDate":"2026-12-01","eventTime":["九时"],
            "meetingUrl":"https://meeting.example/","deadline":"2026-12-25","requirements":["本科"],
            "positions":["工程师"],"degrees":["本科"],"location":"山东"});
        for channel in CHANNELS {
            let (fallback,with_fields):(bool,bool)=sqlx::query_as(
                "SELECT campus.needs_body($1,NULL,'{}'), campus.needs_body($1,'单位',$2::text::jsonb)")
                .bind(channel.key()).bind(complete.to_string()).fetch_one(&db).await.unwrap();
            assert!(fallback);
            assert_eq!(with_fields, channel == Channel::Notice);
        }
        let c = Channel::Fair;
        assert!(claim(&db, c).await.unwrap().is_none());
        sqlx::raw_sql(
            "UPDATE campus.feed_term SET starts=(now() AT TIME ZONE 'Asia/Shanghai')::date-20,
          ends=(now() AT TIME ZONE 'Asia/Shanghai')::date+1;
          UPDATE campus.feed_source SET enabled=true, next_check=now()-interval '3 days' WHERE channel='fair'",
        )
        .execute(&db)
        .await
        .unwrap();
        sqlx::query("UPDATE campus.feed_source SET paused=true WHERE channel='fair'")
            .execute(&db)
            .await
            .unwrap();
        assert!(claim(&db, c).await.unwrap().is_none());
        sqlx::query("UPDATE campus.feed_source SET paused=false WHERE channel='fair'")
            .execute(&db)
            .await
            .unwrap();
        let (a, b) = tokio::join!(claim(&db, c), claim(&db, c));
        let (a, b) = (a.unwrap(), b.unwrap());
        assert_ne!(a.is_some(), b.is_some());
        let task = a.or(b).unwrap();
        let day = task.w.end.to_string();
        let page1: Vec<_> = (0..10)
            .map(|i| json!({"id":i.to_string(),"fbsj":"2000-01-01"}))
            .collect();
        let responses = [
            json!({"isSuccess":true,"module":{"total":12,"data":page1}}),
            json!({"isSuccess":true,"module":{"total":12,"data":[
              {"id":"aa","fbsj":day,"zczphmc":"招聘"},{"id":"aa","fbsj":day,"zczphmc":"招聘"}]}}),
        ];
        let mut it = responses.iter();
        task.collect(|req| {
            let req = req.build().unwrap();
            let path = req.url().path();
            let raw = if path.ends_with("getZczpList") {
                it.next().unwrap().to_string()
            } else {
                assert!(path.ends_with("getZczphXqAndSetLlcsById"));
                json!({"isSuccess":true,"module":{"zczphxx":{"fbsj":day,"zczphmc":"招聘"},"zpyq":"<p>公开正文</p>"}})
                    .to_string()
            };
            std::future::ready(Ok(raw))
        })
        .await
        .unwrap();
        assert!(claim(&db, c).await.unwrap().is_none());
        let text: String =
            sqlx::query_scalar("SELECT body FROM campus.feed_article WHERE channel='fair'")
                .fetch_one(&db)
                .await
                .unwrap();
        assert_eq!(text, "公开正文");
        let next_slot: bool = sqlx::query_scalar(
            "SELECT next_check>attempt AND next_check=campus.feed_slot(date_trunc('hour',attempt,'Asia/Shanghai')+interval '1 hour')
             FROM campus.feed_access WHERE channel='fair'",
        )
        .fetch_one(&db)
        .await
        .unwrap();
        assert!(next_slot);
        let revision = || {
            sqlx::query_scalar::<_, i32>(
                "SELECT revision FROM campus.feed_visible WHERE channel='fair'",
            )
            .fetch_one(&db)
        };
        assert_eq!(revision().await.unwrap(), 1);
        for (name, expected) in [("招聘", 1), ("招聘变更", 2)] {
            sqlx::query("UPDATE campus.feed_source SET next_check=now() WHERE channel='fair'")
                .execute(&db)
                .await
                .unwrap();
            let task = claim(&db, c).await.unwrap().unwrap();
            let page = json!({"isSuccess":true,"module":{"total":1,"data":[{"id":"aa","fbsj":day,"zczphmc":name}]}});
            task.collect(|r| {
                std::future::ready(Ok(
                    if r.build().unwrap().url().path().ends_with("getZczpList") {
                        page.to_string()
                    } else {
                        json!({"isSuccess":true,"module":{"zczphxx":{"fbsj":day,"zczphmc":name}}})
                            .to_string()
                    },
                ))
            })
            .await
            .unwrap();
            assert_eq!(revision().await.unwrap(), expected);
        }
        sqlx::query("UPDATE campus.feed_source SET next_check=now() WHERE channel='fair'")
            .execute(&db)
            .await
            .unwrap();
        let task = claim(&db, c).await.unwrap().unwrap();
        let mut it = responses.iter().take(1);
        assert!(
            task.collect(|_| std::future::ready(it.next().map(|r| r.to_string()).ok_or("timeout")))
                .await
                .is_err()
        );
        assert_eq!(revision().await.unwrap(), 2);
        let original:bool=sqlx::query_scalar("UPDATE campus.feed_article SET published=published+interval '1 month' WHERE channel='fair'
             RETURNING published::date=$1::date AND expires=campus.feed_expiry($1::date)")
            .bind(&day).fetch_one(&db).await.unwrap();
        assert!(original);
        task.collect(|_| {
            std::future::ready(Ok(
                json!({"isSuccess":true,"module":{"total":0,"data":[]}}).to_string()
            ))
        })
        .await
        .unwrap();
        assert_eq!(
            sqlx::query_scalar::<_, i64>(
                "SELECT count(*) FROM campus.feed_visible WHERE channel='fair'"
            )
            .fetch_one(&db)
            .await
            .unwrap(),
            0
        );
        sqlx::query("UPDATE campus.feed_source SET next_check=now() WHERE channel='fair'")
            .execute(&db)
            .await
            .unwrap();
        let task = claim(&db, c).await.unwrap().unwrap();
        sqlx::query("INSERT INTO campus.feed_article(school,site,channel,external_id,published,title,link,facts)
            SELECT school,site,channel,'disable-me',today,'招聘','https://example.invalid/','{}' FROM campus.feed_access WHERE channel='fair'")
            .execute(&db).await.unwrap();
        sqlx::query("UPDATE campus.feed_source SET enabled=false WHERE channel='fair'")
            .execute(&db)
            .await
            .unwrap();
        assert!(task.save(vec![], &[], Some((0, 0, None))).await.is_err());
        assert_eq!(
            sqlx::query_scalar::<_, i64>(
                "SELECT count(*) FROM campus.feed_article WHERE channel='fair'"
            )
            .fetch_one(&db)
            .await
            .unwrap(),
            0
        );
        incremental_notices(&db, &day).await;
    }

    async fn incremental_notices(db: &PgPool, day: &str) {
        sqlx::query("UPDATE campus.feed_source SET enabled=true WHERE channel='notice'")
            .execute(db)
            .await
            .unwrap();
        for expected in [5, 4] {
            sqlx::query("UPDATE campus.feed_source SET next_check=now() WHERE channel='notice'")
                .execute(db)
                .await
                .unwrap();
            let task = claim(db, Channel::Notice).await.unwrap().unwrap();
            let mut requests = 0;
            task.collect(|r|{
                requests+=1;
                let req=r.build().unwrap();
                let path=req.url().path();
                let html=if path.ends_with("page.htm"){
                    assert!(path.ends_with("c1024a2/page.htm"));
                    format!("<div class='article_author'>来源：学校 发布时间：{day}</div><div class='wp_articlecontent'><p>讲座时间：明日</p></div>")
                }else{
                    let n=requests;
                    let d=if n==2{day}else{"2000-01-01"};
                    format!("<div class='list_list_wrap'><li><a href='/2026/1201/c1024a{n}/page.htm'>通知</a>
                        <span class='news-time2'>{d}</span></li></div><em class='curr_page'>{n}</em>
                        <em class='all_pages'>5</em><em class='all_count'>5</em>")
                };
                std::future::ready(Ok(html))
            }).await.unwrap();
            assert_eq!(requests, expected);
        }
        sqlx::query("UPDATE campus.feed_source SET next_check=now() WHERE channel='notice'")
            .execute(db)
            .await
            .unwrap();
        let task = claim(db, Channel::Notice).await.unwrap().unwrap();
        let item = Article {
            channel: Channel::Notice,
            body: None,
            key: "3".into(),
            published: day.into(),
            title: "公开列表标题".into(),
            link: "https://today.hitwh.edu.cn/2026/1201/c1024a3/page.htm".into(),
            publisher: None,
            summary: None,
            facts: json!({}),
        };
        let mut batch = vec![item.clone()];
        for n in 4..=13 {
            batch.push(Article {
                key: n.to_string(),
                link: format!("https://today.hitwh.edu.cn/2026/1201/c1024a{n}/page.htm"),
                ..item.clone()
            });
        }
        let mut requests = 0;
        let failure = task
            .enrich(batch, 1, 11, &mut |_| {
                requests+=1;
                let index=requests;
                async move {
                    if index==11 {
                        let count:i64=sqlx::query_scalar("SELECT count(*) FROM campus.feed_article WHERE external_id='3' AND channel='notice'").fetch_one(db).await.unwrap();
                        assert_eq!(count,1);
                    }
                    Ok("<html>模板变化</html>".into())
                }
            }, crate::RequestGap::new(Duration::ZERO))
            .await;
        assert_eq!(failure, Err("detail_format"));
        assert!(sqlx::query_scalar::<_,bool>("SELECT title='公开列表标题' AND link LIKE 'https://today.hitwh.edu.cn/%' AND summary IS NULL AND detail_checked IS NULL AND expires=campus.feed_expiry(published::date) FROM campus.feed_visible WHERE external_id='3'").fetch_one(db).await.unwrap());
        sqlx::query("UPDATE campus.feed_term SET starts='2001-01-01',ends='2001-02-01'")
            .execute(db)
            .await
            .unwrap();
        sqlx::query("UPDATE campus.feed_article SET verified=now()-interval '4 days' WHERE channel='notice'").execute(db).await.unwrap();
        assert_eq!(
            sqlx::query_scalar::<_, i64>(
                "SELECT count(*) FROM campus.feed_visible WHERE channel='notice'"
            )
            .fetch_one(db)
            .await
            .unwrap(),
            12
        );
        sqlx::query("UPDATE campus.feed_article SET published=now()-interval '8 months' WHERE channel='notice' AND external_id<>'2'").execute(db).await.unwrap();
        cleanup(db).await.unwrap();
        let retained: Vec<String> = sqlx::query_scalar(
            "SELECT external_id FROM campus.feed_article WHERE channel='notice'",
        )
        .fetch_all(db)
        .await
        .unwrap();
        assert_eq!(retained, ["2"]);
        sqlx::query("UPDATE campus.feed_source SET enabled=false WHERE channel='notice'")
            .execute(db)
            .await
            .unwrap();
    }
}
