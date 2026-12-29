use super::{INVALID, Reply, User, uuid};
use axum::{Json, http::StatusCode};
use base64::{Engine, engine::general_purpose::STANDARD};
use image::{
    DynamicImage, ImageDecoder,
    codecs::jpeg::{JpegDecoder, JpegEncoder},
};
use serde_json::{Value, json};
use sqlx::{PgPool, Postgres, Transaction};
use std::io::Cursor;
use uuid::Uuid;

const MISSING: StatusCode = StatusCode::NOT_FOUND;
const ERROR: StatusCode = StatusCode::INTERNAL_SERVER_ERROR;

#[cfg(test)]
async fn list(db: &PgPool, me: &User, scope: &str) -> Reply {
    list_cached(db, me, scope, None).await
}

pub async fn list_cached(
    db: &PgPool,
    me: &User,
    scope: &str,
    cache: Option<&crate::browse::Browse>,
) -> Reply {
    match scope {
        "campus" if me.school.is_none() => return Err(StatusCode::FORBIDDEN),
        "campus" | "city" | "mine" | "favorites" => (),
        _ => return Err(INVALID),
    }
    let mut items: Vec<Value> = sqlx::query_scalar(
        "SELECT jsonb_build_object('id',i.id,'_card',i.id,'scope',i.scope,'seller',market.publisher(p,$2,
                campus.signature(a,o,CASE WHEN g.legacy THEN p.nickname END)),
            'photo',i.photo IS NOT NULL,'favorite',f.item IS NOT NULL,
            'reserved',i.reserved IS NOT NULL,'reservedForMe',coalesce(t.buyer=$1,false),
            'createdAt',floor(extract(epoch FROM g.created_at)*1000)::bigint)
         FROM market.visible_items($1,$2) v
         JOIN market.item i ON i.id=v.id JOIN market.grp g ON g.id=i.id
         JOIN market.people p ON p.account_id=g.seller
         JOIN campus.appearance a ON a.account=g.seller
         LEFT JOIN campus.event_org o ON o.id=g.org
         LEFT JOIN market.favorite f ON f.item=i.id AND f.owner=$1
         LEFT JOIN market.thread t ON t.id=i.reserved
         WHERE CASE $3::text WHEN 'campus' THEN g.school=$2
           WHEN 'city' THEN i.scope='city' WHEN 'mine' THEN g.seller=$1
           ELSE f.item IS NOT NULL END
         ORDER BY g.created_at DESC, i.id DESC",
    )
    .bind(me.id)
    .bind(&me.school)
    .bind(scope)
    .fetch_all(db)
    .await
    .map_err(|_| ERROR)?;
    let cache = cache.filter(|_| matches!(scope, "campus" | "city"));
    crate::appearance::cards::Cards::Market
        .fill(db, cache, &mut items)
        .await?;
    Ok(Json(json!({"items":items})))
}

pub async fn photo(db: &PgPool, me: &User, id: Uuid) -> Result<Vec<u8>, StatusCode> {
    sqlx::query_scalar(
        "SELECT i.photo FROM market.item i JOIN market.visible_items($1,$2) v ON v.id=i.id
         WHERE i.id=$3 AND i.photo IS NOT NULL",
    )
    .bind(me.id)
    .bind(&me.school)
    .bind(id)
    .fetch_optional(db)
    .await
    .map_err(|_| ERROR)?
    .ok_or(MISSING)
}

pub async fn contact(
    tx: &mut Transaction<'_, Postgres>,
    me: &User,
    item: Uuid,
) -> Result<(), StatusCode> {
    // 与预留和删除串行，避免检查完在售状态后再写入过期申请。
    let reserved: bool = sqlx::query_scalar(
        "SELECT i.reserved IS NOT NULL FROM market.item i
         JOIN market.grp g ON g.id=i.id JOIN market.visible_items($1,$2) v ON v.id=i.id
         WHERE i.id=$3 AND NOT i.hidden AND g.seller<>$1 FOR UPDATE OF i",
    )
    .bind(me.id)
    .bind(&me.school)
    .bind(item)
    .fetch_optional(&mut **tx)
    .await
    .map_err(|_| ERROR)?
    .ok_or(MISSING)?;
    if reserved {
        return Err(StatusCode::CONFLICT);
    }
    Ok(())
}

fn field<'a>(body: &'a Value, name: &str, max: usize) -> Result<&'a str, StatusCode> {
    let text = body[name].as_str().ok_or(INVALID)?.trim();
    if text.contains(char::from(0))
        || text.chars().count() > max
        || (name != "description" && text.is_empty())
    {
        return Err(INVALID);
    }
    Ok(text)
}

pub(super) fn clean_jpeg(value: &str) -> Result<Vec<u8>, StatusCode> {
    let bytes = STANDARD.decode(value).map_err(|_| INVALID)?;
    if bytes.len() > 512 * 1024 {
        return Err(INVALID);
    }
    let mut decoder = JpegDecoder::new(Cursor::new(bytes)).map_err(|_| INVALID)?;
    let (w, h) = decoder.dimensions();
    if w > 2048 || h > 2048 {
        return Err(INVALID);
    }
    // 保留方向，重新编码以去除 EXIF 定位等私有信息。
    let orientation = decoder.orientation().map_err(|_| INVALID)?;
    let mut photo = DynamicImage::from_decoder(decoder).map_err(|_| INVALID)?;
    photo.apply_orientation(orientation);
    let mut data = Vec::new();
    JpegEncoder::new_with_quality(&mut data, 80)
        .encode_image(&photo)
        .map_err(|_| INVALID)?;
    Ok(data)
}

async fn publish(db: &PgPool, me: &User, body: &Value) -> Reply {
    let school = me.school.as_deref().ok_or(StatusCode::FORBIDDEN)?;
    let scope = match body.get("scope") {
        None => "campus",
        Some(scope) if scope == "city" => "city",
        Some(scope) if scope == "campus" => "campus",
        _ => return Err(INVALID),
    };
    let price = body["price"]
        .as_u64()
        .filter(|p| *p <= 999_999_999)
        .ok_or(INVALID)? as i32;
    let title = field(body, "title", 60)?;
    let category = field(body, "category", 20)?;
    let condition = field(body, "condition", 20)?;
    let place = field(body, "place", 80)?;
    let description = field(body, "description", 1000)?;
    let photo = if body["photo"].is_null() {
        None
    } else {
        let encoded = body["photo"].as_str().ok_or(INVALID)?.to_owned();
        Some(
            tokio::task::spawn_blocking(move || clean_jpeg(&encoded))
                .await
                .map_err(|_| ERROR)??,
        )
    };
    let org = body
        .get("orgId")
        .filter(|value| !value.is_null())
        .map(uuid)
        .transpose()?;
    let mut tx = db.begin().await.map_err(|_| ERROR)?;
    if let Some(id) = org {
        crate::appearance::organization(&mut tx, id, me.id).await?;
    }
    let item: Uuid = sqlx::query_scalar(
        "WITH new_group AS (
            INSERT INTO market.grp(seller,school,org)
            SELECT account_id,school,$11 FROM market.people WHERE account_id=$1 AND school=$2 RETURNING id)
         INSERT INTO market.item(id,scope,title,price,category,condition,place,description,photo)
            SELECT id,$3,$4,$5,$6,$7,$8,$9,$10 FROM new_group RETURNING id",
    )
    .bind(me.id).bind(school).bind(scope).bind(title).bind(price).bind(category)
    .bind(condition).bind(place).bind(description).bind(photo).bind(org)
    .fetch_optional(&mut *tx).await.map_err(|_| ERROR)?.ok_or(StatusCode::FORBIDDEN)?;
    tx.commit().await.map_err(|_| ERROR)?;
    Ok(Json(json!({"ok":true,"id":item})))
}

async fn report(db: &PgPool, me: &User, body: &Value) -> Reply {
    let item = (!body["item"].is_null())
        .then(|| uuid(&body["item"]))
        .transpose()?;
    let peer = (!body["peer"].is_null())
        .then(|| uuid(&body["peer"]))
        .transpose()?;
    if item.is_none() && peer.is_none() {
        return Err(INVALID);
    }
    let reason = field(body, "reason", 300)?;
    let result=sqlx::query(
        "INSERT INTO market.report(reporter,target,item,reason)
         SELECT $1,p.account_id,$3,$5 FROM market.profile p
         WHERE p.account_id<>$1 AND ($4::uuid IS NULL OR p.public_id=$4)
           AND (EXISTS(SELECT FROM market.visible_items($1,$2) v JOIN market.grp g ON g.id=v.id
                   WHERE g.seller=p.account_id AND ($3::uuid IS NULL OR g.id=$3))
             OR ($3 IS NULL AND EXISTS(SELECT FROM market.thread t JOIN market.grp g ON g.id=t.group_id
                  WHERE (g.seller=$1 AND t.buyer=p.account_id) OR (t.buyer=$1 AND g.seller=p.account_id))))
         ON CONFLICT (reporter,target,item) DO UPDATE SET reason=excluded.reason,created_at=now()",
    )
    .bind(me.id).bind(&me.school).bind(item).bind(peer).bind(reason)
    .execute(db).await.map_err(|_| ERROR)?;
    if result.rows_affected() == 0 {
        return Err(MISSING);
    }
    Ok(Json(json!({"ok":true})))
}

pub async fn action(db: &PgPool, me: &User, body: &Value) -> Reply {
    let op = body["op"].as_str().ok_or(INVALID)?;
    if op == "publish" {
        return publish(db, me, body).await;
    }
    if op == "report" {
        return report(db, me, body).await;
    }
    let item = uuid(&body["item"])?;
    let mut tx = db.begin().await.map_err(|_| ERROR)?;
    match op {
        "favorite" => {
            if body["favorite"].as_bool().ok_or(INVALID)? {
                sqlx::query_scalar::<_, Uuid>(
                    "SELECT i.id FROM market.item i JOIN market.visible_items($1,$2) v ON v.id=i.id
                     WHERE i.id=$3 AND NOT i.hidden FOR SHARE OF i",
                )
                .bind(me.id)
                .bind(&me.school)
                .bind(item)
                .fetch_optional(&mut *tx)
                .await
                .map_err(|_| ERROR)?
                .ok_or(MISSING)?;
                sqlx::query(
                    "INSERT INTO market.favorite(owner,item) VALUES($1,$2) ON CONFLICT DO NOTHING",
                )
                .bind(me.id)
                .bind(item)
                .execute(&mut *tx)
                .await
                .map_err(|_| ERROR)?;
            } else {
                sqlx::query("DELETE FROM market.favorite WHERE owner=$1 AND item=$2")
                    .bind(me.id)
                    .bind(item)
                    .execute(&mut *tx)
                    .await
                    .map_err(|_| ERROR)?;
            }
        }
        "reserve" | "release" => {
            let thread = (op == "reserve")
                .then(|| uuid(&body["thread"]))
                .transpose()?;
            let result=sqlx::query(
                "UPDATE market.item i SET reserved=$3 FROM market.grp g
                 WHERE g.id=i.id AND i.id=$1 AND NOT i.hidden AND g.seller=$2 AND ($3::uuid IS NULL OR
                   (g.school=$4 AND (i.reserved IS NULL OR i.reserved=$3) AND EXISTS(
                    SELECT FROM market.thread t WHERE t.id=$3 AND t.group_id=i.id AND t.state='accepted'
                    AND NOT EXISTS (SELECT FROM market.relation WHERE mode='block' AND
                        ((owner=$2 AND peer=t.buyer) OR (owner=t.buyer AND peer=$2))))))",
            ).bind(item).bind(me.id).bind(thread).bind(&me.school)
             .execute(&mut *tx).await.map_err(|_| ERROR)?;
            if result.rows_affected() == 0 {
                return Err(StatusCode::CONFLICT);
            }
        }
        "sold" | "withdraw" => {
            let result=sqlx::query(
                "DELETE FROM market.item i USING market.grp g WHERE i.id=$1 AND NOT i.hidden AND g.id=i.id AND g.seller=$2",
            ).bind(item).bind(me.id).execute(&mut *tx).await.map_err(|_| ERROR)?;
            if result.rows_affected() == 0 {
                return Err(MISSING);
            }
            sqlx::query("UPDATE market.grp SET ended=$2 WHERE id=$1")
                .bind(item)
                .bind(op)
                .execute(&mut *tx)
                .await
                .map_err(|_| ERROR)?;
            // 已接受会话继续投递。未接受申请随商品关闭，取消待送附言，交给中转清理任务。
            sqlx::query(
                "WITH closed AS (
                    UPDATE market.thread SET state='closed' WHERE group_id=$1 AND state='pending'
                    RETURNING id)
                 UPDATE market.delivery SET status='cancelled', seen=true
                 WHERE thread IN (SELECT id FROM closed) AND status='waiting'",
            )
            .bind(item)
            .execute(&mut *tx)
            .await
            .map_err(|_| ERROR)?;
        }
        _ => return Err(INVALID),
    }
    tx.commit().await.map_err(|_| ERROR)?;
    Ok(Json(json!({"ok":true})))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn jpeg(width: u32) -> String {
        let mut data = Vec::new();
        image::codecs::jpeg::JpegEncoder::new(&mut data)
            .encode_image(&image::RgbImage::new(width, 2))
            .unwrap();
        STANDARD.encode(data)
    }

    #[test]
    fn validate_upload_before_storage() {
        assert!(clean_jpeg(&jpeg(2)).is_ok());
        assert_eq!(clean_jpeg(&jpeg(2049)), Err(StatusCode::BAD_REQUEST));
        assert_eq!(clean_jpeg("ZmFrZQ=="), Err(StatusCode::BAD_REQUEST));
    }

    async fn member(db: &PgPool, student: bool) -> User {
        let id: i64 = sqlx::query_scalar(
            "INSERT INTO app_account(username, password_hash) VALUES (uuidv7()::text, 'fixture') RETURNING id",
        )
        .fetch_one(db).await.unwrap();
        if student {
            sqlx::query(
                "INSERT INTO school_identity(school, student, profile_id, account_id)
                VALUES ('hitwh',uuidv7()::text,uuidv7(),$1)",
            )
            .bind(id)
            .execute(db)
            .await
            .unwrap();
        }
        super::super::user(db, id).await.unwrap()
    }

    #[tokio::test]
    #[ignore = "requires isolated aihelper_test"]
    async fn listing_permissions_reservation_and_deletion() {
        let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
            .await
            .unwrap();
        assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
        crate::init(&db).await.unwrap();
        let seller = member(&db, true).await;
        let campus = member(&db, true).await;
        let guest = member(&db, false).await;
        let mut post = json!({"op":"publish","scope":"campus","title":"教材","price":1500,
            "category":"书籍","condition":"九成新","description":"无笔记","place":"图书馆","photo":jpeg(2)});
        assert_eq!(
            action(&db, &guest, &post).await.unwrap_err(),
            StatusCode::FORBIDDEN
        );
        let org: Uuid = sqlx::query_scalar(
            "INSERT INTO campus.event_org(account,name) VALUES($1,'模拟集市组织') RETURNING id",
        )
        .bind(seller.id)
        .fetch_one(&db)
        .await
        .unwrap();
        post["orgId"] = json!(org);
        assert_eq!(
            action(&db, &campus, &post).await.unwrap_err(),
            StatusCode::FORBIDDEN
        );
        let id = action(&db, &seller, &post).await.unwrap().0["id"].clone();
        let item = Uuid::parse_str(id.as_str().unwrap()).unwrap();
        sqlx::query("UPDATE campus.event_org SET active=false WHERE id=$1")
            .bind(org)
            .execute(&db)
            .await
            .unwrap();
        assert_eq!(
            action(&db, &seller, &post).await.unwrap_err(),
            StatusCode::FORBIDDEN
        );
        let mine = list(&db, &seller, "mine").await.unwrap().0;
        assert_eq!(mine["items"][0]["seller"]["name"], "模拟集市组织");
        assert_eq!(mine["items"][0]["seller"]["byline"]["orgVerified"], false);
        post.as_object_mut().unwrap().remove("orgId");
        assert!(photo(&db, &campus, item).await.is_ok());
        assert!(photo(&db, &guest, item).await.is_err());
        assert_eq!(
            list(&db, &guest, "campus").await.unwrap_err(),
            StatusCode::FORBIDDEN
        );
        let mut tx = db.begin().await.unwrap();
        assert_eq!(contact(&mut tx, &guest, item).await, Err(MISSING));
        tx.rollback().await.unwrap();
        assert!(
            action(
                &db,
                &guest,
                &json!({"op":"favorite","item":id,"favorite":true})
            )
            .await
            .is_err()
        );
        assert!(
            action(&db, &campus, &json!({"op":"withdraw","item":id}))
                .await
                .is_err()
        );
        let _ = action(&db, &seller, &json!({"op":"withdraw","item":id}))
            .await
            .unwrap();
        post["scope"] = json!("city");
        let id = action(&db, &seller, &post).await.unwrap().0["id"].clone();
        let item = Uuid::parse_str(id.as_str().unwrap()).unwrap();
        let _ = action(
            &db,
            &guest,
            &json!({"op":"favorite","item":id,"favorite":true}),
        )
        .await
        .unwrap();
        assert_eq!(
            list(&db, &guest, "favorites").await.unwrap().0["items"][0]["id"],
            id
        );
        let report = json!({"op":"report","item":id,"reason":"商品描述与实物不符"});
        let _ = action(&db, &guest, &report).await.unwrap();
        let _ = action(&db, &guest, &report).await.unwrap();
        let _ = action(
            &db,
            &guest,
            &json!({"op":"report","peer":seller.public_id,"reason":"交易异常"}),
        )
        .await
        .unwrap();
        sqlx::query("INSERT INTO market.relation(owner,peer,mode) VALUES($1,$2,'mute')")
            .bind(guest.id)
            .bind(seller.id)
            .execute(&db)
            .await
            .unwrap();
        assert_eq!(photo(&db, &guest, item).await, Err(MISSING));
        assert_eq!(
            list(&db, &guest, "favorites").await.unwrap().0["items"],
            json!([])
        );
        sqlx::query("DELETE FROM market.relation WHERE owner=$1 AND peer=$2")
            .bind(guest.id)
            .bind(seller.id)
            .execute(&db)
            .await
            .unwrap();
        let thread: Uuid = sqlx::query_scalar(
            "INSERT INTO market.thread(group_id,buyer,state) VALUES ($1,$2,'accepted') RETURNING id"
        ).bind(item).bind(guest.id).fetch_one(&db).await.unwrap();
        let pending: Uuid = sqlx::query_scalar(
            "INSERT INTO market.thread(group_id,buyer,state) VALUES ($1,$2,'pending') RETURNING id",
        )
        .bind(item)
        .bind(campus.id)
        .fetch_one(&db)
        .await
        .unwrap();
        sqlx::query(
            "INSERT INTO market.delivery(thread,sender,recipient,client_id,silent)
             VALUES($1,$2,$3,uuidv7(),false),($4,$5,$3,uuidv7(),false)",
        )
        .bind(pending)
        .bind(campus.id)
        .bind(seller.id)
        .bind(thread)
        .bind(guest.id)
        .execute(&db)
        .await
        .unwrap();
        assert!(
            action(
                &db,
                &seller,
                &json!({"op":"reserve","item":id,"thread":pending})
            )
            .await
            .is_err()
        );
        let _ = action(
            &db,
            &seller,
            &json!({"op":"reserve","item":id,"thread":thread}),
        )
        .await
        .unwrap();
        let mut tx = db.begin().await.unwrap();
        assert!(contact(&mut tx, &campus, item).await.is_err());
        tx.rollback().await.unwrap();
        assert_eq!(
            list(&db, &guest, "favorites").await.unwrap().0["items"][0]["reservedForMe"],
            true
        );
        let _ = action(&db, &seller, &json!({"op":"release","item":id}))
            .await
            .unwrap();
        let mut tx = db.begin().await.unwrap();
        contact(&mut tx, &campus, item).await.unwrap();
        tx.rollback().await.unwrap();
        let _ = action(&db, &seller, &json!({"op":"sold","item":id}))
            .await
            .unwrap();
        assert!(photo(&db, &campus, item).await.is_err());
        assert_eq!(
            list(&db, &guest, "favorites").await.unwrap().0["items"],
            json!([])
        );
        let states: Vec<String> =
            sqlx::query_scalar("SELECT state FROM market.thread WHERE group_id=$1 ORDER BY state")
                .bind(item)
                .fetch_all(&db)
                .await
                .unwrap();
        assert_eq!(states, ["accepted", "closed"]);
        let statuses: Vec<String> = sqlx::query_scalar(
            "SELECT d.status FROM market.delivery d JOIN market.thread t ON d.thread=t.id
             WHERE t.group_id=$1 ORDER BY t.state",
        )
        .bind(item)
        .fetch_all(&db)
        .await
        .unwrap();
        assert_eq!(statuses, ["waiting", "cancelled"]);

        // 管理下架保留商品与图片用于追溯，卖家、收藏者、公开列表均不可再读取或修改。
        let hidden = action(&db, &seller, &post).await.unwrap().0["id"].clone();
        let key = uuid(&hidden).unwrap();
        sqlx::query("UPDATE market.item SET hidden=true WHERE id=$1")
            .bind(key)
            .execute(&db)
            .await
            .unwrap();
        assert!(photo(&db, &seller, key).await.is_err());
        assert!(photo(&db, &campus, key).await.is_err());
        for (user, scope) in [(&seller, "mine"), (&campus, "campus")] {
            let visible = list(&db, user, scope).await.unwrap();
            assert!(
                !visible.0["items"]
                    .as_array()
                    .unwrap()
                    .iter()
                    .any(|i| i["id"] == hidden)
            );
        }
        for op in ["release", "sold", "withdraw"] {
            assert!(
                action(&db, &seller, &json!({"op":op, "item":hidden}))
                    .await
                    .is_err()
            );
        }
        let mut tx = db.begin().await.unwrap();
        assert!(contact(&mut tx, &campus, key).await.is_err());
        tx.rollback().await.unwrap();
    }
}
