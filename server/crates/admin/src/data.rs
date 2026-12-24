use super::*;
#[derive(Default, serde::Deserialize)]
#[serde(default)]
pub struct Filter {
    page: u32,
    q: String,
    pub status: String,
    kind: String,
    id: String,
    channel: String,
    pub range: String,
    pub live: bool,
}
pub async fn audit<'a>(
    db: impl sqlx::PgExecutor<'a>,
    actor: &str,
    action: &str,
    target: &str,
    reason: &str,
    ok: bool,
) -> Result<()> {
    sqlx::query(
        "INSERT INTO management.audit(actor,action,target,reason,success) VALUES($1,$2,$3,$4,$5)",
    )
    .bind(actor)
    .bind(action)
    .bind(target)
    .bind(reason)
    .bind(ok)
    .execute(db)
    .await?;
    Ok(())
}
const SOURCES:&str="SELECT row_to_json(x)::jsonb FROM (
 SELECT a.channel,a.name,a.site,a.permitted,s.paused,a.attempt,a.checked_at,a.next_check,a.last_error,
 coalesce(a.lease_until>now(),false) running,
 (SELECT count(*) FROM campus.feed_visible v WHERE v.channel=a.channel) articles,
 (SELECT count(*) FROM campus.feed_visible v WHERE v.channel=a.channel AND (SELECT body IS NULL FROM campus.feed_article WHERE id=v.id) AND campus.needs_body(channel,publisher,facts)) pending,
 r.added,r.changed,r.failed,extract(epoch FROM r.finished-r.started) seconds,
 (SELECT round(100*avg((error IS NULL)::int),1) FROM campus.feed_run f WHERE f.channel=a.channel AND finished>now()-interval '15 days') rate
 FROM campus.feed_access a JOIN campus.feed_source s USING(channel)
 LEFT JOIN LATERAL (SELECT * FROM campus.feed_run WHERE channel=a.channel ORDER BY started DESC LIMIT 1) r ON true
 ORDER BY a.site,a.channel) x";
pub const JOBS:&str="SELECT jsonb_build_object('queued',count(*) FILTER(WHERE state='queued'),
 'running',count(*) FILTER(WHERE state='running'),'done',count(*) FILTER(WHERE state='done'),
 'failed',count(*) FILTER(WHERE state='failed'),'partial',count(*) FILTER(WHERE state='partial'),
 'verification',count(*) FILTER(WHERE state='verification'),
 'oldest',coalesce(extract(epoch FROM now()-min(created_at) FILTER(WHERE state='queued' AND structured AND active AND reason IS NULL AND (NOT periodic OR background_until>now()))),0))
 FROM school_job j JOIN school_identity i ON i.id=j.owner";
pub async fn read(db: &PgPool, path: &str, q: Filter) -> Result<Value> {
    let offset = 20 * i64::from(q.page.saturating_sub(1));
    let items:Vec<Value>=match path{
 "overview"=>{
    let summary:Value=sqlx::query_scalar("SELECT jsonb_build_object('users',(SELECT count(*) FROM app_account),
    'sessions',(SELECT count(*) FROM app_session WHERE coalesce(device_until,expires_at)>now()),
    'articles',(SELECT count(*) FROM campus.feed_visible),'failures',(SELECT count(*) FROM campus.feed_source WHERE last_error IS NOT NULL))")
    .fetch_one(db).await?;
    let jobs:Value=sqlx::query_scalar(JOBS).fetch_one(db).await?;
    let sources:Vec<Value>=sqlx::query_scalar(SOURCES).fetch_all(db).await?;
    let audit:Vec<Value>=sqlx::query_scalar("SELECT to_jsonb(a) FROM management.audit a ORDER BY id DESC LIMIT 5").fetch_all(db).await?;
    return Ok(json!({"summary":summary,"jobs":jobs,"sources":sources,"audit":audit}))
 }
 "sources"=>sqlx::query_scalar(SOURCES).fetch_all(db).await?,
 "accounts"=>sqlx::query_scalar("SELECT to_jsonb(x) FROM (SELECT a.id,CASE WHEN password_hash IS NOT NULL THEN username END username,
 CASE WHEN password_hash IS NULL THEN 'school' ELSE 'user' END kind,registered_at,disabled,
 (SELECT count(*) FROM app_session WHERE account_id=a.id AND coalesce(device_until,expires_at)>now()) sessions
 FROM app_account a WHERE ($1='' OR strpos(lower(CASE WHEN password_hash IS NOT NULL THEN username END),lower($1))>0 OR id::text=$1)
 AND ($2='' OR disabled=($2='disabled')) AND ($3='' OR (password_hash IS NULL)=($3='school'))
 ORDER BY id DESC LIMIT 20 OFFSET $4)x").bind(q.q).bind(q.status).bind(q.kind).bind(offset).fetch_all(db).await?,
 "sessions"=>sqlx::query_scalar("SELECT jsonb_build_object('session',session_id,'until',coalesce(device_until,expires_at),'school',school_login)
 FROM app_session WHERE account_id=$1 AND coalesce(device_until,expires_at)>now() ORDER BY 1").bind(q.id.parse::<i64>().map_err(|_|INVALID)?).fetch_all(db).await?,
 "articles"=>sqlx::query_scalar("SELECT to_jsonb(x) FROM (SELECT id,channel,title,publisher,published,link,
 CASE WHEN $3<>'' THEN (SELECT body FROM campus.feed_article WHERE id=v.id) END body, CASE WHEN $3<>'' THEN facts END facts
 FROM campus.feed_visible v WHERE ($1='' OR strpos(lower(title),lower($1))>0 OR strpos(lower(publisher),lower($1))>0)
 AND ($2='' OR channel=$2) AND ($3='' OR id::text=$3) ORDER BY published DESC,id DESC LIMIT 20 OFFSET $4)x")
 .bind(q.q).bind(q.channel).bind(q.id).bind(offset).fetch_all(db).await?,
 "audit"=>sqlx::query_scalar("SELECT to_jsonb(x) FROM management.audit x WHERE strpos(concat_ws(' ',actor,action,target,reason),$1)>0 ORDER BY id DESC LIMIT 20 OFFSET $2").bind(q.q).bind(offset).fetch_all(db).await?,
 "alerts"=>sqlx::query_scalar("SELECT to_jsonb(x) FROM management.alert x WHERE ($1='' OR (resolved IS NULL)=($1='active')) AND ($2='' OR key=$2) ORDER BY resolved IS NULL DESC,id DESC LIMIT 20 OFFSET $3").bind(q.status).bind(q.q).bind(offset).fetch_all(db).await?,
 "thresholds"=>sqlx::query_scalar("SELECT to_jsonb(x) FROM management.threshold x ORDER BY key").fetch_all(db).await?,
 _=>return Err(INVALID)
 };
    Ok(json!({"items":items}))
}
pub async fn change(db: &PgPool, actor: &str, path: &str, v: &Value) -> Result<Value> {
    let mut tx = db.begin().await?;
    let reason = field(v, "reason")?;
    let mut target = String::new();
    let id = || v["id"].as_i64().ok_or(INVALID);
    let affected = match path {
        "accounts/status" => {
            let disabled = v["disabled"].as_bool().ok_or(INVALID)?;
            target = format!("#{} disabled={disabled}", id()?);
            sqlx::query("UPDATE app_account SET disabled=$2 WHERE id=$1 AND password_hash IS NOT NULL AND disabled<>$2").bind(id()?).bind(disabled).execute(&mut *tx).await?
        }
        "accounts/revoke" => {
            let session = match v.get("session") {
                Some(_) => field(v, "session")?,
                None => "",
            };
            target = format!(
                "#{} {}",
                id()?,
                if session.is_empty() {
                    "全部"
                } else {
                    session
                }
            );
            sqlx::query(
                "DELETE FROM app_session WHERE account_id=$1 AND ($2='' OR session_id::text=$2)",
            )
            .bind(id()?)
            .bind(session)
            .execute(&mut *tx)
            .await?
        }
        "sources/pause" => {
            let paused = v["paused"].as_bool().ok_or(INVALID)?;
            let ch = field(v, "channel")?;
            target = format!("{ch} paused={paused}");
            sqlx::query("UPDATE campus.feed_source s SET paused=$2 FROM campus.feed_access a WHERE s.channel=$1 AND a.channel=s.channel AND a.permitted AND s.paused<>$2").bind(ch).bind(paused).execute(&mut *tx).await?
        }
        "thresholds/update" => {
            let k = field(v, "key")?;
            let value = v["value"]
                .as_f64()
                .filter(|n| *n >= 0.0 && *n <= 86400.)
                .ok_or(INVALID)?;
            if matches!(k, "cpu" | "memory" | "disk" | "connections" | "errors") && value > 100. {
                return Err(INVALID);
            }
            target = format!("{k}={value}");
            sqlx::query("UPDATE management.threshold SET value=$2 WHERE key=$1")
                .bind(k)
                .bind(value)
                .execute(&mut *tx)
                .await?
        }
        "alerts/update" => {
            let action = field(v, "action")?;
            target.push_str(&format!("#{} {action}", id()?));
            sqlx::query(match action{
    "confirm"=>"UPDATE management.alert SET confirmed=true WHERE id=$1 AND resolved IS NULL",
    "mute"=>"UPDATE management.alert SET muted_until=now()+interval '1 hour' WHERE id=$1 AND resolved IS NULL",
    _=>return Err(INVALID)
    }).bind(id()?).execute(&mut *tx).await?
        }
        _ => return Err(INVALID),
    };
    if affected.rows_affected() == 0 {
        return Err(CONFLICT);
    }
    audit(&mut *tx, actor, path, &target, reason, true).await?;
    tx.commit().await?;
    Ok(json!({"ok":true}))
}
