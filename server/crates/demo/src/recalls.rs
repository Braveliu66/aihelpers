//! Private-message retractions share delivery state, but use each service's
//! existing conversation lock and membership checks before calling this module.
use crate::auth::Reply;
use axum::{Json, http::StatusCode};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::{Postgres, Transaction};
use uuid::Uuid;

fn db_error(_: sqlx::Error) -> StatusCode {
    StatusCode::INTERNAL_SERVER_ERROR
}

#[derive(Deserialize)]
pub struct Thread {
    pub thread: Uuid,
}

pub enum Chat {
    Market,
    Friend,
}

impl Chat {
    fn table(&self) -> &'static str {
        match self {
            Self::Market => "market.delivery",
            Self::Friend => "friendship.delivery",
        }
    }

    pub async fn list(
        &self,
        tx: &mut Transaction<'_, Postgres>,
        thread: Uuid,
        owner: i64,
    ) -> Reply {
        let sql=format!("SELECT id, floor(extract(epoch FROM sent_at)*1000)::bigint, sender=$2
            FROM {} WHERE thread=$1 AND $2 IN (sender,recipient) AND recalled_at IS NOT NULL ORDER BY id",self.table());
        let rows: Vec<(Uuid, i64, bool)> = sqlx::query_as(&sql)
            .bind(thread)
            .bind(owner)
            .fetch_all(&mut **tx)
            .await
            .map_err(db_error)?;
        let ids: Vec<_> = rows.iter().map(|row| row.0).collect();
        let items: Vec<Value> = rows
            .into_iter()
            .map(|(id, at, mine)| json!({"id":id,"at":at,"mine":mine}))
            .collect();
        Ok(Json(json!({"ids":ids,"items":items})))
    }

    // A repeat is acknowledged without emitting a new event. Changing status
    // prevents a concurrent ack or late relay read from reviving the content.
    pub async fn apply(
        &self,
        tx: &mut Transaction<'_, Postgres>,
        thread: Uuid,
        owner: i64,
        id: Uuid,
    ) -> Result<bool, StatusCode> {
        let sql = format!(
            "SELECT recalled_at IS NOT NULL FROM {} WHERE thread=$1 AND sender=$2 AND id=$3 FOR UPDATE",
            self.table()
        );
        let recalled: bool = sqlx::query_scalar(&sql)
            .bind(thread)
            .bind(owner)
            .bind(id)
            .fetch_optional(&mut **tx)
            .await
            .map_err(db_error)?
            .ok_or(StatusCode::FORBIDDEN)?;
        if recalled {
            return Ok(false);
        }
        let allow = match self {
            Self::Market => " AND NOT is_request",
            Self::Friend => "",
        };
        let sql = format!(
            "UPDATE {} SET recalled_at=clock_timestamp(),seen=true,
            status=CASE WHEN status='done' THEN 'done' ELSE 'cancelled' END
            WHERE id=$1 AND status IN ('waiting','purge','done')
            AND sent_at>clock_timestamp()-interval '2 minutes'{allow}",
            self.table()
        );
        let result = sqlx::query(&sql)
            .bind(id)
            .execute(&mut **tx)
            .await
            .map_err(db_error)?;
        if result.rows_affected() == 0 {
            return Err(StatusCode::CONFLICT);
        }
        Ok(true)
    }
}
