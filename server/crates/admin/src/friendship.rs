//! 限管理员会话读取的最小投影。只按举报编号查看主动提交的证据。
use super::*;
use sqlx::{Postgres, Transaction};

type Tx<'a> = Transaction<'a, Postgres>;

pub(super) async fn read(db: &PgPool, q: &Filter, offset: i64) -> Result<Value> {
    let items:Vec<Value>=match q.kind.as_str(){
        ""|"rounds"=>{
            let rows:Vec<Value>=sqlx::query_scalar(include_str!("friendship.sql")).bind(offset).fetch_all(db).await?;
            let summary:Value=sqlx::query_scalar("SELECT jsonb_build_object(
                'pending',(SELECT count(*) FROM friendship.review WHERE state='pending'),
                'reports',(SELECT count(*) FROM friendship.report WHERE state IN ('pending','appeal')),
                'blocks',(SELECT count(*) FROM friendship.block),
                'waiting',(SELECT count(*) FROM friendship.delivery WHERE status='waiting'),
                'errors',(SELECT count(*) FROM friendship.model_request WHERE state='error' AND at>now()-interval '24 hours'))")
                .fetch_one(db).await?;
            return Ok(json!({"summary":summary,"items":rows}));
        }
        "settings"=>{
            let config:Value=sqlx::query_scalar("SELECT config FROM friendship.settings").fetch_one(db).await?;
            return Ok(json!({"items":[],"config":config}));
        }
        "members"=>sqlx::query_scalar("SELECT jsonb_build_object('id',p.public_id,'nickname',p.nickname,
              'paused',p.paused,'suspended',p.suspended,'eligible',i.account IS NOT NULL)
              FROM friendship.profile p LEFT JOIN academic.friendship_identity i USING(account)
              WHERE $1='' OR p.public_id::text=$1 OR strpos(p.nickname,$1)>0
              ORDER BY p.suspended DESC,p.public_id LIMIT 20 OFFSET $2")
                .bind(&q.q).bind(offset).fetch_all(db).await?,
        "reviews"=>sqlx::query_scalar("SELECT jsonb_build_object('id',r.id,'kind',r.kind,'nickname',p.nickname,
              'round',r.round_id,'created',r.created,'content',CASE WHEN $1<>'' THEN r.content END)
              FROM friendship.review r JOIN friendship.profile p USING(account)
              WHERE r.state='pending' AND ($1='' OR r.id::text=$1)
              ORDER BY r.created,r.id LIMIT 20 OFFSET $2")
                .bind(&q.id).bind(offset).fetch_all(db).await?,
        "reports"=>sqlx::query_scalar("SELECT jsonb_build_object('id',r.id,'state',r.state,'nickname',p.nickname,
              'peer',p.public_id,'created',r.created,'reason',r.reason,'appeal',CASE WHEN $1<>'' THEN r.appeal END,
              'reply',CASE WHEN $1<>'' THEN r.reply END,'evidence',CASE WHEN $1<>'' THEN r.evidence END)
              FROM friendship.report r JOIN friendship.profile p ON r.peer=p.account
              WHERE r.state IN ('pending','appeal') AND ($1='' OR r.id::text=$1)
              ORDER BY r.created,r.id LIMIT 20 OFFSET $2")
                .bind(&q.id).bind(offset).fetch_all(db).await?,
        _=>return Err(INVALID),
    };
    Ok(json!({"items":items}))
}

pub(super) async fn change(tx: &mut Tx<'_>, v: &Value) -> Result<String> {
    let action = field(v, "action")?;
    if action == "config" {
        let config: Value = sqlx::query_scalar("SELECT config FROM friendship.settings FOR UPDATE")
            .fetch_one(&mut **tx)
            .await?;
        if config["version"] != v["version"] {
            return Err(CONFLICT);
        }
        let updated = patch_config(config, &v["patch"])?;
        sqlx::query("UPDATE friendship.settings SET config=$1")
            .bind(&updated)
            .execute(&mut **tx)
            .await?;
        return Ok(format!("config v{}", updated["version"]));
    }
    let id = field(v, "id")?;
    match action {
        "approve" | "return" => review(tx, id, action == "approve").await?,
        "suspend" | "restore" => {
            let account: i64 = sqlx::query_scalar(
                "UPDATE friendship.profile SET suspended=$2
              WHERE public_id::text=$1 AND suspended<>$2 RETURNING account",
            )
            .bind(id)
            .bind(action == "suspend")
            .fetch_optional(&mut **tx)
            .await?
            .ok_or(CONFLICT)?;
            if action == "suspend" {
                sqlx::query("UPDATE friendship.match SET void=true WHERE (a=$1 OR b=$1) AND NOT void
                    AND NOT EXISTS(SELECT FROM friendship.relationship r WHERE r.id=friendship.match.id)")
                    .bind(account).execute(&mut **tx).await?;
                sqlx::query(
                    "DELETE FROM friendship.registration g USING friendship.round r
                    WHERE g.account=$1 AND g.round_id=r.id AND r.state<>'revealed'",
                )
                .bind(account)
                .execute(&mut **tx)
                .await?;
                sqlx::query("DELETE FROM friendship.review WHERE account=$1 AND kind='weekly' AND state='pending'")
                    .bind(account).execute(&mut **tx).await?;
            }
        }
        "close" => {
            let n = sqlx::query(
                "UPDATE friendship.report SET state='closed',reply=$2
               WHERE id::text=$1 AND state IN ('pending','appeal')",
            )
            .bind(id)
            .bind(field(v, "reply")?)
            .execute(&mut **tx)
            .await?;
            if n.rows_affected() != 1 {
                return Err(CONFLICT);
            }
        }
        _ => return Err(INVALID),
    }
    Ok(format!("{action} {id}"))
}

async fn review(tx: &mut Tx<'_>, id: &str, approve: bool) -> Result<()> {
    // 先锁定资料行，与用户重新提交时的加锁顺序一致。旧审核号不能批准新内容。
    let kind:String=sqlx::query_scalar("SELECT r.kind FROM friendship.review r
         JOIN friendship.profile p USING(account) WHERE r.id::text=$1 AND r.state='pending' FOR UPDATE OF p")
        .bind(id).fetch_optional(&mut **tx).await?.ok_or(CONFLICT)?;
    if approve {
        let n=match kind.as_str(){
            "card"=>sqlx::query("UPDATE friendship.profile p SET nickname=r.content->>'nickname',intro=r.content->>'intro',
                 avatar=coalesce(r.content->>'avatar',p.avatar)
                 FROM friendship.review r WHERE p.account=r.account AND r.id::text=$1 AND r.state='pending'
                 AND p.draft @> r.content").bind(id).execute(&mut **tx).await?,
            "weekly"=>sqlx::query("UPDATE friendship.registration g SET card=g.card||r.content
                 FROM friendship.review r WHERE g.account=r.account AND g.round_id=r.round_id
                 AND r.id::text=$1 AND r.state='pending' AND g.data->'request' @> r.content")
                 .bind(id).execute(&mut **tx).await?,
            "notes"=>return finish(tx,id,true).await,
            _=>return Err(CONFLICT)
        };
        if n.rows_affected() != 1 {
            return Err(CONFLICT);
        }
    }
    finish(tx, id, approve).await
}

async fn finish(tx: &mut Tx<'_>, id: &str, approve: bool) -> Result<()> {
    let n =
        sqlx::query("UPDATE friendship.review SET state=$2 WHERE id::text=$1 AND state='pending'")
            .bind(id)
            .bind(if approve { "approved" } else { "returned" })
            .execute(&mut **tx)
            .await?;
    if n.rows_affected() != 1 {
        return Err(CONFLICT);
    }
    Ok(())
}

fn string(v: &Value, limit: usize) -> bool {
    v.as_str()
        .is_some_and(|s| !s.trim().is_empty() && s.chars().count() <= limit)
}

fn patch_config(mut c: Value, patch: &Value) -> Result<Value> {
    let updates = patch.as_object().filter(|m| !m.is_empty()).ok_or(INVALID)?;
    for (key, v) in updates {
        let range = |min, max| v.as_u64().is_some_and(|x| (min..=max).contains(&x));
        match key.as_str() {
            "question" | "activity" => {
                let question = key == "question";
                let list = if question { "items" } else { "activities" };
                let fields = if question { 4 } else { 3 };
                if !v.as_object().is_some_and(|m| m.len() == fields) || !string(&v["id"], 50) {
                    return Err(INVALID);
                }
                if question {
                    if !string(&v["text"], 120)
                        || !v["options"]
                            .as_array()
                            .is_some_and(|a| a.len() == 3 && a.iter().all(|s| string(s, 60)))
                        || !matches!(
                            v["dimension"].as_str(),
                            Some("values" | "communication" | "expectations" | "pace")
                        )
                    {
                        return Err(INVALID);
                    }
                } else if !string(&v["name"], 50) || !string(&v["category"], 20) {
                    return Err(INVALID);
                }
                let rows = c[list].as_array_mut().ok_or(CONFLICT)?;
                if let Some(row) = rows.iter_mut().find(|r| r["id"] == v["id"]) {
                    *row = v.clone();
                } else if rows.len() < 200 {
                    rows.push(v.clone());
                } else {
                    return Err(INVALID);
                }
                continue;
            }
            "friendWeights" | "partnerWeights" => {
                let a = v.as_array().filter(|a| a.len() == 5).ok_or(INVALID)?;
                if a.iter().any(|n| !n.as_u64().is_some_and(|x| x <= 100))
                    || a.iter().filter_map(Value::as_u64).sum::<u64>() != 100
                {
                    return Err(INVALID);
                }
            }
            "threshold" | "relaxed" if range(1, 100) => (),
            "skipWeeks" if range(1, 52) => (),
            "revealMinute" if range(1, 1439) => (),
            "closeBefore" if range(1, 360) => (),
            "decisionHours" if range(1, 168) => (),
            "weeklyQuestion" if string(v, 120) => (),
            "weeklyOptions"
                if v.as_array().is_some_and(|a| {
                    (2..=6).contains(&a.len()) && a.iter().all(|s| string(s, 100))
                }) => {}
            _ => return Err(INVALID),
        }
        c[key] = v.clone();
    }
    if c["relaxed"].as_u64() > c["threshold"].as_u64()
        || c["revealMinute"].as_u64() < c["closeBefore"].as_u64()
    {
        return Err(INVALID);
    }
    c["version"] = json!(c["version"].as_u64().ok_or(CONFLICT)? + 1);
    Ok(c)
}

#[test]
fn validates_settings() {
    let initial = json!({"version":2,"relaxed":50,"threshold":70,"items":[{"id":"q1"}]});
    for invalid in [
        json!({"threshold":40}),
        json!({"unknown":42}),
        json!({"friendWeights":[1,2,3,4,5]}),
        json!({"question":{"id":"q1"}}),
        json!({"activity":{"id":"bad"}}),
    ] {
        assert!(patch_config(initial.clone(), &invalid).is_err());
    }
    let Ok(next) = patch_config(
        initial,
        &json!({"question":{"id":"q1","text":"例如","options":["甲","乙","丙"],"dimension":"communication"}}),
    ) else {
        panic!("question update")
    };
    assert_eq!(next["version"], 3);
    assert_eq!(next["items"].as_array().unwrap().len(), 1);
}
