use super::*;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

#[derive(Deserialize, Serialize, Default)]
#[serde(default, deny_unknown_fields)]
struct Audience {
    mode: String,
    accounts: Vec<i64>,
    schools: Vec<String>,
    colleges: Vec<String>,
    grades: Vec<String>,
    majors: Vec<String>,
}
impl Audience {
    fn parse(v: &Value) -> Result<Value> {
        let a: Self = serde_json::from_value(v.clone()).map_err(|_| INVALID)?;
        let filters = [&a.schools, &a.colleges, &a.grades, &a.majors];
        if filters
            .iter()
            .flat_map(|f| f.iter())
            .any(|x| x.is_empty() || x.len() > 256 || x.trim() != x)
            || a.accounts.iter().any(|id| *id <= 0)
        {
            return Err(INVALID);
        }
        match (
            a.mode.as_str(),
            !a.accounts.is_empty(),
            filters.iter().any(|f| !f.is_empty()),
        ) {
            ("all", false, false) | ("accounts", true, false) | ("students", false, true) => {
                Ok(json!(a))
            }
            _ => Err(INVALID),
        }
    }
}
pub(super) async fn tasks(db: &PgPool) -> Result<Value> {
    let mut data:Value=sqlx::query_scalar("SELECT jsonb_build_object(
  'events',(SELECT count(*) FROM campus.event_revision WHERE state='pending'),
  'eventReports',(SELECT count(*) FROM campus.event_report WHERE NOT handled),
  'posts',(SELECT count(*) FROM experience.post_version v JOIN experience.post p ON p.id=v.post WHERE v.state='pending' AND NOT p.hidden),
  'reports',(SELECT count(*) FROM experience.report r JOIN experience.post_version v ON v.post=r.post AND v.state='published' WHERE NOT r.done),
  'sources',(SELECT count(*) FROM campus.feed_source WHERE enabled AND NOT paused AND (last_error IS NOT NULL OR next_check<now()-interval '1 day')),
  'rooms',(SELECT count(*) FROM school_room_run WHERE school='hitwh'
      AND run_date=(now() AT TIME ZONE 'Asia/Shanghai')::date AND state NOT IN ('running','done')),
  'jobs',(SELECT count(*) FROM school_job WHERE state IN ('failed','verification') AND updated_at>now()-interval '24 hours'))")
  .fetch_one(db).await?;
    if sqlx::query_scalar::<_, bool>("SELECT to_regclass('friendship.review') IS NOT NULL")
        .fetch_one(db)
        .await?
    {
        let (reviews,reports):(i64,i64)=sqlx::query_as("SELECT (SELECT count(*) FROM friendship.review WHERE state='pending'), (SELECT count(*) FROM friendship.report WHERE state IN ('pending','appeal'))").fetch_one(db).await?;
        data["reviews"] = json!(reviews);
        data["appeals"] = json!(reports);
    }
    Ok(data)
}
pub(super) async fn history(db: &PgPool, offset: i64) -> Result<Value> {
    let items:Vec<Value>=sqlx::query_scalar("WITH page AS (SELECT * FROM management.notice ORDER BY created DESC,id DESC LIMIT 20 OFFSET $1)
 SELECT to_jsonb(p)||jsonb_build_object('total',t.total,'delivered',t.delivered,'opened',t.opened)
 FROM page p CROSS JOIN LATERAL (SELECT count(*) total,count(delivered) delivered,count(opened) opened
   FROM management.notice_recipient WHERE notice=p.id) t ORDER BY created DESC,id DESC")
   .bind(offset).fetch_all(db).await?;
    Ok(json!({"items":items}))
}
pub(super) async fn action(db: &PgPool, actor: &str, path: &str, v: &Value) -> Result<Value> {
    let mut tx = db.begin().await?;
    let id;
    let reason;
    let mut result = json!({});
    match path {
        "notices/preview" | "notices/publish" => {
            let title = field(v, "title")?.trim();
            let body = v["body"].as_str().unwrap_or_default().trim();
            if title.chars().count() > 80 || body.is_empty() || body.chars().count() > 2000 {
                return Err(INVALID);
            }
            let audience = Audience::parse(&v["audience"])?;
            let accounts: Vec<i64> = sqlx::query_scalar(
                "SELECT account FROM management.notice_audience($1) ORDER BY account",
            )
            .bind(&audience)
            .fetch_all(&mut *tx)
            .await?;
            let count = accounts.len();
            if count == 0 {
                return Err(Error(Code::BAD_REQUEST, "没有符合条件的有效账号"));
            }
            let proof = hex::encode(Sha256::digest(
                json!([actor, title, body, audience, accounts]).to_string(),
            ));
            if path == "notices/preview" {
                return Ok(json!({"count":count,"proof":proof}));
            }
            if v["proof"] != proof {
                return Err(Error(Code::CONFLICT, "接收范围或内容已变化，请重新预览"));
            }
            let request = field(v, "request")?;
            if request.len() != 36 || !request.bytes().all(|b| b.is_ascii_hexdigit() || b == b'-') {
                return Err(INVALID);
            }
            id = sqlx::query_scalar::<_, String>(
                "INSERT INTO management.notice(id,actor,title,body,audience)
      SELECT $1::text::uuid,$2,$3,$4,$5 WHERE pg_input_is_valid($1,'uuid')
      ON CONFLICT DO NOTHING RETURNING id::text",
            )
            .bind(request)
            .bind(actor)
            .bind(title)
            .bind(body)
            .bind(&audience)
            .fetch_optional(&mut *tx)
            .await?
            .ok_or(CONFLICT)?;
            sqlx::query("INSERT INTO management.notice_recipient(notice,account) SELECT $1::text::uuid,x FROM unnest($2::bigint[]) x")
        .bind(&id).bind(accounts).execute(&mut *tx).await?;
            reason = format!("发布通知，目标 {count} 人");
            result = json!({"id":id,"count":count});
        }
        "notices/withdraw" => {
            reason = field(v, "reason")?.to_owned();
            id=sqlx::query_scalar::<_,String>("UPDATE management.notice SET withdrawn=now() WHERE id::text=$1 AND withdrawn IS NULL RETURNING id::text")
       .bind(field(v,"id")?).fetch_optional(&mut *tx).await?.ok_or(CONFLICT)?;
        }
        "notices/receipts" => {
            id = field(v, "id")?.to_string();
            let page = v["page"].as_u64().unwrap_or(1).clamp(1, 1_000_000);
            let items:Vec<Value>=sqlx::query_scalar("SELECT jsonb_build_object('account',account::text,'delivered',delivered,'opened',opened)
      FROM management.notice_recipient WHERE notice::text=$1 ORDER BY account LIMIT 20 OFFSET $2")
      .bind(&id).bind((page as i64-1)*20).fetch_all(&mut *tx).await?;
            reason = format!("查看通知回执，第 {page} 页");
            result = json!({"items":items});
        }
        _ => return Err(INVALID),
    }
    if path != "notices/receipts" {
        sqlx::query("SELECT pg_notify('youpu_live',account || ':notices') FROM management.notice_recipient WHERE notice=$1::text::uuid")
       .bind(&id).execute(&mut *tx).await?;
    }
    audit(&mut *tx, actor, path, &id, &reason, true).await?;
    tx.commit().await?;
    Ok(result)
}
