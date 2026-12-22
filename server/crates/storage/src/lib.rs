use campus::{Channel, Item, Section, Status};
use chrono::{DateTime, Utc};
use sqlx::{PgPool, Row, postgres::PgPoolOptions};

#[derive(Clone)]
pub struct Store(PgPool);
type FeedState = (DateTime<Utc>, Option<DateTime<Utc>>, Option<String>);

impl Store {
    pub async fn account_draft(&self) -> Result<Option<(String, bool, bool)>, sqlx::Error> {
        sqlx::query_as("SELECT label, notices, lectures FROM source_account_draft WHERE singleton")
            .fetch_optional(&self.0)
            .await
    }

    pub async fn save_account_draft(
        &self,
        label: &str,
        notices: bool,
        lectures: bool,
    ) -> Result<(), sqlx::Error> {
        sqlx::query(
            "INSERT INTO source_account_draft(label, notices, lectures) VALUES($1,$2,$3)
            ON CONFLICT(singleton) DO UPDATE SET label=$1,notices=$2,lectures=$3",
        )
        .bind(label)
        .bind(notices)
        .bind(lectures)
        .execute(&self.0)
        .await?;
        Ok(())
    }

    pub async fn clear_account_draft(&self) -> Result<(), sqlx::Error> {
        sqlx::query("DELETE FROM source_account_draft WHERE singleton")
            .execute(&self.0)
            .await?;
        Ok(())
    }

    pub async fn connect(url: &str) -> Result<Self, sqlx::Error> {
        let pool = PgPoolOptions::new().max_connections(6).connect(url).await?;
        sqlx::migrate!("../../migrations").run(&pool).await?;
        Ok(Self(pool))
    }

    pub async fn checked(&self, c: Channel) -> Result<Option<DateTime<Utc>>, sqlx::Error> {
        sqlx::query_scalar("SELECT checked_at FROM feed_state WHERE channel=$1")
            .bind(c.name())
            .fetch_optional(&self.0)
            .await
    }

    pub async fn attempt(
        &self,
        c: Channel,
    ) -> Result<Option<(DateTime<Utc>, Option<String>)>, sqlx::Error> {
        sqlx::query_as("SELECT checked_at,error_kind FROM feed_state WHERE channel=$1")
            .bind(c.name())
            .fetch_optional(&self.0)
            .await
    }

    // A manual invocation and a background worker share the same minimum interval.
    pub async fn reserve(
        &self,
        c: Channel,
        at: DateTime<Utc>,
        interval: u32,
    ) -> Result<bool, sqlx::Error> {
        let r = sqlx::query(
            "INSERT INTO feed_state(channel,checked_at,error_kind) VALUES($1,$2,'running')
            ON CONFLICT(channel) DO UPDATE SET checked_at=$2,error_kind='running'
            WHERE feed_state.checked_at <= $3 AND
              (feed_state.error_kind IS DISTINCT FROM 'running' OR feed_state.checked_at <= $4)",
        )
        .bind(c.name())
        .bind(at)
        .bind(at - chrono::Duration::seconds(interval.into()))
        .bind(at - chrono::Duration::seconds(15))
        .execute(&self.0)
        .await?;
        Ok(r.rows_affected() == 1)
    }

    pub async fn failed(
        &self,
        c: Channel,
        at: DateTime<Utc>,
        reason: &'static str,
    ) -> Result<(), sqlx::Error> {
        sqlx::query("INSERT INTO feed_state(channel,checked_at,error_kind) VALUES($1,$2,$3)
            ON CONFLICT(channel) DO UPDATE SET checked_at=$2, error_kind=$3
            WHERE feed_state.checked_at < $2 OR (feed_state.checked_at=$2 AND feed_state.error_kind='running')")
            .bind(c.name()).bind(at).bind(reason).execute(&self.0).await?;
        Ok(())
    }

    pub async fn commit(
        &self,
        c: Channel,
        at: DateTime<Utc>,
        items: &[Item],
        expires_at: DateTime<Utc>,
    ) -> Result<(), sqlx::Error> {
        let mut tx = self.0.begin().await?;
        let count = sqlx::query(
            "INSERT INTO feed_state(channel,checked_at,last_success) VALUES($1,$2,$2)
            ON CONFLICT(channel) DO UPDATE SET checked_at=$2,last_success=$2,error_kind=NULL
            WHERE feed_state.checked_at < $2 OR (feed_state.checked_at=$2 AND feed_state.error_kind='running')",
        )
        .bind(c.name())
        .bind(at)
        .execute(&mut *tx)
        .await?
        .rows_affected();
        if count == 0 {
            return Ok(());
        }
        for item in items {
            if item.channel != c.name() {
                return Err(sqlx::Error::Protocol("wrong channel".into()));
            }
            sqlx::query("INSERT INTO articles(channel,id,title,published_on,publisher,url,verified_at,expires_at)
                SELECT $1,$2,$3,$4,$5,$6,$7,$8 WHERE NOT EXISTS
                  (SELECT FROM withdrawals WHERE channel=$1 AND id=$2)
                ON CONFLICT(channel,id) DO UPDATE SET
                version=articles.version + (ROW(articles.title,articles.published_on,articles.publisher,articles.url)
                  IS DISTINCT FROM ROW(excluded.title,excluded.published_on,excluded.publisher,excluded.url))::int,
                title=$3,published_on=$4,publisher=$5,url=$6,verified_at=$7,expires_at=$8")
                .bind(c.name()).bind(&item.id).bind(&item.title).bind(item.published_on)
                .bind(&item.publisher).bind(&item.url).bind(at).bind(expires_at).execute(&mut *tx).await?;
        }
        tx.commit().await
    }

    pub async fn withdraw(&self, c: Channel, ids: &[String]) -> Result<(), sqlx::Error> {
        if ids.is_empty() {
            return Ok(());
        }
        let mut tx = self.0.begin().await?;
        sqlx::query("INSERT INTO withdrawals SELECT $1, unnest($2::text[]) ON CONFLICT DO NOTHING")
            .bind(c.name())
            .bind(ids)
            .execute(&mut *tx)
            .await?;
        sqlx::query("DELETE FROM articles WHERE channel=$1 AND id=ANY($2)")
            .bind(c.name())
            .bind(ids)
            .execute(&mut *tx)
            .await?;
        tx.commit().await
    }

    pub async fn prune(&self, c: Channel, cutoff: DateTime<Utc>) -> Result<(), sqlx::Error> {
        sqlx::query(
            "DELETE FROM articles WHERE channel=$1 AND (verified_at < $2 OR expires_at<=now())",
        )
        .bind(c.name())
        .bind(cutoff)
        .execute(&self.0)
        .await?;
        Ok(())
    }

    pub async fn expiry(&self, c: Channel) -> Result<Option<DateTime<Utc>>, sqlx::Error> {
        sqlx::query_scalar("SELECT min(expires_at) FROM articles WHERE channel=$1")
            .bind(c.name())
            .fetch_one(&self.0)
            .await
    }

    pub async fn read(&self, c: Channel, cutoff: DateTime<Utc>) -> Result<Section, sqlx::Error> {
        let state: Option<FeedState> = sqlx::query_as(
            "SELECT checked_at,last_success,error_kind FROM feed_state WHERE channel=$1",
        )
        .bind(c.name())
        .fetch_optional(&self.0)
        .await?;
        let (status, last_success) = match state {
            Some((t, s, _)) if s == Some(t) => (Status::Current, s),
            Some((_, s, reason)) if reason.as_deref() == Some("running") => (Status::Pending, s),
            Some((_, s, _)) => (Status::Failed, s),
            None => (Status::Pending, None),
        };
        let items:Vec<Item>=sqlx::query("SELECT id,title,published_on,publisher,url,verified_at
            FROM articles WHERE channel=$1 AND verified_at >= $2 AND expires_at>now()
            AND NOT EXISTS(SELECT FROM withdrawals w WHERE w.channel=articles.channel AND w.id=articles.id)
            ORDER BY published_on DESC,id DESC")
            .bind(c.name()).bind(cutoff).map(|r:sqlx::postgres::PgRow|Item{
                id:r.get("id"),channel:c.name().into(),title:r.get("title"),publisher:r.get("publisher"),
                url:r.get("url"),published_on:r.get("published_on"),verified_at:r.get("verified_at")
            }).fetch_all(&self.0).await?;
        Ok(Section {
            status,
            last_success,
            total: items.len(),
            items,
        })
    }
}
