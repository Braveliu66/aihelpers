use crate::{
    auth::{Accounts, Reply, bearer},
    tasks::Vault,
};
use axum::{
    Json, Router,
    extract::{DefaultBodyLimit, Query, State, rejection::JsonRejection},
    http::{HeaderMap, StatusCode as Code},
    routing::get,
};
use rules::{Rights, valid_offer};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::PgConnection;
use uuid::Uuid;

mod rules;

const BAD: Code = Code::BAD_REQUEST;
const DENIED: Code = Code::FORBIDDEN;
const STALE: Code = Code::CONFLICT;
const DOWN: Code = Code::SERVICE_UNAVAILABLE;

fn fail(e: sqlx::Error) -> Code {
    if e.as_database_error()
        .is_some_and(|err| err.is_unique_violation())
    {
        return STALE;
    }
    #[cfg(test)]
    eprintln!("{e}");
    DOWN
}

pub fn routes() -> Router<Accounts> {
    Router::new()
        .route("/api/v1/errands", get(read).post(write))
        .layer(DefaultBodyLimit::max(16 * 1024))
}

struct Viewer {
    account: i64,
    subject: Vec<u8>,
    now: i64,
}

async fn viewer(db: &mut PgConnection, key: &[u8]) -> Result<Viewer, Code> {
    let (account, subject, now): (i64, Option<Vec<u8>>, i64) = sqlx::query_as(
        "SELECT s.account_id,v.subject,floor(extract(epoch FROM statement_timestamp()))::bigint
         FROM app_session s LEFT JOIN academic.verification_subject v ON v.account=s.account_id
         WHERE s.digest=$1 AND s.expires_at>statement_timestamp() FOR SHARE OF s",
    )
    .bind(key)
    .fetch_optional(db)
    .await
    .map_err(fail)?
    .ok_or(Code::UNAUTHORIZED)?;
    Ok(Viewer {
        account,
        subject: subject.ok_or(DENIED)?,
        now,
    })
}

struct Job {
    state: String,
    instant: bool,
    mine: bool,
    helper: bool,
    owner_valid: bool,
    helper_valid: bool,
    same_person: bool,
    application: Option<String>,
}

impl Job {
    fn rights(&self) -> Rights<'_> {
        Rights {
            state: &self.state,
            mine: self.mine,
            helper: self.helper,
            both_valid: self.owner_valid && self.helper_valid,
        }
    }

    fn public(&self) -> bool {
        self.state == "open" && self.owner_valid
    }

    fn visible(&self) -> bool {
        self.mine || self.public() || self.application.is_some()
    }
}

async fn job(db: &mut PgConnection, id: Uuid, u: &Viewer) -> Result<Job, Code> {
    let (state, instant, mine, helper, owner_valid, helper_valid, same_person, application) =
        sqlx::query_as(include_str!("errands/job.sql"))
            .bind(id)
            .bind(u.account)
            .bind(&u.subject)
            .bind(u.now)
            .fetch_optional(db)
            .await
            .map_err(fail)?
            .ok_or(Code::NOT_FOUND)?;
    Ok(Job {
        state,
        instant,
        mine,
        helper,
        owner_valid,
        helper_valid,
        same_person,
        application,
    })
}

#[derive(Deserialize, Default)]
#[serde(rename_all = "lowercase")]
enum Scope {
    #[default]
    Hall,
    Mine,
}

#[derive(Deserialize, Default)]
#[serde(default, deny_unknown_fields)]
struct Filter {
    id: Option<Uuid>,
    scope: Scope,
}

async fn read(State(s): State<Accounts>, h: HeaderMap, Query(f): Query<Filter>) -> Reply {
    let key = bearer(&h)?;
    let mut tx = s.db.begin().await.map_err(fail)?;
    // 身份、详情和私信必须来自同一份权限快照。
    sqlx::query("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ")
        .execute(&mut *tx)
        .await
        .map_err(fail)?;
    let u = viewer(&mut tx, &key).await?;
    let detail = if let Some(id) = f.id {
        let j = job(&mut tx, id, &u).await?;
        if !j.visible() {
            return Err(Code::NOT_FOUND);
        }
        Some((id, j))
    } else {
        None
    };
    let mut items: Vec<Value> = sqlx::query_scalar(include_str!("errands/cards.sql"))
        .bind(u.account)
        .bind(&u.subject)
        .bind(u.now)
        .bind(f.id)
        .bind(matches!(f.scope, Scope::Mine))
        .fetch_all(&mut *tx)
        .await
        .map_err(fail)?;
    let result = if let Some((id, j)) = detail {
        let mut card = items.pop().ok_or(Code::NOT_FOUND)?;
        let rights = j.rights();
        card["canCancel"] = json!(rights.can_cancel());
        card["canMessage"] = json!(rights.can_message());
        if rights.can_message() {
            card["messages"] = messages(&mut tx, id, u.account).await?;
        }
        card
    } else {
        json!({"items": items})
    };
    tx.commit().await.map_err(fail)?;
    Ok(Json(result))
}

type Message = (Uuid, i64, Uuid, Vec<u8>, i64);

async fn messages(db: &mut PgConnection, id: Uuid, account: i64) -> Result<Value, Code> {
    let rows: Vec<Message> = sqlx::query_as(
        "SELECT id,account,nonce,body,floor(extract(epoch FROM created))::bigint
         FROM errands.message WHERE job=$1 ORDER BY id DESC LIMIT 100",
    )
    .bind(id)
    .fetch_all(db)
    .await
    .map_err(fail)?;
    let mut items = Vec::with_capacity(rows.len());
    if !rows.is_empty() {
        let key = Vault::load()?;
        for (mid, author, nonce, cipher, created) in rows.into_iter().rev() {
            let plain = key.open(format!("errands:{id}:{author}:{nonce}"), cipher)?;
            let body = String::from_utf8(plain).map_err(|_| DOWN)?;
            items.push(json!({"id":mid,"mine":author==account,"body":body,"created":created}));
        }
    }
    Ok(Value::Array(items))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Offer {
    category: String,
    title: String,
    body: String,
    area: String,
    reward: i32,
    #[serde(default)]
    budget: i32,
    #[serde(default)]
    instant: bool,
    deadline: i64,
    nonce: Uuid,
}

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "lowercase", deny_unknown_fields)]
enum Action {
    Create(Offer),
    Apply {
        #[serde(default)]
        note: String,
    },
    Withdraw {
        target: Uuid,
    },
    Accept {
        target: Uuid,
    },
    Decline {
        target: Uuid,
    },
    Cancel {
        #[serde(rename = "expectedState")]
        expected_state: String,
    },
    Submit {},
    Complete {},
    Message {
        body: String,
        nonce: Uuid,
    },
    Report {
        reason: String,
    },
}

#[derive(Deserialize)]
struct Command {
    id: Option<Uuid>,
    #[serde(flatten)]
    action: Action,
}

fn text(s: &str, min: usize, max: usize) -> Result<&str, Code> {
    let s = s.trim();
    if !(min..=max).contains(&s.chars().count()) || s.contains('\0') {
        return Err(BAD);
    }
    Ok(s)
}

async fn write(
    State(s): State<Accounts>,
    h: HeaderMap,
    body: Result<Json<Command>, JsonRejection>,
) -> Reply {
    let key = bearer(&h)?;
    let Json(Command { id, action }) = body.map_err(|_| BAD)?;
    let mut tx = s.db.begin().await.map_err(fail)?;
    // 所有参与者和审核共用任务行锁。等到锁后再读取权限、截止时间和最新申请。
    let id = match (id, action) {
        (None, Action::Create(offer)) => {
            let u = viewer(&mut tx, &key).await?;
            create(&mut tx, &u, offer).await?
        }
        (None, _) | (Some(_), Action::Create(_)) => return Err(BAD),
        (Some(id), action) => {
            let locked = sqlx::query(
                "SELECT FROM errands.job j WHERE j.id=$1 AND EXISTS (
                    SELECT FROM app_session s JOIN academic.verification_subject v ON v.account=s.account_id
                    WHERE s.digest=$2 AND s.expires_at>statement_timestamp())
                 FOR UPDATE OF j",
            )
            .bind(id).bind(&key).fetch_optional(&mut *tx).await.map_err(fail)?;
            let u = viewer(&mut tx, &key).await?;
            locked.ok_or(Code::NOT_FOUND)?;
            let j = job(&mut tx, id, &u).await?;
            change(&mut tx, &u, id, j, action).await?;
            id
        }
    };
    tx.commit().await.map_err(fail)?;
    Ok(Json(json!({"id":id})))
}

async fn create(db: &mut PgConnection, u: &Viewer, offer: Offer) -> Result<Uuid, Code> {
    if !valid_offer(
        &offer.category,
        offer.reward,
        offer.budget,
        offer.instant,
        offer.deadline,
        u.now,
    ) {
        return Err(BAD);
    }
    sqlx::query_scalar(
        "INSERT INTO errands.job AS j(owner,subject,category,title,body,area,reward,budget,instant,deadline,nonce)
         VALUES($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11)
         ON CONFLICT(owner,subject,nonce) DO UPDATE SET nonce=excluded.nonce
         WHERE (j.category,j.title,j.body,j.area,j.reward,j.budget,j.instant,j.deadline)=
               (excluded.category,excluded.title,excluded.body,excluded.area,excluded.reward,
                excluded.budget,excluded.instant,excluded.deadline)
         RETURNING j.id",
    )
    .bind(u.account).bind(&u.subject).bind(&offer.category)
    .bind(text(&offer.title, 1, 40)?).bind(text(&offer.body, 1, 500)?)
    .bind(text(&offer.area, 1, 40)?).bind(offer.reward)
    .bind(offer.budget).bind(offer.instant).bind(offer.deadline).bind(offer.nonce)
    .fetch_optional(db).await.map_err(fail)?.ok_or(STALE)
}

async fn change(
    db: &mut PgConnection,
    u: &Viewer,
    id: Uuid,
    j: Job,
    action: Action,
) -> Result<(), Code> {
    let rights = j.rights();
    let next = match action {
        Action::Apply { note } => {
            if j.same_person {
                return Err(DENIED);
            }
            if !j.public() || !matches!(j.application.as_deref(), None | Some("withdrawn")) {
                return Err(STALE);
            }
            sqlx::query(
                "INSERT INTO errands.application(job,account,subject,note,state) VALUES($1,$2,$3,$4,$5)",
            )
            .bind(id).bind(u.account).bind(&u.subject).bind(text(&note, 0, 120)?)
            .bind(if j.instant { "accepted" } else { "pending" })
            .execute(&mut *db).await.map_err(fail)?;
            if !j.instant {
                return Ok(());
            }
            "active"
        }
        Action::Withdraw { target } => {
            sqlx::query(
                "UPDATE errands.application SET state='withdrawn'
                 WHERE job=$1 AND id=$2 AND account=$3 AND subject=$4 AND state='pending' RETURNING id",
            )
            .bind(id).bind(target).bind(u.account).bind(&u.subject)
            .fetch_optional(db).await.map_err(fail)?.ok_or(STALE)?;
            return Ok(());
        }
        Action::Accept { target } | Action::Decline { target } => {
            if !j.mine {
                return Err(DENIED);
            }
            if !j.public() {
                return Err(STALE);
            }
            let accept = matches!(action, Action::Accept { .. });
            sqlx::query(
                "UPDATE errands.application a SET state=$3
                 WHERE a.job=$1 AND a.id=$2 AND a.state='pending'
                   AND EXISTS (SELECT FROM academic.verification_subject v
                               WHERE v.account=a.account AND v.subject=a.subject)
                 RETURNING id",
            )
            .bind(id)
            .bind(target)
            .bind(if accept { "accepted" } else { "declined" })
            .fetch_optional(&mut *db)
            .await
            .map_err(fail)?
            .ok_or(STALE)?;
            if !accept {
                return Ok(());
            }
            "active"
        }
        Action::Cancel { expected_state } => {
            if !matches!(
                expected_state.as_str(),
                "pending" | "open" | "active" | "submitted"
            ) {
                return Err(BAD);
            }
            if !j.mine && !j.helper {
                return Err(DENIED);
            }
            if j.state != expected_state || !rights.can_cancel() {
                return Err(STALE);
            }
            "cancelled"
        }
        Action::Submit {} if j.helper && rights.both_valid && j.state == "active" => "submitted",
        Action::Complete {} if j.mine && rights.both_valid && j.state == "submitted" => "done",
        Action::Message { body, nonce } if rights.can_message() => {
            return send(db, id, u.account, nonce, text(&body, 1, 500)?).await;
        }
        Action::Report { reason } if !j.same_person && j.visible() => {
            sqlx::query(
                "INSERT INTO errands.report(job,account,reason,post_version)
                 SELECT id,$2,$3,version::text FROM errands.job WHERE id=$1",
            )
            .bind(id)
            .bind(u.account)
            .bind(text(&reason, 1, 150)?)
            .execute(db)
            .await
            .map_err(fail)?;
            return Ok(());
        }
        Action::Message { .. } if j.mine || j.helper => return Err(STALE),
        Action::Submit {} if j.helper => return Err(STALE),
        Action::Complete {} if j.mine => return Err(STALE),
        _ => return Err(DENIED),
    };
    sqlx::query("UPDATE errands.job SET state=$2 WHERE id=$1")
        .bind(id)
        .bind(next)
        .execute(&mut *db)
        .await
        .map_err(fail)?;
    if matches!(next, "active" | "cancelled") {
        sqlx::query(
            "UPDATE errands.application SET state='declined' WHERE job=$1 AND state='pending'",
        )
        .bind(id)
        .execute(db)
        .await
        .map_err(fail)?;
    }
    Ok(())
}

async fn send(
    db: &mut PgConnection,
    id: Uuid,
    account: i64,
    nonce: Uuid,
    body: &str,
) -> Result<(), Code> {
    let key = Vault::load()?;
    let context = format!("errands:{id}:{account}:{nonce}");
    let previous: Option<Vec<u8>> = sqlx::query_scalar(
        "SELECT body FROM errands.message WHERE job=$1 AND account=$2 AND nonce=$3",
    )
    .bind(id)
    .bind(account)
    .bind(nonce)
    .fetch_optional(&mut *db)
    .await
    .map_err(fail)?;
    if let Some(cipher) = previous {
        return if key.open(context, cipher)? == body.as_bytes() {
            Ok(())
        } else {
            Err(STALE)
        };
    }
    let cipher = key.seal(context, body.as_bytes().to_vec())?;
    sqlx::query("INSERT INTO errands.message(job,account,nonce,body) VALUES($1,$2,$3,$4)")
        .bind(id)
        .bind(account)
        .bind(nonce)
        .bind(cipher)
        .execute(db)
        .await
        .map_err(fail)?;
    Ok(())
}
