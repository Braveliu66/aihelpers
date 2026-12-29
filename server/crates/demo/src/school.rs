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

#[derive(serde::Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
pub struct VerificationGrant {
    authorized: bool,
    student: Option<String>,
    device_key: Option<String>,
}

// 只使用平台会话。短期教务登录票据没有权限授予个人资料用途。
pub async fn verification(State(state): State<Accounts>, headers: HeaderMap) -> Reply {
    let status: sqlx::types::Json<Value> = sqlx::query_scalar(
        "SELECT jsonb_build_object('bound',v.account IS NOT NULL,
           'authorized',e.account IS NOT NULL, 'verified',f.account IS NOT NULL,
           'gender',f.gender, 'pending',coalesce(e.subject=v.subject AND e.requested_at>now()-interval '15 minutes',false))
         FROM app_session s JOIN app_account a ON s.account_id=a.id AND NOT a.disabled
         LEFT JOIN LATERAL (SELECT account,subject FROM academic.verification_subject
                            WHERE account=a.id LIMIT 1) v ON true
         LEFT JOIN academic.enrollment_verification e ON e.account=a.id
         LEFT JOIN LATERAL (SELECT account,gender FROM academic.friendship_identity
                            WHERE account=a.id LIMIT 1) f ON true
         WHERE s.digest=$1 AND s.expires_at>now()",
    )
    .bind(bearer(&headers)?).fetch_optional(&state.db).await.map_err(|_|SERVER)?
    .ok_or(StatusCode::UNAUTHORIZED)?;
    Ok(Json(status.0))
}

pub async fn authorize_verification(
    State(state): State<Accounts>,
    headers: HeaderMap,
    Json(input): Json<VerificationGrant>,
) -> Reply {
    let mut tx = state.db.begin().await.map_err(|_| SERVER)?;
    let (account, direct): (i64, bool) = sqlx::query_as(
        "SELECT a.id,s.school_login FROM app_session s JOIN app_account a ON a.id=s.account_id
         WHERE s.digest=$1 AND s.expires_at>now() AND NOT a.disabled FOR UPDATE OF a",
    )
    .bind(bearer(&headers)?)
    .fetch_optional(&mut *tx)
    .await
    .map_err(|_| SERVER)?
    .ok_or(StatusCode::UNAUTHORIZED)?;
    let mut existing = None;
    if input.authorized {
        state.limit(true)?;
        let (subject, owner): (Vec<u8>, Option<i64>) = sqlx::query_as(
            "SELECT subject,owner FROM academic.verification_subject WHERE account=$1",
        )
        .bind(account)
        .fetch_optional(&mut *tx)
        .await
        .map_err(|_| SERVER)?
        .ok_or(StatusCode::FORBIDDEN)?;
        match (input.student, input.device_key) {
            (None, None) => {}
            (Some(student), Some(key))
                if direct
                    && state.allow_mobile_login
                    && (4..=32).contains(&student.len())
                    && student.bytes().all(|b| b.is_ascii_digit())
                    && key.len() == 64
                    && key.bytes().all(|b| b.is_ascii_hexdigit())
                    && crate::auth::digest(&format!("hitwh:{student}")) == subject =>
            {
                existing = Some((student, key));
            }
            _ => return Err(StatusCode::FORBIDDEN),
        }
        sqlx::query(
            "DELETE FROM academic.enrollment_verification WHERE account=$1 AND subject<>$2",
        )
        .bind(account)
        .bind(&subject)
        .execute(&mut *tx)
        .await
        .map_err(|_| SERVER)?;
        sqlx::query(
            "INSERT INTO academic.enrollment_verification(account,subject) VALUES($1,$2)
             ON CONFLICT(account) DO UPDATE SET request_id=gen_random_uuid(),requested_at=now()",
        )
        .bind(account)
        .bind(subject)
        .execute(&mut *tx)
        .await
        .map_err(|_| SERVER)?;
        // 普通账号复用已绑定的本机教务配置。
        if let Some(id) = owner
            && !direct
            && std::env::var("YOUPU_ACADEMIC_WORKER").as_deref() == Ok("1")
        {
            sqlx::query(
                "INSERT INTO school_job(owner,section,scope) VALUES($1,'profile','enrollment')
                ON CONFLICT DO NOTHING",
            )
            .bind(id)
            .execute(&mut *tx)
            .await
            .map_err(|_| SERVER)?;
        }
    } else {
        sqlx::query("DELETE FROM academic.enrollment_verification WHERE account=$1")
            .bind(account)
            .execute(&mut *tx)
            .await
            .map_err(|_| SERVER)?;
        sqlx::query("UPDATE school_job SET state='cancelled',updated_at=now() WHERE owner IN
            (SELECT id FROM school_identity WHERE account_id=$1) AND section='profile' AND scope='enrollment'
            AND state IN ('queued','running','partial','verification')")
            .bind(account).execute(&mut *tx).await.map_err(|_|SERVER)?;
    }
    tx.commit().await.map_err(|_| SERVER)?;
    if let Some((student, key)) = existing {
        tokio::spawn(youpu_school::mobile::verify_existing(
            state.db.clone(),
            student,
            key,
        ));
    }
    verification(State(state), headers).await
}

async fn owner(db: &mut sqlx::PgConnection, headers: &HeaderMap) -> Result<i64, StatusCode> {
    let row:Option<(Option<i64>,)>=sqlx::query_as("SELECT i.id FROM app_session s LEFT JOIN school_identity i ON NOT s.school_login AND s.account_id=i.account_id AND i.active AND i.school='hitwh' WHERE digest=$1 AND expires_at>now()")
 .bind(bearer(headers)?).fetch_optional(db).await.map_err(|_|SERVER)?;
    row.ok_or(StatusCode::UNAUTHORIZED)?
        .0
        .ok_or(StatusCode::FORBIDDEN)
}
// 仅接受绑定账号或该次直登核实的本人身份。刷新还须匹配原设备。
pub(crate) async fn schedule_identity(
    db: &mut sqlx::PgConnection,
    key: &[u8],
    device: Option<&[u8]>,
) -> Result<i64, StatusCode> {
    let row:Option<(Option<i64>,)>=sqlx::query_as(
        "SELECT i.id FROM app_session s JOIN app_account a ON a.id=s.account_id AND NOT a.disabled
         LEFT JOIN school_identity i ON i.active AND i.school='hitwh' AND
         ((s.school_login AND i.id=s.school_owner) OR (NOT s.school_login AND i.account_id=a.id)) AND
         ($2::bytea IS NULL OR (s.school_login AND s.school_device=$2)) AND
         (CASE WHEN s.school_login THEN s.school_owner=i.id AND
             (i.account_id=a.id OR (i.account_id IS NULL AND a.school_subject=sha256(convert_to('hitwh:'||i.student,'UTF8'))))
          ELSE i.account_id=a.id END)
         WHERE s.digest=$1 AND s.expires_at>now()")
        .bind(key).bind(device).fetch_optional(db).await.map_err(|_|SERVER)?;
    row.ok_or(StatusCode::UNAUTHORIZED)?
        .0
        .ok_or(StatusCode::FORBIDDEN)
}

#[derive(serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Snapshot {
    version: Option<String>,
}

// 仅从有谱读当前学期，未变化时省去课程正文。
pub async fn snapshot(
    State(state): State<Accounts>,
    headers: HeaderMap,
    Query(q): Query<Snapshot>,
) -> Result<Json<Value>, StatusCode> {
    let mut conn = state.db.acquire().await.map_err(|_| SERVER)?;
    let id = schedule_identity(&mut conn, &bearer(&headers)?, None).await?;
    let (version, body):(String,Option<String>)=sqlx::query_as(
        "WITH rows AS (SELECT scope,item,revision,checked_at,data FROM academic.schedules WHERE owner=$1 AND item<>'total'),
         stamp AS (SELECT encode(sha256(convert_to(coalesce(string_agg(jsonb_build_array(scope,item,revision,checked_at)::text,',' ORDER BY scope,item),''),'UTF8')),'hex') AS v FROM rows)
         SELECT v, CASE WHEN v IS DISTINCT FROM $2 THEN (SELECT coalesce(jsonb_agg(jsonb_build_object('key',item,'scope',scope,'revision',revision,'checkedAt',checked_at,'data',data) ORDER BY scope,item),'[]')::text FROM rows) END FROM stamp")
        .bind(id).bind(q.version).fetch_one(&mut *conn).await.map_err(|_|SERVER)?;
    let weeks: Option<Value> = body
        .map(|s| serde_json::from_str(&s))
        .transpose()
        .map_err(|_| SERVER)?;
    Ok(Json(json!({"version":version,"weeks":weeks})))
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
        schedule_identity(&mut db, &bearer(&headers)?, None).await?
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
    #[serde(rename = "deviceKey")]
    device_key: Option<String>,
}
pub async fn refresh(
    State(state): State<Accounts>,
    headers: HeaderMap,
    Path(section): Path<String>,
    Json(input): Json<Refresh>,
) -> Result<(StatusCode, Json<Value>), StatusCode> {
    if let Some(device_key) = input.device_key {
        if (section != "rooms" && !sync::SECTIONS.contains(&section.as_str()))
            || input.term.is_some()
        {
            return Err(StatusCode::BAD_REQUEST);
        }
        let key = bearer(&headers)?;
        let token =
            crate::mobile::refresh_section(state.clone(), &key, device_key, &section).await?;
        state.mobile.lock().map_err(|_| SERVER)?.remove(&key);
        return Ok((StatusCode::ACCEPTED, token));
    }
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
