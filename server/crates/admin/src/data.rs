use super::*;
#[cfg(test)]
#[path = "event_tests.rs"]
mod event_tests;
#[path = "events.rs"]
mod events;
#[path = "friendship.rs"]
mod friendship;
#[cfg(test)]
#[path = "notice_tests.rs"]
mod notice_tests;
#[path = "notices.rs"]
mod notices;
#[cfg(test)]
mod collector_tests {
    use super::*;

    #[tokio::test]
    #[ignore = "requires isolated aihelper_test"]
    async fn public_collector_lifecycle_is_explicit() {
        let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
            .await
            .unwrap();
        assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
        youpu_school::sync::init(&db).await.unwrap();
        let add = json!({"alias":"room-test","school":"hitwh","campus":"威海","section":"rooms","reason":"fixture"});
        assert!(
            change(
                &db,
                "test",
                "collectors/add",
                &json!({"section":"scores","reason":"test"})
            )
            .await
            .is_err()
        );
        assert!(change(&db, "test", "collectors/add", &add).await.is_ok());
        let list = read(&db, "collectors", Filter::default())
            .await
            .ok()
            .unwrap();
        let row = list["items"]
            .as_array()
            .unwrap()
            .iter()
            .find(|v| v["alias"] == "room-test")
            .unwrap();
        assert_eq!(row["state"], "new");
        assert!(row.get("profile").is_none());
        let id = row["id"].as_i64().unwrap();
        let req = json!({"id":id,"reason":"fixture"});
        let recipient:i64=sqlx::query_scalar("INSERT INTO app_account(username,password_hash) VALUES(uuidv7()::text,'test') RETURNING id").fetch_one(&db).await.unwrap();
        let mut config=json!({"id":id,"reason":"fixture","recipient":recipient.to_string(),"student":"00001111","password":"fixture-private"});
        assert!(change(&db,"test","collectors/configure",&config).await.is_err());
        config["authorized"]=json!(true);
        assert!(change(&db,"test","collectors/configure",&config).await.is_ok());
        assert!(change(&db,"test","collectors/configure",&config).await.is_err());
        let result=read(&db,"collectors",Filter::default()).await.ok().unwrap();
        assert!(!result.to_string().contains("fixture-private"));
        assert!(!result.to_string().contains("00001111"));
        let profile:String=sqlx::query_scalar("UPDATE management.public_collector SET state='new' WHERE id=$1 RETURNING profile::text")
            .bind(id).fetch_one(&db).await.unwrap();
        sqlx::query("DELETE FROM app_account WHERE id=$1").bind(recipient).execute(&db).await.unwrap();
        youpu_school::collector::forget(profile.parse().unwrap()).unwrap();
        assert!(
            change(&db, "test", "collectors/enable", &req)
                .await
                .is_err()
        );
        assert!(change(&db, "test", "collectors/verify", &req).await.is_ok());
        assert!(
            change(&db, "test", "collectors/enable", &req)
                .await
                .is_err()
        );
        sqlx::query("UPDATE management.public_collector SET state='ready' WHERE id=$1")
            .bind(id)
            .execute(&db)
            .await
            .unwrap();
        for op in ["enable", "disable", "remove"] {
            assert!(
                change(&db, "test", &format!("collectors/{op}"), &req)
                    .await
                    .is_ok()
            );
        }
        assert!(
            change(&db, "test", "collectors/enable", &req)
                .await
                .is_err()
        );
        assert!(sqlx::query_scalar::<_,bool>("SELECT EXISTS(SELECT FROM management.audit WHERE target LIKE '%room-test%' AND action='collectors/remove' AND success)").fetch_one(&db).await.unwrap());
        sqlx::query("DELETE FROM management.public_collector WHERE id=$1")
            .bind(id)
            .execute(&db)
            .await
            .unwrap();
    }
}
#[cfg(test)]
#[path = "friendship_tests.rs"]
mod friendship_tests;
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
 "notices"=>return notices::history(db,offset).await,
 "tasks"=>return notices::tasks(db).await,
 "events"=>return events::read(db,&q,offset).await,
 "friendship"=>return friendship::read(db,&q,offset).await,
 "teams"=>sqlx::query_scalar(include_str!("teams.sql")).bind(q.status).bind(offset).fetch_all(db).await?,
 "experiences"=>sqlx::query_scalar(include_str!("experience.sql")).bind(q.status).bind(q.id).bind(offset).fetch_all(db).await?,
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
 "collectors"=>sqlx::query_scalar("SELECT jsonb_build_object('id',id,'alias',alias,'school',school,
 'sections',jsonb_build_array('rooms','notice','lecture','abroad','disclosure','job','internship','startup','fair'),
 'automatic',EXISTS(SELECT FROM management.collector_login l WHERE l.profile=p.profile),
 'waiting',EXISTS(SELECT FROM management.collector_challenge c WHERE c.profile=p.profile AND c.revision=p.revision AND expires>now()),
 'campus',campus,'section',section,'state',state,'checked_at',checked_at,'last_error',last_error,
 'running',state='enabled' AND (EXISTS(SELECT FROM campus.feed_source WHERE lease IS NOT NULL AND lease_until>now())
 OR EXISTS(SELECT FROM school_room_run WHERE school='hitwh'
 AND run_date=(now() AT TIME ZONE 'Asia/Shanghai')::date AND state='running')))
 FROM management.public_collector p ORDER BY id").fetch_all(db).await?,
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
    if path.starts_with("notices/") {
        return notices::action(db, actor, path, v).await;
    }
    let mut tx = db.begin().await?;
    let reason = field(v, "reason")?;
    let mut target = String::new();
    let id = || v["id"].as_i64().ok_or(INVALID);
    let affected = match path {
        "events" => {
            let (target,result) = if v["action"]=="invite" {
                events::invite(&mut tx,v).await?
            } else {
                (events::change(&mut tx, v, reason).await?, json!({"ok":true}))
            };
            audit(&mut *tx, actor, path, &target, reason, true).await?;
            tx.commit().await?;
            return Ok(result);
        }
        "collectors/add" => {
            let alias = field(v, "alias")?;
            if v["school"] != "hitwh"
                || v["campus"] != "威海"
                || v["section"] != "rooms"
                || alias.len() > 40
                || !alias.as_bytes()[0].is_ascii_alphabetic()
                || !alias
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-'))
            {
                return Err(INVALID);
            }
            target = format!("{alias} hitwh/rooms");
            sqlx::query(
                "INSERT INTO management.public_collector(alias) VALUES($1) ON CONFLICT DO NOTHING",
            )
            .bind(alias)
            .execute(&mut *tx)
            .await?
        }
        "collectors/configure" => {
            if v["authorized"] != true {
                return Err(INVALID);
            }
            let student = field(v, "student")?;
            let recipient = field(v, "recipient")?.parse::<i64>().map_err(|_| INVALID)?;
            let profile:String=sqlx::query_scalar("SELECT profile::text FROM management.public_collector
                WHERE id=$1 AND state IN ('new','ready') AND EXISTS(SELECT FROM app_account WHERE id=$2 AND NOT disabled)
                AND NOT EXISTS(SELECT FROM school_identity WHERE school='hitwh' AND student=$3) FOR UPDATE")
                .bind(id()?).bind(recipient).bind(student).fetch_optional(&mut *tx).await?.ok_or(CONFLICT)?;
            let sealed =
                youpu_school::collector::credentials(&profile, student, field(v, "password")?)
                    .map_err(|_| INVALID)?;
            sqlx::query("INSERT INTO management.collector_login(profile,recipient,sealed) VALUES($1::uuid,$2,$3)
                ON CONFLICT(profile) DO UPDATE SET recipient=$2,sealed=$3,verified_at=NULL")
                .bind(&profile).bind(recipient).bind(sealed).execute(&mut *tx).await?;
            sqlx::query("UPDATE management.public_collector SET state='verifying',revision=revision+1,changed_at=now(),last_error=NULL WHERE id=$1")
                .bind(id()?).execute(&mut *tx).await?;
            audit(
                &mut *tx,
                actor,
                path,
                &id()?.to_string(),
                "授权公共采集专用教务账号自动续登",
                true,
            )
            .await?;
            tx.commit().await?;
            return Ok(json!({"ok":true}));
        }
        "collectors/verify" | "collectors/enable" | "collectors/disable" | "collectors/remove" => {
            let (from, to) = match path {
                "collectors/verify" => ("new,ready", "verifying"),
                "collectors/enable" => ("ready", "enabled"),
                "collectors/disable" => ("enabled", "ready"),
                _ => ("new,ready,enabled,verifying", "removing"),
            };
            let alias: String = sqlx::query_scalar(
                "UPDATE management.public_collector
                SET state=$3,revision=revision+1,changed_at=now(),last_error=NULL
                WHERE id=$1 AND state=ANY(string_to_array($2,',')) RETURNING alias",
            )
            .bind(id()?)
            .bind(from)
            .bind(to)
            .fetch_optional(&mut *tx)
            .await
            .map_err(|e| {
                if e.as_database_error()
                    .is_some_and(|e| e.is_unique_violation())
                {
                    CONFLICT
                } else {
                    e.into()
                }
            })?
            .ok_or(CONFLICT)?;
            if to == "removing" {
                sqlx::query("UPDATE management.collector_login SET sealed=''::bytea,recipient=NULL WHERE profile=(SELECT profile FROM management.public_collector WHERE id=$1)")
                    .bind(id()?).execute(&mut *tx).await?;
            }
            audit(
                &mut *tx,
                actor,
                path,
                &format!("{alias} hitwh/rooms"),
                reason,
                true,
            )
            .await?;
            tx.commit().await?;
            return Ok(json!({"ok":true}));
        }
        "friendship" => {
            target=friendship::change(&mut tx,v).await?;
            audit(&mut *tx,actor,path,&target,reason,true).await?;
            tx.commit().await?;
            return Ok(json!({"ok":true}));
        }
        "teams" => {
            let item=field(v,"id")?;
            let decision=field(v,"action")?;
            let ok:bool=sqlx::query_scalar("SELECT teams.moderate($1::text::uuid,$2,$3)")
                .bind(item).bind(decision).bind(reason).fetch_one(&mut *tx).await?;
            if !ok { return Err(CONFLICT); }
            audit(&mut *tx,actor,path,item,decision,true).await?;
            tx.commit().await?;
            return Ok(json!({"ok":true}));
        }
        "experiences" => {
            let item = field(v, "id")?;
            let decision = field(v, "action")?;
            if !matches!(decision, "approve" | "return" | "hide" | "dismiss") {
                return Err(INVALID);
            }
            let ok: bool = sqlx::query_scalar("SELECT experience.moderate(uuid,$2,$3,$4) FROM (SELECT CASE WHEN pg_input_is_valid($1,'uuid') THEN $1::uuid END AS uuid) input")
                .bind(item).bind(decision).bind(actor).bind(reason).fetch_one(&mut *tx).await?;
            if !ok {
                return Err(CONFLICT);
            }
            audit(&mut *tx, actor, path, item, decision, true).await?;
            tx.commit().await?;
            return Ok(json!({"ok":true}));
        }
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

#[cfg(test)]
mod experience_tests {
    use super::*;

    #[tokio::test]
    #[ignore = "requires isolated aihelper_test"]
    async fn review_is_version_bound_and_audited() {
        let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap()).await.unwrap();
        assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
        youpu_school::sync::init(&db).await.unwrap();
        let item: String = sqlx::query_scalar(
            "WITH a AS (INSERT INTO app_account(username,school_subject)
             VALUES('fixture-moderation',sha256('hitwh:test-admin-item')) RETURNING id),
             m AS (INSERT INTO experience.member(account) SELECT id FROM a RETURNING account),
             p AS (INSERT INTO experience.post(author,school,kind,campus_wide)
             SELECT account,'hitwh','story',true FROM m RETURNING id)
             INSERT INTO experience.post_version(post,title,body)
             SELECT id,'审核测试','合成内容' FROM p RETURNING id::text",
        ).fetch_one(&db).await.unwrap();
        let filter = Filter { id: item.clone(), ..Default::default() };
        let Ok(queue) = read(&db, "experiences", filter).await else { panic!("read queue") };
        assert_eq!(queue["items"][0]["id"], item);
        let input = json!({"id":item,"reason":"测试通过","action":"approve"});
        assert!(change(&db,"reviewer","experiences",&input).await.is_ok());
        assert!(change(&db,"reviewer","experiences",&input).await.is_err());
        let count: i64 = sqlx::query_scalar(
            "SELECT count(*) FROM management.audit WHERE action='experiences' AND target=$1 AND success",
        ).bind(item).fetch_one(&db).await.unwrap();
        assert_eq!(count,1);
    }
}
