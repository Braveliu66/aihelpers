use crate::auth::{Accounts, bearer};
use axum::{
    Json,
    extract::{Path, Query, State},
    http::{HeaderMap, StatusCode, header},
    response::IntoResponse,
};
use serde_json::{Value, json};
use youpu_school::sync;
type Reply = Result<Json<Value>, StatusCode>;
const SERVER: StatusCode = StatusCode::INTERNAL_SERVER_ERROR;

async fn owner(db: &mut sqlx::PgConnection, headers: &HeaderMap) -> Result<i64, StatusCode> {
    let row:Option<(Option<i64>,)>=sqlx::query_as("SELECT i.id FROM app_session s LEFT JOIN school_identity i ON NOT s.school_login AND s.account_id=i.account_id AND i.active AND i.school='hitwh' WHERE digest=$1 AND expires_at>now()")
 .bind(bearer(headers)?).fetch_optional(db).await.map_err(|_|SERVER)?;
    row.ok_or(StatusCode::UNAUTHORIZED)?
        .0
        .ok_or(StatusCode::FORBIDDEN)
}
#[derive(serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Filter {
    week: Option<i32>,
    term: Option<String>,
    scope: Option<String>,
    building: Option<String>,
}

pub async fn read(
    State(state): State<Accounts>,
    headers: HeaderMap,
    Path(section): Path<String>,
    Query(q): Query<Filter>,
) -> Result<impl IntoResponse, StatusCode> {
    let mut db = state.db.acquire().await.map_err(|_| SERVER)?;
    let id = if let Some(id) = crate::mobile::schedule_owner(&state, &bearer(&headers)?) {
        if section != "schedule" {
            return Err(StatusCode::FORBIDDEN);
        }
        sqlx::query_scalar(
            "SELECT id FROM school_identity WHERE id=$1 AND active AND school='hitwh'",
        )
        .bind(id)
        .fetch_optional(&mut *db)
        .await
        .map_err(|_| SERVER)?
        .ok_or(StatusCode::FORBIDDEN)?
    } else {
        owner(&mut db, &headers).await?
    };
    if q.week.is_some_and(|v| {
        !(1..=53).contains(&v) || !matches!(section.as_str(), "rooms" | "schedule")
    }) || q
        .building
        .as_ref()
        .is_some_and(|s| section != "rooms" || s.trim().is_empty() || s.chars().count() > 256)
        || q.term
            .as_ref()
            .is_some_and(|s| section != "scores" || s.trim().is_empty() || s.chars().count() > 64)
        || q.scope.as_deref().is_some_and(|s| {
            section != "gpa" || !matches!(s, "cumulative" | "semester" | "year" | "courses")
        })
    {
        return Err(StatusCode::BAD_REQUEST);
    }
    let raw: String = match section.as_str() {
        "jobs" => sqlx::query_scalar(
            "SELECT coalesce(jsonb_agg(jsonb_build_object('id',id,'section',section,
                'scope',scope,'state',state,'reason',reason,'updatedAt',updated_at)
                ORDER BY id DESC),'[]'::jsonb)::text
             FROM (SELECT * FROM school_job WHERE owner=$1 AND structured ORDER BY id DESC LIMIT 100) q"
        ).bind(id).fetch_one(&mut *db).await.map_err(|_|SERVER)?,
        "rooms" => youpu_school::rooms::read_json(&mut db,id,q.week,q.building.as_deref()).await.map_err(|_|SERVER)?,
        s if sync::SECTIONS.contains(&s) => sync::filtered_json(&mut db,id,s,q.term.or(q.scope).as_deref(),q.week).await.map_err(|_|SERVER)?,
        _ => return Err(StatusCode::BAD_REQUEST)
    };
    // 响应已经由 PostgreSQL jsonb 构造，无需在 Rust 中解码后再编码。
    Ok(([(header::CONTENT_TYPE, "application/json")], raw))
}
#[derive(serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Refresh {
    term: Option<String>,
}
pub async fn refresh(
    State(state): State<Accounts>,
    headers: HeaderMap,
    Path(section): Path<String>,
    Json(input): Json<Refresh>,
) -> Result<(StatusCode, Json<Value>), StatusCode> {
    let id = owner(
        &mut *state.db.acquire().await.map_err(|_| SERVER)?,
        &headers,
    )
    .await?;
    if !sync::SECTIONS.contains(&section.as_str()) {
        return Err(StatusCode::BAD_REQUEST);
    }
    let scope = match input.term {
        Some(t)
            if section == "scores"
                && t.chars().count() == 6
                && t.starts_with("20")
                && t.chars().take(4).all(|c| c.is_ascii_digit())
                && ["秋季", "春季", "夏季"].iter().any(|s| t.ends_with(s)) =>
        {
            format!("term:{t}")
        }
        Some(_) => return Err(StatusCode::BAD_REQUEST),
        None if matches!(section.as_str(), "schedule" | "gpa" | "scores") => "refresh".to_string(),
        None => "all".to_string(),
    };
    let job = sync::enqueue(&state.db, id, &section, &scope)
        .await
        .map_err(|_| SERVER)?;
    Ok((StatusCode::ACCEPTED, Json(json!({"id":job}))))
}
pub async fn cancel(
    State(state): State<Accounts>,
    headers: HeaderMap,
    Path(job): Path<i64>,
) -> Reply {
    let id = owner(
        &mut *state.db.acquire().await.map_err(|_| SERVER)?,
        &headers,
    )
    .await?;
    Ok(Json(
        json!({"cancelled":sync::cancel(&state.db,id,job).await.map_err(|_|SERVER)?}),
    ))
}
