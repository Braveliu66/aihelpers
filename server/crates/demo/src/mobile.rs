//! 教务手机登录仅在本人本机 USB 联调时启用。随机票据保留在手机内存，服务端只以摘要索引。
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
use youpu_school::mobile::{Action, Stage};

pub type Sessions = Arc<Mutex<HashMap<Vec<u8>, Flow>>>;
pub struct Flow {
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
        Stage::Ready(id, _, _) => Some(*id),
        _ => None,
    })
    .flatten()
}
pub async fn start(State(state): State<Accounts>, Json(input): Json<Credentials>) -> Reply {
    let student = input.student.trim().to_owned();
    if !(4..=32).contains(&student.len())
        || !student.bytes().all(|b| b.is_ascii_digit())
        || input.device_key.len() != 64
        || !input.device_key.bytes().all(|b| b.is_ascii_hexdigit())
    {
        return Err(StatusCode::BAD_REQUEST);
    }
    if !state.usb {
        return Err(StatusCode::SERVICE_UNAVAILABLE);
    }
    state.limit()?;
    let secret = token();
    let key = digest(&secret);
    let (tx, status) = watch::channel(Stage::Login);
    let (action, rx) = mpsc::channel(1);
    let mut sessions = state.mobile.lock().map_err(|_| ERROR)?;
    sessions.retain(|_, f| f.expires > Instant::now());
    if sessions.values().any(|v| {
        !matches!(
            *v.status.borrow(),
            Stage::Ready(..) | Stage::Failed(_) | Stage::ScheduleFailed(_)
        )
    }) {
        return Err(StatusCode::CONFLICT);
    }
    sessions.insert(
        key.clone(),
        Flow {
            status,
            action,
            expires: Instant::now() + Duration::from_secs(310),
            sent: false,
        },
    );
    drop(sessions);
    let db = state.db.clone();
    tokio::spawn(async move {
        let result =
            youpu_school::mobile::login(db, student, input.device_key, tx.clone(), rx).await;
        access(&state, &key, |v| match result {
            Ok((owner, term, week)) => {
                v.expires = Instant::now() + Duration::from_secs(900);
                tx.send_replace(Stage::Ready(owner, term, week));
            }
            Err(reason) => {
                eprintln!("MOBILE_LOGIN {reason}");
                v.expires = Instant::now() + Duration::from_secs(60);
                let portal = matches!(*tx.borrow(), Stage::Portal);
                tx.send_replace(if portal {
                    Stage::ScheduleFailed(reason)
                } else {
                    Stage::Failed(reason)
                });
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
                Stage::Login => json!({"state":"login"}),
                Stage::Password => json!({"state":"password"}),
                Stage::Portal => json!({"state":"portal"}),
                Stage::ScheduleFailed(reason) => json!({"state":"schedule_failed","reason":reason}),
                Stage::Choose => json!({"state":"choose"}),
                Stage::Selected(hint) => json!({"state":"selected","hint":hint}),
                Stage::Sent(hint) => json!({"state":"code","hint":hint}),
                Stage::RetryCode(hint) => {
                    json!({"state":"code","hint":hint,"reason":"code_rejected"})
                }
                Stage::Opening => json!({"state":"opening"}),
                Stage::Ready(_, term, week) => json!({"state":"ready","term":term,"week":week}),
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
    async fn challenge_has_no_access_until_verified_and_expires() {
        let state = Accounts::new(
            sqlx::PgPool::connect_lazy("postgres://127.0.0.1:1/aihelper_test").unwrap(),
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
        tx.send_replace(Stage::ScheduleFailed("week_changed"));
        assert_eq!(schedule_owner(&state, &key), None);
        tx.send_replace(Stage::Ready(123, "T".into(), "第1周".into()));
        assert_eq!(schedule_owner(&state, &key), Some(123));
        assert_eq!(schedule_owner(&state, &digest(&token())), None);
        access(&state, &key, |v| v.expires = Instant::now());
        assert_eq!(schedule_owner(&state, &key), None);
        assert!(tx.is_closed());
    }
}
