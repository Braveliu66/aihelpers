use crate::auth::{Accounts, Reply, bearer};
use axum::{
    Json,
    extract::{State, rejection::JsonRejection},
    http::{HeaderMap, StatusCode as Code},
};
use serde::Deserialize;
use serde_json::json;
use uuid::Uuid;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct Feedback {
    request_id: Uuid,
    category: String,
    content: String,
    version: String,
    platform: String,
}

fn fail(_: sqlx::Error) -> Code {
    Code::INTERNAL_SERVER_ERROR
}

pub async fn submit(
    State(state): State<Accounts>,
    headers: HeaderMap,
    input: Result<Json<Feedback>, JsonRejection>,
) -> Reply {
    let key = bearer(&headers)?;
    let Json(item) = input.map_err(|_| Code::BAD_REQUEST)?;
    let version_parts = match item.platform.as_str() {
        "harmony" => 3,
        "android" => 2,
        _ => return Err(Code::BAD_REQUEST),
    };
    let text = item.content.trim();
    if text.is_empty()
        || text.contains('\0')
        || text.chars().count() > 1000
        || !matches!(item.category.as_str(), "bug" | "suggestion" | "other")
        || item.version.len() > 32
        || item.version.split('.').count() != version_parts
        || item
            .version
            .split('.')
            .any(|part| part.is_empty() || !part.bytes().all(|b| b.is_ascii_digit()))
    {
        return Err(Code::BAD_REQUEST);
    }
    let mut tx = state.db.begin().await.map_err(fail)?;
    // 按账号串行检查重试与额度，网络重试即使已达上限也能取回原回执。
    let owner: i64 = sqlx::query_scalar(
        "SELECT a.id FROM app_session s JOIN app_account a ON s.account_id=a.id
         WHERE s.digest=$1 AND s.expires_at>now() AND NOT a.disabled FOR UPDATE OF a",
    )
    .bind(key)
    .fetch_optional(&mut *tx)
    .await
    .map_err(fail)?
    .ok_or(Code::UNAUTHORIZED)?;
    let previous: Option<(Uuid, bool)> = sqlx::query_as(
        "SELECT id, category=$3 AND content=$4 AND platform=$5 AND version=$6
         FROM management.feedback WHERE account=$1 AND request_id=$2",
    )
    .bind(owner)
    .bind(item.request_id)
    .bind(&item.category)
    .bind(text)
    .bind(&item.platform)
    .bind(&item.version)
    .fetch_optional(&mut *tx)
    .await
    .map_err(fail)?;
    let id = match previous {
        Some((_, false)) => return Err(Code::CONFLICT),
        Some((id, true)) => id,
        None => sqlx::query_scalar(
            "INSERT INTO management.feedback(account,request_id,category,content,platform,version)
             SELECT $1,$2,$3,$4,$5,$6 WHERE
             (SELECT count(*) FROM management.feedback
              WHERE account=$1 AND created>now()-interval '1 hour') < 5
             RETURNING id",
        )
        .bind(owner)
        .bind(item.request_id)
        .bind(item.category)
        .bind(text)
        .bind(item.platform)
        .bind(item.version)
        .fetch_optional(&mut *tx)
        .await
        .map_err(fail)?
        .ok_or(Code::TOO_MANY_REQUESTS)?,
    };
    tx.commit().await.map_err(fail)?;
    Ok(Json(json!({"id":id})))
}
