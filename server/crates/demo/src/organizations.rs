use super::*;
use crate::auth::digest;

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "camelCase", deny_unknown_fields)]
pub(super) enum Operation {
    Check {
        code: String,
    },
    Claim {
        code: String,
        avatar: String,
        intro: String,
    },
}

async fn require_direct(writer: &Writer) -> ResultCode<()> {
    let direct:bool=sqlx::query_scalar("SELECT EXISTS(SELECT FROM app_session WHERE digest=$1 AND account_id=$2 AND expires_at>now() AND school_login)")
        .bind(&writer.key).bind(writer.account).fetch_one(&writer.db).await.map_err(fail)?;
    if !direct {
        return Err(DENIED);
    }
    Ok(())
}

#[derive(Deserialize, Default)]
#[serde(default, deny_unknown_fields)]
pub(super) struct ListOptions {
    options: bool,
}

pub(super) async fn list(writer: Writer, Query(q): Query<ListOptions>) -> Reply {
    if !q.options {
        require_direct(&writer).await?;
    }
    let items: Vec<Value> = sqlx::query_scalar(
        "SELECT jsonb_build_object('id',id,'name',name) || CASE WHEN $2 THEN '{}'::jsonb
            ELSE jsonb_build_object('intro',intro,'avatar',coalesce(avatar,'')) END
        FROM campus.event_org WHERE active AND account=$1 ORDER BY name",
    )
    .bind(writer.account)
    .bind(q.options)
    .fetch_all(&writer.db)
    .await
    .map_err(fail)?;
    Ok(Json(json!({"items":items})))
}

pub(super) async fn apply(writer: Writer, Json(op): Json<Operation>) -> Reply {
    require_direct(&writer).await?;
    let code = match &op {
        Operation::Check { code } | Operation::Claim { code, .. } => {
            code.trim().to_ascii_lowercase()
        }
    };
    if code.len() != 32 || !code.bytes().all(|c| c.is_ascii_hexdigit()) {
        return Err(BAD);
    }
    let mut tx = writer.db.begin().await.map_err(fail)?;
    let name: String = sqlx::query_scalar(
        "SELECT name FROM campus.org_invite
        WHERE digest=$1 AND NOT revoked AND claimed IS NULL AND expires>now() FOR UPDATE",
    )
    .bind(digest(&code))
    .fetch_optional(&mut *tx)
    .await
    .map_err(fail)?
    .ok_or(GONE)?;
    let Operation::Claim { avatar, intro, .. } = op else {
        return Ok(Json(json!({"name":name})));
    };
    if intro.chars().count() > 240 || intro.contains('\0') || avatar.len() > 32768 {
        return Err(BAD);
    }
    let avatar = if avatar.is_empty() {
        avatar
    } else {
        crate::friendship::clean_avatar(&avatar)?
    };
    let id: Uuid = sqlx::query_scalar(
        "INSERT INTO campus.event_org(name,account,avatar,intro)
        SELECT $1,a.id,$2,$3 FROM app_session s JOIN app_account a ON a.id=s.account_id
        JOIN campus.event_identity v ON v.account=a.id
        WHERE s.digest=$4 AND s.school_login AND s.expires_at>now() AND NOT a.disabled AND a.id=$5
        ON CONFLICT(name) DO NOTHING RETURNING id",
    )
    .bind(&name)
    .bind(avatar)
    .bind(intro.trim())
    .bind(&writer.key)
    .bind(writer.account)
    .fetch_optional(&mut *tx)
    .await
    .map_err(fail)?
    .ok_or(STALE)?;
    sqlx::query("UPDATE campus.org_invite SET claimed=$1 WHERE digest=$2")
        .bind(id)
        .bind(digest(&code))
        .execute(&mut *tx)
        .await
        .map_err(fail)?;
    tx.commit().await.map_err(fail)?;
    Ok(Json(json!({"id":id,"name":name})))
}
