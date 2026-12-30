//! 仅在本人的设备会话中访问教务。首个进入学生端的会话可在个人同步之后补充公共教室快照。
use crate::{
    academic::{self, Result},
    browser::Profile,
    entry, sync, worker,
};
use chromiumoxide::{
    Page,
    cdp::browser_protocol::network::{
        EventLoadingFailed, EventRequestWillBeSent, EventResponseReceived, ResourceType,
    },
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
    Schedule,
    CollectingWithoutSchedule(&'static str),
    ScheduleFailed(&'static str),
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
    // 3xx 的状态随下一跳请求上报。只监听浏览器事件，不能暂停、改写或重放请求。
    let mut requests = page
        .event_listener::<EventRequestWillBeSent>()
        .await
        .map_err(|_| "listener")?;
    let mut failures = page
        .event_listener::<EventLoadingFailed>()
        .await
        .map_err(|_| "listener")?;
    let mut blocked = false;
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
    let mut last_path = String::new();
    let mut ticks = entry::page_checks();
    for _ in 0..450 {
        ticks.tick().await;
        // 只标记当前标签是否有请求被浏览器过滤，不能据此判断主文档被拦。
        while let Some(Some(event)) = failures.next().now_or_never() {
            if !blocked && (event.blocked_reason.is_some() || event.error_text == "UrlBlocked") {
                println!("AUTH_RESOURCE_BLOCKED");
                blocked = true;
            }
        }
        // 仅记录主文档分类、状态码及脱敏后的门户路径。
        while let Some(Some(event)) = requests.next().now_or_never() {
            if event.r#type == Some(ResourceType::Document) && event.frame_id == main {
                let target = entry::navigation_target(&event.request.url);
                if let Some(previous) = &event.redirect_response {
                    println!("AUTH_REDIRECT {} {target}", previous.status);
                } else {
                    println!("AUTH_NAVIGATE {target}");
                }
            }
        }
        while let Some(Some(event)) = responses.next().now_or_never() {
            if event.r#type != ResourceType::Document || event.frame_id != main {
                continue;
            }
            let target = entry::navigation_target(&event.response.url);
            println!("AUTH_RESPONSE {target} {}", event.response.status);
            if let Some(path) = entry::portal_log_path(&event.response.url) {
                println!("AUTH_PORTAL_RESPONSE {} {path}", event.response.status);
            }
            if matches!(target, "HTTP_CALLBACK" | "HTTPS_CALLBACK") {
                println!("PORTAL_CALLBACK_STATUS {}", event.response.status);
                if event.response.status == 404 {
                    return Err("portal_callback_404");
                }
            }
        }
        let state = match entry::observe_navigation(page, Some(&mut last_path)).await {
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
            "PORTAL_READY" | "APPS_READY" => return Ok(()),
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
    crate::dispatch::exclusive(&db, async {
        let profile = Profile::for_identity(root, id);
        profile.finish_logout()?;
        if profile.login_pending()? || !profile.has_mobile_profile() {
            return Err("profile_unavailable");
        }
        let attempt = profile.login_attempt()?;
        let result = async {
            let session = profile.launch_mobile(false).await?;
            let result = async {
                let browser = session.browser();
                let portal = entry::restore_portal(browser).await?;
                let page = entry::academic_login(browser, &portal).await?;
                crate::verification::refresh_requested(&db, &page, &student, false)
                    .await
                    .then_some(())
                    .ok_or("verification")
            }
            .await;
            session.close_login(result.is_ok()).await?;
            result
        }
        .await;
        attempt.finish(result.is_ok())?;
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
    .ok_or("identity_inactive")
}

fn note_warning(warning: &mut Option<&'static str>, reason: &'static str) {
    if matches!(*warning, None | Some("term_not_open")) {
        *warning = Some(reason);
    }
}

async fn initial_profile(
    worker: &worker::Worker<'_>,
    person: &serde_json::Value,
) -> Result<Option<&'static str>> {
    if worker::finished(worker.db, worker.id)
        .await?
        .contains(&("profile".into(), "all".into()))
    {
        return Ok(None);
    }
    let job = sync::enqueue(worker.db, worker.id, "profile", "mobile:all").await?;
    match worker.run(job, "profile", "mobile:all", person).await {
        Ok(()) => Ok(None),
        Err(
            reason @ ("identity_mismatch" | "verification" | "cancelled" | "manual_dialog"
            | "school_paused" | "lease_lost" | "queue_database"),
        ) => Err(reason),
        Err(reason) => Ok(Some(reason)),
    }
}

async fn collect(
    worker: &worker::Worker<'_>,
    person: &serde_json::Value,
    refresh: bool,
    tx: &watch::Sender<Stage>,
    mut warning: Option<&'static str>,
) -> Result<Stage> {
    let db = worker.db;
    let id = worker.id;
    // 没有课表入口的账号不创建虚构学期或空快照，仍继续其他已授权栏目。
    let current = worker.mobile_week.map(academic::schedule).transpose()?;
    let snapshot = |collecting, warning| match &current {
        Some(week) => Stage::Ready {
            owner: id,
            term: week.scope.clone(),
            week: week.item.clone(),
            collecting,
            warning,
        },
        None => collecting.map_or(
            Stage::ScheduleFailed("no_schedule"),
            Stage::CollectingWithoutSchedule,
        ),
    };
    let (same, total, complete) = if let (Some(week), Some(page)) = (&current, worker.mobile_week) {
        let prior = sync::results(db, id, "schedule").await?;
        let rows = academic::array(&prior)?;
        let same = rows
            .iter()
            .any(|r| r["scope"] == week.scope && r["key"] == week.item && r["data"] == week.data);
        let total = rows
            .iter()
            .any(|r| r["scope"] == week.scope && r["key"] == "total");
        let complete = total
            && academic::options(page, "zc")?.iter().all(|w| {
                rows.iter().any(|r| {
                    r["scope"] == week.scope && r["key"] == *w && r["data"]["dates"].is_array()
                })
            });
        (same, total, complete)
    } else {
        (false, false, false)
    };
    // 本周已保存、总表刷新中断时，下一次有效登录仍应补齐变化周。
    let unfinished: bool = sqlx::query_scalar(
        "SELECT coalesce((SELECT state <> 'done' OR scope='mobile:first' FROM school_job
        WHERE owner=$1 AND section='schedule' AND scope LIKE 'mobile:%' ORDER BY id DESC LIMIT 1),false)")
        .bind(id).fetch_one(db).await.map_err(|_|"job_read")?;
    let done = worker::finished(db, id).await?;
    let mut readable = current.is_none();
    for (section, scope) in worker::FIRST {
        if section == "profile" || (refresh && section != "schedule") {
            continue;
        }
        let scope = match (section, scope) {
            ("schedule", _) if current.is_none() => continue,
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
                | "lease_lost" | "queue_database" | "permission_changed" | "collector_db"
                | "collector_key"),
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
    // 无课表状态已通知手机。其他栏目失败仍需触发浏览器清理和站点健康检查。
    if current.is_none()
        && let Some(reason) = warning
    {
        return Err(reason);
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

// 门户已登录但新教务入口未打开时，保留该设备的校方登录，避免下次操作重复提交密码。
fn keep_login(verified: bool, error: Option<&str>) -> bool {
    verified
        && matches!(
            error,
            None | Some(
                "term_not_open"
                    | "jwts_browser_error"
                    | "jwts_connection_reset"
                    | "jwts_connection_closed"
                    | "jwts_connection_refused"
            )
        )
}

fn failure(result: &Result<Stage>) -> Option<&'static str> {
    match result {
        Ok(Stage::Ready { warning, .. } | Stage::SectionReady { warning, .. }) => *warning,
        Err(e) => Some(*e),
        _ => None,
    }
}

// 仅由服务端控制的登录流程在校方确认后调用。设备和学号共同确定独立浏览器配置。
async fn portal_login(db: &sqlx::PgPool, student: &str, tx: &watch::Sender<Stage>) -> Result<i64> {
    let owner = identity(db, student).await?;
    tx.send_replace(Stage::Portal);
    Ok(owner)
}

fn rooms_ready() -> Stage {
    Stage::SectionReady {
        section: "rooms",
        warning: None,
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
    // 只允许原设备的显式刷新在校区无快照时领取。命中和并发等待都不占用浏览器。
    let manual = if refresh.is_some_and(|target| target.section == "rooms") {
        use crate::rooms::Manual;
        match crate::rooms::claim_manual(&db).await? {
            Manual::Ready => return Ok(rooms_ready()),
            Manual::Waiting => {
                tx.send_replace(Stage::Login("rooms_waiting"));
                tokio::select! {
                    _ = tx.closed() => return Err("cancelled"),
                    done = crate::rooms::wait_manual(&db) => done?,
                }
                return Ok(rooms_ready());
            }
            Manual::Start(run) => Some(run),
        }
    } else {
        None
    };
    let priority = if refresh.is_some() { 2 } else { 1 };
    let work = async {
        let id = mobile_id(&student, &device_key);
        let profile = if cfg!(all(windows, debug_assertions))
            && let Some(exe) = std::env::var_os("YOUPU_CHROME_TESTING_ONCE")
        {
            Profile::chrome_testing(Path::new(PROBE_ROOT), id, exe.into())?
        } else {
            Profile::for_identity(Path::new(DAILY_ROOT), id)
        };
        let attempt = profile.login_attempt()?;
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
                attempt.finish(false)?;
                return Err(error);
            }
        };
        let mut active_owner = None;
        let mut room_run = None;
        let manual_rooms = manual.is_some();
        let run = async {
            // 配置锁和本地启动都不能阻塞另一窗口恢复验证。
            crate::dispatch::checkpoint(priority).await?;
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
            // 直登在校方确认门户会话后即可进入首页，不等待新教务、学号读取或课表。
            let id = if let Some(target) = refresh {
                // 已登录设备发起的栏目刷新不得创建身份或兑换新会话。
                sqlx::query_scalar("SELECT id FROM school_identity WHERE id=$1 AND school='hitwh' AND active AND student=$2")
                    .bind(target.owner).bind(&student).fetch_optional(&db).await
                    .map_err(|_| "database")?.ok_or("identity_mismatch")?
            } else {
                portal_login(&db, &student, &tx).await?
            };
            println!("MOBILE_PORTAL_OK restored={restored}");
            active_owner = Some(id);
            let tab = entry::academic_login(browser, &portal).await?;
            if let Some(run) = manual {
                tx.send_replace(Stage::Login("rooms_collecting"));
                // 只查教室，不读取学号、课表或触发个人后台任务。
                run.collect(&tab).await.map_err(|reason| match reason {
                    "cancelled" | "verification" | "school_paused" | "school_rate_limited" => {
                        reason
                    }
                    _ => "rooms_unavailable",
                })?;
                return Ok(rooms_ready());
            }
            // 在首次进入学生端时竞争当天唯一名额。等个人任务完成后再使用同一页面。
            match crate::rooms::claim_daily(&db).await {
                Ok(Some(run)) => room_run = Some((run, tab.clone())),
                Ok(None) => {}
                Err(reason) => eprintln!("ROOMS {reason}"),
            }
            let person = json!({"学号":student});
            let worker = worker::Worker {
                db: &db,
                page: &tab,
                id,
                mobile_week: None,
            };
            if let Some(target) = refresh
                && target.section != "schedule"
            {
                // 单项核对不打开课表，另有授权的到期任务排在其后。
                let result = collect_section(&worker, &person, target.section).await?;
                tx.send_replace(result.clone());
                run_due(&worker, &person).await;
                return Ok(result);
            }
            // 课表未开放或查询超时，已经验证并补齐的本人资料仍然可用。
            let warning = if refresh.is_none() {
                initial_profile(&worker, &person).await?
            } else {
                None
            };
            // 显式在读核验独立授权；无请求不读取学校。个人档案由 initial_profile 只补缺项。
            crate::verification::refresh_requested(&db, &tab, &student, false).await;
            tx.send_replace(Stage::Schedule);
            let week = match academic::weekly(&tab).await {
                Ok(page) => Some(page),
                Err("no_schedule" | "term_not_open") => None,
                Err(e) => return Err(e),
            };
            let schedule = worker::Worker {
                mobile_week: week.as_ref(),
                ..worker
            };
            let result = collect(&schedule, &person, refresh.is_some(), &tx, warning).await?;
            tx.send_replace(result.clone());
            if week.is_some() {
                run_due(&worker, &person).await;
            }
            Ok(result)
        };
        let result = tokio::select! {
            biased;
            _=tx.closed()=>Err("cancelled"),
            _=session.disconnected()=>Err("browser_closed"),
            r=timeout(Duration::from_secs(if manual_rooms { 600 } else { 300 }),run)=>r.unwrap_or(Err("timeout"))
        };
        // 本人的完成状态已发给手机。空教室另设时限，失败不清除个人登录或覆盖同步结果。
        if result.is_ok()
            && let Some((run, tab)) = room_run
        {
            let rooms = tokio::select! {
                biased;
                _ = tx.closed() => Err("cancelled"),
                _ = session.disconnected() => Err("browser_closed"),
                r = timeout(Duration::from_secs(600), run.collect(&tab)) => r.unwrap_or(Err("room_timeout")),
            };
            if let Err(reason) = rooms {
                eprintln!("ROOMS {reason}");
            }
        }
        // 仅本次本机观察给出读屏时间。身份已核实时照常允许立即进入。
        if visible && result.is_err() && matches!(*tx.borrow(), Stage::Portal | Stage::Schedule) {
            tokio::select! {
                _ = tx.closed() => {},
                _ = session.disconnected() => {},
                _ = sleep(Duration::from_secs(30)) => {}
            }
        }
        // 必须先确认门户和本地身份才允许导出。关闭过程中本人仍可能取消。
        let keep = !tx.is_closed() && keep_login(active_owner.is_some(), failure(&result));
        let cleanup = session
            .close_login(keep)
            .await
            .and_then(|()| attempt.finish(keep && !tx.is_closed()));
        if let Some(owner) = active_owner
            && !manual_rooms
            && result.is_err()
        {
            sqlx::query("UPDATE school_job SET state='cancelled',reason='session_ended',updated_at=now()
          WHERE owner=$1 AND scope LIKE 'mobile:%' AND state IN ('queued','running','partial') AND reason IS NULL")
          .bind(owner).execute(&db).await.map_err(|_|"job_update")?;
        }
        cleanup?;
        result
    };
    let result = crate::dispatch::mobile(&db, &student, priority, &tx, work).await;
    let reason = failure(&result);
    if crate::dispatch::report(&db, reason).await.is_err() {
        eprintln!("SCHOOL_HEALTH_WRITE_FAILED");
    }
    result
}

// 手机票据不会授予后台权限。仅合并同一身份已独立授权的待办。
async fn run_due(worker: &worker::Worker<'_>, person: &serde_json::Value) {
    if std::env::var("YOUPU_ACADEMIC_WORKER").as_deref() == Ok("1") {
        let batch = async {
            sync::due(worker.db, worker.id).await?;
            worker::drain(worker, person).await
        };
        if let Err(reason) = batch.await {
            eprintln!("PERSONAL_SYNC {reason}");
        }
    }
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
        assert!(keep_login(true, Some("jwts_browser_error")));
        assert!(!keep_login(false, Some("jwts_browser_error")));
        assert!(!keep_login(true, Some("identity_mismatch")));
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
        // 只有本地有效账号和校方成功阶段，完全没有新教务页面，也能立即开放首页。
        let (stages, observed) = watch::channel(Stage::Opening);
        assert_eq!(portal_login(&db, &student, &stages).await, Ok(id));
        assert!(matches!(*observed.borrow(), Stage::Portal));
        assert_eq!(identity(&db, &student).await.unwrap(), id);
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
        let (tx, rx) = watch::channel(Stage::Schedule);
        let person = json!({"学号":student});
        // 空白本地页无法提供总表。本周先入库，中断、重复、调课、可疑空表按顺序复验。
        for (lesson, count) in [("甲", 1), ("甲", 1), ("乙", 2), ("", 2)] {
            week["grid"][1][2] = if lesson.is_empty() {
                json!("")
            } else {
                json!(format!("{lesson}\n教师[1]周\nA-1"))
            };
            let worker = worker::Worker {
                db: &db,
                page: &tab,
                id,
                mobile_week: Some(&week),
            };
            let result = collect(&worker, &person, true, &tx, None).await;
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
            db: &db,
            page: &tab,
            id: other_id,
            mobile_week: Some(&week),
        };
        let warning = initial_profile(&first, &profile).await.unwrap();
        // 已有完整档案时，即使没有可读的个人信息页面也不再次采集。
        assert_eq!(
            initial_profile(&first, &json!({"学号":other}))
                .await
                .unwrap(),
            None
        );
        let _ = collect(&first, &profile, false, &tx, warning).await;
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
        stages.send_replace(Stage::Opening);
        assert_eq!(
            portal_login(&db, &student, &stages).await,
            Err("identity_inactive")
        );
        assert!(matches!(*observed.borrow(), Stage::Opening));
        // 没有周课表也要让已核实的本人进应用，并独立启动考试等其余缺项。
        let owner = identity(&db, &uuid::Uuid::new_v4().to_string())
            .await
            .unwrap();
        let missing = worker::Worker {
            db: &db,
            id: owner,
            page: &tab,
            mobile_week: None,
        };
        let (notice, observed) = watch::channel(Stage::Schedule);
        let absent = collect(&missing, &json!({}), true, &notice, None).await;
        assert!(matches!(absent, Ok(Stage::ScheduleFailed("no_schedule"))));
        assert!(keep_login(true, failure(&absent)));
        let partial = collect(
            &missing,
            &json!({}),
            true,
            &notice,
            Some("profile_incomplete"),
        )
        .await;
        assert_eq!(failure(&partial), Some("profile_incomplete"));
        assert!(!keep_login(true, failure(&partial)));
        let _ = collect(&missing, &json!({}), false, &notice, None).await;
        // 空白样页上的考试读取会中断，过程中仍可交换身份，不能提前报告采集结束。
        assert!(matches!(
            *observed.borrow(),
            Stage::CollectingWithoutSchedule("exams")
        ));
        let jobs: Vec<String> =
            sqlx::query_scalar("SELECT section FROM school_job WHERE owner=$1 ORDER BY id")
                .bind(owner)
                .fetch_all(&db)
                .await
                .unwrap();
        assert_eq!(jobs.first().map(String::as_str), Some("exams"));
        assert!(!jobs.iter().any(|s| s == "schedule"));
        assert_eq!(
            sync::results(&db, owner, "schedule").await.unwrap(),
            json!([])
        );
        // 同一套个人信息解析在离线样页上覆盖有、无性别两种布局。
        let script = include_str!("read.js")
            .replace("https://jwts.hitwh.edu.cn", "null")
            .replace("__OP__", "'profile'")
            .replace("__ARG__", "null")
            .replace("__FIELDS__", "['学院','性别']");
        for sex in ["", "<tr><th>性别：</th><td>女</td></tr>"] {
            tab.set_content(format!(r#"<a href="about:blank" target="form">个人信息</a>
                <iframe name="form" srcdoc="<table><tr><th>学院：</th><td>X</td></tr>{sex}</table>"></iframe>"#))
                .await.unwrap();
            let data = tab
                .evaluate(script.as_str())
                .await
                .unwrap()
                .into_value::<serde_json::Value>()
                .unwrap();
            let no_schedule = include_str!("read.js")
                .replace("https://jwts.hitwh.edu.cn", "null")
                .replace("__OP__", "'open'")
                .replace("__ARG__", "'个人课表查询'")
                .replace("__FIELDS__", "[]");
            assert_eq!(
                tab.evaluate(no_schedule)
                    .await
                    .unwrap()
                    .into_value::<String>()
                    .unwrap(),
                "no_schedule"
            );
            assert_eq!(data["学院"], "X");
            assert_eq!(data["性别"].as_str(), (!sex.is_empty()).then_some("女"));
        }
        browser.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
    }
}
