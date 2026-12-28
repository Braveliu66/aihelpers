//! 门户登录和本人课表授权分开。仅凭手机持有的随机密钥复用专用浏览器。
use crate::{
    academic::{self, Result},
    browser::Profile,
    entry, sync, worker,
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
    Queued(i64),
    Login(&'static str),
    Password,
    Portal,
    Verified,
    ScheduleFailed(&'static str, bool),
    Choose,
    Selected(String),
    Sent(String),
    RetryCode(String),
    Opening,
    Ready {
        owner: i64,
        term: String,
        week: String,
        collecting: Option<&'static str>,
        warning: Option<&'static str>,
    },
    SectionReady {
        section: &'static str,
        warning: Option<&'static str>,
    },
    Failed(&'static str),
}

#[derive(Clone, Copy)]
pub struct Refresh {
    pub owner: i64,
    pub section: &'static str,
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
    let channel = match crate::dispatch::input(rx).await? {
        Some(Action::App) => "app",
        Some(Action::Sms) => "sms",
        _ => return Err("cancelled"),
    };
    click(page, channel).await?;
    let hint=timeout(Duration::from_secs(2),async {
        loop {
            let name=page.evaluate(r#"(() => {
              if(location.origin!=='https://ids.hit.edu.cn') return '';
              const fields=[...document.querySelectorAll('input:disabled')].filter(e=>e.getClientRects().length);
              return fields.length===1?fields[0].value.trim():'';
            })()"#).await.ok().and_then(|r|r.into_value::<String>().ok()).unwrap_or_default();
            if !name.is_empty() && name.len()<=240 && name.contains('*')==(channel=="sms"){break name}
            sleep(Duration::from_millis(100)).await;
        }
    }).await.map_err(|_|"mfa_controls")?;
    tx.send_replace(Stage::Selected(hint.clone()));
    if !matches!(crate::dispatch::input(rx).await?, Some(Action::Send)) {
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
    let mut action = crate::dispatch::input(rx).await?;
    while matches!(action, Some(Action::Send)) && retry {
        let command = if hint.contains('*') {
            "send_sms"
        } else {
            "send_app"
        };
        match click(page, command).await {
            Ok(()) => {
                tx.send_replace(Stage::Sent(hint.to_owned()));
                action = crate::dispatch::input(rx).await?;
                break;
            }
            Err(_) => {
                tx.send_replace(Stage::RetryCode(hint.to_owned()));
                action = crate::dispatch::input(rx).await?;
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
    entry::recheck_login(page).await?.callback?;
    entry::remember(page).await?;
    fill(page, vec![student.to_owned(), password]).await?;
    click_login(page).await
}

async fn click_login(page: &Page) -> Result<()> {
    let links = page
        .find_xpaths("//a[translate(normalize-space(.),' ','')='登录']")
        .await
        .map_err(|_| "controls")?;
    let [login] = links.as_slice() else {
        return Err("controls");
    };
    let point = entry::target_point(login)
        .await
        .ok_or("login_target_unavailable")?;
    // 导航可能早于点击回执，继续观察校方页面，绝不重放密码。
    match timeout(Duration::from_secs(3), page.click(point)).await {
        Ok(Ok(_)) => println!("LOGIN_CLICK_SENT"),
        Ok(Err(_)) => println!("LOGIN_CLICK_UNCONFIRMED"),
        Err(_) => println!("LOGIN_CLICK_TIMEOUT"),
    }
    Ok(())
}

pub(crate) async fn authenticate(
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
        // HTTP 200 或单独的密码框不足以向手机请求密码。填写前还会复核一次。
        entry::inspect(page).await?.callback?;
        tx.send_replace(Stage::Password);
        let Some(Action::Password(password)) = crate::dispatch::input(rx).await? else {
            return Err("cancelled");
        };
        tx.send_replace(Stage::Login("form"));
        submit_login(page, student, password).await?;
        tx.send_replace(Stage::Login("submitted"));
    }
    let mut hint = None;
    let mut submitted_at = tokio::time::Instant::now();
    let mut verification = crate::mfa::Verification::new(None);
    let mut last = "";
    let mut ticks = entry::page_checks();
    for _ in 0..450 {
        ticks.tick().await;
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

pub fn mobile_id(student: &str, key: &str) -> uuid::Uuid {
    let hash = Sha256::new()
        .chain_update(b"hitwh/mobile/")
        .chain_update(student)
        .chain_update(b"/")
        .chain_update(key)
        .finalize();
    uuid::Uuid::from_slice(&hash[..16]).expect("16 bytes")
}

// 仅本机网关可以在服务程序旁放置一次观察标记。公网请求不能开启窗口。
fn take_observation(marker: &Path, id: uuid::Uuid) -> bool {
    std::fs::metadata(marker)
        .and_then(|m| m.modified())
        .is_ok_and(|time| {
            time.elapsed()
                .is_ok_and(|age| age < Duration::from_secs(120))
        })
        && std::fs::read(marker).is_ok_and(|bytes| bytes == id.as_bytes())
        && std::fs::remove_file(marker).is_ok()
}

// 不让 Chrome 打开旧 Edge 的配置，也不借用单次联调的 Cookie。
const LEGACY_ROOT: &str = ".local/school-mobile";
const PROBE_ROOT: &str = ".local/school-mobile-chrome161";
const DAILY_ROOT: &str = if cfg!(windows) {
    ".local/school-mobile/daily-chrome161"
} else {
    LEGACY_ROOT
};

// 从绑定的配置编号定位，不能使用客户端提供的路径。
pub fn logout_profile(id: uuid::Uuid) -> Result<()> {
    for root in [DAILY_ROOT, LEGACY_ROOT, PROBE_ROOT] {
        Profile::for_identity(Path::new(root), id).logout()?;
    }
    Ok(())
}

// 只打开本人已有的隔离配置，不回退到测试浏览器、密码登录或课表采集。
pub async fn verify_existing(db: sqlx::PgPool, student: String, key: String) -> Result<()> {
    let root = Path::new(DAILY_ROOT);
    let id = mobile_id(&student, &key);
    if !root.join(id.to_string()).join("Default").is_dir() {
        return Err("profile_unavailable");
    }
    crate::dispatch::exclusive(&db, async {
        let profile = Profile::for_identity(root, id);
        profile.finish_logout()?;
        if profile.login_pending()? {
            return Err("profile_unavailable");
        }
        profile.begin_login()?;
        let result = async {
            let session = profile.launch_mobile(false).await?;
            let ok = crate::verification::refresh_requested(&db, session.browser(), &student).await;
            session.close().await?;
            ok.then_some(()).ok_or("verification")
        }
        .await;
        profile.finish_login(result.is_ok())?;
        result
    })
    .await
}

// 已有配置和账号关系不变。首次教务直登时创建教务身份，设备浏览器仍按设备隔离。
async fn identity(db: &sqlx::PgPool, student: &str) -> Result<i64> {
    {
        sqlx::query(
            "INSERT INTO school_identity(school,student,profile_id)
          VALUES ('hitwh',$1,gen_random_uuid()) ON CONFLICT(school,student) DO NOTHING",
        )
        .bind(student)
        .execute(db)
        .await
        .map_err(|_| "database")?;
    }
    sqlx::query_scalar(
        "SELECT id FROM school_identity WHERE school='hitwh' AND active AND student=$1",
    )
    .bind(student)
    .fetch_optional(db)
    .await
    .map_err(|_| "database")?
    .ok_or("no_schedule")
}

fn note_warning(warning: &mut Option<&'static str>, reason: &'static str) {
    if matches!(*warning, None | Some("term_not_open")) {
        *warning = Some(reason);
    }
}

async fn collect(
    worker: &worker::Worker<'_>,
    person: &serde_json::Value,
    refresh: bool,
    tx: &watch::Sender<Stage>,
) -> Result<Stage> {
    let db = worker.db;
    let id = worker.id;
    let page = worker.mobile_week.ok_or("no_week")?;
    let current = academic::schedule(page)?;
    let prior = sync::results(db, id, "schedule").await?;
    let rows = academic::array(&prior)?;
    let same = rows.iter().any(|r| {
        r["scope"] == current.scope && r["key"] == current.item && r["data"] == current.data
    });
    let snapshot = |collecting, warning| Stage::Ready {
        owner: id,
        term: current.scope.clone(),
        week: current.item.clone(),
        collecting,
        warning,
    };
    let total = rows
        .iter()
        .any(|r| r["scope"] == current.scope && r["key"] == "total");
    let complete = total
        && academic::options(page, "zc")?.iter().all(|w| {
            rows.iter().any(|r| {
                r["scope"] == current.scope && r["key"] == *w && r["data"]["dates"].is_array()
            })
        });
    // 本周已保存、总表刷新中断时，下一次有效登录仍应补齐变化周。
    let unfinished: bool = sqlx::query_scalar(
        "SELECT coalesce((SELECT state <> 'done' OR scope='mobile:first' FROM school_job
        WHERE owner=$1 AND section='schedule' AND scope LIKE 'mobile:%' ORDER BY id DESC LIMIT 1),false)")
        .bind(id).fetch_one(db).await.map_err(|_|"job_read")?;
    let done = worker::finished(db, id).await?;
    let mut warning = None;
    let mut readable = false;
    for (section, scope) in worker::FIRST {
        if refresh && section != "schedule" {
            continue;
        }
        let scope = match (section, scope) {
            ("schedule", "first") => {
                if same {
                    readable = true;
                    continue;
                }
                "first"
            }
            ("schedule", "all") => {
                if same && complete && !refresh && !unfinished {
                    continue;
                }
                if total { "refresh" } else { "all" }
            }
            _ if done.contains(&(section.into(), scope.into())) => continue,
            _ => scope,
        };
        if readable {
            tx.send_replace(snapshot(Some(section), warning));
        }
        if tx.is_closed() {
            return Err("cancelled");
        }
        // 独立的范围避免调度器在手机会话结束后重新执行此次授权。
        if readable {
            crate::dispatch::checkpoint(
                if refresh || matches!(section, "exams") || (section == "gpa" && scope == "first") {
                    2
                } else {
                    3
                },
            )
            .await?;
        }
        let job = sync::enqueue(db, id, section, &format!("mobile:{scope}")).await?;
        let result = worker.run(job, section, scope, person).await;
        match result {
            Ok(()) => {}
            Err(
                reason @ ("verification" | "cancelled" | "manual_dialog" | "school_paused"
                | "lease_lost" | "queue_database"),
            ) => return Err(reason),
            Err(reason) if section == "schedule" && scope == "first" => return Err(reason),
            Err(reason) => {
                note_warning(&mut warning, reason);
            }
        }
        if section == "schedule" && scope == "first" {
            readable = true;
        }
    }
    Ok(snapshot(None, warning))
}

async fn collect_section(
    worker: &worker::Worker<'_>,
    person: &serde_json::Value,
    section: &'static str,
) -> Result<Stage> {
    if section == "schedule" || !sync::SECTIONS.contains(&section) {
        return Err("invalid_section");
    }
    // 从未完成历史成绩首采时先查全量，后续仅查当前、上学期及未结项。
    let scope = match section {
        "gpa" => "mobile:refresh",
        "scores"
            if worker::finished(worker.db, worker.id)
                .await?
                .contains(&(section.into(), "all".into())) =>
        {
            "mobile:refresh"
        }
        _ => "mobile:all",
    };
    let job = sync::enqueue(worker.db, worker.id, section, scope).await?;
    let warning = match worker.run(job, section, scope, person).await {
        Ok(()) => None,
        Err("term_not_open") => Some("term_not_open"),
        Err(e) => return Err(e),
    };
    Ok(Stage::SectionReady { section, warning })
}

// 学期未开放是正常业务结果，其他采集错误不能留到下次复用。
fn keep_login(verified: bool, error: Option<&str>) -> bool {
    verified && matches!(error, None | Some("term_not_open"))
}

fn failure(result: &Result<Stage>) -> Option<&'static str> {
    match result {
        Ok(Stage::Ready { warning, .. } | Stage::SectionReady { warning, .. }) => *warning,
        Err(e) => Some(*e),
        _ => None,
    }
}

// 门户和新教务都可以独立核对学号。先确认的来源建立会话，只有新教务本人页可用于采集。
async fn login_identity<T>(
    db: &sqlx::PgPool,
    student: &str,
    tx: &watch::Sender<Stage>,
    portal: impl Future<Output = Result<()>>,
    academic: impl Future<Output = Result<T>>,
) -> Result<(i64, T)> {
    tokio::pin!(portal, academic);
    let verify = async {
        let id = identity(db, student).await?;
        tx.send_replace(Stage::Verified);
        Ok::<_, &'static str>(id)
    };
    let proof = tokio::select! {
        biased;
        proof = &mut portal => proof,
        data = &mut academic => match data {
            Ok(data) => return Ok((verify.await?, data)),
            Err("identity_mismatch") => return Err("identity_mismatch"),
            Err(reason) => {
                match portal.await {
                    Ok(()) => { verify.await?; }
                    Err("identity_mismatch") => return Err("identity_mismatch"),
                    Err(failure) => eprintln!("PORTAL_IDENTITY {failure}"),
                }
                return Err(reason);
            }
        }
    };
    match proof {
        Ok(()) => {
            let id = verify.await?;
            println!("PORTAL_IDENTITY_OK");
            Ok((id, academic.await?))
        }
        Err("identity_mismatch") => Err("identity_mismatch"),
        Err(reason) => {
            eprintln!("PORTAL_IDENTITY {reason}");
            let data = academic.await?;
            Ok((verify.await?, data))
        }
    }
}

pub async fn login(
    db: sqlx::PgPool,
    student: String,
    device_key: String,
    refresh: Option<Refresh>,
    tx: watch::Sender<Stage>,
    mut rx: mpsc::Receiver<Action>,
) -> Result<Stage> {
    let work = async {
        let id = mobile_id(&student, &device_key);
        let profile = if cfg!(all(windows, debug_assertions))
            && let Some(exe) = std::env::var_os("YOUPU_CHROME_TESTING_ONCE")
        {
            Profile::chrome_testing(Path::new(PROBE_ROOT), id, exe.into())?
        } else {
            Profile::for_identity(Path::new(DAILY_ROOT), id)
        };
        profile.begin_login()?;
        let visible = cfg!(all(windows, debug_assertions))
            && refresh.is_none()
            && std::env::current_exe()
                .is_ok_and(|exe| take_observation(&exe.with_file_name("observe-login.once"), id));
        if visible {
            println!("MOBILE_OBSERVE_ONCE");
        }
        let session = match profile.launch_mobile(visible).await {
            Ok(session) => session,
            Err(error) => {
                profile.finish_login(false)?;
                return Err(error);
            }
        };
        let mut active_owner = None;
        let mut enrollment_ok = false;
        let run = async {
            let browser = session.browser();
            let (portal, step) = entry::vpn_page(browser, |step| {
                tx.send_replace(Stage::Login(step));
            })
            .await?;
            println!("VPN_LANDING {step:?}");
            let restored = step == entry::VpnStep::Portal;
            if !restored {
                authenticate(&portal, &student, step, &tx, &mut rx).await?;
            }
            tx.send_replace(Stage::Portal);
            println!("MOBILE_PORTAL_OK restored={restored}");
            for _ in 0..100 {
                if matches!(
                    entry::observe(&portal).await,
                    Ok("PORTAL_READY" | "APPS_READY")
                ) {
                    break;
                }
                sleep(Duration::from_millis(100)).await;
            }
            let academic = async {
                let tab = entry::academic_login(browser, &portal).await?;
                let person = academic::profile(&tab).await?;
                if person["学号"] != student {
                    return Err("identity_mismatch");
                }
                Ok((tab, person))
            };
            let (id, (tab, person)) = if let Some(target) = refresh {
                let data = academic.await?;
                // 排队期间身份可能停用。刷新不能创建新身份或切换已有身份。
                let id = sqlx::query_scalar("SELECT id FROM school_identity WHERE id=$1 AND school='hitwh' AND active AND student=$2")
                    .bind(target.owner).bind(&student).fetch_optional(&db).await
                    .map_err(|_| "database")?.ok_or("identity_mismatch")?;
                tx.send_replace(Stage::Verified);
                (id, data)
            } else {
                login_identity(
                    &db,
                    &student,
                    &tx,
                    crate::verification::portal_identity(browser, &student),
                    academic,
                )
                .await?
            };
            active_owner = Some(id);
            if let Some(target) = refresh
                && target.section != "schedule"
            {
                // 单项核对不打开课表，不顺带执行其他栏目或交友核验。
                enrollment_ok = true;
                let worker = worker::Worker {
                    browser,
                    db: &db,
                    page: &tab,
                    id,
                    mobile_week: None,
                };
                return collect_section(&worker, &person, target.section).await;
            }
            enrollment_ok = crate::verification::refresh_requested(&db, browser, &student).await;
            let week = academic::weekly(&tab).await?;
            let worker = worker::Worker {
                browser,
                db: &db,
                page: &tab,
                id,
                mobile_week: Some(&week),
            };
            collect(&worker, &person, refresh.is_some(), &tx).await
        };
        let result = tokio::select! {
            biased;
            _=tx.closed()=>Err("cancelled"),
            _=session.disconnected()=>Err("browser_closed"),
            r=timeout(Duration::from_secs(300),run)=>r.unwrap_or(Err("timeout"))
        };
        // 仅本次本机观察给出读屏时间。身份已核实时照常允许立即进入。
        if visible && result.is_err() && matches!(*tx.borrow(), Stage::Portal | Stage::Verified) {
            tokio::select! {
                _ = tx.closed() => {},
                _ = session.disconnected() => {},
                _ = sleep(Duration::from_secs(30)) => {}
            }
        }
        let closed = session.close().await;
        let keep = closed.is_ok()
            && enrollment_ok
            && !tx.is_closed()
            && keep_login(active_owner.is_some(), failure(&result));
        let cleanup = profile.finish_login(keep);
        if let Some(owner) = active_owner
            && result.is_err()
        {
            sqlx::query("UPDATE school_job SET state='cancelled',reason='session_ended',updated_at=now()
          WHERE owner=$1 AND scope LIKE 'mobile:%' AND state IN ('queued','running','partial') AND reason IS NULL")
          .bind(owner).execute(&db).await.map_err(|_|"job_update")?;
        }
        cleanup?;
        closed?;
        result
    };
    let result = crate::dispatch::mobile(&db, &student, refresh.is_some(), &tx, work).await;
    let reason = failure(&result);
    if crate::dispatch::report(&db, reason).await.is_err() {
        eprintln!("SCHOOL_HEALTH_WRITE_FAILED");
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn observation_only_once_for_same_local_login() {
        let marker = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let id = mobile_id("0000", "fixture");
        assert!(!take_observation(&marker, id));
        std::fs::write(&marker, id.as_bytes()).unwrap();
        assert!(!take_observation(&marker, mobile_id("0000", "other")));
        assert!(!take_observation(&marker, mobile_id("1111", "fixture")));
        assert!(take_observation(&marker, id));
        assert!(!take_observation(&marker, id));
    }

    #[tokio::test]
    #[ignore = "local Chromium only"]
    async fn login_click_works_without_observer_and_rejects_overlay() {
        if std::env::var_os("YOUPU_CHROMIUM").is_none() {
            return;
        }
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let session = Profile::fresh(&root).open().await.unwrap();
        let page = session.browser().new_page("about:blank").await.unwrap();
        page.set_content(
            r#"<a href="about:blank"><span>登 录</span></a>
            <script>
            window.clicks=0;
            document.querySelector('a').onclick=e=>{e.preventDefault();if(e.isTrusted) clicks++};
            window.IntersectionObserver=class{observe(){}};
            </script>"#,
        )
        .await
        .unwrap();
        let first = click_login(&page).await;
        page.evaluate("document.body.insertAdjacentHTML('beforeend','<div style=position:fixed;inset:0></div>'); true").await.unwrap();
        let second = click_login(&page).await;
        let count = page
            .evaluate("window.clicks")
            .await
            .unwrap()
            .into_value::<i32>()
            .unwrap();
        session.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
        assert_eq!(first, Ok(()));
        assert_eq!(count, 1, "未收到观察器回调时也应只点一次");
        assert_eq!(second, Err("login_target_unavailable"));
    }

    #[test]
    fn closed_term_does_not_hide_failure() {
        let mut warning = None;
        note_warning(&mut warning, "term_not_open");
        assert_eq!(warning, Some("term_not_open"));
        note_warning(&mut warning, "page_drift");
        note_warning(&mut warning, "term_not_open");
        assert_eq!(warning, Some("page_drift"));
    }

    #[test]
    fn cookie_retention_requires_verified_identity_and_no_interruption() {
        for error in [
            "login_page_timeout",
            "controls",
            "login_unconfirmed",
            "portal_callback_404",
            "identity_mismatch",
        ] {
            assert!(!keep_login(false, Some(error)));
        }
        for error in ["cancelled", "browser_closed", "timeout", "verification"] {
            assert!(!keep_login(true, Some(error)));
        }
        assert!(!keep_login(false, None));
        assert!(keep_login(true, None));
        let partial = Ok(Stage::Ready {
            owner: 1,
            term: String::new(),
            week: String::new(),
            collecting: None,
            warning: Some("page_drift"),
        });
        assert!(!keep_login(true, failure(&partial)));
        assert!(keep_login(true, Some("term_not_open")));
        for error in ["no_week", "page_drift", "manual_dialog"] {
            assert!(!keep_login(true, Some(error)));
        }
    }

    #[test]
    fn profile_needs_same_device_secret_and_student() {
        assert_eq!(mobile_id("0000", "a"), mobile_id("0000", "a"));
        assert_ne!(mobile_id("0000", "a"), mobile_id("0000", "b"));
        assert_ne!(mobile_id("0000", "a"), mobile_id("0001", "a"));
    }

    #[tokio::test]
    #[ignore = "requires isolated aihelper_test and local Chromium"]
    async fn mobile_first_week_survives_interruption_and_empty_update() {
        if std::env::var_os("YOUPU_CHROMIUM").is_none() {
            return;
        }
        let db = sqlx::PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
            .await
            .unwrap();
        assert_eq!(
            sqlx::query_scalar::<_, String>("select current_database()")
                .fetch_one(&db)
                .await
                .unwrap(),
            "aihelper_test"
        );
        sync::init(&db).await.unwrap();
        let student = uuid::Uuid::new_v4().to_string();
        let id = identity(&db, &student).await.unwrap();
        // 门户先核验本人时，教务页尚未返回也可交换会话；采集失败不撤销这次核验。
        let (stages, observed) = watch::channel(Stage::Portal);
        let academic = async {
            tokio::task::yield_now().await;
            assert!(matches!(*observed.borrow(), Stage::Verified));
            Err::<(), _>("jwts_browser_error")
        };
        assert_eq!(
            login_identity(&db, &student, &stages, async { Ok(()) }, academic).await,
            Err("jwts_browser_error")
        );
        assert!(matches!(*observed.borrow(), Stage::Verified));
        stages.send_replace(Stage::Portal);
        assert_eq!(
            login_identity(
                &db,
                &student,
                &stages,
                async { Err("identity_mismatch") },
                async { Err::<(), _>("jwts_browser_error") }
            )
            .await,
            Err("identity_mismatch")
        );
        assert!(matches!(*observed.borrow(), Stage::Portal));
        assert_eq!(
            login_identity(
                &db,
                &student,
                &stages,
                async { Err("report_timeout") },
                async { Ok(()) }
            )
            .await,
            Ok((id, ()))
        );
        assert!(matches!(*observed.borrow(), Stage::Verified));
        assert_eq!(identity(&db, &student).await.unwrap(), id);
        assert_eq!(
            crate::rooms::verify_profile(&db, uuid::Uuid::new_v4(), &student, false).await,
            Err("personal_profile_forbidden")
        );
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let browser = Profile::fresh(&root).launch_mobile(false).await.unwrap();
        let tab = browser.browser().new_page("about:blank").await.unwrap();
        let mut grid = vec![json!([
            "",
            "星期一",
            "星期二",
            "星期三",
            "星期四",
            "星期五",
            "星期六",
            "星期日"
        ])];
        for n in (1..12).step_by(2) {
            grid.push(json!([
                "",
                format!("{}-{}", n, n + 1),
                "",
                "",
                "",
                "",
                "",
                "",
                ""
            ]));
        }
        let mut week = json!({"title":"周课表(12/21-12/27)","options":{"xnxq":["2026秋季",["2026秋季"]],"zc":["第1周",["第1周","第2周"]]},"grid":grid});
        let (tx, rx) = watch::channel(Stage::Verified);
        let person = json!({"学号":student});
        // 空白本地页无法提供总表。本周先入库，中断、重复、调课、可疑空表按顺序复验。
        for (lesson, count) in [("甲", 1), ("甲", 1), ("乙", 2), ("", 2)] {
            week["grid"][1][2] = if lesson.is_empty() {
                json!("")
            } else {
                json!(format!("{lesson}\n教师[1]周\nA-1"))
            };
            let worker = worker::Worker {
                browser: browser.browser(),
                db: &db,
                page: &tab,
                id,
                mobile_week: Some(&week),
            };
            let result = collect(&worker, &person, true, &tx).await;
            if lesson.is_empty() {
                assert!(matches!(result, Err("week_empty_unconfirmed")));
            } else {
                assert!(
                    matches!(*rx.borrow(),Stage::Ready{owner,collecting:Some("schedule"),..} if owner==id)
                );
            }
            let saved = sync::results(&db, id, "schedule").await.unwrap();
            assert_eq!(saved.as_array().unwrap().len(), 1);
            assert_eq!(saved[0]["revision"], count);
            assert_eq!(
                saved[0]["data"]["entries"][0]["name"],
                if count == 1 { "甲" } else { "乙" }
            );
        }
        assert_eq!(
            sqlx::query_scalar::<_, i64>(
                "select count(*) from school_job where owner=$1 and section<>'schedule'"
            )
            .bind(id)
            .fetch_one(&db)
            .await
            .unwrap(),
            0
        );
        // 单项资料刷新不依赖课表。重复执行仍仅触发指定栏目。
        let other = uuid::Uuid::new_v4().to_string();
        let other_id = identity(&db, &other).await.unwrap();
        let profile = json!({"学号":other,"学校":"测试学校","校区":"A","姓名":"甲","性别":"女","学院":"X","专业":"Y","年级":"Z","班级":"B"});
        let single = worker::Worker {
            browser: browser.browser(),
            db: &db,
            page: &tab,
            id: other_id,
            mobile_week: None,
        };
        assert!(matches!(
            collect_section(&single, &profile, "rooms").await,
            Err("invalid_section")
        ));
        for _ in 0..2 {
            assert!(matches!(
                collect_section(&single, &profile, "profile").await,
                Ok(Stage::SectionReady {
                    section: "profile",
                    warning: None
                })
            ));
        }
        let jobs: Vec<String> = sqlx::query_scalar("SELECT section FROM school_job WHERE owner=$1")
            .bind(other_id)
            .fetch_all(&db)
            .await
            .unwrap();
        assert_eq!(jobs, ["profile", "profile"]);
        let key = ("profile".to_string(), "all".to_string());
        assert!(
            worker::finished(&db, other_id)
                .await
                .unwrap()
                .contains(&key)
        );
        sqlx::query("UPDATE academic.students SET data=data-'性别' WHERE owner=$1")
            .bind(other_id)
            .execute(&db)
            .await
            .unwrap();
        assert!(
            !worker::finished(&db, other_id)
                .await
                .unwrap()
                .contains(&key)
        );
        collect_section(&single, &profile, "profile").await.unwrap();
        let stored = sync::results(&db, other_id, "profile").await.unwrap();
        assert_eq!(stored[0]["data"]["性别"], "女");
        assert_eq!(stored[0]["data"]["学院"], "X");
        let job = sync::enqueue(&db, other_id, "exams", "mobile:all")
            .await
            .unwrap();
        let term = "2026秋季";
        let mut page = json!({"pages":1,"list":[{"headers":["课程名称","课程代码","考试地点","座位号","考试具体时间","考试时间段"],"data":[]}]});
        let empty = academic::exam_records(&page, term).unwrap();
        assert!(!single.save_current_exams(job, term, &empty).await.unwrap());
        page["list"][0]["data"] = json!([["示例", "A", "楼", "1", "待定", "期末"]]);
        let exam = academic::exam_records(&page, term).unwrap();
        assert!(!single.save_current_exams(job, term, &exam).await.unwrap());
        let prior = sync::results(&db, other_id, "exams").await.unwrap();
        assert!(single.save_current_exams(job, term, &empty).await.unwrap());
        assert_eq!(sync::results(&db, other_id, "exams").await.unwrap(), prior);
        // 从空库走默认登录。用离线空白页代替后续考试查询，不访问学校。
        let other = uuid::Uuid::new_v4().to_string();
        let other_id = identity(&db, &other).await.unwrap();
        let profile = json!({"学号":other,"学校":"测试学校","校区":"A","姓名":"甲","性别":"女","学院":"X","专业":"Y","年级":"Z","班级":"B"});
        week["grid"][1][2] = json!("丙\n教师[1]周\nA-1");
        let first = worker::Worker {
            browser: browser.browser(),
            db: &db,
            page: &tab,
            id: other_id,
            mobile_week: Some(&week),
        };
        let _ = collect(&first, &profile, false, &tx).await;
        let order: Vec<String> =
            sqlx::query_scalar("SELECT section FROM school_job WHERE owner=$1 ORDER BY id LIMIT 3")
                .bind(other_id)
                .fetch_all(&db)
                .await
                .unwrap();
        assert_eq!(order, ["profile", "schedule", "exams"]);
        assert_eq!(
            sync::results(&db, other_id, "profile")
                .await
                .unwrap()
                .as_array()
                .unwrap()
                .len(),
            1
        );
        assert_eq!(
            sync::results(&db, other_id, "schedule").await.unwrap()[0]["data"]["entries"][0]["name"],
            "丙"
        );
        assert_eq!(
            sync::results(&db, id, "schedule").await.unwrap()[0]["data"]["entries"][0]["name"],
            "乙"
        );
        sqlx::query("update school_identity set active=false where id=$1")
            .bind(id)
            .execute(&db)
            .await
            .unwrap();
        assert_eq!(identity(&db, &student).await, Err("no_schedule"));
        // 同一套个人信息解析在离线样页上覆盖有、无性别两种布局。
        let script = include_str!("read.js")
            .replace("https://jwts.hitwh.edu.cn", "null")
            .replace("__OP__", "'profile'")
            .replace("__ARG__", "null")
            .replace("__FIELDS__", "['学院','性别']");
        for sex in ["", "<tr><th>性别：</th><td>女</td></tr>"] {
            tab.set_content(format!(r#"<a href="about:blank" target="form">学分绩查询</a>
                <iframe name="form" srcdoc="<table><tr><th>学院：</th><td>X</td></tr>{sex}</table>"></iframe>"#))
                .await.unwrap();
            let data = tab
                .evaluate(script.as_str())
                .await
                .unwrap()
                .into_value::<serde_json::Value>()
                .unwrap();
            assert_eq!(data["学院"], "X");
            assert_eq!(data["性别"].as_str(), (!sex.is_empty()).then_some("女"));
        }
        browser.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
    }
}
