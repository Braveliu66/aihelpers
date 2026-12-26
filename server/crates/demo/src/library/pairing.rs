use super::{DENIED, INVALID, db_error};
use crate::{
    auth::{Accounts, Reply, bearer, digest, token},
    friendship::account,
};
use axum::{Json, extract::State, http::HeaderMap};
use serde::Deserialize;
use serde_json::json;
use uuid::Uuid;

pub(super) async fn pair(State(s): State<Accounts>, headers: HeaderMap) -> Reply {
    let owner = account(&s.db, &headers).await?;
    let code = token()[..12].to_ascii_uppercase();
    let result = sqlx::query(
        "INSERT INTO library.space(owner,code_digest,code_until)
         SELECT id,$2,now()+interval '5 minutes' FROM app_account WHERE id=$1 AND NOT disabled FOR SHARE
         ON CONFLICT(owner) DO UPDATE SET code_digest=excluded.code_digest,code_until=excluded.code_until",
    )
    .bind(owner)
    .bind(digest(&code))
    .execute(&s.db).await.map_err(db_error)?;
    if result.rows_affected() == 0 {
        return Err(DENIED);
    }
    Ok(Json(json!({"code":code})))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Pairing {
    code: String,
}

pub(super) async fn connect(State(s): State<Accounts>, Json(p): Json<Pairing>) -> Reply {
    s.limit(false)?;
    if p.code.len() != 12 || !p.code.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(INVALID);
    }
    let mut tx = s.db.begin().await.map_err(db_error)?;
    // 消费配对码和写入电脑会话共用一次事务，与撤销锁同一行。
    let (owner, public_id): (i64, Uuid) = sqlx::query_as(
        "UPDATE library.space l SET code_digest=NULL,code_until=NULL
            FROM app_account a WHERE l.owner=a.id AND NOT a.disabled AND code_digest=$1 AND code_until>now()
            RETURNING l.owner,l.public_id",
    )
    .bind(digest(&p.code.to_ascii_uppercase()))
    .fetch_optional(&mut *tx).await.map_err(db_error)?.ok_or(DENIED)?;
    let secret = token();
    sqlx::query("DELETE FROM library.desktop WHERE expires_at<=now()")
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    sqlx::query("INSERT INTO library.desktop(digest,owner) VALUES($1,$2)")
        .bind(digest(&secret))
        .bind(owner)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    tx.commit().await.map_err(db_error)?;
    Ok(Json(json!({"owner":public_id,"token":secret})))
}

pub(super) async fn revoke(State(s): State<Accounts>, headers: HeaderMap) -> Reply {
    let owner = account(&s.db, &headers).await?;
    sqlx::query("SELECT library.revoke_all($1)")
        .bind(owner)
        .execute(&s.db)
        .await
        .map_err(db_error)?;
    Ok(Json(json!({})))
}

pub(super) async fn disconnect(State(s): State<Accounts>, headers: HeaderMap) -> Reply {
    sqlx::query("DELETE FROM library.desktop WHERE digest=$1")
        .bind(bearer(&headers)?)
        .execute(&s.db)
        .await
        .map_err(db_error)?;
    Ok(Json(json!({})))
}
