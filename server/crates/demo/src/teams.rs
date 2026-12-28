use crate::{
    auth::{Accounts, Reply, bearer},
    tasks::Vault,
};
use axum::{
    Json, Router,
    extract::{DefaultBodyLimit, Query, State},
    http::{HeaderMap, StatusCode as Code},
    routing::get,
};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::PgPool;
use uuid::Uuid;
const BAD: Code = Code::BAD_REQUEST;
const DENIED: Code = Code::FORBIDDEN;
const STALE: Code = Code::CONFLICT;
fn err(_e: sqlx::Error) -> Code {
    #[cfg(test)]
    eprintln!("{_e}");
    Code::SERVICE_UNAVAILABLE
}
pub fn routes() -> Router<Accounts> {
    Router::new()
        .route("/api/v1/teams", get(read).post(write))
        .layer(DefaultBodyLimit::max(64000))
}
pub async fn sweep(db: PgPool) {
    loop {
        if sqlx::query("DELETE FROM teams.room WHERE id IN (SELECT id FROM teams.room WHERE finish<=extract(epoch from now())-604800 LIMIT 200 FOR UPDATE SKIP LOCKED)").execute(&db).await.is_err(){eprintln!("team retention sweep failed");}
        tokio::time::sleep(std::time::Duration::from_secs(60)).await;
    }
}
type IdentityRow = (
    i64,
    Vec<u8>,
    String,
    String,
    i64,
    Option<Uuid>,
    Option<bool>,
    Uuid,
);
struct User {
    id: Uuid,
    college: String,
    grade: String,
    expires: i64,
    generation: Uuid,
}
async fn user(db: &PgPool, h: &HeaderMap, alerts_only: bool) -> Result<User, Code> {
    let token = bearer(h)?;
    let (account,subject,college,grade,expires,id,suspended,generation):IdentityRow=
 sqlx::query_as("SELECT i.account,i.subject,i.college,i.grade,i.expires,p.id,p.suspended,(SELECT token FROM teams.generation) FROM app_session s JOIN teams.identity i ON i.account=s.account_id LEFT JOIN teams.person p USING(account,subject) WHERE s.digest=$1 AND s.expires_at>now()")
 .bind(token).fetch_optional(db).await.map_err(err)?.ok_or(DENIED)?;
    if suspended == Some(true) || (alerts_only && id.is_none()) {
        return Err(DENIED);
    }
    let id=match id{Some(id)=>id,None=>sqlx::query_scalar("INSERT INTO teams.person(account,subject) VALUES($1,$2) ON CONFLICT(account,subject) DO UPDATE SET account=excluded.account WHERE NOT teams.person.suspended RETURNING id").bind(account).bind(subject).fetch_optional(db).await.map_err(err)?.ok_or(DENIED)?};
    Ok(User {
        id,
        college,
        grade,
        expires,
        generation,
    })
}
fn templates() -> Value {
    json!({
    "比赛":[["数学建模","程序设计","创新创业","电子设计"],["建模","编程","论文","设计","答辩"],["不限经验","有参赛经验","新手友好"],["积累经验","冲击奖项"]],
    "课设":[["数据结构","软件工程","电路设计","工程实践"],["前端","后端","硬件","文档","测试"],["线上协作","线下协作","线上线下"],["不限专业","计算机相关","电子相关"]],
    "运动":[["羽毛球","篮球","乒乓球","网球","跑步","足球"],["体育馆","操场","球场"],["水平不限","入门","进阶"],["休闲","高强度"],["自带装备","可借装备"]],
    "拼车":[["学校","威海站","威海北站","威海机场"],["威海站","威海北站","威海机场","学校"],["轻装","小行李箱","大行李箱"],["准时出发","可协调半小时","可协调一小时"]]
    })
}
fn text(v: &Value, max: usize) -> Result<&str, Code> {
    v.as_str()
        .filter(|s| s.chars().count() <= max && !s.contains('\0'))
        .ok_or(BAD)
}
fn validate(b: &mut Value) -> Result<(), Code> {
    let op = text(&b["op"], 20)?.to_owned();
    b.as_object_mut().ok_or(BAD)?.remove("evidence");
    b["review"] = json!(false);
    for field in ["target", "nonce", "id"] {
        if !b[field].is_null() {
            Uuid::parse_str(text(&b[field], 36)?).map_err(|_| BAD)?;
        }
    }
    for field in ["reply", "seq"] {
        if !b[field].is_null() && b[field].as_i64().is_none() {
            return Err(BAD);
        }
    }
    if matches!(op.as_str(), "create" | "apply") {
        let nick = text(&b["profile"]["nickname"], 20)?.trim();
        if nick.is_empty() || nick.chars().any(char::is_control) {
            return Err(BAD);
        }
        let avatar = match text(&b["profile"]["avatar"], 40000)? {
            "" => String::new(),
            s => crate::friendship::clean_avatar(s)?,
        };
        b["profile"] = json!({"nickname":nick,"avatar":avatar});
    }
    match op.as_str() {
        "create" | "edit" => {
            let info = &b["info"];
            let kind = text(&info["kind"], 10)?;
            let options = templates();
            let groups = options[kind].as_array().ok_or(BAD)?;
            let fields = info["fields"]
                .as_array()
                .filter(|a| a.len() == groups.len())
                .ok_or(BAD)?;
            let mut labels = Vec::new();
            for (group, field) in groups.iter().zip(fields) {
                if !group.as_array().unwrap().contains(field) {
                    return Err(BAD);
                }
                labels.push(text(field, 40)?);
            }
            let custom = text(&info["custom"], 60)?.trim();
            let note = text(&info["note"], 500)?.trim();
            let deadline = info["deadline"].as_i64().ok_or(BAD)?;
            let start = info["start"].as_i64().ok_or(BAD)?;
            let end = info["end"].as_i64().ok_or(BAD)?;
            let cap = info["capacity"].as_i64().ok_or(BAD)?;
            if !(2..=50).contains(&cap)
                || deadline > start
                || start >= end
                || end > 4102444800
                || kind == "拼车" && (labels[0] == labels[1] || !custom.is_empty())
            {
                return Err(BAD);
            }
            let title = if kind == "拼车" {
                format!("{} → {}", labels[0], labels[1])
            } else if custom.is_empty() {
                labels[0].to_owned()
            } else {
                custom.to_owned()
            };
            let review = !custom.is_empty() || !note.is_empty();
            if op == "create" {
                for c in b["colleges"]
                    .as_array()
                    .filter(|a| a.len() <= 100)
                    .ok_or(BAD)?
                {
                    text(c, 100)?;
                }
            }
            b["info"] = json!({"title":title,"kind":kind,"fields":fields,"custom":custom,"note":note,"deadline":deadline,"start":start,"end":end,"capacity":cap});
            b["review"] = json!(review);
        }
        "apply" => {
            if b["consent"] != true {
                return Err(BAD);
            }
            for key in ["role", "experience", "note"] {
                text(&b[key], 200)?;
            }
        }
        "board" | "chat" | "pin" => {
            if b["nonce"].is_null() || text(&b["body"], 1200)?.trim().is_empty() {
                return Err(BAD);
            }
        }
        "report" | "reject" if text(&b["reason"], 150)?.trim().is_empty() => return Err(BAD),
        _ => (),
    }
    Ok(())
}
fn decode(key: &Vault, r: Uuid, n: Uuid, cipher: Vec<u8>) -> Result<String, Code> {
    String::from_utf8(key.open(format!("teams:{r}:{n}"), cipher)?)
        .map_err(|_| Code::SERVICE_UNAVAILABLE)
}
async fn write(State(s): State<Accounts>, h: HeaderMap, Json(mut b): Json<Value>) -> Reply {
    let u = user(&s.db, &h, false).await?;
    validate(&mut b)?;
    let r = if b["op"] == "create" {
        Uuid::nil()
    } else {
        Uuid::parse_str(text(&b["id"], 36)?).map_err(|_| BAD)?
    };
    let mut cipher = None;
    if matches!(b["op"].as_str(), Some("chat" | "pin" | "board")) {
        let n = Uuid::parse_str(text(&b["nonce"], 36)?).map_err(|_| BAD)?;
        cipher = Some(Vault::load()?.seal(
            format!("teams:{r}:{n}"),
            b["body"].take().as_str().unwrap().as_bytes().to_vec(),
        )?);
    }
    if b["op"] == "report"
        && let Some(seq) = b["seq"].as_i64()
    {
        let (n,data)=sqlx::query_as("SELECT nonce,body FROM teams.post p JOIN teams.member m USING(room) WHERE room=$1 AND seq=$2 AND person=$3 AND (kind<>'chat' OR seq>since_seq)").bind(r).bind(seq).bind(u.id).fetch_optional(&s.db).await.map_err(err)?.ok_or(DENIED)?;
        b["evidence"] = json!(decode(&Vault::load()?, r, n, data)?);
    }
    if b["op"] == "seen" {
        let seq = b["seq"].as_i64().ok_or(BAD)?;
        sqlx::query("UPDATE teams.member SET seen=$3 WHERE room=$1 AND person=$2 AND seen<$3 AND EXISTS(SELECT FROM teams.post WHERE room=$1 AND seq=$3 AND kind='chat')").bind(r).bind(u.id).bind(seq).execute(&s.db).await.map_err(err)?;
        return Ok(Json(json!({"id":r})));
    }
    let result: Option<Value> = sqlx::query_scalar("SELECT teams.command($1,$2,$3,$4)")
        .bind(u.id)
        .bind(r)
        .bind(b)
        .bind(cipher)
        .fetch_one(&s.db)
        .await
        .map_err(err)?;
    Ok(Json(result.ok_or(STALE)?))
}
#[derive(Deserialize, Default, Clone, Debug, Hash, PartialEq, Eq)]
#[serde(default)]
struct Filter {
    id: Option<Uuid>,
    view: String,
    q: String,
    kind: String,
    sort: String,
    college: String,
    until: i64,
    full: bool,
    offset: u32,
    before: i64,
    after: i64,
}
// Only hall cards are shared. Check membership and generation even on cache hits.
use axum::{
    body::Bytes,
    http::header,
    response::{IntoResponse, Response},
};
use sha2::{Digest, Sha256};
struct Hall {
    json: Bytes,
    tag: String,
    until: u64,
}
type Page = std::sync::Arc<tokio::sync::Mutex<Option<Hall>>>;
static PAGES: std::sync::LazyLock<moka::sync::Cache<(Uuid, String, Filter), Page>> =
    std::sync::LazyLock::new(|| {
        moka::sync::Cache::builder()
            .max_capacity(256)
            .time_to_live(std::time::Duration::from_secs(15))
            .build()
    });
static READS: tokio::sync::Semaphore = tokio::sync::Semaphore::const_new(10);

async fn read(
    State(s): State<Accounts>,
    h: HeaderMap,
    Query(f): Query<Filter>,
) -> Result<Response, Code> {
    let _slot = READS
        .acquire()
        .await
        .map_err(|_| Code::SERVICE_UNAVAILABLE)?;
    let db = &s.db;
    let u = user(db, &h, f.view == "alerts").await?;
    if f.id.is_none() && f.view.is_empty() {
        return hall(db, u, f).await;
    }
    let mut out = json!({"me":u.id,"expires":u.expires});
    if let Some(r) = f.id {
        let mut tx = db.begin().await.map_err(err)?;
        sqlx::query("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
            .execute(&mut *tx)
            .await
            .map_err(err)?;
        out["team"] = sqlx::query_scalar::<_, Value>(include_str!("team_detail.sql"))
            .bind(r)
            .bind(u.id)
            .bind(&u.college)
            .bind(&f.view)
            .bind(i64::from(f.offset))
            .fetch_optional(&mut *tx)
            .await
            .map_err(err)?
            .ok_or(Code::NOT_FOUND)?;
        if out["team"]["joined"] == true && !matches!(f.view.as_str(), "requests" | "members") {
            let kind = if f.view == "chat" { "chat" } else { "board" };
            let posts:Vec<(Uuid,Vec<u8>,Value)>=sqlx::query_as("SELECT nonce,body,jsonb_build_object('seq',seq,'name',name,'own',author=$2,'created',p.created,'reply',reply,'kind',kind,'nonce',nonce)
 FROM (
 (SELECT p.* FROM teams.post p JOIN teams.member m USING(room) WHERE p.room=$1 AND m.person=$2 AND
 kind=$3 AND ($3<>'chat' OR seq>since_seq) AND ($4=0 OR seq<$4) AND seq>$5
 ORDER BY CASE WHEN $5>0 THEN seq END,seq DESC LIMIT 51)
 UNION ALL SELECT p.* FROM teams.post p JOIN teams.room t ON t.pin=p.seq WHERE t.id=$1
 ) p ORDER BY CASE WHEN $5>0 THEN seq END,seq DESC")
 .bind(r).bind(u.id).bind(kind).bind(f.before).bind(f.after).fetch_all(&mut *tx).await.map_err(err)?;
            let mut messages = vec![];
            let key = if posts.is_empty() {
                None
            } else {
                Some(Vault::load()?)
            };
            for (n, data, mut v) in posts {
                v["body"] = json!(decode(key.as_ref().ok_or(BAD)?, r, n, data)?);
                if v["kind"] == "pin" {
                    out["pin"] = v;
                } else {
                    messages.push(v);
                }
            }
            out["more"] = json!(messages.len() > 50);
            messages.truncate(50);
            if f.after == 0 {
                messages.reverse();
            }
            out["posts"] = json!(messages);
        }
        return Ok(Json(out).into_response());
    }
    let items:Vec<Value>=match f.view.as_str(){
 "alerts"=>sqlx::query_scalar("SELECT jsonb_build_object('id',id,'label',label,'room',room) FROM teams.alert WHERE person=$1 ORDER BY id DESC LIMIT 100").bind(u.id).fetch_all(db).await,
 "mine"=>{
 out["requests"]=json!(sqlx::query_scalar::<_,Value>("SELECT jsonb_build_object('id',a.id,'room',t.id,'title',info->>'title','reason',a.reason,'state',
 CASE WHEN a.state<>'pending' THEN a.state WHEN closed OR (info->>'deadline')::bigint<=extract(epoch from now()) THEN 'expired'
 WHEN seats>=(info->>'capacity')::int THEN 'waiting' ELSE 'pending' END) FROM teams.request a JOIN teams.room t ON t.id=a.room WHERE person=$1 AND NOT hidden AND finish>extract(epoch from now())-604800 ORDER BY a.id DESC")
 .bind(u.id).fetch_all(db).await.map_err(err)?);
 sqlx::query_scalar("SELECT teams.card(t)||jsonb_build_object('leader',leader=$1,'draft',CASE WHEN leader=$1 THEN draft END,'pending',version IS NOT NULL,'noteAdmin',note,
 'unread',(SELECT count(*) FROM teams.post WHERE room=t.id AND kind='chat' AND seq>m.seen AND author<>$1),
 'waiting',CASE WHEN leader=$1 AND NOT closed AND (info->>'deadline')::bigint>extract(epoch from now()) THEN (SELECT count(*) FROM teams.request WHERE room=t.id AND state='pending') ELSE 0 END)
 FROM teams.member m JOIN teams.room t ON t.id=m.room WHERE m.person=$1 AND NOT hidden AND finish>extract(epoch from now())-604800 ORDER BY finish>extract(epoch from now()) DESC,finish")
 .bind(u.id).fetch_all(db).await
 }
 "setup"=>{
 out["college"]=json!(u.college);out["grade"]=json!(u.grade);out["templates"]=templates();
 out["colleges"]=json!(sqlx::query_scalar::<_,String>("SELECT DISTINCT c.name FROM campus.colleges c JOIN campus.campuses s ON s.id=c.campus WHERE s.school='hitwh' ORDER BY 1").fetch_all(db).await.map_err(err)?);
 return Ok(Json(out).into_response())
 }
 _=>return Err(BAD)
 }.map_err(err)?;
    out["items"] = Value::Array(items);
    Ok(Json(out).into_response())
}

async fn hall(db: &PgPool, u: User, f: Filter) -> Result<Response, Code> {
    if f.q.len() > 240 {
        return Err(BAD);
    }
    let page = PAGES.get_with(
        (u.generation, u.college.clone(), f.clone()),
        Default::default,
    );
    let mut cached = page.lock().await;
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs();
    if cached.as_ref().is_none_or(|page| page.until <= now) {
        let order = match f.sort.as_str() {
            "new" => "created DESC",
            "start" => "(info->>'start')::bigint",
            _ => "(info->>'deadline')::bigint",
        };
        let rows:Vec<Value>=sqlx::query_scalar(&format!("SELECT teams.card(t) FROM teams.room t WHERE NOT hidden AND NOT closed AND info IS NOT NULL AND
 (info->>'deadline')::bigint>floor(extract(epoch from now()))::bigint AND (cardinality(colleges)=0 OR $1=ANY(colleges))
 AND ($2='' OR info->>'kind'=$2) AND ($3='' OR position(lower($3) in lower(info::text))>0)
 AND ($4 OR seats<(info->>'capacity')::int) AND ($5='' OR $5=ANY(colleges))
 AND ($6=0 OR (info->>'start')::bigint<=$6) ORDER BY {order},id LIMIT 21 OFFSET $7"))
 .bind(&u.college).bind(f.kind).bind(f.q).bind(f.full).bind(f.college).bind(f.until).bind(i64::from(f.offset)).fetch_all(db).await.map_err(err)?;

        let until = rows
            .iter()
            .filter_map(|v| v["deadline"].as_u64())
            .min()
            .unwrap_or(u64::MAX);
        let data = json!({"more":rows.len()>20,"items":&rows[..rows.len().min(20)]});
        let bytes = Bytes::from(data.to_string());
        let tag = format!(r#""{:x}""#, Sha256::digest(&bytes));
        *cached = Some(Hall {
            json: bytes,
            tag,
            until,
        });
    }
    let page = cached.as_ref().unwrap();
    Ok((
        [
            (header::CONTENT_TYPE, "application/json"),
            (header::ETAG, page.tag.as_str()),
        ],
        page.json.clone(),
    )
        .into_response())
}
