use super::*;
use sqlx::{Postgres, Transaction};

type Tx<'a> = Transaction<'a, Postgres>;

pub(super) async fn read(db: &PgPool, q: &Filter, offset: i64) -> Result<Value> {
    let items: Vec<Value> = match q.kind.as_str() {
        "invites" => {
            sqlx::query_scalar(
                "SELECT jsonb_build_object('id',id,'name',name,'expires',expires)
            FROM campus.org_invite WHERE claimed IS NULL AND NOT revoked AND expires>now()
            AND ($1='' OR strpos(lower(name),lower($1))>0) ORDER BY issued DESC LIMIT 20 OFFSET $2",
            )
            .bind(q.q.trim())
            .bind(offset)
            .fetch_all(db)
            .await?
        }
        "orgs" => {
            sqlx::query_scalar(
                "SELECT jsonb_build_object('id',id,'name',name,'account',account::text,
               'active',active,'updated',updated,'intro',intro)
             FROM campus.event_org WHERE ($1='' OR id::text=$1)
               AND ($2='' OR strpos(lower(name),lower($2))>0 OR account::text=$2)
             ORDER BY updated DESC,id LIMIT 20 OFFSET $3",
            )
            .bind(&q.id)
            .bind(q.q.trim())
            .bind(offset)
            .fetch_all(db)
            .await?
        }
        "" | "pending" | "published" | "reports" => {
            sqlx::query_scalar(include_str!("events.sql"))
                .bind(if q.kind.is_empty() {
                    "pending"
                } else {
                    &q.kind
                })
                .bind(&q.id)
                .bind(q.q.trim())
                .bind(offset)
                .fetch_all(db)
                .await?
        }
        _ => return Err(INVALID),
    };
    Ok(json!({"items":items}))
}

pub(super) async fn invite(tx: &mut Tx<'_>, v: &Value) -> Result<(String, Value)> {
    use rand::{RngCore, rngs::OsRng};
    use sha2::{Digest, Sha256};
    let name = field(v, "name")?.trim();
    if name.chars().count() > 30 || name.chars().any(char::is_control) || name == "个人" {
        return Err(INVALID);
    }
    let mut bytes = [0u8; 16];
    OsRng.fill_bytes(&mut bytes);
    let code = hex::encode(bytes);
    sqlx::query("UPDATE campus.org_invite SET revoked=true WHERE name=$1 AND claimed IS NULL AND NOT revoked AND expires<=now()")
        .bind(name).execute(&mut **tx).await?;
    let id: String = sqlx::query_scalar(
        "INSERT INTO campus.org_invite(name,digest)
        SELECT $1,$2 WHERE NOT EXISTS(SELECT FROM campus.event_org WHERE name=$1)
        ON CONFLICT DO NOTHING RETURNING id::text",
    )
    .bind(name)
    .bind(Sha256::digest(code.as_bytes()).to_vec())
    .fetch_optional(&mut **tx)
    .await?
    .ok_or(Error(Code::CONFLICT, "组织或有效邀请已存在，请核对后重试"))?;
    Ok((format!("发放组织邀请 {name} {id}"), json!({"code":code})))
}

pub(super) async fn change(tx: &mut Tx<'_>, v: &Value, reason: &str) -> Result<String> {
    if reason.chars().count() > 150 || reason.contains('\0') {
        return Err(INVALID);
    }
    let action = field(v, "action")?;
    if action == "cancelInvite" {
        let name:String=sqlx::query_scalar("UPDATE campus.org_invite SET revoked=true WHERE id::text=$1 AND NOT revoked AND claimed IS NULL RETURNING name")
            .bind(field(v,"id")?).fetch_optional(&mut **tx).await?.ok_or(CONFLICT)?;
        return Ok(format!("撤销组织邀请 {name}"));
    }
    if matches!(action, "transfer" | "revoke") {
        return organization(tx, v, action).await;
    }
    let id = field(v, "id")?;
    let version = v["version"]
        .as_i64()
        .and_then(|i| i32::try_from(i).ok())
        .filter(|i| *i > 0)
        .ok_or(INVALID)?;
    if action == "resolve" {
        resolve(tx, id, version, "").await?;
        return Ok(format!("处理举报 {id} v{version}"));
    }

    // 与作者修改、撤销使用相同的活动行锁。拿锁后的状态校验失败时整个事务回滚。
    let org: bool =
        sqlx::query_scalar("SELECT org IS NOT NULL FROM campus.event WHERE id::text=$1 FOR UPDATE")
            .bind(id)
            .fetch_optional(&mut **tx)
            .await?
            .ok_or(CONFLICT)?;
    let (label, affected) = match action {
        "approve" | "return" if !org => {
            let (label, state, note) = if action == "approve" {
                sqlx::query("UPDATE campus.event_revision SET state='old' WHERE event=$1::text::uuid AND state='published'")
                    .bind(id).execute(&mut **tx).await?;
                ("通过投稿", "published", "")
            } else {
                ("退回投稿", "rejected", reason)
            };
            (
                label,
                sqlx::query(
                    "UPDATE campus.event_revision SET state=$3,note=$4
                 WHERE event=$1::text::uuid AND version=$2 AND state='pending'",
                )
                .bind(id)
                .bind(version)
                .bind(state)
                .bind(note)
                .execute(&mut **tx)
                .await?,
            )
        }
        "verify" | "unverify" => {
            let verified = action == "verify";
            (
                if verified {
                    "核实学分依据"
                } else {
                    "撤销学分核验"
                },
                sqlx::query(
                    "UPDATE campus.event_revision r SET credit_verified=$3
               FROM campus.event e LEFT JOIN campus.event_org o ON o.id=e.org
               WHERE r.event=$1::text::uuid AND r.version=$2 AND r.state='published'
                 AND r.event=e.id AND r.credit_verified<>$3
                 AND (NOT $3 OR ((e.org IS NULL OR o.active) AND jsonb_array_length(r.data->'benefits')>0))",
                )
                .bind(id)
                .bind(version)
                .bind(verified)
                .execute(&mut **tx)
                .await?,
            )
        }
        "hide" => {
            if v.get("report").is_some() {
                resolve(tx, field(v, "report")?, version, id).await?;
            }
            (
                "下架活动",
                sqlx::query(
                    "UPDATE campus.event_revision SET state='cancelled',
                public_cancelled=false,credit_verified=false,note=$3
              WHERE event=$1::text::uuid AND (state IN ('pending','published') OR public_cancelled)
                AND EXISTS(SELECT FROM campus.event_revision WHERE event=$1::text::uuid
                     AND version=$2 AND (state='published' OR public_cancelled))",
                )
                .bind(id)
                .bind(version)
                .bind(reason)
                .execute(&mut **tx)
                .await?,
            )
        }
        "approve" | "return" => return Err(CONFLICT),
        _ => return Err(INVALID),
    };
    if affected.rows_affected() == 0 {
        return Err(CONFLICT);
    }
    let report = v["report"]
        .as_str()
        .filter(|_| action == "hide")
        .map(|key| format!(" 举报 {key}"))
        .unwrap_or_default();
    Ok(format!("{label} {id} v{version}{report}"))
}

async fn resolve(tx: &mut Tx<'_>, report: &str, version: i32, event: &str) -> Result<()> {
    let result = sqlx::query(
        "UPDATE campus.event_report SET handled=true
          WHERE id::text=$1 AND version=$2 AND ($3='' OR event::text=$3) AND NOT handled",
    )
    .bind(report)
    .bind(version)
    .bind(event)
    .execute(&mut **tx)
    .await?;
    if result.rows_affected() == 0 {
        return Err(CONFLICT);
    }
    Ok(())
}

async fn organization(tx: &mut Tx<'_>, v: &Value, action: &str) -> Result<String> {
    let account = if action == "revoke" {
        None
    } else {
        let account = field(v, "account")?
            .parse::<i64>()
            .ok()
            .filter(|a| *a > 0)
            .ok_or(INVALID)?;
        let eligible: bool =
            sqlx::query_scalar("SELECT EXISTS(SELECT FROM campus.event_identity WHERE account=$1)")
                .bind(account)
                .fetch_one(&mut **tx)
                .await?;
        if !eligible {
            return Err(Error(Code::CONFLICT, "请核对账号编号和有效的威海校区身份"));
        }
        Some(account)
    };
    let id = field(v, "id")?;
    let updated = field(v, "updated")?;
    let (name, owner): (String, i64) = sqlx::query_as(
        "UPDATE campus.event_org SET
          active=$3::bigint IS NOT NULL, account=coalesce($3,account), updated=clock_timestamp()
        WHERE id::text=$1 AND to_jsonb(updated)=to_jsonb($2::text)
          AND (CASE WHEN $3 IS NULL THEN active ELSE NOT active OR account<>$3 END)
        RETURNING name,account",
    )
    .bind(id)
    .bind(updated)
    .bind(account)
    .fetch_optional(&mut **tx)
    .await?
    .ok_or(CONFLICT)?;
    // 交接时仅移交组织经验，个人发帖、评论与收藏仍属于原账号。
    if let Some(next) = account {
        sqlx::query("INSERT INTO experience.member(account) VALUES($1) ON CONFLICT DO NOTHING")
            .bind(next)
            .execute(&mut **tx)
            .await?;
        sqlx::query("UPDATE experience.post SET author=$1 WHERE org=$2::text::uuid")
            .bind(next)
            .bind(id)
            .execute(&mut **tx)
            .await?;
    }
    let label = if account.is_some() {
        "交接组织"
    } else {
        "撤销认证"
    };
    Ok(format!("{label} {name} {id} #{owner}"))
}
