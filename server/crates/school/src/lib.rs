pub mod academic;
pub mod browser;
pub mod campus;
pub mod collector;
pub mod daily;
pub mod dispatch;
pub mod entry;
pub mod grades;
pub mod inventory;
pub mod mfa;
pub mod mobile;
pub mod rooms;
pub mod scheduler;
pub mod sync;
pub mod verification;
pub mod worker;

use scraper::{Html, Selector};
use sqlx::PgPool;
use std::{collections::HashSet, error::Error, future::Future, time::Duration};
use url::Url;

type Result<T> = std::result::Result<T, Box<dyn Error + Send + Sync>>;

// 间隔按相邻请求开始时间计算，读取、解析、落库和排队都计入间隔。
pub(crate) struct RequestGap {
    interval: Duration,
    next: tokio::time::Instant,
}

impl RequestGap {
    fn new(interval: Duration) -> Self {
        Self {
            interval,
            next: tokio::time::Instant::now(),
        }
    }

    async fn wait(&self) {
        if self.next > tokio::time::Instant::now() {
            tokio::time::sleep_until(self.next).await;
        }
    }

    fn started(&mut self) {
        self.next = tokio::time::Instant::now() + self.interval;
    }

    async fn before_request(&mut self) {
        self.wait().await;
        self.started();
    }
}

pub fn vpn_entry(html: &str) -> Result<String> {
    let page = Html::parse_document(html);
    let links = Selector::parse("a[href]").unwrap();
    for link in page.select(&links) {
        if link
            .text()
            .collect::<String>()
            .split_whitespace()
            .collect::<String>()
            == "数据库VPN"
            && let Ok(url) = Url::parse(link.attr("href").unwrap())
            && url.as_str() == "https://webvpn.hitwh.edu.cn/"
        {
            return Ok(url.into());
        }
    }
    Err("no trusted database VPN entrance".into())
}

#[derive(Debug, PartialEq)]
pub struct Notice {
    pub title: String,
    pub link: String,
    pub date: String,
}

fn article_url(href: &str) -> Result<String> {
    let base = Url::parse("https://today.hitwh.edu.cn/1024/list.htm")?;
    let link = base.join(href)?;
    let digits = |s: &str| !s.is_empty() && s.bytes().all(|b| b.is_ascii_digit());
    let parts: Vec<_> = link.path().split('/').collect();
    if link.origin() != base.origin()
        || !link.username().is_empty()
        || link.password().is_some()
        || link.query().is_some()
        || link.fragment().is_some()
        || !matches!(parts.as_slice(), ["", y, md, article, "page.htm"]
          if y.len()==4 && md.len()==4 && digits(y) && digits(md)
          && article.strip_prefix("c1024a").is_some_and(digits))
    {
        return Err("unexpected article link".into());
    }
    Ok(link.into())
}

pub fn notice_list(html: &str) -> Result<Vec<Notice>> {
    let page = Html::parse_document(html);
    let rows = Selector::parse(".list_list_wrap li").unwrap();
    let anchors = Selector::parse("a[href]").unwrap();
    let dates = Selector::parse("span.news-time2").unwrap();
    let mut seen = HashSet::new();
    let mut notices = Vec::new();
    for row in page.select(&rows) {
        let a = row.select(&anchors).next().ok_or("missing article")?;
        let link = article_url(a.attr("href").unwrap())?;
        let title = a
            .attr("title")
            .map(str::to_owned)
            .unwrap_or_else(|| a.text().collect());
        let date: String = row
            .select(&dates)
            .next()
            .ok_or("missing date")?
            .text()
            .collect();
        if title.trim().is_empty() || date.trim().is_empty() {
            return Err("incomplete notice".into());
        }
        if seen.insert(link.clone()) {
            notices.push(Notice {
                title: title.trim().into(),
                date: date.trim().into(),
                link,
            });
        }
    }
    if notices.is_empty() {
        return Err("unexpected or empty list".into());
    }
    Ok(notices)
}

// 相邻分配相隔约 9 小时，步长与一天的秒数互质。数据库持久化，重启不改时刻。
pub async fn assign_slot(pool: &PgPool, identity: i64) -> Result<i32> {
    let slot = (identity.rem_euclid(86400) * 33001 % 86400) as i32;
    sqlx::query("INSERT INTO refresh_slot (identity_id,second_of_day) VALUES ($1, $2) ON CONFLICT DO NOTHING")
        .bind(identity)
        .bind(slot)
        .execute(pool)
        .await?;
    Ok(
        sqlx::query_scalar("SELECT second_of_day FROM refresh_slot WHERE identity_id=$1")
            .bind(identity)
            .fetch_one(pool)
            .await?,
    )
}

// 业务层决定哪一天需要刷新。同一时段重复预约不增加任务，过时顺延至下一个固定时刻。
pub async fn schedule_refresh(pool: &PgPool, identity: i64) -> Result<bool> {
    let result = sqlx::query(
        "WITH target AS (
             SELECT identity_id, ((now() AT TIME ZONE 'Asia/Shanghai')::date
                 + make_interval(secs => second_of_day)) AT TIME ZONE 'Asia/Shanghai' AS slot
             FROM refresh_slot WHERE identity_id=$1
         ), planned AS (
             SELECT identity_id, CASE WHEN slot>now() THEN slot ELSE slot+interval '24 hours' END AS upcoming
             FROM target
         )
         UPDATE refresh_slot s SET due=p.upcoming FROM planned p
         WHERE s.identity_id=p.identity_id AND s.authorized_until>p.upcoming AND s.due IS NULL"
    ).bind(identity).execute(pool).await?;
    Ok(result.rows_affected() == 1)
}

// 只领取一次，失败不自动重新提交认证。真正访问学校前仍需检查会话和授权。
pub async fn claim_refresh(pool: &PgPool) -> Result<Option<i64>> {
    Ok(sqlx::query_scalar(
        "UPDATE refresh_slot SET due=NULL WHERE identity_id=(
            SELECT identity_id FROM refresh_slot WHERE due<=now() AND authorized_until>now()
            ORDER BY due,identity_id LIMIT 1 FOR UPDATE SKIP LOCKED
         ) RETURNING identity_id",
    )
    .fetch_optional(pool)
    .await?)
}

pub async fn read_notices(pool: &PgPool) -> Result<Vec<Notice>> {
    let rows: Vec<(String, String, String)> = sqlx::query_as(
        "SELECT n.title,n.link,n.published::text FROM public_notice n JOIN public_source s USING(school)
          WHERE s.school='hitwh' AND s.enabled AND s.valid_until > now() ORDER BY n.position LIMIT 20"
    ).fetch_all(pool).await?;
    Ok(rows
        .into_iter()
        .map(|(title, link, date)| Notice { title, link, date })
        .collect())
}

// 先占用刷新时段，再访问公开列表。用户读取只走上面的查询。
pub async fn refresh_once<F, Fut>(pool: &PgPool, fetch: F) -> Result<bool>
where
    F: FnOnce() -> Fut,
    Fut: Future<Output = Result<String>>,
{
    let claimed = sqlx::query(
        "UPDATE public_source SET next_check=now()+min_interval
         WHERE school='hitwh' AND enabled AND next_check<=now()",
    )
    .execute(pool)
    .await?;
    if claimed.rows_affected() == 0 {
        return Ok(false);
    }
    let html = tokio::time::timeout(Duration::from_secs(45), fetch()).await??;
    let notices = notice_list(&html)?;
    let mut tx = pool.begin().await?;
    let updated = sqlx::query(
        "UPDATE public_source SET checked_at=now(), valid_until=now()+lifetime
         WHERE school='hitwh' AND enabled",
    )
    .execute(&mut *tx)
    .await?;
    if updated.rows_affected() == 0 {
        return Ok(false);
    }
    sqlx::query("DELETE FROM public_notice WHERE school='hitwh'")
        .execute(&mut *tx)
        .await?;
    for (i, n) in notices.iter().take(20).enumerate() {
        sqlx::query("INSERT INTO public_notice VALUES ('hitwh',$1,$2,$3::text::date,$4)")
            .bind(i as i32)
            .bind(&n.title)
            .bind(&n.date)
            .bind(&n.link)
            .execute(&mut *tx)
            .await?;
    }
    tx.commit().await?;
    Ok(true)
}
