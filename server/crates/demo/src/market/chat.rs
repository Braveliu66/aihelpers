use super::*;
use crate::recalls::{Chat, Thread};
use sqlx::{Postgres, Transaction};
use std::collections::BTreeMap;

type Tx<'a> = Transaction<'a, Postgres>;

fn ok() -> Reply {
    Ok(Json(json!({"ok":true})))
}

// 同一对用户的发信和关系变更串行，按固定顺序加锁，避免两端同时拉黑时死锁。
async fn pair(tx: &mut Tx<'_>, a: i64, b: i64) -> ResultCode<()> {
    if a == b {
        return Err(DENIED);
    }
    sqlx::query("SELECT pg_advisory_xact_lock(hashtextextended($1,14))")
        .bind(format!("market:{}:{}", a.min(b), a.max(b)))
        .execute(&mut **tx)
        .await
        .map_err(db_error)?;
    Ok(())
}
async fn allowed(tx: &mut Tx<'_>, a: i64, b: i64) -> ResultCode<bool> {
    pair(tx, a, b).await?;
    let (blocked, muted): (bool, bool) = sqlx::query_as(
        "SELECT disabled OR EXISTS(SELECT FROM market.relation WHERE mode='block' AND
        ((owner=$1 AND peer=$2) OR (owner=$2 AND peer=$1))),
        EXISTS(SELECT FROM market.relation WHERE owner=$2 AND peer=$1 AND mode='mute')
        FROM app_account WHERE id=$2",
    )
    .bind(a)
    .bind(b)
    .fetch_one(&mut **tx)
    .await
    .map_err(db_error)?;
    if blocked {
        return Err(DENIED);
    }
    Ok(muted)
}

async fn relation(m: &Market, me: &User, body: &Value) -> Reply {
    let mode = body["mode"].as_str().ok_or(INVALID)?;
    if !matches!(mode, "normal" | "mute" | "block") {
        return Err(INVALID);
    }
    let mut tx = m.db.begin().await.map_err(db_error)?;
    let peer: i64 = sqlx::query_scalar("SELECT account_id FROM market.profile WHERE public_id=$1")
        .bind(uuid(&body["peer"])?)
        .fetch_optional(&mut *tx)
        .await
        .map_err(db_error)?
        .ok_or(DENIED)?;
    pair(&mut tx, me.id, peer).await?;
    let statement = if mode == "normal" {
        "DELETE FROM market.relation WHERE owner=$1 AND peer=$2 AND $3::text='normal'"
    } else {
        "INSERT INTO market.relation(owner,peer,mode) VALUES($1,$2,$3)
         ON CONFLICT(owner,peer) DO UPDATE SET mode=excluded.mode"
    };
    sqlx::query(statement)
        .bind(me.id)
        .bind(peer)
        .bind(mode)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    if mode != "normal" {
        sqlx::query(
            "UPDATE market.delivery SET seen=true WHERE sender=$1 AND recipient=$2 AND NOT seen",
        )
        .bind(peer)
        .bind(me.id)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    }
    if mode == "block" {
        sqlx::query(
            "UPDATE market.thread t SET state='closed' FROM market.grp g
            WHERE t.state='pending' AND t.group_id=g.id AND
            ((t.buyer=$1 AND g.seller=$2) OR (t.buyer=$2 AND g.seller=$1))",
        )
        .bind(me.id)
        .bind(peer)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
        sqlx::query(
            "UPDATE market.delivery SET status='cancelled',seen=true WHERE status='waiting'
            AND ((sender=$1 AND recipient=$2) OR (sender=$2 AND recipient=$1))",
        )
        .bind(me.id)
        .bind(peer)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    }
    tx.commit().await.map_err(db_error)?;
    if mode == "block" {
        let _ = purge(m, Some(me.id)).await;
    }
    ok()
}

// 商品删除没有级联到聊天。锁定分组后再检查新消息位置，避免刚到的消息被旧的结束操作覆盖。
async fn finish(db: &PgPool, me: &User, body: &Value) -> Reply {
    let item = uuid(&body["item"])?;
    let mut tx = db.begin().await.map_err(db_error)?;
    sqlx::query("SELECT id FROM market.grp WHERE id=$1 FOR UPDATE")
        .bind(item)
        .fetch_optional(&mut *tx)
        .await
        .map_err(db_error)?
        .ok_or(DENIED)?;
    let latest: Uuid = sqlx::query_scalar(
        "SELECT d.id FROM market.delivery d
        JOIN market.thread t ON t.id=d.thread
        WHERE t.group_id=$1 AND t.state='accepted' AND $2 IN (d.sender,d.recipient)
        AND d.recalled_at IS NULL AND d.status NOT IN ('expired','cancelled') AND NOT (d.silent AND d.recipient=$2)
        AND NOT EXISTS (SELECT FROM market.relation WHERE
            (owner=$2 AND peer IN(d.sender,d.recipient)) OR
            (peer=$2 AND owner IN(d.sender,d.recipient) AND mode='block'))
        ORDER BY d.id DESC LIMIT 1",
    )
    .bind(item)
    .bind(me.id)
    .fetch_optional(&mut *tx)
    .await
    .map_err(db_error)?
    .ok_or(DENIED)?;
    if latest != uuid(&body["lastId"])? {
        return Err(CONFLICT);
    }
    sqlx::query("INSERT INTO market.fold(owner,group_id) VALUES ($1,$2) ON CONFLICT DO NOTHING")
        .bind(me.id)
        .bind(item)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    tx.commit().await.map_err(db_error)?;
    ok()
}

async fn respond(db: &PgPool, me: &User, body: &Value, accept: bool) -> Reply {
    let id = uuid(&body["thread"])?;
    let mut tx = db.begin().await.map_err(db_error)?;
    let buyer = sqlx::query_scalar(
        "SELECT t.buyer FROM market.thread t JOIN market.grp g
        ON t.group_id=g.id WHERE t.id=$1 AND g.seller=$2",
    )
    .bind(id)
    .bind(me.id)
    .fetch_optional(&mut *tx)
    .await
    .map_err(db_error)?
    .ok_or(DENIED)?;
    allowed(&mut tx, me.id, buyer).await?;
    let updated = sqlx::query("UPDATE market.thread SET state=$2 WHERE id=$1 AND state='pending'")
        .bind(id)
        .bind(if accept { "accepted" } else { "closed" })
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    if updated.rows_affected() == 0 {
        return Err(CONFLICT);
    }
    if !accept {
        sqlx::query(
            "UPDATE market.delivery SET status='cancelled' WHERE thread=$1 AND status='waiting'",
        )
        .bind(id)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    }
    tx.commit().await.map_err(db_error)?;
    ok()
}

// 文本不允许 NUL。图片标记和内容一起加密，只在支持图片的客户端领取。
const PHOTO: &str = "\0jpeg:";

async fn send(m: &Market, me: &User, body: &Value, ask: bool) -> Reply {
    let text = if let Some(photo) = body.get("photo") {
        if ask || body.get("text").is_some() {
            return Err(INVALID);
        }
        let encoded = photo.as_str().ok_or(INVALID)?.to_owned();
        let jpeg = tokio::task::spawn_blocking(move || listings::clean_jpeg(&encoded))
            .await
            .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)??;
        if jpeg.len() > 768 * 1024 {
            return Err(INVALID);
        }
        format!("{PHOTO}{}", STANDARD.encode(jpeg))
    } else {
        let text = body["text"].as_str().ok_or(INVALID)?.trim();
        if text.is_empty() || text.chars().count() > 1000 || text.contains('\0') {
            return Err(INVALID);
        }
        text.to_owned()
    };
    let client = uuid(&body["clientId"])?;
    let mut tx = m.db.begin().await.map_err(db_error)?;
    let (group, peer): (Uuid, i64) = if ask {
        sqlx::query_as("SELECT id,seller FROM market.grp WHERE id=$1")
            .bind(uuid(&body["item"])?)
            .fetch_optional(&mut *tx)
            .await
            .map_err(db_error)?
            .ok_or(DENIED)?
    } else {
        sqlx::query_as(
            "SELECT g.id,CASE WHEN g.seller=$1 THEN t.buyer ELSE g.seller END
            FROM market.thread t JOIN market.grp g ON g.id=t.group_id WHERE t.id=$2
            AND $1 IN(g.seller,t.buyer)",
        )
        .bind(me.id)
        .bind(uuid(&body["thread"])?)
        .fetch_optional(&mut *tx)
        .await
        .map_err(db_error)?
        .ok_or(DENIED)?
    };
    let silent = allowed(&mut tx, me.id, peer).await?;
    let buyer = if ask {
        me.id
    } else {
        sqlx::query_scalar("SELECT buyer FROM market.thread WHERE id=$1")
            .bind(uuid(&body["thread"])?)
            .fetch_one(&mut *tx)
            .await
            .map_err(db_error)?
    };
    let existing: Option<(Uuid, String)> =
        sqlx::query_as("SELECT id,state FROM market.thread WHERE group_id=$1 AND buyer=$2")
            .bind(group)
            .bind(buyer)
            .fetch_optional(&mut *tx)
            .await
            .map_err(db_error)?;
    if let Some((id, state)) = &existing {
        if state == "closed" {
            return Err(CONFLICT);
        }
        if let Some((mid, at, request, recalled)) = sqlx::query_as::<_, (Uuid, i64,bool,bool)>(
            "SELECT id,floor(extract(epoch FROM sent_at)*1000)::bigint,is_request,recalled_at IS NOT NULL FROM market.delivery
             WHERE sender=$1 AND client_id=$2 AND thread=$3",
        )
        .bind(me.id)
        .bind(client)
        .bind(id)
        .fetch_optional(&mut *tx)
        .await
        .map_err(db_error)?
        {
            return Ok(Json(json!({"ok":true,"thread":id,"id":mid,"at":at,"isRequest":request,"recalled":recalled})));
        }
        if ask {
            return Ok(Json(json!({"ok":true,"thread":id})));
        }
        if state != "accepted" {
            return Err(CONFLICT);
        }
    }
    let thread = if let Some((id, _)) = existing {
        id
    } else {
        listings::contact(&mut tx, me, group).await?;
        sqlx::query_scalar(
            "INSERT INTO market.thread(group_id,buyer,state) VALUES($1,$2,'pending') RETURNING id",
        )
        .bind(group)
        .bind(buyer)
        .fetch_one(&mut *tx)
        .await
        .map_err(db_error)?
    };
    let school: String = sqlx::query_scalar("SELECT school FROM market.grp WHERE id=$1 FOR UPDATE")
        .bind(group)
        .fetch_one(&mut *tx)
        .await
        .map_err(db_error)?;
    let (mid,at):(Uuid,i64)=sqlx::query_as(
        "INSERT INTO market.delivery(thread,sender,recipient,client_id,silent,is_request) VALUES($1,$2,$3,$4,$5,$6)
        ON CONFLICT(sender,client_id) DO NOTHING RETURNING id,floor(extract(epoch FROM sent_at)*1000)::bigint")
        .bind(thread).bind(me.id).bind(peer).bind(client).bind(silent).bind(ask)
        .fetch_optional(&mut *tx).await.map_err(db_error)?.ok_or(CONFLICT)?;
    sqlx::query(
        "DELETE FROM market.fold WHERE group_id=$1 AND (owner=$2 OR (owner=$3 AND NOT $4))",
    )
    .bind(group)
    .bind(me.id)
    .bind(peer)
    .bind(silent)
    .execute(&mut *tx)
    .await
    .map_err(db_error)?;
    // 中转失败回滚主库。主库提交失败时密文没有可读引用，由中转库独立到期清除。
    m.relays
        .put(&school, mid, thread, me.id, peer, &text)
        .await?;
    tx.commit().await.map_err(db_error)?;
    Ok(Json(
        json!({"ok":true,"thread":thread,"id":mid,"at":at,"isRequest":ask,"recalled":false}),
    ))
}

async fn accepted(tx: &mut Tx<'_>, owner: i64, thread: Uuid) -> ResultCode<i64> {
    sqlx::query_scalar(
        "SELECT CASE WHEN t.buyer=$2 THEN g.seller ELSE t.buyer END
        FROM market.thread t JOIN market.grp g ON g.id=t.group_id WHERE t.id=$1
        AND t.state='accepted' AND $2 IN (g.seller,t.buyer)",
    )
    .bind(thread)
    .bind(owner)
    .fetch_optional(&mut **tx)
    .await
    .map_err(db_error)?
    .ok_or(DENIED)
}
pub(super) async fn recalls(
    State(m): State<Market>,
    h: HeaderMap,
    Query(q): Query<Thread>,
) -> Reply {
    let owner = session(&m.db, &h).await?.id;
    let mut tx = m.db.begin().await.map_err(db_error)?;
    // 已接受的私人会话在拉黑后保留。双方仍需同步旧撤回编号以清除本机副本。
    accepted(&mut tx, owner, q.thread).await?;
    Chat::Market.list(&mut tx, q.thread, owner).await
}
async fn recall(m: &Market, owner: i64, body: &Value) -> Reply {
    let thread = uuid(&body["thread"])?;
    let id = uuid(&body["id"])?;
    let mut tx = m.db.begin().await.map_err(db_error)?;
    let peer = accepted(&mut tx, owner, thread).await?;
    allowed(&mut tx, owner, peer).await?;
    if Chat::Market.apply(&mut tx, thread, owner, id).await? {
        // This is a quiet directory update, not another incoming-message alert.
        sqlx::query(
            "SELECT pg_notify('youpu_live',account||':market') FROM unnest($1::bigint[]) account",
        )
        .bind([owner, peer])
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    }
    tx.commit().await.map_err(db_error)?;
    let _ = purge(m, Some(owner)).await;
    ok()
}

pub async fn action(m: &Market, me: &User, op: &str, body: &Value) -> Reply {
    match op {
        "recall" => recall(m, me.id, body).await,
        "relation" => relation(m, me, body).await,
        "send" | "ask" => send(m, me, body, op == "ask").await,
        "accept" | "ignore" => respond(&m.db, me, body, op == "accept").await,
        "finish" => finish(&m.db, me, body).await,
        "read" => {
            sqlx::query(
                "UPDATE market.delivery SET seen=true WHERE recipient=$1 AND thread=$2 AND id<=$3
              AND EXISTS (SELECT FROM market.delivery WHERE thread=$2 AND id=$3)",
            )
            .bind(me.id)
            .bind(uuid(&body["thread"])?)
            .bind(uuid(&body["lastId"])?)
            .execute(&m.db)
            .await
            .map_err(db_error)?;
            ok()
        }
        "ack" => {
            let raw = body["ids"]
                .as_array()
                .filter(|v| !v.is_empty() && v.len() <= 100)
                .ok_or(INVALID)?;
            let ids = raw.iter().map(uuid).collect::<Result<Vec<_>, _>>()?;
            sqlx::query("UPDATE market.delivery SET status='purge' WHERE recipient=$1 AND id=ANY($2) AND status='waiting'")
                .bind(me.id).bind(&ids).execute(&m.db).await.map_err(db_error)?;
            let _ = purge(m, Some(me.id)).await;
            ok()
        }
        _ => Err(INVALID),
    }
}

pub(super) async fn pending(m: &Market, owner: i64, query: Pending) -> Reply {
    let batches: Vec<(String, Vec<Uuid>)> = sqlx::query_as(
        "SELECT school,array_agg(id ORDER BY id) FROM (
            SELECT g.school,d.id,row_number() OVER(PARTITION BY g.school ORDER BY d.id) AS n
            FROM market.delivery d JOIN market.thread t ON t.id=d.thread
            JOIN market.grp g ON g.id=t.group_id WHERE d.recipient=$1 AND d.status='waiting'
             AND t.state<>'closed' AND d.sent_at>now()-interval '72 hours'
             AND ($2::uuid IS NULL OR d.thread=$2) AND ($3::uuid IS NULL OR d.id>$3)
        ) q WHERE n<=100 GROUP BY school",
    )
    .bind(owner)
    .bind(query.thread)
    .bind(query.after)
    .fetch_all(&m.db)
    .await
    .map_err(db_error)?;
    let mut bodies = BTreeMap::new();
    let mut partial = false;
    let mut more = false;
    for (school, ids) in batches {
        match m.relays.get(&school, owner, &ids).await {
            Ok(rows) => {
                more |=
                    rows.iter().map(|(_, body)| body.len()).sum::<usize>() >= relay::BATCH_BYTES;
                bodies.extend(rows);
            }
            Err(_) => partial = true,
        }
    }
    // 取密文时可能刚发生拉黑或另一设备完成确认。返回前再次核对投递状态。
    let ids: Vec<Uuid> = bodies.keys().take(100).copied().collect();
    let rows: Vec<(Uuid, Uuid, Uuid, i64, bool)> = sqlx::query_as(
        "SELECT d.id,d.thread,d.client_id,floor(extract(epoch FROM d.sent_at)*1000)::bigint,d.is_request
         FROM market.delivery d JOIN market.thread t ON t.id=d.thread
         WHERE d.id=ANY($1) AND d.recipient=$2 AND d.status='waiting' AND t.state<>'closed'
          AND d.sent_at>now()-interval '72 hours' AND NOT EXISTS (
            SELECT FROM market.relation r WHERE r.mode='block' AND
             ((r.owner=$2 AND r.peer=d.sender) OR (r.owner=d.sender AND r.peer=$2)))
         ORDER BY d.id",
    )
    .bind(ids)
    .bind(owner)
    .fetch_all(&m.db)
    .await
    .map_err(db_error)?;
    let mut messages = Vec::new();
    let mut size = 0;
    for (id, t, c, at, request) in rows {
        let body = &bodies[&id];
        if size >= relay::BATCH_BYTES {
            more = true;
            break;
        }
        let mut message = json!({"id":id,"thread":t,"clientId":c,"at":at,"isRequest":request});
        if let Some(photo) = body.strip_prefix(PHOTO) {
            if !query.images {
                partial = true;
                continue;
            }
            message["photo"] = json!(photo);
            message["text"] = json!("[图片]");
        } else {
            message["text"] = json!(body);
        }
        size += body.len();
        messages.push(message);
    }
    more |= bodies.len() > 100;
    Ok(Json(
        json!({"messages":messages,"partial":partial,"more":more}),
    ))
}

async fn purge(m: &Market, owner: Option<i64>) -> ResultCode<()> {
    let batches:Vec<(String,Vec<Uuid>)>=sqlx::query_as(
        "SELECT g.school,array_agg(d.id) FROM market.delivery d
         JOIN market.thread t ON t.id=d.thread JOIN market.grp g ON g.id=t.group_id
         WHERE d.status IN ('purge','cancelled') AND ($1::bigint IS NULL OR $1 IN (d.sender,d.recipient))
         GROUP BY g.school")
        .bind(owner).fetch_all(&m.db).await.map_err(db_error)?;
    let mut result = Ok(());
    for (school, ids) in batches {
        if let Err(e) = m.relays.remove(&school, &ids).await {
            result = Err(e);
            continue;
        }
        // 保存回执和定时清理可能同时完成，重复清理不能将已送达的消息改成过期。
        sqlx::query(
            "UPDATE market.delivery SET status=CASE WHEN status='purge' THEN 'done' ELSE 'expired' END
             WHERE id=ANY($1) AND status IN ('purge','cancelled')",
        )
        .bind(ids)
        .execute(&m.db)
        .await
        .map_err(db_error)?;
    }
    result
}

pub async fn sweep(m: &Market) -> ResultCode<()> {
    let relay = m.relays.cleanup().await;
    sqlx::query(
        "UPDATE market.delivery SET status='expired',seen=true
        WHERE status='waiting' AND sent_at<=now()-interval '72 hours'",
    )
    .execute(&m.db)
    .await
    .map_err(db_error)?;
    purge(m, None).await?;
    relay
}
