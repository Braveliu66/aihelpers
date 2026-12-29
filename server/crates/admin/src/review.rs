// 本机后台与手机共用同一版本检查。只提供投稿审批，不引入任何会话或后台管理路由。
use sqlx::{Postgres, Transaction};

type Tx<'a> = Transaction<'a, Postgres>;

pub async fn event(
    tx: &mut Tx<'_>,
    id: &str,
    version: i32,
    approve: bool,
    reason: &str,
) -> Result<bool, sqlx::Error> {
    // 与作者修改、撤销使用相同的活动行锁。版本不匹配时不能碰已发布版。
    if sqlx::query_scalar::<_, bool>(
        "SELECT org IS NULL FROM campus.event WHERE id::text=$1 FOR UPDATE",
    )
    .bind(id)
    .fetch_optional(&mut **tx)
    .await?
        != Some(true)
    {
        return Ok(false);
    }
    if approve {
        sqlx::query(
            "UPDATE campus.event_revision SET state='old' WHERE event=$1::text::uuid
            AND state='published' AND EXISTS(SELECT FROM campus.event_revision
            WHERE event=$1::text::uuid AND version=$2 AND state='pending')",
        )
        .bind(id)
        .bind(version)
        .execute(&mut **tx)
        .await?;
    }
    let n = sqlx::query(
        "UPDATE campus.event_revision SET state=$3,note=$4
        WHERE event=$1::text::uuid AND version=$2 AND state='pending'",
    )
    .bind(id)
    .bind(version)
    .bind(if approve { "published" } else { "rejected" })
    .bind(if approve { "" } else { reason })
    .execute(&mut **tx)
    .await?;
    Ok(n.rows_affected() == 1)
}

pub async fn friendship(tx: &mut Tx<'_>, id: &str, approve: bool) -> Result<bool, sqlx::Error> {
    // 先锁定资料行，与用户重新提交时的加锁顺序一致。旧审核号不能批准新内容。
    let kind: Option<String> = sqlx::query_scalar("SELECT r.kind FROM friendship.review r
         JOIN friendship.profile p USING(account) WHERE r.id::text=$1 AND r.state='pending' FOR UPDATE OF p")
        .bind(id).fetch_optional(&mut **tx).await?;
    let Some(kind) = kind else { return Ok(false) };
    if approve && kind != "notes" {
        let n=match kind.as_str(){
            "card"=>sqlx::query("UPDATE friendship.profile p SET nickname=coalesce(r.content->>'nickname',p.nickname),
                 intro=r.content->>'intro',avatar=coalesce(r.content->>'avatar',p.avatar)
                 FROM friendship.review r WHERE p.account=r.account AND r.id::text=$1 AND r.state='pending'
                 AND p.draft @> r.content").bind(id).execute(&mut **tx).await?,
            "weekly"=>sqlx::query("UPDATE friendship.registration g SET card=g.card||r.content
                 FROM friendship.review r WHERE g.account=r.account AND g.round_id=r.round_id
                 AND r.id::text=$1 AND r.state='pending' AND g.data->'request' @> r.content")
                 .bind(id).execute(&mut **tx).await?,
            _=>return Ok(false)
        };
        if n.rows_affected() != 1 {
            return Ok(false);
        }
    }
    let n =
        sqlx::query("UPDATE friendship.review SET state=$2 WHERE id::text=$1 AND state='pending'")
            .bind(id)
            .bind(if approve { "approved" } else { "returned" })
            .execute(&mut **tx)
            .await?;
    Ok(n.rows_affected() == 1)
}
