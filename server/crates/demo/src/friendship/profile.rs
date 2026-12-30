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
    if c.get("questionVersion").is_none() {
        let n: i64 = sqlx::query_scalar("SELECT count(*) FROM friendship.registration WHERE account=$1 AND round_id < (now() AT TIME ZONE 'Asia/Shanghai')::date")
            .bind(id).fetch_one(&s.db).await.map_err(db_error)?;
        c["items"]
            .as_array_mut()
            .ok_or(CONFLICT)?
            .truncate(12 + 2 * n as usize);
    } else {
        // 复用最近一次截止时的报名快照。补完两道后同周再进不会继续催答。
        let previous: Option<Value> = sqlx::query_scalar(
            "SELECT g.data->'answers' FROM friendship.registration g JOIN friendship.round r ON r.id=g.round_id
             WHERE g.account=$1 AND r.cutoff<=now() ORDER BY g.round_id DESC LIMIT 1")
            .bind(id).fetch_optional(&s.db).await.map_err(db_error)?;
        let previous = previous.unwrap_or_default();
        let mut left = 2;
        for q in c["items"].as_array_mut().ok_or(CONFLICT)? {
            let suggested = left > 0
                && q["core"] != true
                && previous.get(q["id"].as_str().ok_or(CONFLICT)?).is_none();
            q["weekly"] = json!(suggested);
            if suggested {
                left -= 1;
            }
        }
    }
    c.as_object_mut().ok_or(CONFLICT)?.remove("weeklyTopics");
    Ok(Json(c))
}
pub(super) async fn get_card(State(s): State<Market>, h: HeaderMap) -> Reply {
    let id = member(&s.db, &h).await?;
    let v=sqlx::query_scalar("SELECT jsonb_build_object('intro',p.intro,'interests','[]'::jsonb,
    'showGrade',false,'showCollege',false,'showInterests',false)||p.draft||jsonb_build_object(
    'nickname',a.nickname,'avatar',a.avatar,'revision',p.revision,'paused',p.paused,
    'review',(SELECT state FROM friendship.review WHERE account=$1 AND kind='card' ORDER BY created DESC LIMIT 1))
    FROM friendship.profile p JOIN campus.appearance a USING(account) WHERE p.account=$1")
        .bind(id).fetch_one(&s.db).await.map_err(db_error)?;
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
    // 提交匹配前会再次比较 revision。撤回后仅保留用于计算的私密兴趣。
    sqlx::query(
        "WITH changed AS (
        UPDATE friendship.registration SET card=card-$2::text[],
        revision=revision+CASE WHEN 'interests'=ANY($2::text[]) AND
            data#>>'{profile,showInterests}'='true' THEN 1 ELSE 0 END,
        data=CASE WHEN 'interests'=ANY($2::text[]) THEN
            jsonb_set(data,'{profile,showInterests}','false') ELSE data END
        WHERE account=$1 AND (card ?| $2::text[] OR
            ('interests'=ANY($2::text[]) AND data#>>'{profile,showInterests}'='true'))
        RETURNING round_id)
        INSERT INTO friendship.event(account,kind)
        SELECT DISTINCT CASE WHEN m.a=$1 THEN m.b ELSE m.a END,'profile'
        FROM changed c JOIN friendship.available_match m ON m.round_id=c.round_id
        JOIN friendship.round r ON r.id=m.round_id AND r.state='revealed'
        WHERE $1 IN(m.a,m.b) AND m.reveal_at<=now()
        AND (m.expires>now() OR EXISTS(SELECT FROM friendship.active_thread t WHERE t.id=m.id))
        ORDER BY 1",
    )
    .bind(id)
    .bind(keys)
    .execute(&mut **tx)
    .await
    .map_err(db_error)?;
    if keys.contains(&"interests") {
        sqlx::query(
            "UPDATE friendship.match SET result=jsonb_set(result,'{reasons}',
            (result->'reasons')-'你们有共同公开的兴趣'::text)
            WHERE (a=$1 OR b=$1) AND result->'reasons' ? '你们有共同公开的兴趣'",
        )
        .bind(id)
        .execute(&mut **tx)
        .await
        .map_err(db_error)?;
    }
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
            "intro",
            "showGrade",
            "showCollege",
            "showInterests",
            "interests",
            "paused",
            "revision",
            "review",
        ],
    )?;
    let intro = field(&v, "intro", 200)?.to_owned();
    labels(&v["interests"], &config(&s.db).await?["tags"])?;
    let paused = v["paused"] == true;
    let mut tx = s.db.begin().await.map_err(db_error)?;
    let (old_intro, prev, rev): (String, Value, i64) = sqlx::query_as(
        "SELECT intro,draft,revision FROM friendship.profile WHERE account=$1 FOR UPDATE",
    )
    .bind(id)
    .fetch_one(&mut *tx)
    .await
    .map_err(db_error)?;
    if v["revision"].as_i64().is_some_and(|r| r != rev) {
        return Err(CONFLICT);
    }
    v["intro"] = json!(intro);
    if prev["intro"] != intro {
        let content = if intro.is_empty() || intro == old_intro {
            Value::Null
        } else {
            json!({"intro":intro})
        };
        review(&mut tx, id, "card", content, None).await?;
    }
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
        "UPDATE friendship.profile SET draft=$2,paused=$3,revision=revision+1,
        intro=CASE WHEN intro=$4 THEN intro ELSE '' END WHERE account=$1",
    )
    .bind(id)
    .bind(&v)
    .bind(paused)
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
    let row: Option<(Value, Value)> = sqlx::query_as(
        "SELECT friendship.saved_answers(a,$2), a.important FROM friendship.answer a WHERE account=$1")
        .bind(id).bind(&c).fetch_optional(&s.db).await.map_err(db_error)?;
    let (answers, important) = row.unwrap_or_else(|| (json!({}), json!([])));
    let mut response = json!({"version": c["version"], "answers": answers});
    if c.get("questionVersion").is_some() {
        response["important"] = important;
    }
    Ok(Json(response))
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
    let answers = v["answers"].as_object().ok_or(INVALID)?;
    for (key, a) in answers {
        if !c["items"].as_array().ok_or(CONFLICT)?.iter().any(|q| {
            q["id"] == *key
                && q["options"]
                    .get(a.as_u64().unwrap_or(u64::MAX) as usize)
                    .is_some()
        }) {
            return Err(INVALID);
        }
    }
    if let Some(stars) = v.get("important") {
        let list = stars.as_array().ok_or(INVALID)?;
        if (!list.is_empty() && c.get("questionVersion").is_none())
            || list.len() > 2
            || (list.len() == 2 && list[0] == list[1])
            || list
                .iter()
                .any(|x| !x.as_str().is_some_and(|key| answers.contains_key(key)))
        {
            return Err(INVALID);
        }
    }
    // 旧客户端不传 important 时保留仍有答案的已标记题。
    sqlx::query(
        "INSERT INTO friendship.answer AS a(account,version,answers,important)
        VALUES($1,$2,$3,coalesce($4,'[]'::jsonb))
        ON CONFLICT(account) DO UPDATE SET version=excluded.version, answers=excluded.answers,
        important=coalesce($4,(SELECT jsonb_agg(k) FROM jsonb_array_elements_text(a.important) k
            WHERE excluded.answers ? k),'[]'::jsonb)",
    )
    .bind(id)
    .bind(
        c["questionVersion"]
            .as_i64()
            .or_else(|| c["version"].as_i64())
            .ok_or(INVALID)?,
    )
    .bind(&v["answers"])
    .bind(v.get("important"))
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
                "confirmed",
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
            || item["confirmed"] != true
            || (item["slots"].as_array().unwrap().len() > 1
                && item["slots"].as_array().unwrap().iter().any(|s| s == "any"))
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
