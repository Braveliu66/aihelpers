use super::*;

pub(super) async fn withdraw(tx: &mut Tx<'_>, id: i64) -> Api<()> {
    sqlx::query(
        "UPDATE friendship.match SET void=true WHERE $1 IN (a,b)
        AND NOT EXISTS(SELECT FROM friendship.relationship WHERE id=friendship.match.id)",
    )
    .bind(id)
    .execute(&mut **tx)
    .await
    .map_err(db_error)?;
    sqlx::query(
        "DELETE FROM friendship.registration g USING friendship.round r WHERE r.id=g.round_id
        AND g.account=$1 AND r.state<>'revealed'",
    )
    .bind(id)
    .execute(&mut **tx)
    .await
    .map_err(db_error)?;
    Ok(())
}
pub(super) async fn exit(State(s): State<Market>, h: HeaderMap) -> Reply {
    let id = account(&s.db, &h).await?;
    let mut tx = s.db.begin().await.map_err(db_error)?;
    // 仅保留阻止再次骚扰、举报处理和周次去重所需的内部关联。
    sqlx::query("UPDATE friendship.profile SET draft='{}',intro='',nickname='已退出',avatar='avatar_01',public_id=gen_random_uuid(),
        paused=true,revision=revision+1 WHERE account=$1 AND (NOT paused OR nickname<>'已退出')")
        .bind(id).execute(&mut *tx).await.map_err(db_error)?;
    for name in [
        "registration",
        "review",
        "answer",
        "activity_preference",
        "portrait",
        "consent",
        "feedback",
    ] {
        sqlx::query(&format!("DELETE FROM friendship.{name} WHERE account=$1"))
            .bind(id)
            .execute(&mut *tx)
            .await
            .map_err(db_error)?;
    }
    sqlx::query("UPDATE friendship.match SET void=true,result='{}' WHERE $1 IN(a,b)")
        .bind(id)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    sqlx::query("UPDATE friendship.relationship SET active=false WHERE $1 IN(a,b) AND active")
        .bind(id)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    tx.commit().await.map_err(db_error)?;
    ok()
}
pub(super) async fn blocks(State(s): State<Market>, h: HeaderMap) -> Reply {
    let id = account(&s.db, &h).await?;
    let items:Vec<Value>=sqlx::query_scalar("SELECT jsonb_build_object('publicId',p.public_id,'nickname',coalesce(a.nickname,'已退出')) FROM friendship.block b
        JOIN friendship.profile p ON b.peer=p.account LEFT JOIN friendship.people a ON a.account=p.account WHERE b.account=$1").bind(id).fetch_all(&s.db).await.map_err(db_error)?;
    Ok(Json(json!({"items":items})))
}
async fn known(db: &PgPool, id: i64, peer: Uuid) -> Api<i64> {
    sqlx::query_scalar("SELECT p.account FROM friendship.profile p WHERE p.public_id=$2 AND p.account<>$1 AND EXISTS
      (SELECT FROM friendship.match m WHERE a=least($1,p.account) AND b=greatest($1,p.account) AND reveal_at<=now())")
        .bind(id).bind(peer).fetch_optional(db).await.map_err(db_error)?.ok_or(MISSING)
}
pub(super) async fn block(
    State(s): State<Market>,
    h: HeaderMap,
    Path(peer): Path<Uuid>,
    Json(v): Json<Value>,
) -> Reply {
    let id = account(&s.db, &h).await?;
    let to = known(&s.db, id, peer).await?;
    let mut tx = s.db.begin().await.map_err(db_error)?;
    if v["blocked"].as_bool().ok_or(INVALID)? {
        sqlx::query("SELECT account FROM friendship.profile WHERE account IN($1,$2) ORDER BY account FOR UPDATE")
            .bind(id).bind(to).execute(&mut *tx).await.map_err(db_error)?;
        sqlx::query("INSERT INTO friendship.block VALUES ($1,$2) ON CONFLICT DO NOTHING")
            .bind(id)
            .bind(to)
            .execute(&mut *tx)
            .await
            .map_err(db_error)?;
        for stmt in [
            "UPDATE friendship.match SET void=true WHERE a=$1 AND b=$2 AND NOT void",
            "UPDATE friendship.relationship SET active=false WHERE a=$1 AND b=$2 AND active",
        ] {
            sqlx::query(stmt)
                .bind(id.min(to))
                .bind(id.max(to))
                .execute(&mut *tx)
                .await
                .map_err(db_error)?;
        }
    } else {
        sqlx::query("DELETE FROM friendship.block WHERE account=$1 AND peer=$2")
            .bind(id)
            .bind(to)
            .execute(&mut *tx)
            .await
            .map_err(db_error)?;
    }
    tx.commit().await.map_err(db_error)?;
    ok()
}
pub(super) async fn reports(State(s): State<Market>, h: HeaderMap) -> Reply {
    let id = account(&s.db, &h).await?;
    let items: Vec<Value> = sqlx::query_scalar(
        "SELECT jsonb_build_object('id',id,'state',state,'reply',reply,'reason',reason)
      FROM friendship.report WHERE account=$1 ORDER BY created DESC LIMIT 100",
    )
    .bind(id)
    .fetch_all(&s.db)
    .await
    .map_err(db_error)?;
    Ok(Json(json!({"items":items})))
}
pub(super) async fn report(State(s): State<Market>, h: HeaderMap, Json(v): Json<Value>) -> Reply {
    let id = account(&s.db, &h).await?;
    let peer = known(
        &s.db,
        id,
        field(&v, "peer", 36)?.parse().map_err(|_| INVALID)?,
    )
    .await?;
    let reason = field(&v, "reason", 500)?;
    if reason.is_empty() {
        return Err(INVALID);
    }
    let evidence = v
        .get("evidence")
        .map(|_| field(&v, "evidence", 4000))
        .transpose()?;
    sqlx::query("INSERT INTO friendship.report(account,peer,reason,evidence) VALUES($1,$2,$3,$4)")
        .bind(id)
        .bind(peer)
        .bind(reason)
        .bind(evidence)
        .execute(&s.db)
        .await
        .map_err(db_error)?;
    ok()
}
pub(super) async fn appeal(
    State(s): State<Market>,
    h: HeaderMap,
    Path(r): Path<Uuid>,
    Json(v): Json<Value>,
) -> Reply {
    let id = account(&s.db, &h).await?;
    let text = field(&v, "appeal", 500)?;
    if text.is_empty() {
        return Err(INVALID);
    }
    if sqlx::query("UPDATE friendship.report SET state='appeal',appeal=$3 WHERE account=$1 AND id=$2 AND state='closed' AND appeal IS NULL")
        .bind(id).bind(r).bind(text).execute(&s.db).await.map_err(db_error)?.rows_affected()==0{return Err(CONFLICT)}
    ok()
}
pub(super) async fn feedback(State(s): State<Market>, h: HeaderMap, Json(v): Json<Value>) -> Reply {
    let id = session(&s.db, &h).await?;
    let mid: Uuid = field(&v, "matchId", 36)?.parse().map_err(|_| INVALID)?;
    let rating = v["rating"]
        .as_i64()
        .filter(|r| (1..=5).contains(r))
        .ok_or(INVALID)?;
    let comment = v
        .get("comment")
        .map(|_| field(&v, "comment", 500))
        .transpose()?;
    if sqlx::query(
        "INSERT INTO friendship.feedback SELECT id,$1,$3,$4,$5 FROM friendship.match
        WHERE id=$2 AND $1 IN (a,b) AND reveal_at<=now() AND NOT void
        ON CONFLICT(match_id,account) DO UPDATE SET rating=$3,comment=$4,met=$5",
    )
    .bind(id)
    .bind(mid)
    .bind(rating as i32)
    .bind(comment)
    .bind(v["met"].as_bool())
    .execute(&s.db)
    .await
    .map_err(db_error)?
    .rows_affected()
        == 0
    {
        return Err(MISSING);
    }
    ok()
}
