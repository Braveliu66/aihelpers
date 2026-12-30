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
    capacity: i32,
    filled: i32,
    target: Option<Uuid>,
    progress: Option<String>,
}

impl Job {
    fn rights(&self) -> Rights<'_> {
        Rights {
            state: self.progress.as_deref().unwrap_or_default(),
            mine: self.mine,
            helper: self.helper,
            both_valid: self.owner_valid && self.helper_valid,
        }
    }

    fn can_cancel_job(&self) -> bool {
        self.mine && self.filled == 0 && matches!(self.state.as_str(), "pending" | "open")
    }

    fn thread(&self, job: Uuid) -> Result<Thread, Code> {
        Ok(Thread {
            job,
            target: self.target.ok_or(STALE)?,
            single: self.capacity == 1,
        })
    }

    fn public(&self) -> bool {
        self.state == "open" && self.owner_valid && self.filled < self.capacity
    }

    fn visible(&self) -> bool {
        self.mine || self.public() || self.application.is_some()
    }
}

async fn job(
    db: &mut PgConnection,
    id: Uuid,
    u: &Viewer,
    selected: Option<Uuid>,
) -> Result<Job, Code> {
    let (
        state,
        instant,
        mine,
        helper,
        owner_valid,
        helper_valid,
        same_person,
        application,
        capacity,
        filled,
        target,
        progress,
    ) = sqlx::query_as(include_str!("errands/job.sql"))
        .bind(id)
        .bind(u.account)
        .bind(&u.subject)
        .bind(selected)
        .fetch_optional(db)
        .await
        .map_err(fail)?
        .ok_or(Code::NOT_FOUND)?;
    let j = Job {
        state,
        instant,
        mine,
        helper,
        owner_valid,
        helper_valid,
        same_person,
        application,
        capacity,
        filled,
        target,
        progress,
    };
    if selected.is_some() && j.target.is_none() {
        return Err(Code::NOT_FOUND);
    }
    Ok(j)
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
    target: Option<Uuid>,
}

async fn read(State(s): State<Accounts>, h: HeaderMap, Query(f): Query<Filter>) -> Reply {
    let key = bearer(&h)?;
    if f.target.is_some() && f.id.is_none() {
        return Err(BAD);
    }
    let mut tx = s.db.begin().await.map_err(fail)?;
    // 身份、详情和私信必须来自同一份权限快照。
    sqlx::query("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ")
        .execute(&mut *tx)
        .await
        .map_err(fail)?;
    let u = viewer(&mut tx, &key).await?;
    let detail = if let Some(id) = f.id {
        let j = job(&mut tx, id, &u, f.target).await?;
        if !j.visible() {
            return Err(Code::NOT_FOUND);
        }
        if f.target.is_some() && !j.mine && !j.helper {
            return Err(DENIED);
        }
        Some((id, j))
    } else {
        None
    };
    let rows: Vec<(Value, bool)> = sqlx::query_as(include_str!("errands/cards.sql"))
        .bind(u.account)
        .bind(&u.subject)
        .bind(f.id)
        .bind(matches!(f.scope, Scope::Mine))
        .fetch_all(&mut *tx)
        .await
        .map_err(fail)?;
    let mut items = Vec::with_capacity(rows.len());
    for (mut card, owner_valid) in rows {
        if let Some(app) = card.get_mut("myApplication") {
            permissions(app, false, owner_valid);
        }
        items.push(card);
    }
    let result = if let Some((id, j)) = detail {
        let mut card = items.pop().ok_or(Code::NOT_FOUND)?;
        if j.mine {
            let rows: Vec<(Value, bool)> = sqlx::query_as(include_str!("errands/applications.sql"))
                .bind(id)
                .bind(j.public())
                .fetch_all(&mut *tx)
                .await
                .map_err(fail)?;
            let mut people = Vec::with_capacity(rows.len());
            for (mut app, valid) in rows {
                permissions(&mut app, true, valid);
                people.push(app);
            }
            card["applications"] = Value::Array(people);
        }
        let rights = j.rights();
        card["canCancel"] = json!(j.can_cancel_job() || (j.capacity == 1 && rights.can_cancel()));
        card["canMessage"] = json!(rights.can_message());
        if rights.can_message() {
            if j.capacity == 1 {
                let app = if j.mine {
                    &card["applications"][0]
                } else {
                    &card["myApplication"]
                };
                card["helper"] = app["name"].clone();
            }
            card["messages"] = messages(&mut tx, j.thread(id)?, u.account).await?;
        }
        card
    } else {
        json!({"items": items})
    };
    tx.commit().await.map_err(fail)?;
    Ok(Json(result))
}

// 列表、详情和写入使用相同的单份申请权限，其他接单人的资格不影响本次履约。
fn permissions(app: &mut Value, mine: bool, both_valid: bool) {
    if let Some(state) = app["progress"].as_str() {
        let r = Rights {
            state,
            mine,
            helper: !mine,
            both_valid,
        };
        let flags = (
            r.can_cancel(),
            r.can_message(),
            r.can_submit(),
            r.can_complete(),
        );
        app["canCancel"] = json!(flags.0);
        app["canMessage"] = json!(flags.1);
        app["canSubmit"] = json!(flags.2);
        app["canComplete"] = json!(flags.3);
    }
}

struct Thread {
    job: Uuid,
    target: Uuid,
    single: bool,
}

impl Thread {
    fn context(&self, account: i64, nonce: Uuid) -> String {
        // 旧单密文继续使用原关联数据，多人单额外绑定申请编号。
        if self.single {
            format!("errands:{}:{account}:{nonce}", self.job)
        } else {
            format!("errands:{}:{}:{account}:{nonce}", self.job, self.target)
        }
    }
}

type Message = (Uuid, i64, Uuid, Vec<u8>, i64);

async fn messages(db: &mut PgConnection, thread: Thread, account: i64) -> Result<Value, Code> {
    let rows: Vec<Message> = sqlx::query_as(
        "SELECT id,account,nonce,body,floor(extract(epoch FROM created))::bigint
         FROM errands.message WHERE application=$1 ORDER BY id DESC LIMIT 100",
    )
    .bind(thread.target)
    .fetch_all(db)
    .await
    .map_err(fail)?;
    let mut items = Vec::with_capacity(rows.len());
    if !rows.is_empty() {
        let key = Vault::load()?;
        for (mid, author, nonce, cipher, created) in rows.into_iter().rev() {
            let plain = key.open(thread.context(author, nonce), cipher)?;
            let body = String::from_utf8(plain).map_err(|_| DOWN)?;
            items.push(json!({"id":mid,"mine":author==account,"body":body,"created":created}));
        }
    }
    Ok(Value::Array(items))
}

fn single() -> i32 {
    1
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Offer {
    category: String,
    title: String,
    body: String,
    area: String,
    reward: i32,
    #[serde(default = "single")]
    capacity: i32,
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
    Stop {
        #[serde(rename = "expectedFilled")]
        expected_filled: i32,
    },
    Cancel {
        target: Option<Uuid>,
        #[serde(rename = "expectedState")]
        expected_state: String,
    },
    Submit {
        target: Option<Uuid>,
    },
    Complete {
        target: Option<Uuid>,
    },
    Message {
        target: Option<Uuid>,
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
            let target = match &action {
                Action::Cancel { target, .. }
                | Action::Submit { target }
                | Action::Complete { target }
                | Action::Message { target, .. } => *target,
                _ => None,
            };
            let j = job(&mut tx, id, &u, target).await?;
            change(&mut tx, &u, id, j, action).await?;
            id
        }
    };
    tx.commit().await.map_err(fail)?;
    Ok(Json(json!({"id":id})))
}

async fn create(db: &mut PgConnection, u: &Viewer, offer: Offer) -> Result<Uuid, Code> {
    if !(1..=10).contains(&offer.capacity)
        || !valid_offer(
            &offer.category,
            offer.reward,
            offer.budget,
            offer.instant,
            offer.deadline,
            u.now,
        )
    {
        return Err(BAD);
    }
    sqlx::query_scalar(
        "INSERT INTO errands.job AS j(owner,subject,category,title,body,area,reward,budget,instant,deadline,nonce,capacity)
         VALUES($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12)
         ON CONFLICT(owner,subject,nonce) DO UPDATE SET nonce=excluded.nonce
         WHERE (j.category,j.title,j.body,j.area,j.reward,j.budget,j.instant,j.deadline,j.capacity)=
               (excluded.category,excluded.title,excluded.body,excluded.area,excluded.reward,
                excluded.budget,excluded.instant,excluded.deadline,excluded.capacity)
         RETURNING j.id",
    )
    .bind(u.account).bind(&u.subject).bind(&offer.category)
    .bind(text(&offer.title, 1, 40)?).bind(text(&offer.body, 1, 500)?)
    .bind(text(&offer.area, 1, 40)?).bind(offer.reward)
    .bind(offer.budget).bind(offer.instant).bind(offer.deadline).bind(offer.nonce).bind(offer.capacity)
    .fetch_optional(db).await.map_err(fail)?.ok_or(STALE)
}

async fn change(
    db: &mut PgConnection,
    u: &Viewer,
    id: Uuid,
    j: Job,
    action: Action,
) -> Result<(), Code> {
    if j.capacity > 1
        && j.target.is_none()
        && matches!(
            action,
            Action::Submit { .. } | Action::Complete { .. } | Action::Message { .. }
        )
    {
        return Err(BAD);
    }
    let stop = matches!(action, Action::Stop { .. });
    let cancel_job = matches!(action, Action::Cancel { .. }) && j.target.is_none();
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
                "INSERT INTO errands.application(job,account,subject,note,state,progress)
                 VALUES($1,$2,$3,$4,$5,$6)",
            )
            .bind(id)
            .bind(u.account)
            .bind(&u.subject)
            .bind(text(&note, 0, 120)?)
            .bind(if j.instant { "accepted" } else { "pending" })
            .bind(j.instant.then_some("active"))
            .execute(&mut *db)
            .await
            .map_err(fail)?;
            if !j.instant {
                return Ok(());
            }
            None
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
                "UPDATE errands.application a SET state=$3,progress=$4
                 WHERE a.job=$1 AND a.id=$2 AND a.state='pending'
                   AND EXISTS (SELECT FROM academic.verification_subject v
                               WHERE v.account=a.account AND v.subject=a.subject)
                 RETURNING id",
            )
            .bind(id)
            .bind(target)
            .bind(if accept { "accepted" } else { "declined" })
            .bind(accept.then_some("active"))
            .fetch_optional(&mut *db)
            .await
            .map_err(fail)?
            .ok_or(STALE)?;
            if !accept {
                return Ok(());
            }
            None
        }
        Action::Stop { expected_filled } => {
            if !j.mine {
                return Err(DENIED);
            }
            if !(1..=9).contains(&expected_filled) {
                return Err(BAD);
            }
            if !j.public() || j.filled != expected_filled {
                return Err(STALE);
            }
            None
        }
        Action::Cancel { expected_state, .. } => {
            if !matches!(
                expected_state.as_str(),
                "pending" | "open" | "active" | "submitted"
            ) {
                return Err(BAD);
            }
            if !j.mine && !j.helper {
                return Err(DENIED);
            }
            if j.target.is_some() {
                if rights.state != expected_state || !rights.can_cancel() {
                    return Err(STALE);
                }
                Some("cancelled")
            } else {
                if j.state != expected_state || !j.can_cancel_job() {
                    return Err(STALE);
                }
                None
            }
        }
        Action::Submit { .. } if rights.can_submit() => Some("submitted"),
        Action::Complete { .. } if rights.can_complete() => Some("done"),
        Action::Message { body, nonce, .. } if rights.can_message() => {
            return send(db, j.thread(id)?, u.account, nonce, text(&body, 1, 500)?).await;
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
        Action::Submit { .. } if j.helper => return Err(STALE),
        Action::Complete { .. } if j.mine => return Err(STALE),
        _ => return Err(DENIED),
    };
    if let Some(progress) = next {
        sqlx::query("UPDATE errands.application SET progress=$2 WHERE id=$1")
            .bind(j.target.ok_or(STALE)?)
            .bind(progress)
            .execute(&mut *db)
            .await
            .map_err(fail)?;
    }
    // 仅关闭招募时拒绝剩余申请。已关闭的任务按各申请进度汇总，空出名额也不重开。
    let updated = sqlx::query(
        "UPDATE errands.job j SET state=CASE WHEN $2 THEN 'cancelled' ELSE s.closed_state END
         FROM errands.status s WHERE j.id=$1 AND s.id=j.id
           AND ($2 OR $3 OR s.filled>=s.capacity OR s.effective_state<>'open')",
    )
    .bind(id)
    .bind(cancel_job)
    .bind(stop)
    .execute(&mut *db)
    .await
    .map_err(fail)?;
    if updated.rows_affected() > 0 {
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
    thread: Thread,
    account: i64,
    nonce: Uuid,
    body: &str,
) -> Result<(), Code> {
    let key = Vault::load()?;
    let context = thread.context(account, nonce);
    let previous: Option<Vec<u8>> = sqlx::query_scalar(
        "SELECT body FROM errands.message WHERE application=$1 AND account=$2 AND nonce=$3",
    )
    .bind(thread.target)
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
    sqlx::query(
        "INSERT INTO errands.message(job,account,nonce,body,application) VALUES($1,$2,$3,$4,$5)",
    )
    .bind(thread.job)
    .bind(account)
    .bind(nonce)
    .bind(cipher)
    .bind(thread.target)
    .execute(db)
    .await
    .map_err(fail)?;
    Ok(())
}
