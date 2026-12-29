use super::*;
use matching::Candidate;

pub(super) async fn current(db: &PgPool) -> Api<String> {
    if let Some(id)=sqlx::query_scalar("SELECT id::text FROM friendship.round WHERE cutoff>now() AND state='open' ORDER BY id LIMIT 1")
        .fetch_optional(db).await.map_err(db_error)? {return Ok(id)}
    // 以数据库北京时间定位报名批次，跨截止点后只允许下一轮报名。已建批次不随配置漂移。
    sqlx::query_scalar("WITH base AS (SELECT (now() AT TIME ZONE 'Asia/Shanghai')::date d,config c FROM friendship.settings),
    friday AS (SELECT d+(5-extract(isodow FROM d)::int+7)%7+off as f,c FROM base CROSS JOIN (VALUES(0),(7)) AS days(off)),
    times AS (SELECT f,c,(f+make_interval(mins=>(c->>'revealMinute')::int)) AT TIME ZONE 'Asia/Shanghai' AS reveal FROM friday),
    selected AS (SELECT f,c,reveal, reveal-make_interval(mins=>(c->>'closeBefore')::int) cutoff FROM times)
    INSERT INTO friendship.round(id,cutoff,reveal_at,config)
    SELECT f,cutoff,reveal,CASE WHEN topic IS NULL THEN c ELSE
        (c-'weeklyTopics')||jsonb_build_object('weeklyQuestion',topic->0,'weeklyOptions',topic-0) END
    FROM selected LEFT JOIN LATERAL (SELECT (c->'weeklyTopics')->(((f-date '2020-01-03')/7)%
        nullif(jsonb_array_length(c->'weeklyTopics'),0)) AS topic) w ON true WHERE coalesce((SELECT r.cutoff FROM friendship.round r WHERE r.id=f),cutoff)>now()
    ORDER BY f LIMIT 1 ON CONFLICT(id) DO UPDATE SET id=excluded.id RETURNING id::text")
    .fetch_one(db).await.map_err(db_error)
}

// 刚揭晓时统计信息尚未更新，逐张按主键查询，避免先展开全校的资格与会话视图。
const HISTORY:&str="SELECT DISTINCT ON (r.id) jsonb_build_object('roundId',r.id::text,'state',
 CASE WHEN r.state<>'revealed' OR r.reveal_at>now() THEN 'computing'
 WHEN mm.match_id IS NULL THEN 'empty' WHEN m.id IS NULL OR p.account IS NULL THEN 'expired'
 WHEN t.id IS NOT NULL THEN 'matched'
 WHEN m.expires<=now() OR mm.decision='decline' OR EXISTS(SELECT FROM friendship.relationship WHERE id=m.id)
 THEN 'expired' ELSE 'ready' END,
 'matchId',CASE WHEN r.state='revealed' AND r.reveal_at<=now() THEN m.id END,
 'resultMode',CASE WHEN r.state='revealed' AND r.reveal_at<=now() AND
 (t.id IS NOT NULL OR g.data#>>'{request,confirmThree}' IS DISTINCT FROM 'true') THEN m.result->>'resultMode' END)
 FROM friendship.registration g JOIN friendship.round r ON r.id=g.round_id
 LEFT JOIN friendship.match_member mm USING(round_id,account)
 LEFT JOIN LATERAL (SELECT * FROM friendship.available_match WHERE id=mm.match_id LIMIT 1) m ON true
 LEFT JOIN LATERAL (SELECT account FROM friendship.people
    WHERE account=CASE WHEN m.a=$1 THEN m.b ELSE m.a END LIMIT 1) p ON true
 LEFT JOIN LATERAL (SELECT id FROM friendship.active_thread WHERE id=m.id LIMIT 1) t ON true
 WHERE g.account=$1 AND r.cutoff<=now() ORDER BY r.id DESC, (t.id IS NOT NULL) DESC,
 (m.id IS NOT NULL AND p.account IS NOT NULL AND mm.decision<>'decline' AND m.expires>now()) DESC,
 (mm.decision='accept') DESC, m.id";

pub(super) async fn status(State(s): State<Market>, h: HeaderMap) -> Reply {
    let id = account(&s.db, &h).await?;
    let round = current(&s.db).await?;
    let mut v:Value=sqlx::query_scalar("SELECT jsonb_build_object(
    'authenticated',EXISTS(SELECT FROM academic.verification_subject WHERE account=$1),
    'eligible',i.account IS NOT NULL AND NOT coalesce(p.suspended,false),
    'paused',coalesce(p.paused,false),'gender',i.gender,'grade',i.grade,'college',i.college,
    'serverTime',floor(extract(epoch FROM now())*1000)::bigint,'roundId',r.id::text,
    'cutoffAt',(extract(epoch FROM r.cutoff)*1000)::bigint,'revealAt',(extract(epoch FROM r.reveal_at)*1000)::bigint,
    'registered',g.account IS NOT NULL,'registration',CASE WHEN i.account IS NOT NULL AND NOT coalesce(p.suspended,false) THEN g.data->'request' END,
    'lastPreferences',last.preferences,
    'resultRoundId',last.id::text,'resultState',CASE WHEN last.id IS NULL THEN 'none'
        WHEN last.state<>'revealed' OR last.reveal_at>now() THEN 'computing' END,
    'unread',CASE WHEN EXISTS(SELECT FROM friendship.delivery d WHERE d.recipient=$1
        AND NOT d.seen AND d.status IN ('waiting','purge','done')) THEN NULL ELSE 0 END)
    || CASE WHEN r.config ? 'questionVersion' THEN jsonb_build_object(
        'answeredCount',stats.total,'coreCount',stats.core) ELSE '{}'::jsonb END
    FROM friendship.round r LEFT JOIN LATERAL (SELECT account,gender,grade,college
        FROM friendship.identity WHERE account=$1 LIMIT 1) i ON true
    LEFT JOIN friendship.registration g ON g.account=$1 AND g.round_id=r.id
    LEFT JOIN friendship.profile p ON p.account=$1
    LEFT JOIN friendship.answer a ON a.account=i.account AND NOT coalesce(p.suspended,false)
    LEFT JOIN LATERAL (SELECT count(*) total,count(*) FILTER (WHERE q->'core'='true'::jsonb) AS core
        FROM jsonb_array_elements(r.config->'items') q WHERE a.answers ? (q->>'id')) stats ON true
    LEFT JOIN LATERAL (SELECT past.id,past.state,past.reveal_at,
        jsonb_build_object('mode',prior.data->'mode','targetGender',prior.data->'targetGender',
        'allowLowerScore',prior.data->'allowLowerScore') preferences FROM friendship.round past
        JOIN friendship.registration prior ON prior.round_id=past.id
        WHERE prior.account=$1 AND past.cutoff<=now() ORDER BY past.id DESC LIMIT 1) last
        ON i.account IS NOT NULL AND NOT coalesce(p.suspended,false)
    WHERE r.id=$2::text::date")
    .bind(id).bind(round).fetch_one(&s.db).await.map_err(db_error)?;
    // Avoid planning the active-thread view on every idle poll. When there is
    // pending mail the same authorization predicate must still filter the count.
    if v["unread"].is_null() {
        let count: i64 = sqlx::query_scalar(
            "SELECT count(*) FROM friendship.delivery d
            JOIN friendship.active_thread t ON t.id=d.thread
            WHERE d.recipient=$1 AND NOT d.seen AND d.status IN ('waiting','purge','done')",
        )
        .bind(id)
        .fetch_one(&s.db)
        .await
        .map_err(db_error)?;
        v["unread"] = json!(count);
    }
    // 尚未揭晓时不需要查询候选、关系和会话。匹配计算中可独立返回本轮状态。
    if v["resultState"].is_null() {
        let last = sqlx::query_scalar::<_, Value>(&format!("{HISTORY} LIMIT 1"))
            .bind(id)
            .fetch_optional(&s.db)
            .await
            .map_err(db_error)?;
        v["resultState"] = last
            .as_ref()
            .map(|a| a["state"].clone())
            .unwrap_or(json!("none"));
        v["resultRoundId"] = last.map(|a| a["roundId"].clone()).unwrap_or(Value::Null);
    }
    v["provider"] = json!(portrait::provider());
    Ok(Json(v))
}
pub(super) async fn history(State(s): State<Market>, h: HeaderMap) -> Reply {
    let id = session(&s.db, &h).await?;
    let rows: Vec<Value> = sqlx::query_scalar(HISTORY)
        .bind(id)
        .fetch_all(&s.db)
        .await
        .map_err(db_error)?;
    Ok(Json(json!({"items":rows})))
}
fn date(r: &str) -> Api<()> {
    chrono::NaiveDate::parse_from_str(r, "%Y-%m-%d")
        .map(|_| ())
        .map_err(|_| INVALID)
}
pub(super) async fn registered(
    State(s): State<Market>,
    h: HeaderMap,
    Path(r): Path<String>,
) -> Reply {
    let id = member(&s.db, &h).await?;
    date(&r)?;
    let v:Option<Value>=sqlx::query_scalar("SELECT data->'request' FROM friendship.registration WHERE account=$1 AND round_id=$2::text::date")
        .bind(id).bind(r).fetch_optional(&s.db).await.map_err(db_error)?;
    Ok(Json(v.unwrap_or(json!({}))))
}
pub(super) async fn cancel(State(s): State<Market>, h: HeaderMap, Path(r): Path<String>) -> Reply {
    let id = account(&s.db, &h).await?;
    date(&r)?;
    let mut tx = s.db.begin().await.map_err(db_error)?;
    open_round(&mut tx, &r).await?;
    sqlx::query("DELETE FROM friendship.registration WHERE round_id=$1::text::date AND account=$2")
        .bind(&r)
        .bind(id)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    profile::review(&mut tx, id, "weekly", Value::Null, Some(&r)).await?;
    tx.commit().await.map_err(db_error)?;
    ok()
}
async fn open_round(tx: &mut Tx<'_>, r: &str) -> Api<Value> {
    sqlx::query_scalar("SELECT config FROM friendship.round WHERE id=$1::text::date AND cutoff>clock_timestamp() AND state='open' FOR SHARE")
        .bind(r).fetch_optional(&mut **tx).await.map_err(db_error)?.ok_or(CONFLICT)
}

pub(super) async fn register(
    State(s): State<Market>,
    h: HeaderMap,
    Path(r): Path<String>,
    Json(v): Json<Value>,
) -> Reply {
    let id = session(&s.db, &h).await?;
    valid_keys(
        &v,
        &[
            "mode",
            "targetGender",
            "allowLowerScore",
            "profileRevision",
            "portraitRevision",
            "activityIds",
            "weeklyAnswer",
            "confirmDisplay",
            "confirmThree",
        ],
    )?;
    let mode = field(&v, "mode", 12)?;
    if !matches!(mode, "combined" | "friendship" | "partner")
        || !matches!(field(&v, "targetGender", 6)?, "any" | "male" | "female")
        || v["confirmDisplay"] != true
        || v.get("confirmThree").is_some_and(|v| !v.is_boolean())
        || !v["allowLowerScore"].is_boolean()
    {
        return Err(INVALID);
    }
    if current(&s.db).await? != r {
        return Err(CONFLICT);
    }
    let mut tx = s.db.begin().await.map_err(db_error)?;
    let config = open_round(&mut tx, &r).await?;
    let row:Value=sqlx::query_scalar("SELECT jsonb_build_object('rev',p.revision,'draft',p.draft,
      'portrait',coalesce(o.data,'{}'),'portraitRev',coalesce(o.revision,0),'answers',friendship.saved_answers(a,$2),'important',coalesce(a.important,'[]'),
      'activities',coalesce(f.activities,'[]'),'card',jsonb_build_object('intro',p.intro),
      'notes',(SELECT content FROM friendship.review WHERE account=$1 AND state='approved' AND kind='notes' LIMIT 1))
      FROM friendship.profile p JOIN friendship.people i USING(account)
      LEFT JOIN friendship.answer a ON a.account=p.account
      LEFT JOIN friendship.portrait o ON o.account=p.account LEFT JOIN friendship.activity_preference f ON f.account=p.account
      WHERE p.account=$1 FOR UPDATE OF p").bind(id).bind(&config)
      .fetch_optional(&mut *tx).await.map_err(db_error)?.ok_or(FORBIDDEN)?;
    if row["rev"] != v["profileRevision"] || row["portraitRev"] != v["portraitRevision"] {
        return Err(CONFLICT);
    }
    let requested = v["activityIds"].as_array().ok_or(INVALID)?;
    let mut acts = Vec::new();
    if mode != "friendship" {
        for mut item in row["activities"]
            .as_array()
            .ok_or(INVALID)?
            .iter()
            .filter(|x| x["confirmed"] == true && requested.contains(&x["id"]))
            .cloned()
        {
            item.as_object_mut().ok_or(INVALID)?.remove("note");
            acts.push(item);
        }
        if acts.is_empty() || acts.len() != requested.len() {
            return Err(INVALID);
        }
    }
    let draft = &row["draft"];
    if mode != "partner" {
        let answered: Vec<_> = config["items"]
            .as_array()
            .ok_or(CONFLICT)?
            .iter()
            .filter(|q| row["answers"][q["id"].as_str().unwrap_or_default()].is_number())
            .collect();
        if answered.len() < 4
            || !answered
                .iter()
                .any(|q| q["dimension"] != answered[0]["dimension"])
        {
            return Err(INVALID);
        }
    }
    let mut card = row["card"].clone();
    if draft["showInterests"] == true {
        card["interests"] = draft["interests"].clone();
    }
    for flag in ["showCollege", "showGrade"] {
        card[flag] = json!(draft[flag] == true);
    }
    card["portrait"] = portrait::public(&row["portrait"]);
    if mode != "friendship" {
        card["notes"] = row["notes"].clone();
    }
    let answer = field(&v, "weeklyAnswer", 200)?;
    let preset = config["weeklyOptions"]
        .as_array()
        .ok_or(CONFLICT)?
        .contains(&json!(answer));
    let review = if answer.is_empty() || preset {
        Value::Null
    } else {
        json!({"weeklyAnswer":answer})
    };
    card["weeklyAnswer"] = if preset { json!(answer) } else { Value::Null };
    let mut data = json!({"mode":mode,"targetGender":v["targetGender"],"allowLowerScore":v["allowLowerScore"],
        "request":v,"profile":{"interests":draft["interests"],"showInterests":draft["showInterests"]},
        "answers":row["answers"],"important":row["important"],"portrait":row["portrait"],"activities":acts});
    data["request"]["weeklyAnswer"] = json!(answer);
    let changed=sqlx::query("INSERT INTO friendship.registration(account,round_id,data,card,revision) VALUES ($1,$2::text::date,$3,$4,1)
    ON CONFLICT(round_id,account) DO UPDATE SET data=excluded.data,card=excluded.card,revision=friendship.registration.revision+1
    WHERE friendship.registration.data IS DISTINCT FROM excluded.data OR friendship.registration.card-'weeklyAnswer' IS DISTINCT FROM excluded.card-'weeklyAnswer'")
    .bind(id).bind(&r).bind(data).bind(card).execute(&mut *tx).await.map_err(db_error)?;
    if changed.rows_affected() > 0 {
        profile::review(&mut tx, id, "weekly", review, Some(&r)).await?;
    }
    tx.commit().await.map_err(db_error)?;
    ok()
}

pub(super) async fn result(State(s): State<Market>, h: HeaderMap, Path(r): Path<String>) -> Reply {
    let id = session(&s.db, &h).await?;
    let cards = cards(&s.db, id, &r).await?;
    cards.into_iter().next().map(Json).ok_or(MISSING)
}

pub(super) async fn candidates(
    State(s): State<Market>,
    h: HeaderMap,
    Path(r): Path<String>,
) -> Reply {
    let id = session(&s.db, &h).await?;
    Ok(Json(json!({"items": cards(&s.db, id, &r).await?})))
}

async fn cards(db: &PgPool, id: i64, r: &str) -> Api<Vec<Value>> {
    date(r)?;
    let rows:Vec<Value>=sqlx::query_scalar("SELECT jsonb_build_object('matchId',m.id,'result',m.result,'first',m.a=$1,
      'card',(g.card-'avatar')||jsonb_build_object('avatarVersion',p.avatar_version,'nickname',p.nickname),'publicId',p.public_id,'gender',p.gender,
      'college',CASE WHEN current_card.draft->'showCollege'='true'::jsonb THEN p.college END,
      'grade',CASE WHEN current_card.draft->'showGrade'='true'::jsonb THEN p.grade END,
      'decision',mm.decision,'weeklyQuestion',r.config->'weeklyQuestion',
      'decisionUntil',(extract(epoch FROM m.expires)*1000)::bigint,
      'state',CASE WHEN t.id IS NOT NULL THEN 'matched' WHEN m.expires<=now() OR mm.decision='decline' THEN 'expired' ELSE 'ready' END)
      FROM friendship.match_member mm
      JOIN LATERAL (SELECT * FROM friendship.available_match WHERE id=mm.match_id LIMIT 1) m ON true
      JOIN friendship.round r ON r.id=m.round_id
      JOIN LATERAL (SELECT * FROM friendship.people WHERE account=CASE WHEN m.a=$1 THEN m.b ELSE m.a END LIMIT 1) p ON true
      JOIN friendship.registration g ON g.account=p.account AND g.round_id=m.round_id
      JOIN friendship.profile current_card ON current_card.account=p.account
      LEFT JOIN LATERAL (SELECT id FROM friendship.active_thread WHERE id=m.id LIMIT 1) t ON true
      WHERE mm.account=$1 AND mm.round_id=$2::text::date AND r.id=mm.round_id AND r.state='revealed' AND m.reveal_at<=now() AND NOT m.void AND
        (t.id IS NOT NULL OR (m.expires>now() AND mm.decision<>'decline' AND NOT EXISTS
           (SELECT FROM friendship.relationship WHERE id=m.id))) AND
        NOT EXISTS(SELECT FROM friendship.block WHERE (account=$1 AND peer=p.account) OR (account=p.account AND peer=$1))
      ORDER BY m.id")
      .bind(id).bind(r).fetch_all(db).await.map_err(db_error)?;
    let mut cards: Vec<_> = rows.into_iter().map(public_card).collect();
    cards.sort_by_key(|c| {
        let scores = &c["scores"];
        let a = scores["friendship"].as_u64().unwrap_or(0);
        let b = scores["partner"].as_u64().unwrap_or(0);
        std::cmp::Reverse((
            c["relaxed"] != true,
            if a == 0 || b == 0 { a.max(b) } else { a.min(b) },
            a.max(b),
        ))
    });
    Ok(cards)
}

fn public_card(row: Value) -> Value {
    let mut card = row["card"].clone();
    card["publicId"] = row["publicId"].clone();
    card["gender"] = row["gender"].clone();
    card["authenticated"] = json!(true);
    if card["showGrade"] == true {
        card["grade"] = row["grade"].clone();
    }
    if card["showCollege"] == true {
        card["college"] = row["college"].clone();
    }
    if let Some(notes) = card["notes"].as_object_mut() {
        notes.retain(|key, _| {
            row["result"]["commonActivities"]
                .as_array()
                .is_some_and(|a| a.iter().any(|x| x["id"] == *key))
        });
    }
    let first = row["first"] == true;
    let m = &row["result"];
    let sources = |key: &str| m[key].as_array().cloned().unwrap_or_default();
    json!({"matchId":row["matchId"],"resultMode":m["resultMode"],"scores":m["scores"],"commonCount":m["commonCount"],"relaxed":m["relaxed"]==true,"reasons":m["reasons"],
       "peer":card,"commonActivities":m["commonActivities"],"weeklyQuestion":row["weeklyQuestion"],
       "decision":row["decision"],"decisionUntil":row["decisionUntil"],"state":row["state"],
       "sourceCategories":sources(if first{"sourceB"}else{"sourceA"}),"mySourceCategories":sources(if first{"sourceA"}else{"sourceB"})})
}

pub(super) async fn seen(State(s): State<Market>, h: HeaderMap, Path(mid): Path<Uuid>) -> Reply {
    let id = session(&s.db, &h).await?;
    let changed = sqlx::query("UPDATE friendship.registration g SET seen=true
        FROM friendship.available_match m
        WHERE m.id=$1 AND g.account=$2 AND g.round_id=m.round_id
        AND g.account IN (m.a,m.b)
        AND EXISTS(SELECT FROM friendship.people WHERE account=CASE WHEN m.a=$2 THEN m.b ELSE m.a END)
        AND m.reveal_at<=now() AND m.expires>now()
        AND EXISTS(SELECT FROM friendship.round r WHERE r.id=m.round_id AND r.state='revealed')
        AND NOT EXISTS(SELECT FROM friendship.block WHERE (account=m.a AND peer=m.b) OR (account=m.b AND peer=m.a))")
        .bind(mid).bind(id).execute(&s.db).await.map_err(db_error)?;
    if changed.rows_affected() != 1 {
        return Err(MISSING);
    }
    ok()
}

pub(super) async fn decide(
    State(s): State<Market>,
    h: HeaderMap,
    Path(mid): Path<Uuid>,
    Json(body): Json<Value>,
) -> Reply {
    let id = session(&s.db, &h).await?;
    let choice = field(&body, "decision", 7)?;
    if !matches!(choice, "accept" | "decline" | "pending") {
        return Err(INVALID);
    }
    let mut tx = s.db.begin().await.map_err(db_error)?;
    // 不同候选卡可能共享同一个人。按固定顺序锁双方报名，等锁后再读互选结果。
    let locked: Vec<i64> = sqlx::query_scalar(
        "SELECT g.account FROM friendship.match m
        JOIN friendship.registration g ON g.round_id=m.round_id AND g.account IN (m.a,m.b)
        WHERE m.id=$1 AND $2 IN (m.a,m.b) ORDER BY g.account FOR UPDATE OF g",
    )
    .bind(mid)
    .bind(id)
    .fetch_all(&mut *tx)
    .await
    .map_err(db_error)?;
    if locked.len() != 2 {
        return Err(MISSING);
    }
    let (a,b,connected):(i64,i64,bool)=sqlx::query_as("SELECT a,b,EXISTS(SELECT FROM friendship.relationship WHERE id=m.id)
       FROM friendship.available_match m JOIN friendship.round r ON r.id=m.round_id
       JOIN friendship.people pa ON pa.account=m.a JOIN friendship.people pb ON pb.account=m.b
       WHERE m.id=$1 AND $2 IN (m.a,m.b) AND r.state='revealed' AND NOT m.void AND m.reveal_at<=now() AND m.expires>clock_timestamp()
       AND NOT EXISTS(SELECT FROM friendship.block WHERE (account=m.a AND peer=m.b) OR (account=m.b AND peer=m.a)) FOR UPDATE OF m")
       .bind(mid).bind(id).fetch_optional(&mut *tx).await.map_err(db_error)?.ok_or(MISSING)?;
    if connected {
        return if choice == "accept" {
            ok()
        } else {
            Err(CONFLICT)
        };
    }
    if choice == "accept" {
        sqlx::query(
            "UPDATE friendship.match_member SET decision='pending'
            WHERE account=$1 AND round_id=(SELECT round_id FROM friendship.match WHERE id=$2)
            AND match_id<>$2 AND decision='accept'",
        )
        .bind(id)
        .bind(mid)
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    }
    let n=sqlx::query("UPDATE friendship.match_member SET decision=$3 WHERE match_id=$1 AND account=$2 AND (decision<>'decline' OR decision=$3)")
     .bind(mid).bind(id).bind(choice).execute(&mut *tx).await.map_err(db_error)?;
    if n.rows_affected() != 1 {
        return Err(CONFLICT);
    }
    if choice=="accept" && sqlx::query_scalar::<_,bool>("SELECT count(*)=2 FROM friendship.match_member WHERE match_id=$1 AND decision='accept'")
       .bind(mid).fetch_one(&mut *tx).await.map_err(db_error)?{
        social::connect(&mut tx,mid,a,b).await?;
    }
    tx.commit().await.map_err(db_error)?;
    ok()
}

// 事务内短租约避免多实例重复领取。计算不持有数据库连接，重启后可接手超时的批次。
pub(super) async fn tick(db: &PgPool) -> Api<()> {
    let batch:Option<(String,Value,i64,Uuid)>=sqlx::query_as("UPDATE friendship.round SET claim=gen_random_uuid(),claim_until=now()+interval '10 minutes'
        WHERE id=(SELECT id FROM friendship.round WHERE state='open' AND cutoff<=now()
        AND (claim_until IS NULL OR claim_until<=now()) ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED)
        RETURNING id::text,config,(extract(epoch FROM reveal_at)*1000)::bigint,claim")
        .fetch_optional(db).await.map_err(db_error)?;
    if let Some((r, config, reveal, claim)) = batch
        && let Err(error) = compute(db, &r, config, reveal, claim).await
    {
        sqlx::query("UPDATE friendship.round SET failures=failures+1,claim=NULL,claim_until=NULL WHERE id=$1::text::date AND claim=$2")
            .bind(r).bind(claim).execute(db).await.map_err(db_error)?;
        return Err(error);
    }
    let mut tx = db.begin().await.map_err(db_error)?;
    // 截止至揭晓之间若发生学籍更新，不能将旧偏好下的结果交给任一方。
    sqlx::query("WITH due AS (
        UPDATE friendship.round SET state='revealed' WHERE state='ready' AND reveal_at<=now() RETURNING id,reveal_at),
      candidates AS MATERIALIZED (
        SELECT g.round_id,g.account,p.gender,g.data->>'targetGender' AS target
        FROM due JOIN friendship.registration g ON g.round_id=due.id JOIN friendship.people p USING(account)),
      invalid AS MATERIALIZED (
        SELECT m.id FROM due JOIN friendship.match m ON m.round_id=due.id
        LEFT JOIN candidates a ON a.round_id=m.round_id AND a.account=m.a
        LEFT JOIN candidates b ON b.round_id=m.round_id AND b.account=m.b
        WHERE NOT m.void AND (a.gender IS NULL OR b.gender IS NULL
          OR a.target NOT IN ('any',b.gender) OR b.target NOT IN ('any',a.gender)
          OR EXISTS(SELECT FROM friendship.block WHERE (account=m.a AND peer=m.b) OR (account=m.b AND peer=m.a))))
      , cancelled AS (UPDATE friendship.match m SET void=true FROM invalid WHERE m.id=invalid.id RETURNING m.id)
    INSERT INTO friendship.event(account,kind,ref)
    SELECT g.account,'match',NULL
    FROM due JOIN candidates g ON g.round_id=due.id
    WHERE due.reveal_at>now()-interval '72 hours'
    AND EXISTS(SELECT FROM friendship.match_member mm JOIN friendship.match m ON m.id=mm.match_id
        WHERE mm.account=g.account AND mm.round_id=due.id AND NOT m.void
        AND NOT EXISTS(SELECT FROM invalid i WHERE i.id=m.id)) ORDER BY g.account")
        .execute(&mut *tx).await.map_err(db_error)?;
    sqlx::query("WITH remind AS (UPDATE friendship.match SET reminded=true WHERE NOT void AND NOT reminded AND reveal_at<=now()
        AND expires>now() AND expires<=now()+interval '6 hours' RETURNING id)
    INSERT INTO friendship.event(account,kind,ref) SELECT mm.account,'expiry',NULL FROM remind m
    JOIN friendship.available_match a ON a.id=m.id
    JOIN friendship.match_member mm ON mm.match_id=m.id
    JOIN friendship.registration g ON g.round_id=mm.round_id AND g.account=mm.account
    WHERE mm.decision='pending' AND NOT g.seen
    AND NOT EXISTS(SELECT FROM friendship.match_member chosen JOIN friendship.available_match c ON c.id=chosen.match_id
        WHERE chosen.round_id=mm.round_id AND chosen.account=mm.account AND chosen.decision='accept')
    GROUP BY mm.account,mm.round_id ORDER BY mm.account")
        .execute(&mut *tx).await.map_err(db_error)?;
    tx.commit().await.map_err(db_error)
}
async fn compute(db: &PgPool, r: &str, config: Value, reveal: i64, claim: Uuid) -> Api<()> {
    let start = std::time::Instant::now();
    let mut tx = db.begin().await.map_err(db_error)?;
    sqlx::query("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
        .execute(&mut *tx)
        .await
        .map_err(db_error)?;
    let rows: Vec<(i64, String, Value, i64)> = sqlx::query_as(
        "SELECT p.account,p.gender,g.data || jsonb_build_object('emptyRounds',
        (SELECT count(*) FROM friendship.registration prior
         WHERE prior.account=g.account AND prior.round_id < g.round_id AND prior.round_id>=g.round_id-84
         AND prior.round_id>coalesce((SELECT max(mm.round_id) FROM friendship.match_member mm
             WHERE mm.account=g.account AND mm.round_id<g.round_id AND mm.round_id>=g.round_id-84),g.round_id-85)
         )),g.revision FROM friendship.registration g
      JOIN friendship.people p USING(account) WHERE g.round_id=$1::text::date ORDER BY p.account",
    )
    .bind(r)
    .fetch_all(&mut *tx)
    .await
    .map_err(db_error)?;
    let versions: Vec<_> = rows
        .iter()
        .map(|row| (row.0, row.1.clone(), row.3))
        .collect();
    let users: Vec<_> = rows
        .into_iter()
        .map(|(account, gender, data, _)| Candidate {
            account,
            gender,
            data,
        })
        .collect();
    let exclude:Vec<(i64,i64)>=sqlx::query_as("SELECT least(account,peer),greatest(account,peer) FROM friendship.block
      UNION SELECT a,b FROM friendship.relationship WHERE active
      UNION SELECT a,b FROM friendship.match WHERE round_id>=$1::text::date-7*$2::int AND round_id<$1::text::date")
      .bind(r).bind(config["skipWeeks"].as_i64().unwrap_or(12) as i32).fetch_all(&mut *tx).await.map_err(db_error)?;
    tx.commit().await.map_err(db_error)?;
    let frozen = config.clone();
    let records = tokio::task::spawn_blocking(move || {
        matching::allocate(&users, &exclude.into_iter().collect(), &config, reveal)
            .into_iter()
            .map(|(a, b, result)| json!({"a":a,"b":b,"result":result}))
            .collect::<Vec<_>>()
    })
    .await
    .map_err(|_| CONFLICT)?;
    let mut tx = db.begin().await.map_err(db_error)?;
    sqlx::query("SELECT id FROM friendship.round WHERE id=$1::text::date AND claim=$2 AND state='open'
        AND cutoff<=now() AND config=$3 AND (extract(epoch FROM reveal_at)*1000)::bigint=$4 FOR UPDATE")
        .bind(r).bind(claim).bind(frozen).bind(reveal).fetch_optional(&mut *tx).await.map_err(db_error)?.ok_or(CONFLICT)?;
    // 计算期间用户仍可退出或拉黑。提交前重新校验，按账号顺序加锁。
    let locked: Vec<(i64,String,i64)> = sqlx::query_as(
        "SELECT p.account,i.gender,g.revision FROM friendship.profile p JOIN friendship.registration g USING(account)
      JOIN friendship.people i USING(account)
      WHERE g.round_id=$1::text::date ORDER BY p.account FOR UPDATE OF p,g",
    )
    .bind(r)
    .fetch_all(&mut *tx)
    .await
    .map_err(db_error)?;
    // 授权或资格在计算期间变化时回滚本轮，下一次 tick 使用新快照重算。
    if locked != versions {
        return Err(CONFLICT);
    }
    for batch in records.chunks(1000) {
        sqlx::query("WITH eligible AS NOT MATERIALIZED (SELECT account,gender FROM friendship.people),
       pairs AS (SELECT * FROM jsonb_to_recordset($2) x(a bigint,b bigint,result jsonb)),
       inserted AS (INSERT INTO friendship.match(a,b,round_id,result,reveal_at,expires)
       SELECT x.a,x.b,r.id,x.result,r.reveal_at,r.reveal_at+make_interval(hours=>(r.config->>'decisionHours')::int)
       FROM pairs x JOIN eligible pa ON pa.account=x.a JOIN eligible pb ON pb.account=x.b
       JOIN friendship.round r ON r.id=$1::text::date
       JOIN friendship.registration ga ON ga.round_id=r.id AND ga.account=x.a
       JOIN friendship.registration gb ON gb.round_id=r.id AND gb.account=x.b
       WHERE (ga.data->>'targetGender' IN ('any',pb.gender)) AND (gb.data->>'targetGender' IN ('any',pa.gender))
       AND NOT EXISTS(SELECT FROM friendship.block WHERE (account=x.a AND peer=x.b) OR (account=x.b AND peer=x.a))
       RETURNING id,a,b,round_id)
       INSERT INTO friendship.match_member(match_id,account,round_id)
       SELECT i.id,k.account,i.round_id FROM inserted i CROSS JOIN LATERAL (VALUES (i.a),(i.b)) k(account)")
       .bind(r).bind(sqlx::types::Json(batch)).execute(&mut *tx).await.map_err(db_error)?;
    }
    sqlx::query("UPDATE friendship.round SET state='ready',duration_ms=$2,claim=NULL,claim_until=NULL WHERE id=$1::text::date")
        .bind(r).bind(start.elapsed().as_millis() as i64).execute(&mut *tx).await.map_err(db_error)?;
    tx.commit().await.map_err(db_error)
}
