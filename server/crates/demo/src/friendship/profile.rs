use super::*;
use base64::{Engine, engine::general_purpose::STANDARD};
use image::{
    DynamicImage, ImageDecoder,
    codecs::jpeg::{JpegDecoder, JpegEncoder},
};
use std::io::Cursor;

const PHOTO_PREFIX: &str = "data:image/jpeg;base64,";

pub(crate) fn clean_avatar(value: &str) -> Api<String> {
    let encoded = value.strip_prefix(PHOTO_PREFIX).ok_or(INVALID)?;
    let bytes = STANDARD.decode(encoded).map_err(|_| INVALID)?;
    let mut decoder = JpegDecoder::new(Cursor::new(bytes)).map_err(|_| INVALID)?;
    if decoder.dimensions() != (128, 128) {
        return Err(INVALID);
    }
    let orientation = decoder.orientation().map_err(|_| INVALID)?;
    let mut photo = DynamicImage::from_decoder(decoder).map_err(|_| INVALID)?;
    photo.apply_orientation(orientation);
    // 只保留头像像素，避免把原始 EXIF 和附加内容放进审核队列。
    let mut clean = Vec::new();
    JpegEncoder::new_with_quality(&mut clean, 85)
        .encode_image(&photo)
        .map_err(|_| INVALID)?;
    let photo = format!("{PHOTO_PREFIX}{}", STANDARD.encode(clean));
    if photo.len() > 32768 {
        return Err(INVALID);
    }
    Ok(photo)
}

pub(super) async fn config(db: &PgPool) -> Api<Value> {
    sqlx::query_scalar("SELECT config FROM friendship.round WHERE id=$1::text::date")
        .bind(rounds::current(db).await?)
        .fetch_one(db)
        .await
        .map_err(db_error)
}
pub(super) async fn questions(State(s): State<Market>, h: HeaderMap) -> Reply {
    let id = member(&s.db, &h).await?;
    let mut c = config(&s.db).await?;
    let n:i64=sqlx::query_scalar("SELECT count(*) FROM friendship.registration WHERE account=$1 AND round_id < (now() AT TIME ZONE 'Asia/Shanghai')::date")
        .bind(id).fetch_one(&s.db).await.map_err(db_error)?;
    c["items"]
        .as_array_mut()
        .ok_or(CONFLICT)?
        .truncate(12 + 2 * n as usize);
    Ok(Json(c))
}
pub(super) async fn get_card(State(s): State<Market>, h: HeaderMap) -> Reply {
    let id = member(&s.db, &h).await?;
    let v=sqlx::query_scalar("SELECT jsonb_build_object('nickname',nickname,'intro',intro,'interests','[]'::jsonb,
    'avatar',avatar,'showGrade',false,'showCollege',false,'showInterests',false)||draft||jsonb_build_object('revision',revision,'paused',paused,
    'review', (SELECT state FROM friendship.review WHERE account=$1 AND kind='card' ORDER BY created DESC LIMIT 1))
    FROM friendship.profile WHERE account=$1").bind(id).fetch_one(&s.db).await.map_err(db_error)?;
    Ok(Json(v))
}
pub(super) fn labels(arr: &Value, tags: &Value) -> Api<()> {
    let allowed = tags.as_array().ok_or(CONFLICT)?;
    arr.as_array()
        .filter(|a| a.len() <= 32 && a.iter().all(|x| allowed.contains(x)))
        .map(|_| ())
        .ok_or(INVALID)
}
pub(super) async fn review(
    tx: &mut Tx<'_>,
    id: i64,
    kind: &str,
    content: Value,
    round: Option<&str>,
) -> Api<()> {
    sqlx::query("DELETE FROM friendship.review WHERE account=$1 AND kind=$2 AND round_id IS NOT DISTINCT FROM $3::text::date")
        .bind(id).bind(kind).bind(round).execute(&mut **tx).await.map_err(db_error)?;
    if !content.is_null() {
        sqlx::query("INSERT INTO friendship.review(account,kind,content,round_id) VALUES($1,$2,$3,$4::text::date)")
        .bind(id).bind(kind).bind(content).bind(round).execute(&mut **tx).await.map_err(db_error)?;
    }
    Ok(())
}
// 撤销资料时，已发卡也不得继续展示旧快照。
pub(super) async fn redact(tx: &mut Tx<'_>, id: i64, keys: &[&str]) -> Api<()> {
    sqlx::query("UPDATE friendship.registration SET card=card-$2::text[] WHERE account=$1")
        .bind(id)
        .bind(keys)
        .execute(&mut **tx)
        .await
        .map_err(db_error)?;
    Ok(())
}
pub(super) async fn save_card(
    State(s): State<Market>,
    h: HeaderMap,
    Json(mut v): Json<Value>,
) -> Reply {
    let id = member(&s.db, &h).await?;
    valid_keys(
        &v,
        &[
            "nickname",
            "intro",
            "avatar",
            "showGrade",
            "showCollege",
            "showInterests",
            "interests",
            "paused",
            "revision",
            "review",
        ],
    )?;
    let name = field(&v, "nickname", 24)?.to_owned();
    let intro = field(&v, "intro", 200)?.to_owned();
    let avatar = field(&v, "avatar", 32768)?;
    let preset = (1..=8).any(|i| avatar == format!("avatar_0{i}"));
    if name.is_empty() || (!preset && !avatar.starts_with(PHOTO_PREFIX)) {
        return Err(INVALID);
    }
    labels(&v["interests"], &config(&s.db).await?["tags"])?;
    let paused = v["paused"] == true;
    let mut tx = s.db.begin().await.map_err(db_error)?;
    let (old_name, old_intro, old_avatar, prev, rev): (String, String, String, Value, i64) = sqlx::query_as(
        "SELECT nickname,intro,avatar,draft,revision FROM friendship.profile WHERE account=$1 FOR UPDATE",
    )
    .bind(id)
    .fetch_one(&mut *tx)
    .await
    .map_err(db_error)?;
    if v["revision"].as_i64().is_some_and(|r| r != rev) {
        return Err(CONFLICT);
    }
    // 重存其他字段时保留已经清洗过的同一张图片，避免重复压缩及重新送审。
    let avatar = if preset || prev["avatar"] == avatar {
        avatar.to_owned()
    } else {
        clean_avatar(avatar)?
    };
    v["nickname"] = json!(name);
    v["intro"] = json!(intro);
    v["avatar"] = json!(avatar);
    let pending = !preset && avatar != old_avatar;
    if prev["nickname"] != name || prev["intro"] != intro || prev["avatar"] != avatar {
        let mut content = Value::Null;
        if name != old_name || intro != old_intro || pending {
            content = json!({"nickname":name,"intro":intro});
            if pending {
                content["avatar"] = json!(avatar);
            }
        }
        review(&mut tx, id, "card", content, None).await?;
    }
    let public_avatar = if pending { "avatar_01" } else { &avatar };
    let mut remove = Vec::new();
    for (flag, key) in [
        ("showGrade", "showGrade"),
        ("showCollege", "showCollege"),
        ("showInterests", "interests"),
    ] {
        if v[flag] != true || (key == "interests" && v[key] != prev[key]) {
            remove.push(key);
        }
    }
    if prev["intro"] != intro {
        remove.push("intro");
    }
    if !remove.is_empty() {
        redact(&mut tx, id, &remove).await?;
    }
    sqlx::query(
        "UPDATE friendship.profile SET draft=$2,paused=$3,avatar=$4,revision=revision+1,
        intro=CASE WHEN intro=$5 THEN intro ELSE '' END WHERE account=$1",
    )
    .bind(id)
    .bind(&v)
    .bind(paused)
    .bind(public_avatar)
    .bind(intro)
    .execute(&mut *tx)
    .await
    .map_err(db_error)?;
    if paused {
        moderation::withdraw(&mut tx, id).await?;
    }
    tx.commit().await.map_err(db_error)?;
    ok()
}
pub(super) async fn answers(State(s): State<Market>, h: HeaderMap) -> Reply {
    let id = member(&s.db, &h).await?;
    let c = config(&s.db).await?;
    let answers: Option<Value> =
        sqlx::query_scalar("SELECT answers FROM friendship.answer WHERE account=$1 AND version=$2")
            .bind(id)
            .bind(c["version"].as_i64().ok_or(CONFLICT)?)
            .fetch_optional(&s.db)
            .await
            .map_err(db_error)?;
    Ok(Json(
        json!({"version":c["version"],"answers":answers.unwrap_or(json!({}))}),
    ))
}
pub(super) async fn save_answers(
    State(s): State<Market>,
    h: HeaderMap,
    Json(v): Json<Value>,
) -> Reply {
    let id = member(&s.db, &h).await?;
    let c = config(&s.db).await?;
    if v["version"] != c["version"] {
        return Err(CONFLICT);
    }
    for (key, a) in v["answers"].as_object().ok_or(INVALID)? {
        if !c["items"].as_array().ok_or(CONFLICT)?.iter().any(|q| {
            q["id"] == *key
                && q["options"]
                    .get(a.as_u64().unwrap_or(u64::MAX) as usize)
                    .is_some()
        }) {
            return Err(INVALID);
        }
    }
    sqlx::query(
        "INSERT INTO friendship.answer(account,version,answers) VALUES($1,$2,$3)
        ON CONFLICT(account) DO UPDATE SET version=excluded.version,answers=excluded.answers",
    )
    .bind(id)
    .bind(v["version"].as_i64().ok_or(INVALID)?)
    .bind(&v["answers"])
    .execute(&s.db)
    .await
    .map_err(db_error)?;
    ok()
}
pub(super) async fn activities(State(s): State<Market>, h: HeaderMap) -> Reply {
    let id = member(&s.db, &h).await?;
    let a: Option<Value> = sqlx::query_scalar(
        "SELECT activities FROM friendship.activity_preference WHERE account=$1",
    )
    .bind(id)
    .fetch_optional(&s.db)
    .await
    .map_err(db_error)?;
    Ok(Json(json!({"activities":a.unwrap_or(json!([]))})))
}
fn valid_slot(s: &Value) -> bool {
    let Some(s) = s.as_str() else { return false };
    if s == "any" {
        return true;
    }
    let Some((d, t)) = s.split_once(':') else {
        return false;
    };
    (matches!(d, "1" | "2" | "3" | "4" | "5" | "6" | "7")
        || chrono::NaiveDate::parse_from_str(d, "%Y-%m-%d").is_ok())
        && matches!(t, "morning" | "afternoon" | "evening")
}
pub(super) async fn save_activities(
    State(s): State<Market>,
    h: HeaderMap,
    Json(v): Json<Value>,
) -> Reply {
    let id = member(&s.db, &h).await?;
    let c = config(&s.db).await?;
    let mut ids = std::collections::HashSet::new();
    let mut notes = json!({});
    let list = v["activities"]
        .as_array()
        .filter(|a| a.len() <= 12)
        .ok_or(INVALID)?;
    for item in list {
        valid_keys(
            item,
            &[
                "id",
                "level",
                "desiredLevel",
                "frequency",
                "goal",
                "longTerm",
                "note",
                "slots",
            ],
        )?;
        let k = field(item, "id", 50)?;
        if !ids.insert(k)
            || !c["activities"]
                .as_array()
                .ok_or(CONFLICT)?
                .iter()
                .any(|a| a["id"] == k)
            || !item["slots"]
                .as_array()
                .is_some_and(|a| !a.is_empty() && a.len() <= 42 && a.iter().all(valid_slot))
            || !matches!(item["level"].as_i64(), Some(1..=3))
            || !matches!(item["frequency"].as_i64(), Some(1..=3))
            || !matches!(item["desiredLevel"].as_i64(), Some(0..=3))
            || !item["longTerm"].is_boolean()
            || !c["tags"]
                .as_array()
                .ok_or(CONFLICT)?
                .contains(&item["goal"])
        {
            return Err(INVALID);
        }
        if item.get("note").is_some() {
            let n = field(item, "note", 200)?;
            if !n.is_empty() {
                notes[k] = json!(n);
            }
        }
    }
    let mut tx = s.db.begin().await.map_err(db_error)?;
    sqlx::query("INSERT INTO friendship.activity_preference(account,activities) VALUES($1,$2) ON CONFLICT(account) DO UPDATE SET activities=excluded.activities")
        .bind(id).bind(&v["activities"]).execute(&mut *tx).await.map_err(db_error)?;
    if notes == json!({}) {
        notes = Value::Null;
    }
    review(&mut tx, id, "notes", notes, None).await?;
    redact(&mut tx, id, &["notes"]).await?;
    tx.commit().await.map_err(db_error)?;
    ok()
}
