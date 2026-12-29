use super::*;

pub(super) async fn summary(tx: &mut Tx, errands: bool) -> Result<Value, Code> {
    // 数量相同的重报与申诉也要唤醒手机。摘要不包含举报编号或内容。
    sqlx::query_scalar(
        "SELECT jsonb_build_object('total',count(*),'version',
         coalesce(bit_xor(hashtextextended(kind||id::text||version,0)),0)::text)
         FROM management.mobile_report_queue WHERE $1 OR kind<>'errand'",
    )
    .bind(errands)
    .fetch_one(&mut **tx)
    .await
    .map_err(unavailable)
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Filter {
    page: Option<u32>,
    #[serde(default)]
    kind: String,
    id: Option<Uuid>,
}

pub(super) async fn list(
    State(s): State<Service>,
    h: HeaderMap,
    query: Result<Query<Filter>, QueryRejection>,
) -> Reply {
    let (mut tx, _) = super_admin(&s.db, &h).await?;
    let Query(Filter { page, kind, id }) = query.map_err(|_| BAD)?;
    let offset = i64::from(page.unwrap_or(1).checked_sub(1).ok_or(BAD)?) * 20;
    if !matches!(
        kind.as_str(),
        "" | "event" | "experience" | "team" | "friendship" | "share" | "market" | "errand"
    ) || (id.is_some() && kind != "friendship")
    {
        return Err(BAD);
    }
    let errands = kind == "errand" || supports_errands(&h);
    let visible = posts::all_posts(errands)?;
    let sql = include_str!("reports.sql").replace("__VISIBLE_POSTS__", &visible);
    let page = sqlx::query_scalar(&sql)
        .bind(kind)
        .bind(id)
        .bind(offset)
        .bind(errands)
        .fetch_one(&mut *tx)
        .await
        .map_err(unavailable)?;
    tx.commit().await.map_err(unavailable)?;
    Ok(Json(page))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Resolution {
    kind: String,
    id: Uuid,
    version: String,
    reason: String,
    reply: Option<String>,
}

fn valid(text: &str) -> bool {
    !text.is_empty() && !text.contains('\0') && text.chars().count() <= 150
}

pub(super) async fn resolve(
    State(s): State<Service>,
    h: HeaderMap,
    body: Result<Json<Resolution>, JsonRejection>,
) -> Reply {
    let (mut tx, device) = super_admin(&s.db, &h).await?;
    let Json(Resolution {
        kind,
        id,
        version,
        reason,
        reply,
    }) = body.map_err(|_| BAD)?;
    let reason = reason.trim();
    let reply = reply.as_deref().map(str::trim);
    if !valid(reason)
        || version.is_empty()
        || version.len() > 10
        || !version.bytes().all(|c| c.is_ascii_digit())
        || (kind == "friendship" && !reply.is_some_and(valid))
        || (kind != "friendship" && reply.is_some())
    {
        return Err(BAD);
    }
    // 结案只改变举报状态。下架须由管理员另行确认原帖的发布版本。
    let sql = match kind.as_str() {
        "event" => {
            "UPDATE campus.event_report SET handled=true WHERE id=$1 AND xmin::text=$2 AND NOT handled RETURNING true"
        }
        "team" => {
            "SELECT teams.moderate(id,'dismiss',$3) FROM teams.report WHERE id=$1 AND xmin::text=$2 AND NOT done"
        }
        "experience" => {
            "SELECT experience.moderate(id,'dismiss',$3,$4) FROM experience.report WHERE id=$1 AND xmin::text=$2 AND NOT done"
        }
        "friendship" => {
            "UPDATE friendship.report SET state='closed',reply=$3 WHERE id=$1 AND xmin::text=$2 AND state IN ('pending','appeal') RETURNING true"
        }
        "share" => {
            "UPDATE sharing.report SET done=true WHERE id=$1 AND xmin::text=$2 AND NOT done RETURNING true"
        }
        "market" => {
            "UPDATE market.report SET done=true WHERE id=$1 AND xmin::text=$2 AND NOT done RETURNING true"
        }
        "errand" => {
            "UPDATE errands.report SET done=true WHERE id=$1 AND xmin::text=$2 AND NOT done RETURNING true"
        }
        _ => return Err(BAD),
    };
    let query = sqlx::query_scalar(sql).bind(id).bind(&version);
    let query = match kind.as_str() {
        "team" => query.bind(reason),
        "experience" => query.bind(&device.actor).bind(reason),
        "friendship" => query.bind(reply),
        _ => query,
    };
    if query.fetch_optional(&mut *tx).await.map_err(unavailable)? != Some(true) {
        return Err(STALE);
    }
    sqlx::query(
        "INSERT INTO management.audit(actor,action,target,reason,success)
         VALUES($1,'moderation/resolve',$2,$3,true)",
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
