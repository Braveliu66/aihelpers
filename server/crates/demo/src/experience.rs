use crate::auth::{Accounts, Reply, bearer};
use axum::{
    Json, Router,
    extract::{DefaultBodyLimit, FromRequestParts, Path, Query, State},
    http::{StatusCode as Code, request::Parts},
    routing::get,
};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::{Postgres, Transaction};
use uuid::Uuid;
const BAD: Code = Code::BAD_REQUEST;
const GONE: Code = Code::NOT_FOUND;
const STALE: Code = Code::CONFLICT;
const CATEGORIES: [&str; 8] = [
    "选课学习",
    "考试考证",
    "竞赛科研",
    "升学",
    "实习就业",
    "校园办事",
    "校园生活",
    "其他",
];
fn fail(_e: sqlx::Error) -> Code {
    #[cfg(test)]
    eprintln!("{_e}");
    Code::INTERNAL_SERVER_ERROR
}

pub fn routes() -> Router<Accounts> {
    Router::new()
        .route("/api/v1/experiences", get(feed).post(write))
        .route("/api/v1/experiences/me", get(me))
        .route("/api/v1/experiences/photos/{id}", get(photo))
        .layer(DefaultBodyLimit::max(7 * 1024 * 1024))
}

struct Reader {
    tx: Transaction<'static, Postgres>,
    account: i64,
    school: String,
}
impl FromRequestParts<Accounts> for Reader {
    type Rejection = Code;
    async fn from_request_parts(parts: &mut Parts, state: &Accounts) -> Result<Self, Code> {
        let token = bearer(&parts.headers)?;
        let mut tx = state.db.begin().await.map_err(fail)?;
        sqlx::query("SET LOCAL search_path=experience,pg_catalog,public")
            .execute(&mut *tx)
            .await
            .map_err(fail)?;
        let (account,school):(i64,Option<String>)=sqlx::query_as("SELECT m.account,m.school FROM app_session s JOIN people m ON m.account=s.account_id WHERE s.digest=$1 AND s.expires_at>now()")
   .bind(token).fetch_optional(&mut *tx).await.map_err(fail)?.ok_or(Code::UNAUTHORIZED)?;
        let school = school.ok_or(Code::FORBIDDEN)?;
        sqlx::query("SELECT set_config('experience.viewer',$1,true)")
            .bind(account.to_string())
            .execute(&mut *tx)
            .await
            .map_err(fail)?;
        sqlx::query("INSERT INTO member(account) VALUES($1) ON CONFLICT DO NOTHING")
            .bind(account)
            .execute(&mut *tx)
            .await
            .map_err(fail)?;
        Ok(Self {
            tx,
            account,
            school,
        })
    }
}

#[derive(Default, Deserialize)]
#[serde(default, deny_unknown_fields)]
struct Filter {
    id: Option<Uuid>,
    kind: String,
    mine: String,
    q: String,
    scope: String,
    categories: String,
    status: String,
    sort: String,
    offset: u32,
}
async fn feed(mut r: Reader, State(s): State<Accounts>, Query(f): Query<Filter>) -> Reply {
    if !matches!(f.kind.as_str(), "" | "story" | "help")
        || !matches!(
            f.mine.as_str(),
            "" | "posts" | "answers" | "favorites" | "draft"
        )
        || !matches!(f.scope.as_str(), "" | "school" | "college")
        || !matches!(f.status.as_str(), "" | "solved" | "open")
        || !matches!(f.sort.as_str(), "" | "likes" | "favorites")
        || f.q.len() > 512
        || f.categories.len() > 512
    {
        return Err(BAD);
    }
    let mut rows: Vec<Value> = sqlx::query_scalar(include_str!("experience_feed.sql"))
        .bind(r.account)
        .bind(f.id)
        .bind(f.kind)
        .bind(f.mine)
        .bind(f.q)
        .bind(f.scope)
        .bind(f.categories)
        .bind(f.status)
        .bind(f.sort)
        .bind(i64::from(f.offset))
        .fetch_all(&mut *r.tx)
        .await
        .map_err(fail)?;
    if f.id.is_some() && rows.is_empty() {
        return Err(GONE);
    }
    let more = rows.len() > 20;
    rows.truncate(20);
    r.tx.commit().await.map_err(fail)?;
    crate::appearance::cards::Cards::Experience
        .fill(&s.db, Some(&s.browse), &mut rows)
        .await?;
    Ok(Json(json!({"items":rows,"more":more})))
}

async fn me(mut r: Reader) -> Reply {
    let v:Value=sqlx::query_scalar("SELECT jsonb_build_object('alias',a.nickname,'byline',campus.signature(a,NULL),'useCollege',college_enabled,'college',u.college,
 'orgs',ARRAY(SELECT jsonb_build_object('id',o.id,'name',o.name)
    FROM campus.event_org o WHERE o.active AND o.account=m.account ORDER BY o.name),
 'answers',answers,'replies',replies,'accepted',accepted,
 'colleges',ARRAY(SELECT jsonb_build_object('id',c.id,'name',c.name) FROM campus.colleges c JOIN campus.campuses s ON s.id=c.campus WHERE s.school=u.school ORDER BY c.name),
 'messages',ARRAY(SELECT jsonb_build_object('id',n.id,'post',n.post,'title',v.title,'kind',n.kind,'seen',n.seen,'reply',n.reply)
 FROM notification n JOIN post p ON p.id=n.post JOIN post_version v ON v.post=p.id AND v.state='published'
 WHERE n.recipient=m.account AND visible(p,m.account) ORDER BY n.seen,n.created DESC LIMIT 100),
 'archives',ARRAY(SELECT jsonb_build_object('source',c.source,'story',c.story,'finished',c.finished,'saved',c.saved,'state',v.state)
 FROM conversion c JOIN post p ON p.id=c.story JOIN post_version v ON v.post=p.id AND v.state<>'old'
 WHERE p.author=m.account AND visible(p,m.account) AND (NOT c.finished OR v.state='published') ORDER BY c.source))
 FROM member m JOIN people u USING(account) JOIN campus.appearance a USING(account) WHERE m.account=$1")
 .bind(r.account).fetch_one(&mut *r.tx).await.map_err(fail)?;
    r.tx.commit().await.map_err(fail)?;
    Ok(Json(v))
}
async fn photo(
    mut r: Reader,
    State(state): State<Accounts>,
    Path(id): Path<Uuid>,
) -> crate::appearance::PhotoReply {
    let published:bool=sqlx::query_scalar("SELECT v.state='published' FROM photo f
        JOIN post_version v ON v.id=f.version JOIN post p ON p.id=v.post
        WHERE f.id=$1 AND visible(p,$2) AND (v.state='published' OR (p.author=$2 AND v.state<>'old'))")
        .bind(id).bind(r.account).fetch_optional(&mut *r.tx).await.map_err(fail)?.ok_or(GONE)?;
    if !published {
        return crate::appearance::photo_json(None, String::new(), async {
            sqlx::query_scalar("SELECT jpeg FROM photo WHERE id=$1")
                .bind(id)
                .fetch_optional(&mut *r.tx)
                .await
                .map_err(fail)?
                .ok_or(GONE)
        })
        .await;
    }
    r.tx.commit().await.map_err(fail)?;
    crate::appearance::photo_json(Some(&state.browse), format!("experience:{id}"), async {
        sqlx::query_scalar("SELECT jpeg FROM experience.photo WHERE id=$1")
            .bind(id)
            .fetch_optional(&state.db)
            .await
            .map_err(fail)?
            .ok_or(GONE)
    })
    .await
}

#[derive(Default, Deserialize)]
#[serde(default, deny_unknown_fields)]
struct Action {
    #[serde(rename = "orgId")]
    org: Option<Uuid>,
    op: String,
    id: Option<Uuid>,
    version: Option<Uuid>,
    reply: Option<Uuid>,
    body: String,
    kind: String,
    title: String,
    categories: Vec<String>,
    colleges: Vec<Uuid>,
    photos: Vec<String>,
    source: Option<Uuid>,
    revision: Option<i64>,
    device: Option<Uuid>,
    enabled: Option<bool>,
}
fn valid(s: &str, n: usize) -> bool {
    !s.trim().is_empty() && s.chars().count() <= n && !s.contains('\0')
}
type Answer = Result<Value, Code>;
async fn write(mut r: Reader, Json(a): Json<Action>) -> Reply {
    let db = &mut *r.tx;
    let who = r.account;
    let out = match a.op.as_str() {
        "submit" => submit(&mut r, a).await?,
        "setting" => {
            let col = match a.kind.as_str() {
                "answers" => "answers",
                "replies" => "replies",
                "accepted" => "accepted",
                "college" => "college_enabled",
                _ => return Err(BAD),
            };
            sqlx::query(&format!("UPDATE member SET {col}=$2 WHERE account=$1"))
                .bind(who)
                .bind(a.enabled.ok_or(BAD)?)
                .execute(db)
                .await
                .map_err(fail)?;
            json!({})
        }
        "read" => {
            sqlx::query("UPDATE notification SET seen=true WHERE recipient=$1 AND id=$2")
                .bind(who)
                .bind(a.id.ok_or(BAD)?)
                .execute(db)
                .await
                .map_err(fail)?;
            json!({})
        }
        "confirm" => {
            let source = a.source.ok_or(BAD)?;
            let story = a.id.ok_or(BAD)?;
            let device = a.device.ok_or(BAD)?;
            let revision = a.revision.ok_or(BAD)?;
            sqlx::query("SELECT FROM post WHERE id=$1 FOR UPDATE")
                .bind(source)
                .execute(&mut *db)
                .await
                .map_err(fail)?;
            let ok:bool=sqlx::query_scalar("SELECT finished FROM conversion c JOIN post p ON p.id=c.story WHERE source=$1 AND story=$2 AND device=$3 AND p.author=$4 AND visible(p,$4)")
    .bind(source).bind(story).bind(device).bind(who).fetch_optional(&mut *db).await.map_err(fail)?.ok_or(GONE)?;
            if ok {
                json!({"finished":true})
            } else {
                let changed=sqlx::query("UPDATE conversion c SET saved=$1 FROM post p WHERE c.source=p.id AND p.author=$2 AND c.story=$3 AND p.revision=$1 AND visible(p,$2)")
    .bind(revision).bind(who).bind(story).execute(&mut *db).await.map_err(fail)?;
                if changed.rows_affected() != 1 {
                    return Err(STALE);
                }
                let done: bool = sqlx::query_scalar("SELECT publish($1)")
                    .bind(story)
                    .fetch_one(db)
                    .await
                    .map_err(fail)?;
                json!({"finished":done})
            }
        }
        _ => interact(&mut r, a).await?,
    };
    r.tx.commit().await.map_err(fail)?;
    Ok(Json(out))
}

async fn submit(r: &mut Reader, mut a: Action) -> Answer {
    let db = &mut *r.tx;
    let who = r.account;
    a.categories.sort();
    a.categories.dedup();
    a.colleges.sort();
    a.colleges.dedup();
    if !valid(&a.title, 120)
        || !valid(&a.body, 20000)
        || a.categories.is_empty()
        || a.categories
            .iter()
            .any(|s| !CATEGORIES.contains(&s.as_str()))
        || !matches!(a.kind.as_str(), "help" | "story")
        || a.photos.len() > 9
    {
        return Err(BAD);
    }
    let n:i64=sqlx::query_scalar("SELECT count(*) FROM campus.colleges c JOIN campus.campuses s ON s.id=c.campus WHERE s.school=$1 AND c.id=ANY($2)")
 .bind(&r.school).bind(&a.colleges).fetch_one(&mut *db).await.map_err(fail)?;
    if n != a.colleges.len() as i64 {
        return Err(BAD);
    }
    if let Some(org) = a.org {
        crate::appearance::organization(db, org, who).await?;
    }
    if let Some(source) = a.source {
        if a.kind != "story" || a.id.is_some() || a.device.is_none() || a.revision.is_none() {
            return Err(BAD);
        }
        let existing:Option<(Uuid,bool)>=sqlx::query_as("SELECT c.story,c.finished FROM conversion c JOIN post p ON p.id=c.story WHERE c.source=$1 AND p.author=$2 AND c.device=$3")
   .bind(source).bind(who).bind(a.device).fetch_optional(&mut *db).await.map_err(fail)?;
        if let Some((story, true)) = existing {
            return Ok(json!({"id":story,"finished":true}));
        }
        let allowed:Option<Vec<Uuid>>=sqlx::query_scalar("SELECT ARRAY(SELECT college FROM post_college WHERE post=p.id ORDER BY college) FROM post p JOIN post_version v ON v.post=p.id AND v.state='published'
  WHERE p.id=$1 AND p.author=$2 AND visible(p,$2) AND p.org IS NOT DISTINCT FROM $5 AND p.kind='help' AND (manual OR accepted IS NOT NULL) AND p.revision=$3 AND v.id=$4
  AND NOT EXISTS(SELECT FROM post_version WHERE post=p.id AND state='pending') FOR UPDATE OF p")
  .bind(source).bind(who).bind(a.revision).bind(a.version).bind(a.org).fetch_optional(&mut *db).await.map_err(fail)?;
        if allowed.as_ref() != Some(&a.colleges) {
            return Err(STALE);
        }
        if let Some((story, false)) = existing {
            let returned: bool = sqlx::query_scalar(
                "SELECT EXISTS(SELECT FROM post_version WHERE post=$1 AND state='returned')",
            )
            .bind(story)
            .fetch_one(&mut *db)
            .await
            .map_err(fail)?;
            if !returned {
                return Ok(json!({"id":story}));
            }
            a.id = Some(story);
        }
    }
    let post: Uuid = if let Some(id) = a.id {
        let ok:Option<Uuid>=sqlx::query_scalar("SELECT id FROM post p WHERE id=$1 AND author=$2 AND visible(p,$2) AND kind=$3 AND org IS NOT DISTINCT FROM $6
    AND ARRAY(SELECT college FROM post_college WHERE post=p.id ORDER BY college)=$4
    AND NOT EXISTS(SELECT FROM conversion c WHERE (c.source=p.id OR (c.story=p.id AND $5::uuid IS NULL)) AND NOT c.finished)
    FOR UPDATE")
   .bind(id).bind(who).bind(&a.kind).bind(&a.colleges).bind(a.source).bind(a.org).fetch_optional(&mut *db).await.map_err(fail)?;
        if ok.is_none() {
            return Err(STALE);
        }
        sqlx::query("UPDATE post_version SET state='old' WHERE post=$1 AND state='returned'")
            .bind(id)
            .execute(&mut *db)
            .await
            .map_err(fail)?;
        id
    } else {
        let id: Uuid = sqlx::query_scalar(
            "INSERT INTO post(author,school,kind,campus_wide,org) VALUES($1,$2,$3,$4,$5) RETURNING id",
        )
        .bind(who)
        .bind(&r.school)
        .bind(&a.kind)
        .bind(a.colleges.is_empty())
        .bind(a.org)
        .fetch_one(&mut *db)
        .await
        .map_err(fail)?;
        sqlx::query("INSERT INTO post_college SELECT $1,unnest($2::uuid[])")
            .bind(id)
            .bind(a.colleges)
            .execute(&mut *db)
            .await
            .map_err(fail)?;
        id
    };
    let version:Uuid=sqlx::query_scalar("INSERT INTO post_version(post,title,body) VALUES($1,$2,$3) ON CONFLICT DO NOTHING RETURNING id")
  .bind(post).bind(a.title.trim()).bind(a.body.trim()).fetch_optional(&mut *db).await.map_err(fail)?.ok_or(STALE)?;
    sqlx::query("INSERT INTO post_category SELECT $1,unnest($2::text[])")
        .bind(version)
        .bind(a.categories)
        .execute(&mut *db)
        .await
        .map_err(fail)?;
    for (i, pic) in a.photos.into_iter().enumerate() {
        let jpeg = if let Ok(id) = Uuid::parse_str(&pic) {
            sqlx::query_scalar::<_,Vec<u8>>("SELECT f.jpeg FROM photo f JOIN post_version v ON f.version=v.id WHERE f.id=$1 AND (v.post=$2 OR v.post=$3)")
    .bind(id).bind(post).bind(a.source).fetch_optional(&mut *db).await.map_err(fail)?.ok_or(BAD)?
        } else {
            tokio::task::spawn_blocking(move || crate::shares::clean_photo(&pic))
                .await
                .map_err(|_| BAD)??
        };
        sqlx::query("INSERT INTO photo(version,position,jpeg) VALUES($1,$2,$3)")
            .bind(version)
            .bind(i as i32)
            .bind(jpeg)
            .execute(&mut *db)
            .await
            .map_err(fail)?;
    }
    if let Some(source) = a.source {
        let res=sqlx::query("INSERT INTO conversion(source,source_version,story,device,saved) VALUES($1,$2,$3,$4,$5)
   ON CONFLICT(source) DO UPDATE SET source_version=excluded.source_version,saved=excluded.saved WHERE conversion.story=excluded.story AND conversion.device=excluded.device AND NOT conversion.finished")
   .bind(source).bind(a.version).bind(post).bind(a.device).bind(a.revision).execute(&mut *db).await.map_err(fail)?;
        if res.rows_affected() != 1 {
            return Err(STALE);
        }
    }
    let state = if a.org.is_some() {
        sqlx::query("UPDATE post_version SET state='approved' WHERE id=$1 AND state='pending'")
            .bind(version)
            .execute(&mut *db)
            .await
            .map_err(fail)?;
        if !sqlx::query_scalar::<_, bool>("SELECT publish($1)")
            .bind(post)
            .fetch_one(db)
            .await
            .map_err(fail)?
        {
            return Err(STALE);
        }
        "published"
    } else {
        "pending"
    };
    Ok(json!({"id":post,"version":version,"state":state}))
}

async fn interact(r: &mut Reader, a: Action) -> Answer {
    let db = &mut *r.tx;
    let who = r.account;
    let id = a.id.ok_or(BAD)?;
    let (author,help,solved,accepted,prompted):(i64,bool,bool,Option<Uuid>,bool)=sqlx::query_as(
 "SELECT author,kind='help',manual OR accepted IS NOT NULL,accepted,prompted FROM post p WHERE id=$1 AND visible(p,$2)
 AND (($3 AND author=$2) OR EXISTS(SELECT FROM post_version WHERE post=p.id AND state='published')) FOR UPDATE")
 .bind(id).bind(who).bind(a.op=="withdraw").fetch_optional(&mut *db).await.map_err(fail)?.ok_or(GONE)?;
    let mut recipient = author;
    let mut top = false;
    if let Some(reply) = a.reply {
        (recipient, top) = sqlx::query_as(
            "SELECT author,parent IS NULL FROM reply WHERE post=$1 AND id=$2 AND NOT hidden",
        )
        .bind(id)
        .bind(reply)
        .fetch_optional(&mut *db)
        .await
        .map_err(fail)?
        .ok_or(BAD)?;
    }
    let mut notice = None;
    let mut prompt = false;
    let mut bump = false;
    match a.op.as_str() {
        "withdraw" if who == author => {
            sqlx::query("DELETE FROM post WHERE id IN (SELECT story FROM conversion WHERE source=$1 AND NOT finished)").bind(id).execute(&mut *db).await.map_err(fail)?;
            sqlx::query("DELETE FROM post WHERE id=$1")
                .bind(id)
                .execute(db)
                .await
                .map_err(fail)?;
            return Ok(json!({}));
        }
        "reply" if valid(&a.body, 5000) => {
            let rid: Uuid = sqlx::query_scalar(
                "INSERT INTO reply(post,author,parent,body) VALUES($1,$2,$3,$4) RETURNING id",
            )
            .bind(id)
            .bind(who)
            .bind(a.reply)
            .bind(a.body.trim())
            .fetch_one(&mut *db)
            .await
            .map_err(fail)?;
            notice = Some((
                rid,
                if help && a.reply.is_none() {
                    "answer"
                } else {
                    "reply"
                },
            ));
            bump = true;
        }
        "remove" if a.reply.is_some() && recipient == who => {
            sqlx::query("UPDATE reply SET hidden=true WHERE id=$1")
                .bind(a.reply)
                .execute(&mut *db)
                .await
                .map_err(fail)?;
            sqlx::query("DELETE FROM notification WHERE reply=$1")
                .bind(a.reply)
                .execute(&mut *db)
                .await
                .map_err(fail)?;
            sqlx::query("UPDATE post SET accepted=NULLIF(accepted,$2) WHERE id=$1")
                .bind(id)
                .bind(a.reply)
                .execute(&mut *db)
                .await
                .map_err(fail)?;
            bump = true;
        }
        "solve" if help && who == author => {
            let on = a.enabled.ok_or(BAD)?;
            if let Some(rid) = a.reply {
                if !top || !on {
                    return Err(BAD);
                }
                if accepted != Some(rid) {
                    notice = Some((rid, "accepted"))
                }
            }
            prompt = on && !solved && !prompted;
            sqlx::query(
                "UPDATE post SET manual=$2,accepted=$3,prompted=prompted OR $4 WHERE id=$1",
            )
            .bind(id)
            .bind(on && a.reply.is_none())
            .bind(a.reply)
            .bind(prompt)
            .execute(&mut *db)
            .await
            .map_err(fail)?;
            bump = true;
        }
        "favorite" | "like" => {
            if (a.op == "favorite" && a.reply.is_some())
                || (a.op == "like" && ((help && !top) || (!help && a.reply.is_some())))
            {
                return Err(BAD);
            }
            let sql = if a.enabled.ok_or(BAD)? {
                "INSERT INTO reaction(post,reply,account,kind) VALUES($1,$2,$3,$4) ON CONFLICT DO NOTHING"
            } else {
                "DELETE FROM reaction WHERE post=$1 AND reply IS NOT DISTINCT FROM $2 AND account=$3 AND kind=$4"
            };
            sqlx::query(sql)
                .bind(id)
                .bind(a.reply)
                .bind(who)
                .bind(a.op)
                .execute(&mut *db)
                .await
                .map_err(fail)?;
        }
        "report" if valid(&a.body, 500) => {
            sqlx::query("INSERT INTO report(post,reply,account,reason) VALUES($1,$2,$3,$4)")
                .bind(id)
                .bind(a.reply)
                .bind(who)
                .bind(a.body)
                .execute(&mut *db)
                .await
                .map_err(fail)?;
        }
        _ => return Err(BAD),
    }
    if bump {
        sqlx::query("UPDATE post SET revision=revision+1 WHERE id=$1")
            .bind(id)
            .execute(&mut *db)
            .await
            .map_err(fail)?;
    }
    if let Some((rid, kind)) = notice
        && recipient != who
    {
        sqlx::query("INSERT INTO notification(recipient,post,reply,kind) SELECT account,$2,$3,$4 FROM member WHERE account=$1 AND CASE $4 WHEN 'answer' THEN answers WHEN 'accepted' THEN accepted ELSE replies END")
   .bind(recipient).bind(id).bind(rid).bind(kind).execute(db).await.map_err(fail)?;
    }
    Ok(json!({"prompt":prompt}))
}
