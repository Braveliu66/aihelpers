//! 教务手机登录仅限 USB 和已配对的双向 TLS 入口。随机票据保留在手机内存，服务端只以摘要索引。
use crate::auth::{Accounts, bearer, digest, token};
use axum::{
    Json,
    extract::State,
    http::{HeaderMap, StatusCode},
};
use serde::Deserialize;
use serde_json::{Value, json};
use std::{
    collections::HashMap,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};
use tokio::sync::{mpsc, watch};
use youpu_school::mobile::{Action, Refresh, Stage};

pub type Sessions = Arc<Mutex<HashMap<Vec<u8>, Flow>>>;
pub struct Flow {
    request: Option<(Vec<u8>, String)>,
    student: Option<String>,
    device_digest: Vec<u8>,
    profile: uuid::Uuid,
    status: watch::Receiver<Stage>,
    action: mpsc::Sender<Action>,
    expires: Instant,
    sent: bool,
}
type Reply = Result<Json<Value>, StatusCode>;
const ERROR: StatusCode = StatusCode::INTERNAL_SERVER_ERROR;
const DENIED: StatusCode = StatusCode::UNAUTHORIZED;
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Credentials {
    student: String,
    #[serde(rename = "deviceKey")]
    device_key: String,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Verify {
    action: String,
    code: Option<String>,
    password: Option<String>,
}

fn access<T>(s: &Accounts, key: &[u8], f: impl FnOnce(&mut Flow) -> T) -> Option<T> {
    let mut sessions = s.mobile.lock().ok()?;
    sessions.retain(|_, v| v.expires > Instant::now());
    sessions.get_mut(key).map(f)
}
pub fn schedule_owner(s: &Accounts, key: &[u8]) -> Option<i64> {
    access(s, key, |v| match &*v.status.borrow() {
        Stage::Ready { owner, .. } => Some(*owner),
        _ => None,
    })
    .flatten()
}

pub fn revoke_profile(state: &Accounts, profile: uuid::Uuid) -> Result<(), StatusCode> {
    state
        .mobile
        .lock()
        .map_err(|_| ERROR)?
        .retain(|_, flow| flow.profile != profile);
    youpu_school::mobile::logout_profile(profile).map_err(|_| ERROR)
}

pub fn take_verified(s: &Accounts, key: &[u8]) -> Option<(String, Vec<u8>, uuid::Uuid)> {
    access(s, key, |flow| match &*flow.status.borrow() {
        Stage::Verified | Stage::Ready { .. } | Stage::ScheduleFailed(_, true) => flow
            .student
            .take()
            .map(|user| (user, flow.device_digest.clone(), flow.profile)),
        _ => None,
    })
    .flatten()
}

pub async fn start(State(state): State<Accounts>, Json(input): Json<Credentials>) -> Reply {
    begin(state, input, None).await
}

pub(crate) async fn refresh_section(
    state: Accounts,
    key: &[u8],
    device_key: String,
    section: &str,
) -> Reply {
    let section = youpu_school::sync::SECTIONS
        .into_iter()
        .find(|&s| s == section)
        .ok_or(StatusCode::BAD_REQUEST)?;
    // 非课表栏目必须由平台会话与原设备共同授权，不接受短期流程票据。
    let owner = access(&state, key, |v| match *v.status.borrow() {
        Stage::Ready {
            owner,
            collecting: None,
            ..
        } if section == "schedule" && v.device_digest == digest(&device_key) => Some(owner),
        _ => None,
    })
    .flatten();
    let owner = match owner {
        Some(owner) => owner,
        None => {
            crate::school::schedule_identity(
                &mut *state.db.acquire().await.map_err(|_| ERROR)?,
                key,
                Some(&digest(&device_key)),
            )
            .await?
        }
    };
    let student: String = sqlx::query_scalar(
        "SELECT student FROM school_identity WHERE id=$1 AND active AND school='hitwh'",
    )
    .bind(owner)
    .fetch_optional(&state.db)
    .await
    .map_err(|_| ERROR)?
    .ok_or(DENIED)?;
    let input = Credentials {
        student,
        device_key,
    };
    let refresh = Some(Refresh { owner, section });
    if section != "schedule" {
        return begin(state, input, refresh).await;
    }
    // 只有最近一次手动核对已完成且覆盖今天时才直接复用，失败、跨周仍可重试。
    let recent:Option<(String,String)>=sqlx::query_as(
        "WITH latest AS (SELECT scope,state,updated_at FROM school_job WHERE owner=$1
            AND section='schedule' ORDER BY id DESC LIMIT 1)
         SELECT s.scope,s.item FROM academic.schedules s,latest j WHERE s.owner=$1 AND s.item<>'total'
            AND j.scope='mobile:refresh' AND j.state='done' AND j.updated_at>now()-interval '10 minutes'
            AND s.checked_at>now()-interval '10 minutes'
            AND (s.data->'dates') ? to_char(now() AT TIME ZONE 'Asia/Shanghai','MM/DD')")
        .bind(owner).fetch_optional(&state.db).await.map_err(|_|ERROR)?;
    if let Some((term, week)) = recent {
        state.limit(true)?;
        let secret = token();
        let (_, status) = watch::channel(Stage::Ready {
            owner,
            term,
            week,
            collecting: None,
            warning: None,
        });
        let (action, _) = mpsc::channel(1);
        let mut sessions = state.mobile.lock().map_err(|_| ERROR)?;
        sessions.retain(|_, v| v.expires > Instant::now());
        sessions.insert(
            digest(&secret),
            Flow {
                request: None,
                student: None,
                device_digest: digest(&input.device_key),
                profile: youpu_school::mobile::mobile_id(&input.student, &input.device_key),
                status,
                action,
                expires: Instant::now() + Duration::from_secs(900),
                sent: false,
            },
        );
        return Ok(Json(json!({"token":secret})));
    }
    begin(state, input, refresh).await
}

async fn begin(state: Accounts, input: Credentials, refresh: Option<Refresh>) -> Reply {
    let student = input.student.trim().to_owned();
    if !(4..=32).contains(&student.len())
        || !student.bytes().all(|b| b.is_ascii_digit())
        || input.device_key.len() != 64
        || !input.device_key.bytes().all(|b| b.is_ascii_hexdigit())
    {
        return Err(StatusCode::BAD_REQUEST);
    }
    if !state.allow_mobile_login {
        return Err(StatusCode::SERVICE_UNAVAILABLE);
    }
    let section = refresh.map_or("login", |r| r.section);
    let request = digest(&format!("{student}:{section}:{}", input.device_key));
    let ticket = |nonce: &str| hex::encode(digest(&format!("{nonce}:{}", input.device_key)));
    let (tx, status) = watch::channel(Stage::Queued(1));
    let (action, rx) = mpsc::channel(1);
    let mut sessions = state.mobile.lock().map_err(|_| ERROR)?;
    sessions.retain(|_, f| f.expires > Instant::now());
    let mut waiting = 0;
    for v in sessions.values() {
        let stage = v.status.borrow();
        if matches!(
            *stage,
            Stage::Ready {
                collecting: None,
                ..
            } | Stage::SectionReady { .. }
                | Stage::Failed(_)
                | Stage::ScheduleFailed(..)
        ) {
            continue;
        }
        if let Some((id, nonce)) = &v.request
            && *id == request
        {
            return Ok(Json(json!({"token":ticket(nonce)})));
        }
        if matches!(*stage, Stage::Queued(_)) {
            waiting += 1
        }
    }
    if waiting >= 128 {
        return Err(StatusCode::TOO_MANY_REQUESTS);
    }
    state.limit(true)?;
    let nonce = token();
    let secret = ticket(&nonce);
    let key = digest(&secret);
    sessions.insert(
        key.clone(),
        Flow {
            request: Some((request, nonce)),
            // 刷新只能更新已登录账号的栏目，不再签发新的平台登录凭证。
            student: refresh.is_none().then(|| student.clone()),
            device_digest: digest(&input.device_key),
            profile: youpu_school::mobile::mobile_id(&student, &input.device_key),
            status,
            action,
            expires: Instant::now() + Duration::from_secs(910),
            sent: false,
        },
    );
    drop(sessions);
    let db = state.db.clone();
    tokio::spawn(async move {
        let result =
            youpu_school::mobile::login(db, student, input.device_key, refresh, tx.clone(), rx)
                .await;
        access(&state, &key, |v| match result {
            Ok(ready) => {
                v.expires = Instant::now() + Duration::from_secs(900);
                tx.send_replace(ready);
            }
            Err(reason) => {
                eprintln!("MOBILE_LOGIN {reason}");
                v.expires = Instant::now() + Duration::from_secs(60);
                let failure = match tx.borrow().clone() {
                    Stage::Ready {
                        owner, term, week, ..
                    } => {
                        v.expires = Instant::now() + Duration::from_secs(900);
                        Stage::Ready {
                            owner,
                            term,
                            week,
                            collecting: None,
                            warning: Some(reason),
                        }
                    }
                    Stage::Verified | Stage::Portal
                        if refresh.is_some_and(|r| r.section != "schedule") =>
                    {
                        Stage::Failed(reason)
                    }
                    Stage::Verified => Stage::ScheduleFailed(reason, true),
                    Stage::Portal => Stage::ScheduleFailed(reason, false),
                    _ => Stage::Failed(reason),
                };
                tx.send_replace(failure);
            }
        });
    });
    Ok(Json(json!({"token":secret})))
}
pub async fn status(State(state): State<Accounts>, headers: HeaderMap) -> Reply {
    access(&state, &bearer(&headers)?, |v| {
        if v.status.has_changed().unwrap_or(true) {
            v.sent = false;
        }
        let status = v.status.borrow_and_update();
        Json(if v.sent {
            json!({"state":"working"})
        } else {
            match &*status {
                Stage::Queued(position) => json!({"state":"queued","position":position}),
                Stage::Login(step) => json!({"state":"login","step":step}),
                Stage::Password => json!({"state":"password"}),
                Stage::Portal => json!({"state":"portal"}),
                Stage::Verified => json!({"state":"portal","identityVerified":true}),
                Stage::ScheduleFailed(reason, verified) => {
                    json!({"state":"schedule_failed","reason":reason,"identityVerified":verified})
                }
                Stage::Choose => json!({"state":"choose"}),
                Stage::Selected(hint) => json!({"state":"selected","hint":hint}),
                Stage::Sent(hint) => json!({"state":"code","hint":hint}),
                Stage::RetryCode(hint) => {
                    json!({"state":"code","hint":hint,"reason":"code_rejected"})
                }
                Stage::Opening => json!({"state":"opening"}),
                Stage::Ready{term,week,collecting,warning,..} => {
                    json!({"state":"ready","term":term,"week":week,"identityVerified":true,"collecting":collecting,"warning":warning})
                }
                Stage::SectionReady { section, warning } => {
                    json!({"state":"ready","section":section,"identityVerified":true,"warning":warning})
                }
                Stage::Failed(reason) => json!({"state":"failed","reason":reason}),
            }
        })
    })
    .ok_or(DENIED)
}
pub async fn verify(
    State(state): State<Accounts>,
    headers: HeaderMap,
    Json(input): Json<Verify>,
) -> Reply {
    access(&state, &bearer(&headers)?, |v| {
        if v.sent || v.status.has_changed().unwrap_or(true) {
            return Err(StatusCode::CONFLICT);
        }
        let action = if let Some(password) = input.password {
            if !matches!(*v.status.borrow(), Stage::Password)
                || input.action != "password"
                || input.code.is_some()
                || password.is_empty()
                || password.len() > 256
            {
                return Err(StatusCode::BAD_REQUEST);
            }
            Action::Password(password)
        } else {
            match (&*v.status.borrow(), input.action.as_str(), input.code) {
                (Stage::Choose, "sms", None) => Action::Sms,
                (Stage::Choose, "app", None) => Action::App,
                (Stage::Selected(_) | Stage::RetryCode(_), "send", None) => Action::Send,
                (Stage::Sent(_) | Stage::RetryCode(_), "submit", Some(c))
                    if c.len() == 6 && c.bytes().all(|b| b.is_ascii_digit()) =>
                {
                    Action::Code(c)
                }
                _ => return Err(StatusCode::BAD_REQUEST),
            }
        };
        v.action
            .try_send(action)
            .map_err(|_| StatusCode::CONFLICT)?;
        v.sent = true;
        Ok(Json(json!({"ok":true})))
    })
    .ok_or(DENIED)?
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::http::header::AUTHORIZATION;

    #[tokio::test]
    #[ignore = "requires isolated aihelper_test"]
    async fn direct_session_can_read_scores_but_schedule_ticket_cannot() {
        let db = sqlx::PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
            .await
            .unwrap();
        assert_eq!(
            sqlx::query_scalar::<_, String>("SELECT current_database()")
                .fetch_one(&db)
                .await
                .unwrap(),
            "aihelper_test"
        );
        crate::init(&db).await.unwrap();
        let state = Accounts::new(db.clone(), false);
        let student = format!("{:020}", uuid::Uuid::new_v4().as_u128() as u64);
        let device = token();
        let exchange = || {
            let secret = token();
            let (action, _) = mpsc::channel(1);
            let (_, status) = watch::channel(Stage::ScheduleFailed("no_schedule", true));
            state.mobile.lock().unwrap().insert(
                digest(&secret),
                Flow {
                    request: None,
                    student: Some(student.clone()),
                    device_digest: digest(&device),
                    profile: youpu_school::mobile::mobile_id(&student, &device),
                    status,
                    action,
                    expires: Instant::now() + Duration::from_secs(30),
                    sent: false,
                },
            );
            let mut headers = HeaderMap::new();
            headers.insert(AUTHORIZATION, format!("Bearer {secret}").parse().unwrap());
            crate::auth::school_session(State(state.clone()), headers)
        };
        let anon = exchange().await.unwrap().0;
        assert_eq!(anon["schoolLogin"], true);
        assert_eq!(exchange().await.unwrap().0["username"], anon["username"]);
        let no_password: bool =
            sqlx::query_scalar("SELECT password_hash IS NULL FROM app_account WHERE username=$1")
                .bind(anon["username"].as_str().unwrap())
                .fetch_one(&db)
                .await
                .unwrap();
        assert!(no_password);
        let account: i64 = sqlx::query_scalar(
            "INSERT INTO app_account(username,password_hash) VALUES($1,'disabled') RETURNING id",
        )
        .bind(&student)
        .fetch_one(&db)
        .await
        .unwrap();
        let identity: i64 = sqlx::query_scalar(
            "INSERT INTO school_identity(school,student,profile_id,account_id)
            VALUES ('hitwh',$1,gen_random_uuid(),$2) RETURNING id",
        )
        .bind(&student)
        .bind(account)
        .fetch_one(&db)
        .await
        .unwrap();
        let linked = exchange().await.unwrap().0;
        assert_eq!(linked["username"], student);
        let mut headers = HeaderMap::new();
        headers.insert(
            AUTHORIZATION,
            format!("Bearer {}", linked["token"].as_str().unwrap())
                .parse()
                .unwrap(),
        );
        let saved = crate::school::read(
            State(state.clone()),
            headers.clone(),
            axum::extract::Path("schedule".to_string()),
            axum::extract::Query(serde_json::from_value(json!({})).unwrap()),
        )
        .await;
        assert!(saved.is_ok());
        sqlx::query("INSERT INTO academic.schedules(owner,scope,item,data) VALUES($1,'term','3',$2),($1,'term','total',$3)")
            .bind(identity).bind(json!({"term":"term","week":3})).bind(json!({"term":"term"}))
            .execute(&db).await.unwrap();
        let snapshot = |version: Option<&str>| {
            crate::school::snapshot(
                State(state.clone()),
                headers.clone(),
                axum::extract::Query(serde_json::from_value(json!({"version":version})).unwrap()),
            )
        };
        let first = snapshot(None).await.unwrap().0;
        assert_eq!(first["weeks"].as_array().unwrap().len(), 1);
        let version = first["version"].as_str();
        assert!(snapshot(version).await.unwrap().0["weeks"].is_null());
        sqlx::query(
            "UPDATE academic.schedules SET revision=revision+1 WHERE owner=$1 AND item='3'",
        )
        .bind(identity)
        .execute(&db)
        .await
        .unwrap();
        assert_eq!(
            snapshot(version).await.unwrap().0["weeks"][0]["revision"],
            2
        );
        let key = digest(linked["token"].as_str().unwrap());
        for section in youpu_school::sync::SECTIONS {
            assert_eq!(
                refresh_section(state.clone(), &key, token(), section)
                    .await
                    .unwrap_err(),
                StatusCode::FORBIDDEN
            );
            // 正确设备可进入刷新流程，测试环境不启动校方浏览器。
            assert_eq!(
                refresh_section(state.clone(), &key, device.clone(), section)
                    .await
                    .unwrap_err(),
                StatusCode::SERVICE_UNAVAILABLE
            );
        }
        assert_eq!(
            refresh_section(state.clone(), &key, device.clone(), "rooms")
                .await
                .unwrap_err(),
            StatusCode::BAD_REQUEST
        );
        assert_eq!(
            refresh_section(state.clone(), &digest(&token()), token(), "schedule")
                .await
                .unwrap_err(),
            StatusCode::UNAUTHORIZED
        );
        sqlx::query("UPDATE academic.schedules SET data=data||jsonb_build_object('dates',jsonb_build_array(to_char(now() AT TIME ZONE 'Asia/Shanghai','MM/DD'))) WHERE owner=$1 AND item='3'")
            .bind(identity).execute(&db).await.unwrap();
        sqlx::query("INSERT INTO school_job(owner,section,scope,state) VALUES($1,'schedule','mobile:refresh','done')")
            .bind(identity).execute(&db).await.unwrap();
        let reused = refresh_section(state.clone(), &key, device.clone(), "schedule")
            .await
            .unwrap()
            .0;
        let ticket = digest(reused["token"].as_str().unwrap());
        assert_eq!(schedule_owner(&state, &ticket), Some(identity));
        assert!(take_verified(&state, &ticket).is_none());
        assert_eq!(
            refresh_section(state.clone(), &ticket, device.clone(), "exams")
                .await
                .unwrap_err(),
            StatusCode::UNAUTHORIZED
        );
        let grades = crate::school::read(
            State(state.clone()),
            headers.clone(),
            axum::extract::Path("scores".to_string()),
            axum::extract::Query(serde_json::from_value(json!({})).unwrap()),
        )
        .await;
        assert!(grades.is_ok());
        let mut temporary = HeaderMap::new();
        temporary.insert(
            AUTHORIZATION,
            format!("Bearer {}", reused["token"].as_str().unwrap())
                .parse()
                .unwrap(),
        );
        let denied = crate::school::read(
            State(state.clone()),
            temporary,
            axum::extract::Path("scores".to_string()),
            axum::extract::Query(serde_json::from_value(json!({})).unwrap()),
        )
        .await;
        assert!(matches!(denied, Err(StatusCode::FORBIDDEN)));
        sqlx::query("UPDATE school_identity SET active=false WHERE id=$1")
            .bind(identity)
            .execute(&db)
            .await
            .unwrap();
        let revoked = crate::school::read(
            State(state.clone()),
            headers.clone(),
            axum::extract::Path("schedule".to_string()),
            axum::extract::Query(serde_json::from_value(json!({})).unwrap()),
        )
        .await;
        assert!(matches!(revoked, Err(StatusCode::FORBIDDEN)));
        assert!(matches!(exchange().await, Err(StatusCode::UNAUTHORIZED)));
        assert!(
            crate::auth::me(State(state.clone()), headers.clone())
                .await
                .is_ok()
        );
        let _ = crate::auth::logout(State(state.clone()), headers, None)
            .await
            .unwrap();
        assert_eq!(schedule_owner(&state, &ticket), None);
    }

    #[tokio::test]
    async fn challenge_has_no_access_until_verified_and_expires() {
        let state = Accounts::new(
            sqlx::PgPool::connect_lazy("postgres://127.0.0.1:1/aihelper_test").unwrap(),
            false,
        );
        let secret = token();
        let key = digest(&secret);
        let mut headers = HeaderMap::new();
        headers.insert(AUTHORIZATION, format!("Bearer {secret}").parse().unwrap());
        let (tx, status) = watch::channel(Stage::Password);
        let (action, mut rx) = mpsc::channel(1);
        state.mobile.lock().unwrap().insert(
            key.clone(),
            Flow {
                request: None,
                student: Some("test-user".to_owned()),
                device_digest: vec![],
                profile: uuid::Uuid::new_v4(),
                status,
                action,
                expires: Instant::now() + Duration::from_secs(5),
                sent: false,
            },
        );
        assert_eq!(schedule_owner(&state, &key), None);
        let password = || {
            verify(
                State(state.clone()),
                headers.clone(),
                Json(Verify {
                    action: "password".into(),
                    password: Some(token()),
                    code: None,
                }),
            )
        };
        assert!(password().await.is_ok());
        assert!(matches!(rx.recv().await, Some(Action::Password(_))));
        assert!(matches!(password().await, Err(StatusCode::CONFLICT)));
        tx.send_replace(Stage::Choose);
        let _ = super::status(State(state.clone()), headers.clone())
            .await
            .unwrap();
        assert!(matches!(password().await, Err(StatusCode::BAD_REQUEST)));
        let choose = || {
            verify(
                State(state.clone()),
                headers.clone(),
                Json(Verify {
                    action: "sms".into(),
                    code: None,
                    password: None,
                }),
            )
        };
        assert!(choose().await.is_ok());
        assert!(matches!(rx.recv().await, Some(Action::Sms)));
        assert!(matches!(choose().await, Err(StatusCode::CONFLICT)));
        tx.send_replace(Stage::RetryCode(String::new()));
        let retry = super::status(State(state.clone()), headers.clone())
            .await
            .unwrap();
        assert_eq!(retry.0["state"], "code");
        assert_eq!(retry.0["reason"], "code_rejected");
        assert_eq!(schedule_owner(&state, &key), None);
        assert!(rx.try_recv().is_err());
        let resend = || {
            verify(
                State(state.clone()),
                headers.clone(),
                Json(Verify {
                    action: "send".into(),
                    code: None,
                    password: None,
                }),
            )
        };
        assert!(resend().await.is_ok());
        assert!(matches!(rx.recv().await, Some(Action::Send)));
        assert!(matches!(resend().await, Err(StatusCode::CONFLICT)));
        tx.send_replace(Stage::Portal);
        assert_eq!(schedule_owner(&state, &key), None);
        assert_eq!(
            super::status(State(state.clone()), headers.clone())
                .await
                .unwrap()
                .0["state"],
            "portal"
        );
        assert_eq!(take_verified(&state, &key), None);
        tx.send_replace(Stage::SectionReady {
            section: "exams",
            warning: Some("term_not_open"),
        });
        let section = super::status(State(state.clone()), headers.clone())
            .await
            .unwrap()
            .0;
        assert_eq!(section["state"], "ready");
        assert_eq!(section["section"], "exams");
        assert_eq!(section["warning"], "term_not_open");
        assert!(section.get("week").is_none());
        assert_eq!(schedule_owner(&state, &key), None);
        assert_eq!(take_verified(&state, &key), None);
        tx.send_replace(Stage::ScheduleFailed("identity_mismatch", false));
        assert_eq!(take_verified(&state, &key), None);
        tx.send_replace(Stage::ScheduleFailed("week_changed", true));
        assert_eq!(schedule_owner(&state, &key), None);
        assert_eq!(
            take_verified(&state, &key).map(|v| v.0).as_deref(),
            Some("test-user")
        );
        assert_eq!(take_verified(&state, &key), None);
        tx.send_replace(Stage::Verified);
        let verified = super::status(State(state.clone()), headers.clone())
            .await
            .unwrap()
            .0;
        assert_eq!(verified["identityVerified"], true);
        assert_eq!(schedule_owner(&state, &key), None);
        tx.send_replace(Stage::Ready {
            owner: 123,
            term: "T".into(),
            week: "第1周".into(),
            collecting: Some("scores"),
            warning: None,
        });
        assert_eq!(schedule_owner(&state, &key), Some(123));
        assert_eq!(schedule_owner(&state, &digest(&token())), None);
        access(&state, &key, |v| v.expires = Instant::now());
        assert_eq!(schedule_owner(&state, &key), None);
        assert!(tx.is_closed());
    }
}
