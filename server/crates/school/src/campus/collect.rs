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
    permit: Option<(String, i64)>,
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
        let (profile, revision) = self
            .permit
            .as_ref()
            .map(|(id, rev)| (Some(id), *rev))
            .unwrap_or_default();
        let n=sqlx::query("UPDATE campus.feed_source s SET lease_until=now()+make_interval(secs=>s.request_gap+90)
          FROM campus.feed_access a WHERE a.channel=s.channel AND s.channel=$1 AND s.lease=$2::text::uuid
          AND a.permitted AND a.starts=$3::text::date AND a.today=$4::text::date
          AND ($5::text IS NULL OR EXISTS(SELECT FROM management.public_collector WHERE profile=$5::text::uuid AND revision=$6 AND state='enabled'))")
            .bind(self.channel.key()).bind(&self.lease).bind(self.w.start.to_string()).bind(self.w.end.to_string())
            .bind(profile).bind(revision).execute(db).await.map_err(|_|DB)?.rows_affected();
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
             AND success_term=starts AND last_page IS NOT NULL AND list_total IS NOT NULL",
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
            // 今日工大按发布日期倒序。首次命中本学期后再跨两页核实边界，避免扫描历年归档。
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
        let known: HashMap<String,String>=sqlx::query_as(
          "SELECT external_id,list_hash FROM campus.feed_article WHERE channel=$1 AND term_start=$2::text::date
           AND expires>now() AND list_hash IS NOT NULL AND detail_checked>now()-interval '14 days'")
            .bind(self.channel.key()).bind(self.w.start.to_string()).fetch_all(self.db).await.map_err(|_|DB)?.into_iter().collect();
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
                    sqlx::query("DELETE FROM campus.feed_article a USING campus.feed_source s WHERE a.channel=s.channel AND a.channel=$1 AND a.external_id=$2 AND s.lease=$3::text::uuid")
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
        if let Some((id, revision)) = &self.permit {
            sqlx::query("SELECT FROM management.public_collector WHERE profile=$1::text::uuid AND revision=$2 AND state='enabled' FOR SHARE")
                .bind(id).bind(revision).fetch_optional(&mut *tx).await.map_err(|_|DB)?.ok_or("authorization_changed")?;
        }
        if let Some((last_page, total, error)) = finish {
            let ok=sqlx::query("UPDATE campus.feed_source s SET checked_at=now(),success_term=a.starts,
            last_error=$7,lease=NULL,lease_until=NULL,last_page=$5,list_total=$6
            FROM campus.feed_access a WHERE s.channel=a.channel AND s.channel=$1 AND s.lease=$2::text::uuid
            AND a.permitted AND a.starts=$3::text::date AND a.today=$4::text::date")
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

async fn claim(db: &PgPool, channel: Channel) -> Result<Option<Task<'_>>> {
    // 每日任务按北京自然日排期，避免今天的耗时导致明天同一时刻尚未到期。
    let row:Option<(String,String,String,String,i32)>=sqlx::query_as(
        "UPDATE campus.feed_source s SET attempt=now(),lease=uuidv7(),lease_until=now()+interval '90 seconds',
           next_check=CASE WHEN s.min_interval=interval '1 day'
             THEN ((a.today+1)+time '08:00') AT TIME ZONE 'Asia/Shanghai'
             ELSE now()+s.min_interval END FROM campus.feed_access a
         WHERE s.channel=$1 AND s.channel=a.channel AND a.permitted AND s.enabled AND NOT s.paused AND s.next_check<=now()
          AND (s.lease IS NULL OR s.lease_until<=now())
         RETURNING s.lease::text,a.starts::text,a.ends::text,a.today::text,s.request_gap")
        .bind(channel.key()).fetch_optional(db).await.map_err(|_|DB)?;
    let Some((lease, start, end, today, gap)) = row else {
        return Ok(None);
    };
    // reqwest 只构造已核对的地址和表单，实际网络请求统一交给专用浏览器。
    let client = Client::builder()
        .https_only(true)
        .no_proxy()
        .build()
        .map_err(|_| "http_client")?;
    Ok(Some(Task {
        db,
        channel,
        lease,
        w: Window::new(&start, &end, &today)?,
        gap,
        client,
        permit: None,
    }))
}

async fn collect_public(task: &Task<'_>, key: uuid::Uuid) -> Result<()> {
    let profile = crate::browser::Profile::for_identity(
        std::path::Path::new(crate::rooms::PROFILE_ROOT),
        key,
    );
    let session = profile.launch_mobile(false).await?;
    let result = async {
        let origin = public_browser::origin(task.channel.directory().is_some());
        let page = tokio::time::timeout(
            Duration::from_secs(15),
            public_browser::open(session.browser(), origin),
        )
        .await
        .map_err(|_| "network")??;
        task.collect(|req| public_browser::read(&page, req, origin))
            .await
    }
    .await;
    session.close().await?;
    result
}

async fn cleanup(db: &PgPool) -> Result<()> {
    sqlx::query("DELETE FROM campus.feed_article WHERE expires<=now()")
        .execute(db)
        .await
        .map_err(|_| DB)?;
    Ok(())
}

async fn assignment<'a>(
    db: impl sqlx::PgExecutor<'a>,
    channel: Channel,
) -> Result<Option<(String, i64)>> {
    sqlx::query_as("SELECT p.profile::text,p.revision FROM management.public_collector p
        JOIN campus.feed_access a ON a.school=p.school JOIN campus.feed_source s ON s.channel=a.channel
        WHERE p.state='enabled' AND p.registered AND a.channel=$1
        AND a.permitted AND NOT s.paused AND s.next_check<=now()")
        .bind(channel.key()).fetch_optional(db).await.map_err(|_|DB)
}

pub async fn refresh(db: &PgPool, channel: Channel) -> Result<bool> {
    cleanup(db).await?;
    let permit = assignment(db, channel).await?;
    let Some((id, revision)) = permit else {
        return Ok(false);
    };
    let key = id.parse().map_err(|_| "invalid_profile")?;
    let Some(_lock) = crate::collector::lock(key)? else {
        return Ok(false);
    };
    let Some(mut task) = claim(db, channel).await? else {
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
    task.permit = Some((id, revision));
    let outcome = collect_public(&task, key).await;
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

pub async fn run(db: PgPool) {
    if std::env::var("YOUPU_CAMPUS_WORKER").as_deref() == Ok("1") {
        let pool = db.clone();
        tokio::spawn(async move {
            loop {
                for c in CHANNELS {
                    if let Err(e) = refresh(&pool, c).await {
                        eprintln!("campus {} {e}", c.key())
                    }
                }
                tokio::time::sleep(Duration::from_secs(60)).await;
            }
        });
    }
    loop {
        if let Err(e) = cleanup(&db).await {
            eprintln!("campus cleanup {e}");
        }
        tokio::time::sleep(Duration::from_secs(60)).await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[tokio::test]
    #[ignore = "isolated aihelper_test"]
    async fn public_browser_assignment_requires_both_permissions() {
        let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
            .await
            .unwrap();
        assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
        crate::sync::init(&db).await.unwrap();
        let mut tx = db.begin().await.unwrap();
        sqlx::raw_sql(
            "DELETE FROM management.public_collector;
            UPDATE campus.feed_term SET starts=current_date-20,ends=current_date+20;
            UPDATE campus.feed_source SET enabled=true,allowed_until=now()+interval '2 days',
              approval='test',paused=false,next_check=now()-interval '1 minute'",
        )
        .execute(&mut *tx)
        .await
        .unwrap();
        assert!(assignment(&mut *tx, Channel::Job).await.unwrap().is_none());
        let id:String=sqlx::query_scalar("INSERT INTO management.public_collector(alias,state,registered) VALUES('public-test','enabled',true) RETURNING profile::text")
            .fetch_one(&mut *tx).await.unwrap();
        for channel in CHANNELS {
            assert_eq!(
                assignment(&mut *tx, channel).await.unwrap(),
                Some((id.clone(), 1))
            );
        }
        sqlx::query("UPDATE campus.feed_source SET paused=true WHERE channel='job'")
            .execute(&mut *tx)
            .await
            .unwrap();
        assert!(assignment(&mut *tx, Channel::Job).await.unwrap().is_none());
        sqlx::query("UPDATE management.public_collector SET state='ready',revision=revision+1")
            .execute(&mut *tx)
            .await
            .unwrap();
        assert!(
            assignment(&mut *tx, Channel::Notice)
                .await
                .unwrap()
                .is_none()
        );
    }

    #[tokio::test]
    async fn response_is_available_before_next_request_slot() {
        let server = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}/", server.local_addr().unwrap());
        // Chrome 可预建空闲连接，只检查实际收到的请求。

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
                            conn.write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok").await.unwrap();
                            true
                        });
                    }
                    Some(result)=readers.join_next(),if !readers.is_empty()=>if result.unwrap(){completed+=1; if completed==3{break}}
                }
            }
        });
        let origin = url.trim_end_matches('/');
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let profile = crate::browser::Profile::fresh(&root);
        let session = profile.launch_mobile(false).await.unwrap();
        let page = tokio::time::timeout(
            Duration::from_secs(10),
            public_browser::open(session.browser(), origin),
        )
        .await
        .unwrap()
        .unwrap();
        page.evaluate_expression("document.cookie='school=private'")
            .await
            .unwrap();
        let req = Client::builder()
            .no_proxy()
            .build()
            .unwrap()
            .get(format!("{origin}/public"));
        let mut gap = crate::RequestGap::new(Duration::from_secs(2));
        gap.before_request().await;
        let result = tokio::time::timeout(
            Duration::from_millis(800),
            public_browser::read(&page, req, origin),
        )
        .await;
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
        assert_eq!(
            public_browser::read(&page, form, origin).await.unwrap(),
            "ok"
        );
        let restricted = client.get(format!("{origin}/restricted"));
        assert_eq!(
            public_browser::read(&page, restricted, origin).await,
            Err("restricted")
        );
        assert_eq!(
            public_browser::read(&page, client.get("https://example.invalid/"), origin).await,
            Err("authorization_changed")
        );
        server.await.unwrap();
        session.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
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
          UPDATE campus.feed_source SET enabled=true,allowed_until=now()+interval '2 days',
            min_interval=interval '1 day',approval='test' WHERE channel='fair'",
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
        let tomorrow: bool = sqlx::query_scalar(
            "SELECT (next_check AT TIME ZONE 'Asia/Shanghai')=(today+1)+time '08:00'
             FROM campus.feed_access WHERE channel='fair'",
        )
        .fetch_one(&db)
        .await
        .unwrap();
        assert!(tomorrow);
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
        sqlx::query(
            "UPDATE campus.feed_source SET enabled=true,allowed_until=now()+interval '2 days',
            approval='test' WHERE channel='notice'",
        )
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
        assert!(sqlx::query_scalar::<_,bool>("SELECT title='公开列表标题' AND link LIKE 'https://today.hitwh.edu.cn/%' AND summary IS NULL AND detail_checked IS NULL AND expires=(published::date+interval '6 months') AT TIME ZONE 'Asia/Shanghai' FROM campus.feed_visible WHERE external_id='3'").fetch_one(db).await.unwrap());
        sqlx::query("UPDATE campus.feed_term SET starts=starts+1")
            .execute(db)
            .await
            .unwrap();
        assert_eq!(
            sqlx::query_scalar::<_, i64>(
                "SELECT count(*) FROM campus.feed_visible WHERE channel='notice'"
            )
            .fetch_one(db)
            .await
            .unwrap(),
            0
        );
        sqlx::query("UPDATE campus.feed_article SET expires=now() WHERE channel='notice' AND external_id<>'2'").execute(db).await.unwrap();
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
