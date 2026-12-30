//! 已发布内容的下架与待审流程独立。只投影公开标题和分类摘要。
use super::*;

#[cfg(test)]
#[path = "posts_tests.rs"]
mod tests;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Filter {
    kind: String,
    page: Option<u32>,
    q: Option<String>,
    days: Option<i32>,
}

/// 帖子列表和举报关联只使用同一组公开字段。kind 必须命中以下固定分支。
fn projection(kind: &str) -> Result<String, Code> {
    // 不选取用户资料、联系方式、位置、报名表、评论或聊天内容。
    // 已发布组队没有待审版本号，使用行版本识别更新。闲置商品同样检查预留状态是否变化。
    let source = match kind {
        "event" => "SELECT 'event'::text kind,event id,version::text,data->>'title' title,
            concat_ws(' · ',data->>'kind',first_day::text) summary,created
            FROM campus.event_revision WHERE state='published'",
        "story" | "help" => "SELECT p.kind,p.id,v.id::text version,v.title,
            concat(CASE p.kind WHEN 'story' THEN '经验分享' ELSE '求助' END,' · ',length(v.body),' 字') summary,v.created
            FROM experience.post p JOIN experience.post_version v ON v.post=p.id
            WHERE v.state='published' AND NOT p.hidden",
        "team" => "SELECT 'team'::text kind,id,xmin::text version,info->>'title' title,
            concat(info->>'kind',' · ',seats,'/',info->>'capacity',' 人') summary,to_timestamp(created) created
            FROM teams.room WHERE info IS NOT NULL AND NOT hidden AND NOT closed
            AND (info->>'deadline')::bigint>floor(extract(epoch FROM now()))::bigint",
        "share" => "SELECT 'share'::text kind,id,card_version::text version,title,
            concat(category,' · ',round(cents/100.0,2),' 元') summary,created_at created
            FROM sharing.post WHERE NOT hidden",
        "market" => "SELECT 'market'::text kind,i.id,i.xmin::text version,i.title,
            concat('闲置集市 · ',round(i.price/100.0,2),' 元') summary,g.created_at created
            FROM market.item i JOIN market.grp g ON g.id=i.id WHERE NOT i.hidden AND g.ended IS NULL",
        "errand" => "SELECT 'errand'::text kind,id,version::text,title,
            concat(category,' · 招募 ',capacity,' 人 · ',CASE WHEN reward=0 THEN '无偿' ELSE concat('每人 ',round(reward/100.0,2),' 元 · 招满 ',round(reward*capacity/100.0,2),' 元') END) summary,created
            FROM errands.job WHERE state='open' AND deadline>extract(epoch FROM now())",
        _ => return Err(BAD),
    };
    Ok(format!(
        "SELECT kind,id,version,
           CASE WHEN title ~* '(https?://|@|微信|电话|QQ|[0-9]([ -]?[0-9]){{6}})' THEN '标题含联系方式，已隐藏' ELSE title END title,
           summary,created FROM ({source}) p WHERE p.kind='{kind}'"
    ))
}

pub(super) fn all_posts(errands: bool) -> Result<String, Code> {
    Ok(["event", "story", "help", "team", "share", "market"]
        .into_iter()
        .chain(errands.then_some("errand"))
        .map(projection)
        .collect::<Result<Vec<_>, _>>()?
        .join(" UNION ALL "))
}

pub(super) async fn list(
    State(s): State<Service>,
    h: HeaderMap,
    query: Result<Query<Filter>, QueryRejection>,
) -> Reply {
    let (mut tx, _) = authorize(&s.db, &credential(&h)?).await?;
    let Query(Filter {
        kind,
        page,
        q,
        days,
    }) = query.map_err(|_| BAD)?;
    let q = q.unwrap_or_default();
    if !matches!(days, None | Some(7 | 30))
        || q.chars().count() > 80
        || q.chars().any(char::is_control)
    {
        return Err(BAD);
    }
    let offset = i64::from(page.unwrap_or(1).checked_sub(1).ok_or(BAD)?) * 20;
    let visible = if kind == "all" {
        all_posts(supports_errands(&h))?
    } else {
        projection(&kind)?
    };
    // 仅匹配脱敏后的文本，避免用查询结果猜出被隐藏的标题。
    let mut items: Vec<Value> = sqlx::query_scalar(&format!(
        "SELECT jsonb_build_object('kind',kind,'id',id,'version',version,
           'title',title,'summary',summary,'created',floor(extract(epoch FROM created))::bigint)
         FROM ({visible}) v
         WHERE ($1::integer IS NULL OR created >= now()-$1*interval '24 hours')
           AND ($2::text='' OR strpos(lower(title),lower($2))>0 OR strpos(lower(summary),lower($2))>0)
         ORDER BY created DESC,id DESC,kind LIMIT 21 OFFSET $3"
    ))
    .bind(days)
    .bind(q.trim())
    .bind(offset)
    .fetch_all(&mut *tx)
    .await
    .map_err(unavailable)?;
    tx.commit().await.map_err(unavailable)?;
    let more = items.len() > 20;
    items.truncate(20);
    Ok(Json(json!({"items":items,"hasMore":more})))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Removal {
    kind: String,
    id: Uuid,
    version: String,
    reason: String,
}

pub(super) async fn remove(
    State(s): State<Service>,
    h: HeaderMap,
    input: Result<Json<Removal>, JsonRejection>,
) -> Reply {
    let (mut tx, device) = authorize(&s.db, &credential(&h)?).await?;
    let Json(Removal {
        kind,
        id,
        version,
        reason,
    }) = input.map_err(|_| BAD)?;
    let reason = reason.trim();
    if reason.is_empty()
        || reason.chars().count() > 150
        || reason.contains('\0')
        || version.is_empty()
        || version.len() > 64
        || version.contains('\0')
    {
        return Err(BAD);
    }
    // 与作者编辑、批准新版本相同的锁顺序。拿到主记录后重新核对发布版本。
    let statement = match kind.as_str() {
        "event" => {
            sqlx::query("SELECT FROM campus.event WHERE id=$1 FOR UPDATE").bind(id)
                .execute(&mut *tx).await.map_err(unavailable)?;
            "UPDATE campus.event_revision SET state='cancelled',public_cancelled=false,credit_verified=false,note=$3
             WHERE event=$1 AND (state IN ('pending','published','rejected') OR public_cancelled)
             AND EXISTS(SELECT FROM campus.event_revision WHERE event=$1 AND state='published' AND version::text=$2)"
        }
        "story" | "help" => {
            sqlx::query("SELECT FROM experience.post WHERE id=$1 FOR UPDATE").bind(id)
                .execute(&mut *tx).await.map_err(unavailable)?;
            "UPDATE experience.post SET hidden=true WHERE id=$1 AND NOT hidden AND kind=$3
             AND EXISTS(SELECT FROM experience.post_version WHERE post=$1 AND id::text=$2 AND state='published')"
        }
        "team" => "UPDATE teams.room SET hidden=true,finish=least(finish,extract(epoch FROM now())::bigint)
             WHERE id=$1 AND xmin::text=$2 AND NOT hidden AND NOT closed AND info IS NOT NULL
             AND (info->>'deadline')::bigint>floor(extract(epoch FROM now()))::bigint",
        "share" => "UPDATE sharing.post SET hidden=true WHERE id=$1 AND card_version::text=$2 AND NOT hidden",
        "market" => "UPDATE market.item SET hidden=true WHERE id=$1 AND xmin::text=$2 AND NOT hidden
             AND EXISTS(SELECT FROM market.grp WHERE id=$1 AND ended IS NULL)",
        "errand" => {
            lock_errand(&mut tx, id, &version).await?;
            "UPDATE errands.job j SET unlisted=true,state=CASE WHEN s.filled>0 THEN s.closed_state ELSE 'removed' END
             FROM errands.status s WHERE s.id=j.id AND j.id=$1 AND j.version::text=$2
             AND j.state='open' AND j.deadline>extract(epoch FROM statement_timestamp())"
        }
        _ => return Err(BAD),
    };
    let update = sqlx::query(statement).bind(id).bind(&version);
    let update = match kind.as_str() {
        "event" => update.bind(reason),
        "story" | "help" => update.bind(&kind),
        _ => update,
    };
    if update
        .execute(&mut *tx)
        .await
        .map_err(unavailable)?
        .rows_affected()
        == 0
    {
        return Err(STALE);
    }
    if kind == "team" {
        sqlx::query("SELECT teams.broadcast($1,'队伍已下架')")
            .bind(id)
            .execute(&mut *tx)
            .await
            .map_err(unavailable)?;
    } else if kind == "errand" {
        sqlx::query(
            "UPDATE errands.application SET state='declined' WHERE job=$1 AND state='pending'",
        )
        .bind(id)
        .execute(&mut *tx)
        .await
        .map_err(unavailable)?;
    } else if kind == "market" {
        // 沿用卖家下架语义，仅关闭待接受申请，不删除商品与已接受的会话。
        sqlx::query("UPDATE market.grp SET ended='withdraw' WHERE id=$1")
            .bind(id)
            .execute(&mut *tx)
            .await
            .map_err(unavailable)?;
        sqlx::query("WITH closed AS (
              UPDATE market.thread SET state='closed' WHERE group_id=$1 AND state='pending' RETURNING id)
              UPDATE market.delivery SET status='cancelled',seen=true
              WHERE thread IN (SELECT id FROM closed) AND status='waiting'")
            .bind(id).execute(&mut *tx).await.map_err(unavailable)?;
    }
    sqlx::query(
        "INSERT INTO management.audit(actor,action,target,reason,success)
         VALUES($1,'moderation/remove',$2,$3,true)",
    )
    .bind(device.actor)
    .bind(format!(
        "{} {} {kind} {id} v{version}",
        device.id, device.role
    ))
    .bind(reason)
    .execute(&mut *tx)
    .await
    .map_err(unavailable)?;
    tx.commit().await.map_err(unavailable)?;
    Ok(Json(json!({"ok":true})))
}
