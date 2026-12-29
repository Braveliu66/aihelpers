use crate::auth::{Accounts, Reply, bearer};
use axum::{
    Json, Router,
    extract::{
        DefaultBodyLimit, FromRequestParts, Path, Query, State,
        rejection::{JsonRejection, QueryRejection},
    },
    http::{StatusCode, request::Parts},
    routing::{get, post, put},
};
use base64::{Engine, engine::general_purpose::STANDARD};
use image::{
    DynamicImage, ImageDecoder,
    codecs::jpeg::{JpegDecoder, JpegEncoder},
};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::{PgConnection, PgPool};
use std::{collections::HashSet, io::Cursor};
use uuid::Uuid;

const INVALID: StatusCode = StatusCode::BAD_REQUEST;
const HIDDEN: StatusCode = StatusCode::NOT_FOUND;
const MAX_CENTS: i32 = 999_999_999;
const MAX_UPLOAD: usize = 7 * 1024 * 1024;
const MAX_JPEG: usize = 512 * 1024;
static DECODERS: tokio::sync::Semaphore = tokio::sync::Semaphore::const_new(2);
type Input<T> = Result<Json<T>, JsonRejection>;

fn db_error(_: sqlx::Error) -> StatusCode {
    StatusCode::INTERNAL_SERVER_ERROR
}

pub fn routes() -> Router<Accounts> {
    Router::new()
        .route(
            "/api/v1/shares",
            get(list)
                .post(create)
                .layer(DefaultBodyLimit::max(MAX_UPLOAD)),
        )
        .route(
            "/api/v1/shares/{id}",
            get(detail)
                .put(edit)
                .delete(remove)
                .layer(DefaultBodyLimit::max(MAX_UPLOAD)),
        )
        .route("/api/v1/shares/photos/{id}", get(photo))
        .route("/api/v1/shares/{id}/like", put(like))
        .route("/api/v1/shares/{id}/favorite", put(favorite))
        .route("/api/v1/shares/{id}/comments", post(comment))
        .route("/api/v1/shares/{id}/reports", post(report))
        .layer(DefaultBodyLimit::max(8192))
}

struct Reader {
    db: PgPool,
    account: i64,
    school: String,
}
impl FromRequestParts<Accounts> for Reader {
    type Rejection = StatusCode;
    async fn from_request_parts(parts: &mut Parts, state: &Accounts) -> Result<Self, StatusCode> {
        // Direct accounts were issued by HITWH only. A later deactivation or
        // reassignment of that student overrides the initial verification.
        let (account, school): (i64, Option<String>) = sqlx::query_as(
            "SELECT a.id, CASE
                WHEN b.active=false THEN NULL
                WHEN a.school_subject IS NOT NULL THEN
                  CASE WHEN NOT EXISTS (SELECT FROM school_identity i
                     WHERE i.school='hitwh' AND (NOT i.active OR i.account_id<>a.id)
                       AND i.browse_subject=a.school_subject)
                    THEN 'hitwh' END
                WHEN b.active THEN b.school
                WHEN a.password_hash IS NOT NULL THEN t.school END
             FROM app_session s JOIN app_account a ON a.id=s.account_id
             LEFT JOIN school_identity b ON b.account_id=a.id
             LEFT JOIN sharing.temporary_access t ON t.account_id=a.id
                AND t.granted_at<=now() AND now()<t.expires_at
             WHERE s.digest=$1 AND s.expires_at>now() AND NOT a.disabled",
        )
        .bind(bearer(&parts.headers)?)
        .fetch_optional(&state.db)
        .await
        .map_err(db_error)?
        .ok_or(StatusCode::UNAUTHORIZED)?;
        Ok(Self {
            db: state.db.clone(),
            account,
            school: school.ok_or(StatusCode::FORBIDDEN)?,
        })
    }
}

fn category_valid(tab: &str, category: &str) -> bool {
    match tab {
        "goods" => matches!(
            category,
            "宿舍神器" | "数码电子" | "学习用品" | "服饰穿搭" | "生活日用" | "运动户外" | "其他"
        ),
        "food" => matches!(
            category,
            "校内食堂" | "校园周边" | "外卖推荐" | "奶茶甜品" | "零食饮料" | "聚餐探店" | "其他"
        ),
        _ => false,
    }
}

#[derive(Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Filters {
    tab: Option<String>,
    category: Option<String>,
    q: Option<String>,
    min_cents: Option<i32>,
    max_cents: Option<i32>,
    price_type: Option<String>,
    months: Option<i32>,
    tried: Option<bool>,
    sort: Option<String>,
    mine: Option<String>,
    offset: Option<i64>,
}

async fn feed(
    r: Reader,
    f: Filters,
    id: Option<Uuid>,
    cache: Option<&crate::browse::Browse>,
) -> Reply {
    let low = f.min_cents.unwrap_or(0);
    let high = f.max_cents.unwrap_or(MAX_CENTS);
    let offset = f.offset.unwrap_or_default();
    if low < 0
        || low > high
        || high > MAX_CENTS
        || offset < 0
        || !matches!(f.tab.as_deref(), None | Some("goods" | "food"))
        || !matches!(f.price_type.as_deref(), None | Some("item" | "person"))
        || !matches!(f.months, None | Some(1 | 3 | 12))
        || !matches!(
            f.sort.as_deref(),
            None | Some("latest" | "likes" | "favorites" | "asc" | "desc")
        )
        || !matches!(
            f.mine.as_deref(),
            None | Some("posts" | "likes" | "favorites")
        )
        || f.q
            .as_ref()
            .is_some_and(|s| s.chars().count() > 80 || s.contains('\0'))
        || f.category.as_deref().is_some_and(|c| {
            !["goods", "food"]
                .iter()
                .any(|t| f.tab.as_deref().is_none_or(|v| v == *t) && category_valid(t, c))
        })
    {
        return Err(INVALID);
    }
    let rows: Vec<String> = sqlx::query_scalar(include_str!("share_feed.sql"))
        .bind(r.school)
        .bind(r.account)
        .bind(id)
        .bind(f.tab)
        .bind(f.category)
        .bind(f.q)
        .bind(low)
        .bind(high)
        .bind(f.price_type)
        .bind(f.months)
        .bind(f.tried.unwrap_or(false))
        .bind(f.mine)
        .bind(f.sort)
        .bind(offset)
        .fetch_all(&r.db)
        .await
        .map_err(db_error)?;
    let mut items: Vec<Value> = rows
        .iter()
        .take(20)
        .map(|s| serde_json::from_str(s))
        .collect::<Result<_, _>>()
        .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?;
    if id.is_some() {
        return items.pop().map(Json).ok_or(HIDDEN);
    }
    crate::appearance::cards::Cards::Shares
        .fill(&r.db, cache, &mut items)
        .await?;
    Ok(Json(json!({"items":items,"hasMore":rows.len()>20})))
}

async fn list(
    r: Reader,
    State(s): State<Accounts>,
    q: Result<Query<Filters>, QueryRejection>,
) -> Reply {
    feed(r, q.map_err(|_| INVALID)?.0, None, Some(&s.browse)).await
}
async fn detail(r: Reader, Path(id): Path<Uuid>) -> Reply {
    feed(r, Filters::default(), Some(id), None).await
}

async fn photo(
    r: Reader,
    State(state): State<Accounts>,
    Path(id): Path<Uuid>,
) -> crate::appearance::PhotoReply {
    sqlx::query(
        "SELECT FROM sharing.photo f JOIN sharing.post p ON p.id=f.post WHERE f.id=$1 AND p.school=$2 AND NOT p.hidden",
    )
    .bind(id)
    .bind(r.school)
    .fetch_optional(&r.db)
    .await
    .map_err(db_error)?
    .ok_or(HIDDEN)?;
    crate::appearance::photo_json(Some(&state.browse), format!("share:{id}"), async {
        sqlx::query_scalar("SELECT f.jpeg FROM sharing.photo f JOIN sharing.post p ON p.id=f.post WHERE f.id=$1 AND NOT p.hidden")
            .bind(id)
            .fetch_optional(&r.db)
            .await
            .map_err(db_error)?
            .ok_or(HIDDEN)
    })
    .await
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Draft {
    org_id: Option<Uuid>,
    tab: String,
    category: String,
    title: String,
    cents: i32,
    price_type: String,
    #[serde(default)]
    link: String,
    #[serde(default)]
    place: String,
    body: String,
    tried: bool,
    photos: Vec<String>,
}

#[test]
fn share_links_need_an_explicit_web_origin() {
    let mut draft = Draft {
        org_id: None,
        tab: "goods".into(),
        category: "其他".into(),
        title: "灯".into(),
        cents: 200,
        price_type: "item".into(),
        link: "https://example.org".into(),
        place: String::new(),
        body: String::new(),
        tried: false,
        photos: vec!["cover".into()],
    };
    assert!(draft.valid());
    draft.link.clear();
    assert!(draft.valid());
    draft.tab = "food".into();
    assert!(draft.valid());
    for invalid in [
        "https:abc",
        "https:/abc",
        "https:///abc",
        "http://u:p@example.org",
        "ftp://abc",
    ] {
        draft.link = invalid.into();
        assert!(!draft.valid(), "{invalid}");
    }
}

fn valid_text(text: &str, max: usize, required: bool) -> bool {
    text.chars().count() <= max && !text.contains('\0') && (!required || !text.trim().is_empty())
}

impl Draft {
    fn valid(&self) -> bool {
        let goods = self.tab == "goods";
        category_valid(&self.tab, &self.category)
            && valid_text(&self.title, 80, true)
            && (0..=MAX_CENTS).contains(&self.cents)
            && (self.price_type == "item" || (!goods && self.price_type == "person"))
            && valid_text(&self.body, 2000, self.tried)
            && valid_text(&self.place, 160, false)
            && (1..=9).contains(&self.photos.len())
            && (self.link.is_empty()
                || (valid_text(&self.link, 2048, true)
                    && !self.link.contains(['\\', '\r', '\n', '\t'])
                    && !self.link.contains(char::is_whitespace)
                    && self.link.split_once("://").is_some_and(|(scheme, rest)| {
                        matches!(scheme.to_ascii_lowercase().as_str(), "http" | "https")
                            && !rest.starts_with('/')
                    })
                    && url::Url::parse(&self.link).is_ok_and(|u| {
                        matches!(u.scheme(), "http" | "https")
                            && u.has_host()
                            && u.username().is_empty()
                            && u.password().is_none()
                    })))
    }
}

// Re-encoding drops EXIF, location, embedded thumbnails and trailing bytes.
pub(crate) fn clean_photo(value: &str) -> Result<Vec<u8>, StatusCode> {
    clean_photo_limited(value, MAX_JPEG)
}

pub(crate) fn clean_photo_limited(value: &str, limit: usize) -> Result<Vec<u8>, StatusCode> {
    let bytes = STANDARD.decode(value).map_err(|_| INVALID)?;
    if bytes.len() > limit {
        return Err(INVALID);
    }
    let mut decoder = JpegDecoder::new(Cursor::new(bytes)).map_err(|_| INVALID)?;
    let (w, h) = decoder.dimensions();
    if w > 4096 || h > 4096 || w * h > 12_000_000 {
        return Err(INVALID);
    }
    let orientation = decoder.orientation().map_err(|_| INVALID)?;
    let mut image = DynamicImage::from_decoder(decoder).map_err(|_| INVALID)?;
    image.apply_orientation(orientation);
    for edge in [1600, 1024, 640] {
        if image.width().max(image.height()) > edge {
            image = image.thumbnail(edge, edge);
        }
        let mut output = Vec::new();
        JpegEncoder::new_with_quality(&mut output, 85)
            .encode_image(&image)
            .map_err(|_| INVALID)?;
        if output.len() <= limit {
            return Ok(output);
        }
    }
    Err(INVALID)
}

enum Photo {
    Keep(Uuid),
    New(Vec<u8>),
}
fn process_photos(values: Vec<String>, editing: bool) -> Result<Vec<Photo>, StatusCode> {
    let mut kept = HashSet::new();
    values
        .into_iter()
        .map(|v| {
            if let Ok(id) = Uuid::parse_str(&v) {
                if !editing || !kept.insert(id) {
                    return Err(INVALID);
                }
                Ok(Photo::Keep(id))
            } else {
                clean_photo(&v).map(Photo::New)
            }
        })
        .collect()
}

async fn identify(db: &mut PgConnection, id: i64) -> Result<(), StatusCode> {
    sqlx::query("INSERT INTO sharing.member(account) VALUES($1) ON CONFLICT DO NOTHING")
        .bind(id)
        .execute(db)
        .await
        .map_err(db_error)?;
    Ok(())
}

async fn write(r: Reader, id: Option<Uuid>, input: Input<Draft>) -> Reply {
    let Json(d) = input.map_err(|_| INVALID)?;
    if !d.valid() {
        return Err(INVALID);
    }
    let permit = DECODERS
        .acquire()
        .await
        .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?;
    let photos = tokio::task::spawn_blocking(move || {
        let _permit = permit;
        process_photos(d.photos, id.is_some())
    })
    .await
    .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)??;
    let mut tx = r.db.begin().await.map_err(db_error)?;
    if let Some(org) = d.org_id {
        crate::appearance::organization(&mut tx, org, r.account).await?;
    }
    identify(&mut tx, r.account).await?;
    let sql = if id.is_some() {
        "UPDATE sharing.post SET tab=$3,category=$4,title=$5,cents=$6,price_type=$7,
            link=$8,place=$9,body=$10,tried=$11
         WHERE school=$1 AND author=$2 AND org IS NOT DISTINCT FROM $12 AND id=$13 AND NOT hidden RETURNING id"
    } else {
        "INSERT INTO sharing.post(school,author,tab,category,title,cents,price_type,link,place,body,tried,org)
         VALUES($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12) RETURNING id"
    };
    let mut query = sqlx::query_scalar::<_, Uuid>(sql)
        .bind(r.school)
        .bind(r.account)
        .bind(d.tab)
        .bind(d.category)
        .bind(d.title.trim())
        .bind(d.cents)
        .bind(d.price_type)
        .bind(d.link.trim())
        .bind(d.place.trim())
        .bind(d.body.trim())
        .bind(d.tried)
        .bind(d.org_id);
    if let Some(post) = id {
        query = query.bind(post)
    }
    let post = query
        .fetch_optional(&mut *tx)
        .await
        .map_err(db_error)?
        .ok_or(HIDDEN)?;
    let mut ordered = Vec::new();
    for (position, photo) in photos.into_iter().enumerate() {
        let position = position as i32;
        let photo_id: Uuid = match photo {
            Photo::Keep(photo_id) => sqlx::query_scalar(
                "UPDATE sharing.photo SET position=$2 WHERE post=$1 AND id=$3 RETURNING id",
            )
            .bind(post)
            .bind(position)
            .bind(photo_id)
            .fetch_optional(&mut *tx)
            .await
            .map_err(db_error)?
            .ok_or(INVALID)?,
            Photo::New(bytes) => sqlx::query_scalar(
                "INSERT INTO sharing.photo(post,position,jpeg) VALUES($1,$2,$3) RETURNING id",
            )
            .bind(post)
            .bind(position)
            .bind(bytes)
            .fetch_one(&mut *tx)
            .await
            .map_err(db_error)?,
        };
        ordered.push(photo_id);
    }
    if id.is_some() {
        sqlx::query("DELETE FROM sharing.photo WHERE post=$1 AND NOT (id=ANY($2))")
            .bind(post)
            .bind(ordered)
            .execute(&mut *tx)
            .await
            .map_err(db_error)?;
    }
    tx.commit().await.map_err(db_error)?;
    Ok(Json(json!({"id":post})))
}

async fn create(r: Reader, input: Input<Draft>) -> Reply {
    write(r, None, input).await
}
async fn edit(r: Reader, Path(id): Path<Uuid>, input: Input<Draft>) -> Reply {
    write(r, Some(id), input).await
}
async fn remove(r: Reader, Path(id): Path<Uuid>) -> Reply {
    let deleted = sqlx::query("DELETE FROM sharing.post WHERE id=$1 AND school=$2 AND author=$3 AND NOT hidden")
        .bind(id)
        .bind(r.school)
        .bind(r.account)
        .execute(&r.db)
        .await
        .map_err(db_error)?;
    if deleted.rows_affected() == 0 {
        return Err(HIDDEN);
    }
    Ok(Json(json!({})))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Switch {
    enabled: bool,
}

async fn visible(tx: &mut PgConnection, r: &Reader, id: Uuid) -> Result<(), StatusCode> {
    sqlx::query("SELECT FROM sharing.post WHERE id=$1 AND school=$2 AND NOT hidden FOR SHARE")
        .bind(id)
        .bind(&r.school)
        .fetch_optional(tx)
        .await
        .map_err(db_error)?
        .ok_or(HIDDEN)?;
    Ok(())
}

async fn react(r: Reader, id: Uuid, kind: &str, input: Input<Switch>) -> Reply {
    let Json(toggle) = input.map_err(|_| INVALID)?;
    let mut tx = r.db.begin().await.map_err(db_error)?;
    visible(&mut tx, &r, id).await?;
    let sql = if toggle.enabled {
        "INSERT INTO sharing.reaction(post,account,kind) VALUES($1,$2,$3) ON CONFLICT DO NOTHING"
    } else {
        "DELETE FROM sharing.reaction WHERE post=$1 AND account=$2 AND kind=$3"
    };
    sqlx::query(sql)
        .bind(id)
        .bind(r.account)
        .bind(kind)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    tx.commit().await.map_err(db_error)?;
    Ok(Json(json!({})))
}
async fn like(r: Reader, Path(id): Path<Uuid>, input: Input<Switch>) -> Reply {
    react(r, id, "like", input).await
}
async fn favorite(r: Reader, Path(id): Path<Uuid>, input: Input<Switch>) -> Reply {
    react(r, id, "favorite", input).await
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Comment {
    body: String,
    reply_to: Option<Uuid>,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Report {
    body: String,
}

async fn comment(r: Reader, Path(id): Path<Uuid>, input: Input<Comment>) -> Reply {
    let Json(c) = input.map_err(|_| INVALID)?;
    if !valid_text(&c.body, 500, true) {
        return Err(INVALID);
    }
    let mut tx = r.db.begin().await.map_err(db_error)?;
    visible(&mut tx, &r, id).await?;
    identify(&mut tx, r.account).await?;
    let result = sqlx::query(
        "INSERT INTO sharing.comment(post,author,body,reply_to)
        SELECT $1,$2,$3,$4 WHERE $4::uuid IS NULL OR EXISTS
        (SELECT FROM sharing.comment WHERE post=$1 AND id=$4)",
    )
    .bind(id)
    .bind(r.account)
    .bind(c.body.trim())
    .bind(c.reply_to)
    .execute(&mut *tx)
    .await
    .map_err(db_error)?;
    if result.rows_affected() == 0 {
        return Err(INVALID);
    }
    tx.commit().await.map_err(db_error)?;
    Ok(Json(json!({})))
}

async fn report(r: Reader, Path(id): Path<Uuid>, input: Input<Report>) -> Reply {
    let Json(c) = input.map_err(|_| INVALID)?;
    if !valid_text(&c.body, 500, true) {
        return Err(INVALID);
    }
    let mut tx = r.db.begin().await.map_err(db_error)?;
    visible(&mut tx, &r, id).await?;
    sqlx::query(
        "INSERT INTO sharing.report(post,account,body) VALUES($1,$2,$3)
        ON CONFLICT(post,account) DO UPDATE SET body=excluded.body,created_at=now()",
    )
    .bind(id)
    .bind(r.account)
    .bind(c.body.trim())
    .execute(&mut *tx)
    .await
    .map_err(db_error)?;
    tx.commit().await.map_err(db_error)?;
    Ok(Json(json!({})))
}
