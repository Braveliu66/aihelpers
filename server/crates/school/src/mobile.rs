//! 门户登录和本人课表授权分开。仅凭手机持有的随机密钥复用专用浏览器。
use crate::{
    academic::{self, Result},
    browser::Profile,
    entry,
};
use chromiumoxide::{
    Page,
    cdp::browser_protocol::network::{EventResponseReceived, ResourceType},
    cdp::js_protocol::runtime::{CallArgument, CallFunctionOnParams},
};
use futures_util::{FutureExt, StreamExt};
use serde_json::json;
use sha2::{Digest, Sha256};
use std::{path::Path, time::Duration};
use tokio::{
    sync::{mpsc, watch},
    time::{sleep, timeout},
};

#[derive(Clone)]
pub enum Stage {
    Login,
    Password,
    Portal,
    Verified,
    ScheduleFailed(&'static str, bool),
    Choose,
    Selected(String),
    Sent(String),
    RetryCode(String),
    Opening,
    Ready(i64, String, String),
    Failed(&'static str),
}
pub enum Action {
    Password(String),
    App,
    Sms,
    Send,
    Code(String),
}

async fn fill(page: &Page, values: Vec<String>) -> Result<()> {
    let args = CallArgument::builder().value(json!(values)).build();
    let params=CallFunctionOnParams::builder()
       .function_declaration(r#"function(values){
           if(location.origin!=='https://ids.hit.edu.cn')return false;
           const one=css=>{
             const items=[...document.querySelectorAll(css)].filter(e=>e.getClientRects().length&&!e.disabled);
             return items.length===1?items[0]:null;
           };
           const set=(e,v)=>{
             Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(e,v);
             for(const name of ['input','change'])e.dispatchEvent(new Event(name,{bubbles:true}));
             return e.value===v;
           };
           if(values.length===1){
             const code=one('input[placeholder="请输入"]');
             return !!code&&set(code,values[0]);
           }
           const u=one('input[placeholder="请输入学号/工号"]');
           const p=one('input[type=password][placeholder="请输入密码"]');
           if(!u||!p||!p.form||p.form!==u.form||new URL(p.form.action).origin!==location.origin)return false;
           return set(u,values[0])&&set(p,values[1])&&new FormData(p.form).has('rememberMe');
       }"#).argument(args).return_by_value(true).silent(true).build().map_err(|_|"controls")?;
    let ok = page
        .evaluate_function(params)
        .await
        .ok()
        .and_then(|r| r.into_value::<bool>().ok());
    if ok == Some(true) {
        Ok(())
    } else {
        Err("controls")
    }
}

async fn click(page: &Page, action: &str) -> Result<()> {
    let script = include_str!("mfa.js").replace("__ACTION__", action);
    if page
        .evaluate(script)
        .await
        .ok()
        .and_then(|r| r.into_value::<bool>().ok())
        == Some(true)
    {
        Ok(())
    } else {
        Err("mfa_controls")
    }
}

async fn challenge(
    page: &Page,
    tx: &watch::Sender<Stage>,
    rx: &mut mpsc::Receiver<Action>,
) -> Result<String> {
    tx.send_replace(Stage::Choose);
    let channel = match rx.recv().await {
        Some(Action::App) => "app",
        Some(Action::Sms) => "sms",
        _ => return Err("cancelled"),
    };
    click(page, channel).await?;
    let hint=timeout(Duration::from_secs(8),async {
        loop {
            sleep(Duration::from_millis(200)).await;
            let name=page.evaluate(r#"(() => {
              if(location.origin!=='https://ids.hit.edu.cn') return '';
              const fields=[...document.querySelectorAll('input:disabled')].filter(e=>e.getClientRects().length);
              return fields.length===1?fields[0].value.trim():'';
            })()"#).await.ok().and_then(|r|r.into_value::<String>().ok()).unwrap_or_default();
            if !name.is_empty() && name.len()<=240 && name.contains('*')==(channel=="sms"){break name}
        }
    }).await.map_err(|_|"mfa_controls")?;
    tx.send_replace(Stage::Selected(hint.clone()));
    if !matches!(rx.recv().await, Some(Action::Send)) {
        return Err("cancelled");
    }
    click(
        page,
        if channel == "sms" {
            "send_sms"
        } else {
            "send_app"
        },
    )
    .await?;
    tx.send_replace(Stage::Sent(hint.clone()));
    Ok(hint)
}

async fn submit_code(
    page: &Page,
    tx: &watch::Sender<Stage>,
    rx: &mut mpsc::Receiver<Action>,
    hint: &str,
    retry: bool,
) -> Result<()> {
    if retry {
        tx.send_replace(Stage::RetryCode(hint.to_owned()));
    }
    let mut action = rx.recv().await;
    while matches!(action, Some(Action::Send)) && retry {
        let command = if hint.contains('*') {
            "send_sms"
        } else {
            "send_app"
        };
        match click(page, command).await {
            Ok(()) => {
                tx.send_replace(Stage::Sent(hint.to_owned()));
                action = rx.recv().await;
                break;
            }
            Err(_) => {
                tx.send_replace(Stage::RetryCode(hint.to_owned()));
                action = rx.recv().await;
            }
        }
    }
    let Some(Action::Code(code)) = action else {
        return Err("cancelled");
    };
    fill(page, vec![code]).await?;
    click(page, "submit").await?;
    tx.send_replace(Stage::Opening);
    Ok(())
}

async fn submit_login(page: &Page, student: &str, password: String) -> Result<()> {
    entry::inspect(page).await?.callback?;
    entry::remember(page).await?;
    fill(page, vec![student.to_owned(), password]).await?;
    let links = page
        .find_xpaths("//a[translate(normalize-space(.),' ','')='登录']")
        .await
        .map_err(|_| "controls")?;
    let [login] = links.as_slice() else {
        return Err("controls");
    };
    // 导航可能早于点击回执，只派发一次，不重放密码。
    let _ = timeout(Duration::from_secs(3), login.click()).await;
    Ok(())
}

async fn authenticate(
    page: &Page,
    student: &str,
    step: entry::VpnStep,
    tx: &watch::Sender<Stage>,
    rx: &mut mpsc::Receiver<Action>,
) -> Result<()> {
    let main = page.mainframe().await.map_err(|_| "navigation_pending")?;
    let mut responses = page
        .event_listener::<EventResponseReceived>()
        .await
        .map_err(|_| "listener")?;
    if step == entry::VpnStep::Password {
        tx.send_replace(Stage::Password);
        let Some(Action::Password(password)) = rx.recv().await else {
            return Err("cancelled");
        };
        tx.send_replace(Stage::Login);
        submit_login(page, student, password).await?;
    }
    let mut hint = None;
    let mut submitted_at = tokio::time::Instant::now();
    let mut verification = crate::mfa::Verification::new(None);
    let mut last = "";
    for _ in 0..150 {
        sleep(Duration::from_millis(300)).await;
        // 只记主文档的固定分类和状态码，不记录回跳参数、票据和响应正文。
        while let Some(Some(event)) = responses.next().now_or_never() {
            if event.r#type == ResourceType::Document
                && event.frame_id == main
                && let Ok(url) = url::Url::parse(&event.response.url)
                && url.host_str() == Some("i.hitwh.edu.cn")
                && url.path() == "/common/casLogin"
            {
                println!("PORTAL_CALLBACK_STATUS {}", event.response.status);
                if event.response.status == 404 {
                    return Err("portal_callback_404");
                }
            }
        }
        let state = match entry::observe(page).await {
            Err("navigation_pending") => continue,
            result => result?,
        };
        if state != last {
            println!("AUTH_STAGE {state}");
            last = state;
        }
        if let Some(action) = verification.advance(page, state).await? {
            println!("{action}");
        }
        match state {
            "WAITING_MFA" => {
                let retry = hint.is_some();
                if retry {
                    if submitted_at.elapsed() < Duration::from_secs(2) {
                        continue;
                    }
                    let rejected=page.evaluate("location.origin==='https://ids.hit.edu.cn' && document.body.innerText.includes('验证码错误')")
                        .await.ok().and_then(|r| r.into_value::<bool>().ok())==Some(true);
                    if !rejected {
                        continue;
                    }
                    println!("MFA_CODE_REJECTED");
                } else {
                    hint = Some(challenge(page, tx, rx).await?);
                }
                submit_code(page, tx, rx, hint.as_deref().ok_or("mfa_controls")?, retry).await?;
                verification = crate::mfa::Verification::new(None);
                submitted_at = tokio::time::Instant::now();
                println!("MFA_LOGIN_CLICKED");
            }
            "PORTAL_READY" | "PORTAL_ARRIVED" | "APPS_READY" => return Ok(()),
            _ => {}
        }
    }
    Err("login_unconfirmed")
}

fn mobile_id(student: &str, key: &str) -> uuid::Uuid {
    let hash = Sha256::new()
        .chain_update(b"hitwh/mobile/")
        .chain_update(student)
        .chain_update(b"/")
        .chain_update(key)
        .finalize();
    uuid::Uuid::from_slice(&hash[..16]).expect("16 bytes")
}

// 只打开本人已有的隔离配置，不回退到测试浏览器、密码登录或课表采集。
pub async fn verify_existing(db: sqlx::PgPool, student: String, key: String) -> Result<()> {
    let root = Path::new(".local/school-mobile");
    let id = mobile_id(&student, &key);
    if !root.join(id.to_string()).join("Default").is_dir() {
        return Err("profile_unavailable");
    }
    let mut lock = db.begin().await.map_err(|_| "database")?;
    if !sqlx::query_scalar::<_, bool>("SELECT pg_try_advisory_xact_lock(710013)")
        .fetch_one(&mut *lock)
        .await
        .map_err(|_| "database")?
    {
        return Err("school_busy");
    }
    let session = Profile::for_identity(root, id).launch_mobile(false).await?;
    crate::verification::refresh_requested(&db, session.browser(), &student).await;
    session.close().await
}

pub async fn login(
    db: sqlx::PgPool,
    student: String,
    device_key: String,
    tx: watch::Sender<Stage>,
    mut rx: mpsc::Receiver<Action>,
) -> Result<(i64, String, String)> {
    let mut lock = db.begin().await.map_err(|_| "database")?;
    if !sqlx::query_scalar::<_, bool>("SELECT pg_try_advisory_xact_lock(710013)")
        .fetch_one(&mut *lock)
        .await
        .map_err(|_| "database")?
    {
        return Err("school_busy");
    }
    let profile = if cfg!(all(windows, debug_assertions))
        && let Some(exe) = std::env::var_os("YOUPU_CHROME_TESTING_ONCE")
    {
        let local = std::env::var_os("LOCALAPPDATA").ok_or("profile_unavailable")?;
        Profile::chrome_testing(Path::new(&local), exe.into())?
    } else {
        Profile::for_identity(
            Path::new(".local/school-mobile"),
            mobile_id(&student, &device_key),
        )
    };
    let session = profile.launch_mobile(true).await?;
    let mut success = false;
    let run = async {
        let browser = session.browser();
        let (portal, step) = entry::vpn_page(browser).await?;
        println!("VPN_LANDING {step:?}");
        let restored = step == entry::VpnStep::Portal;
        if !restored {
            authenticate(&portal, &student, step, &tx, &mut rx).await?;
        }
        success = true;
        tx.send_replace(Stage::Portal);
        println!("MOBILE_PORTAL_OK restored={restored}");
        for _ in 0..40 {
            if matches!(
                entry::observe(&portal).await,
                Ok("PORTAL_READY" | "APPS_READY")
            ) {
                break;
            }
            sleep(Duration::from_millis(250)).await;
        }
        let tab = entry::academic_login(browser, &portal).await?;
        let person = academic::profile(&tab).await?;
        if person["学号"] != student {
            return Err("identity_mismatch");
        }
        crate::verification::refresh_requested(&db, browser, &student).await;
        // 学号核验独立于课表是否已采集、是否与本周一致。
        tx.send_replace(Stage::Verified);
        let id: i64 = sqlx::query_scalar(
            "SELECT id FROM school_identity WHERE school='hitwh' AND active AND student=$1",
        )
        .bind(&student)
        .fetch_optional(&mut *lock)
        .await
        .map_err(|_| "database")?
        .ok_or("no_schedule")?;
        let v = academic::weekly(&tab).await?;
        let record = academic::schedule(&v)?;
        let term = record.scope;
        let week = record.item;
        let same:bool=sqlx::query_scalar("SELECT EXISTS(SELECT FROM academic.schedules WHERE owner=$1 AND scope=$2 AND item=$3 AND data=$4::jsonb)")
          .bind(id).bind(&term).bind(&week).bind(record.data.to_string()).fetch_one(&mut *lock).await.map_err(|_|"database")?;
        if !same {
            return Err("week_changed");
        }
        Ok((id, term, week))
    };
    let result = tokio::select! {
        _=tx.closed()=>Err("cancelled"),
        r=timeout(Duration::from_secs(300),run)=>r.unwrap_or(Err("timeout"))
    };
    let closed = session.close().await;
    profile.finish_walk(success)?;
    closed?;
    result
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn profile_needs_same_device_secret_and_student() {
        assert_eq!(mobile_id("0000", "a"), mobile_id("0000", "a"));
        assert_ne!(mobile_id("0000", "a"), mobile_id("0000", "b"));
        assert_ne!(mobile_id("0000", "a"), mobile_id("0001", "a"));
    }
}
