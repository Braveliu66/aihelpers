use super::{
    auth::{Accounts, Reply, bearer},
    mobile,
};
use axum::response::{IntoResponse, Response};
use axum::{
    Json,
    extract::{Path, Query, State},
    http::{HeaderMap, StatusCode},
};
use serde::Deserialize;
use youpu_school::campus::Channel;

const INVALID: StatusCode = StatusCode::BAD_REQUEST;
const DB: StatusCode = StatusCode::INTERNAL_SERVER_ERROR;

// Direct accounts can precede the first schedule sync. A later revocation or
// reassignment overrides that verification. Marketplace trial grants never apply.
pub(crate) async fn authorize(
    state: &Accounts,
    h: &HeaderMap,
    home: bool,
) -> Result<(uuid::Uuid, i64), StatusCode> {
    let key = bearer(h)?;
    let school = mobile::schedule_owner(state, &key);
    let allowed: Option<(bool,uuid::Uuid,i64)> = sqlx::query_as(
        "SELECT ok, stamp, floor(extract(epoch FROM now())*1000)::bigint FROM campus.browse_version,
         (SELECT EXISTS (SELECT FROM academic.verification_subject v WHERE v.account=a.id) AS ok
         FROM app_session s JOIN app_account a ON a.id=s.account_id
         WHERE s.digest=$1 AND s.expires_at>now() AND NOT a.disabled
         UNION ALL SELECT active AND school='hitwh' FROM school_identity WHERE id=$2) auth WHERE kind=$3",
    )
    .bind(key)
    .bind(school)
    .bind(if home { "feed-home" } else { "feed" })
    .fetch_optional(&state.db)
    .await
    .map_err(|_| DB)?;
    match allowed {
        Some((true, stamp, now)) => Ok((stamp, now)),
        Some((false, ..)) => Err(StatusCode::FORBIDDEN),
        None => Err(StatusCode::UNAUTHORIZED),
    }
}

const SOURCES: &str = "SELECT jsonb_build_object('starts',min(starts),'ends',min(ends),
        'items',jsonb_agg(jsonb_build_object('channel',channel,'site',site,'name',name,
        'attemptedAt',attempt,'checkedAt',checked_at,'state',CASE
         WHEN NOT enabled THEN 'disabled'
         WHEN NOT permitted THEN 'expired'
         WHEN lease_until>now() THEN 'refreshing'
         WHEN last_error IS NOT NULL OR lease IS NOT NULL THEN 'failed'
         WHEN checked_at IS NULL THEN 'pending'
         WHEN checked_at+interval '2 days'<=now() THEN 'stale'
         WHEN EXISTS(SELECT FROM campus.feed_visible v WHERE v.channel=a.channel) THEN 'ready'
         WHEN had_items THEN 'expired'
         ELSE 'empty' END) ORDER BY channel)) FROM campus.feed_access a";

pub async fn sources(State(s): State<Accounts>, h: HeaderMap) -> Reply {
    authorize(&s, &h, false).await?;
    let raw: String = sqlx::query_scalar(&format!("SELECT ({SOURCES})::text"))
        .fetch_one(&s.db)
        .await
        .map_err(|_| DB)?;
    Ok(Json(serde_json::from_str(&raw).map_err(|_| DB)?))
}

pub async fn job_options(State(s): State<Accounts>, h: HeaderMap) -> Reply {
    authorize(&s, &h, false).await?;
    // 从当前可见记录派生，不维护另一份可能过期的选项表。长段落仍支持关键词匹配。
    let rows: Vec<(String, String)> = sqlx::query_as(
        "WITH options AS (
           SELECT kind, btrim(part, ' 。.；;') AS label
           FROM campus.feed_visible
           CROSS JOIN LATERAL (VALUES
             ('degrees',jsonb_path_query_array(facts,'$.degrees[*]')),
             ('majors',jsonb_path_query_array(facts,'$.majors[*]'))) AS fields(kind,vals)
           CROSS JOIN LATERAL jsonb_array_elements_text(vals) AS v(raw)
           CROSS JOIN LATERAL regexp_split_to_table(raw,'[、,，;；/]') AS t(part)
           WHERE school='hitwh' AND site='employment'
           AND raw !~ '不限|不限制|无要求|未注明|暂无|未知|优先|能力|具备|热爱|任务|仅限|以上|以下|思维'
         )
         SELECT kind,label FROM options
         WHERE label ~ '^[一-龥A-Za-z][一-龥A-Za-z0-9+·-]{1,29}([(（][一-龥A-Za-z0-9+·-]+[)）])?$'
         AND label !~ '相关专业|等专业|等$'
         GROUP BY kind,label ORDER BY count(*) DESC,label",
    )
    .fetch_all(&s.db)
    .await
    .map_err(|_| DB)?;
    let mut result = serde_json::json!({"degrees":[], "majors":[]});
    for (kind, label) in rows {
        result[kind].as_array_mut().unwrap().push(label.into());
    }
    Ok(Json(result))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Filter {
    channel: Option<String>,
    site: Option<String>,
    #[serde(rename = "activeOnly", default)]
    active_only: bool,
    q: Option<String>,
    publisher: Option<String>,
    degree: Option<String>,
    major: Option<String>,
    from: Option<String>,
    to: Option<String>,
    cursor: Option<String>,
    limit: Option<usize>,
}

fn day(s: &str) -> Result<chrono::NaiveDate, StatusCode> {
    if s.len() != 10 {
        return Err(INVALID);
    }
    s.parse().map_err(|_| INVALID)
}

// SQL 只投影客户端允许读取的字段。日期与时间均使用北京时间。
const ARTICLE: &str = "json_build_object('id',id,'channel',channel,'site',site,'title',title,
    'publisher',publisher,'publishedAt',published AT TIME ZONE 'Asia/Shanghai','link',link,
    'summary',summary,'facts',facts,'revision',revision,
    'activeUntil',active_until AT TIME ZONE 'Asia/Shanghai')";

fn response(raw: String) -> Response {
    (
        [(axum::http::header::CONTENT_TYPE, "application/json")],
        raw,
    )
        .into_response()
}
pub async fn articles(
    State(s): State<Accounts>,
    h: HeaderMap,
    Query(f): Query<Filter>,
) -> Result<Response, StatusCode> {
    list(s, h, f, false).await
}
#[derive(Deserialize)]
pub struct ArticleIds {
    ids: Vec<uuid::Uuid>,
}

// 版本列表保持轻量；只有订阅栏目有变化时才批量读取可见标题。
pub async fn titles(
    State(s): State<Accounts>,
    h: HeaderMap,
    Json(batch): Json<ArticleIds>,
) -> Reply {
    authorize(&s, &h, false).await?;
    if batch.ids.is_empty() || batch.ids.len() > 100 {
        return Err(INVALID);
    }
    let items: Vec<serde_json::Value> = sqlx::query_scalar(
        "SELECT jsonb_build_object('id',id,'revision',revision,'title',title)
         FROM campus.feed_visible WHERE school='hitwh' AND id=ANY($1)
         AND (site<>'employment' OR active_until IS NULL OR active_until>now() AT TIME ZONE 'Asia/Shanghai')",
    )
    .bind(&batch.ids)
    .fetch_all(&s.db)
    .await
    .map_err(|_| DB)?;
    Ok(Json(serde_json::json!({"items":items})))
}

pub async fn versions(
    State(s): State<Accounts>,
    h: HeaderMap,
    Query(f): Query<Filter>,
) -> Result<Response, StatusCode> {
    if f.limit.is_some() || f.cursor.is_some() {
        return Err(INVALID);
    }
    list(s, h, f, true).await
}
async fn list(
    s: Accounts,
    h: HeaderMap,
    f: Filter,
    versions: bool,
) -> Result<Response, StatusCode> {
    authorize(&s, &h, false).await?;
    let limit = f.limit.unwrap_or(20);
    let from = f.from.as_deref().map(day).transpose()?;
    let to = f.to.as_deref().map(day).transpose()?;
    if !(1..=100).contains(&limit)
        || !matches!(f.site.as_deref(), None | Some("today" | "employment"))
        || from.zip(to).is_some_and(|(a, b)| a > b)
        || f.channel
            .as_deref()
            .is_some_and(|c| Channel::parse(c).is_err())
        || [&f.q, &f.publisher, &f.major, &f.degree]
            .into_iter()
            .flatten()
            .any(|s| s.trim().is_empty() || s.chars().count() > 128)
    {
        return Err(INVALID);
    }
    let cursor = f
        .cursor
        .map(|v| {
            uuid::Uuid::parse_str(&v)
                .map(|id| id.to_string())
                .map_err(|_| INVALID)
        })
        .transpose()?;
    let sources = if !versions && cursor.is_none() {
        format!("'sources',({SOURCES}),")
    } else {
        String::new()
    };
    let fields = if versions {
        "json_build_object('id',id,'revision',revision,'channel',channel)"
    } else {
        ARTICLE
    };
    // 两项独立判定。没有可判断的值时 bool_or 返回 NULL，按匹配处理。
    let sql=format!("WITH page AS MATERIALIZED (
        SELECT * FROM campus.feed_visible WHERE school='hitwh'
        AND ($1::text IS NULL OR channel=$1)
        AND ($2::text IS NULL OR strpos(lower(concat_ws(' ',title,publisher,facts->>'positions',facts->>'jobCategories',facts->>'majors')),lower($2))>0)
        AND ($3::text IS NULL OR strpos(lower(publisher),lower($3))>0)
        AND ($4::text IS NULL OR published::date >= $4::text::date)
        AND ($5::text IS NULL OR published::date <= $5::text::date)
        AND ($6::text IS NULL OR (published,id)<(SELECT published,id FROM campus.feed_visible WHERE id=$6::text::uuid))
        AND ($8::text IS NULL OR site=$8)
        AND (NOT $9 OR site<>'employment' OR active_until IS NULL OR active_until>now() AT TIME ZONE 'Asia/Shanghai')
        AND ($10::text IS NULL OR site<>'employment' OR COALESCE((
            SELECT bool_or(btrim(d)=$10 OR d ~ '不限|不限制|无要求')
            FROM jsonb_array_elements_text(jsonb_path_query_array(facts,'$.degrees[*]')) AS t(d)
            WHERE btrim(d) NOT IN ('','-','未知','未注明','暂无')),true))
        AND ($11::text IS NULL OR site<>'employment' OR COALESCE((
            SELECT bool_or(strpos(lower(m),lower($11))>0 OR m ~ '不限|不限制|无要求')
            FROM jsonb_array_elements_text(jsonb_path_query_array(facts,'$.majors[*]')) AS t(m)
            WHERE btrim(m) NOT IN ('','-','未知','未注明','暂无')),true))
        ORDER BY published DESC,id DESC LIMIT ($7::bigint+1))
        SELECT json_build_object({sources}'items',coalesce(json_agg({fields} ORDER BY published DESC,id DESC),'[]'),
        'nextCursor',CASE WHEN (SELECT count(*) FROM page)>$7 THEN
        (SELECT id FROM page ORDER BY published DESC,id DESC OFFSET ($7-1) LIMIT 1) END)::text
        FROM (SELECT * FROM page ORDER BY published DESC,id DESC LIMIT $7) selected");
    let raw: String = sqlx::query_scalar(&sql)
        .bind(f.channel)
        .bind(f.q)
        .bind(f.publisher)
        .bind(f.from)
        .bind(f.to)
        .bind(cursor)
        .bind((!versions).then_some(limit as i64))
        .bind(f.site)
        .bind(f.active_only)
        .bind(f.degree.as_deref().map(str::trim))
        .bind(f.major.as_deref().map(str::trim))
        .fetch_one(&s.db)
        .await
        .map_err(|_| DB)?;
    Ok(response(raw))
}

pub async fn article(
    State(s): State<Accounts>,
    h: HeaderMap,
    Path(id): Path<String>,
) -> Result<Response, StatusCode> {
    authorize(&s, &h, false).await?;
    let id = uuid::Uuid::parse_str(&id).map_err(|_| INVALID)?;
    let row: Option<String> = sqlx::query_scalar(&format!(
        "SELECT (SELECT ({ARTICLE}::jsonb || jsonb_build_object('body',
         (SELECT a.body FROM campus.feed_article a WHERE a.id=v.id)))::text
         FROM campus.feed_visible v WHERE v.school='hitwh' AND v.id=$1::text::uuid)"
    ))
    .bind(id.to_string())
    .fetch_one(&s.db)
    .await
    .map_err(|_| DB)?;
    Ok(response(row.ok_or(StatusCode::NOT_FOUND)?))
}
