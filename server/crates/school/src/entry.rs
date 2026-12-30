//! 入口链接、真实表单以及认证回跳分别核对。
use chromiumoxide::{Browser, Page};
use std::time::Duration;
use tokio::time::{sleep, timeout};
use url::Url;

type Result<T> = std::result::Result<T, &'static str>;
const HOME: &str = "https://www.hitwh.edu.cn/";
const IDS: &str = "ids.hit.edu.cn";
const PORTAL: &str = "i.hitwh.edu.cn";
const JWTS: &str = "http://jwts.hitwh.edu.cn/";

// 第一轮立即检查。仅在控件尚未就绪时继续观察本地页面，不刷新或重放请求。
pub(crate) fn page_checks() -> tokio::time::Interval {
    let mut ticks = tokio::time::interval(Duration::from_millis(100));
    ticks.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    ticks
}

pub async fn find_academic_app(page: &Page) -> Result<chromiumoxide::Element> {
    // 名称也出现在推荐列表，按最近的 li 核对启动控件，不固化应用编号。
    let mut apps = page.find_xpaths("//div[@id='yyckdz'][ancestor::li[1][.//div[normalize-space(.)='新教务平台']]]/parent::*")
        .await.map_err(|_| "apps_unavailable")?;
    match apps.len() {
        0 => Err("app_missing"),
        1 => Ok(apps.remove(0)),
        _ => Err("ambiguous_app"),
    }
}

fn academic_tab(raw: &str) -> bool {
    Url::parse(raw).is_ok_and(|url| {
        matches!(url.scheme(), "http" | "https") && exact_host(&url, "jwts.hitwh.edu.cn")
    })
}

async fn click_academic_app(page: &Page) -> Result<()> {
    let app = timeout(Duration::from_secs(8), async {
        loop {
            match find_academic_app(page).await {
                // Chromium 在 XPath 暂无匹配时也可能返回查询区间错误。
                Err("app_missing" | "apps_unavailable") => sleep(Duration::from_millis(100)).await,
                result => return result,
            }
        }
    })
    .await
    .map_err(|_| "app_missing")??;
    let point = target_point(&app).await.ok_or("app_hover_failed")?;
    page.move_mouse(point)
        .await
        .map_err(|_| "app_hover_failed")?;
    let target = app
        .find_element(":scope > [id=yyckdz]")
        .await
        .map_err(|_| "app_target_missing")?;
    let point = target_point(&target).await.ok_or("app_target_missing")?;
    let _ = timeout(Duration::from_secs(3), page.click(point)).await;
    Ok(())
}

pub async fn open_academic_app(browser: &Browser, page: &Page) -> Result<Page> {
    // 门户地址先于导航菜单出现。只等待本次页面，不刷新、不重放登录。
    let state = timeout(Duration::from_secs(15), async {
        let mut ticks = page_checks();
        loop {
            ticks.tick().await;
            match observe(page).await {
                Ok(state @ ("PORTAL_READY" | "APPS_READY")) => return Ok(state),
                Ok("WAITING_LOGIN" | "WAITING_MFA" | "WAITING_DEVICE_TRUST") => {
                    return Err("verification");
                }
                Ok(_) | Err("navigation_pending") => continue,
                Err(e) => return Err(e),
            }
        }
    })
    .await
    .map_err(|_| "portal_navigation_timeout")??;
    let old = browser.pages().await.map_err(|_| "browser_closed")?;
    let mut direct = false;
    if state == "PORTAL_READY" {
        // 桌面导航可能在回跳后被图标首页替换，等待同一个可点击目标稳定。
        let (x, y, tile) = timeout(Duration::from_secs(8), async {
            let mut ticks = page_checks();
            let mut last = None;
            let mut stable = 0;
            loop {
                ticks.tick().await;
                let current = app_point(page).await;
                if current == last {
                    stable += 1;
                } else {
                    stable = 0;
                }
                if let Some(point) = current
                    && stable >= 4
                {
                    return point;
                }
                last = current;
            }
        })
        .await
        .map_err(|_| "check_app_navigation")?;
        direct = tile;
        if direct {
            println!("PORTAL_ACADEMIC_TILE_READY");
        } else {
            println!("PORTAL_APP_LINK_READY");
        }
        let point = chromiumoxide::layout::Point::new(x, y);
        let _ = timeout(Duration::from_secs(3), page.click(point)).await;
    }
    if !direct {
        click_academic_app(page).await?;
    }
    timeout(Duration::from_secs(10), async {
        loop {
            for tab in browser.pages().await.map_err(|_| "browser_closed")? {
                let same_tab = direct && tab.target_id() == page.target_id();
                if !same_tab && old.iter().any(|p| p.target_id() == tab.target_id()) {
                    continue;
                }
                // 错误页的文档地址可能是 chrome-error，当前标签的导航目标仍是公开入口。
                let info = tab
                    .execute(
                        chromiumoxide::cdp::browser_protocol::target::GetTargetInfoParams::default(
                        ),
                    )
                    .await
                    .map_err(|_| "tab_info_failed")?
                    .result
                    .target_info;
                if academic_tab(&info.url)
                    && (same_tab || info.opener_id.as_ref() == Some(page.target_id()))
                {
                    tab.bring_to_front()
                        .await
                        .map_err(|_| "jwts_tab_not_confirmed")?;
                    println!("JWTS_PUBLIC_TAB");
                    return Ok(tab);
                }
            }
            sleep(Duration::from_millis(100)).await;
        }
    })
    .await
    .map_err(|_| "jwts_tab_not_confirmed")?
}

pub fn jwts_link(html: &str) -> Result<Url> {
    let doc = scraper::Html::parse_document(html);
    let anchors = scraper::Selector::parse("a[href]").unwrap();
    let mut links = doc
        .select(&anchors)
        .filter(|a| a.text().collect::<String>().trim() == "统一身份认证登录");
    let href = links
        .next()
        .and_then(|a| a.attr("href"))
        .ok_or("missing_jwts_login")?;
    let base = Url::parse(JWTS).unwrap();
    let link = base.join(href).map_err(|_| "invalid_jwts_login")?;
    if links.next().is_some()
        || link.origin() != base.origin()
        || !exact_host(&link, "jwts.hitwh.edu.cn")
        || link.query().is_some()
        || link.fragment().is_some()
        || link.path() == "/"
    {
        return Err("unexpected_jwts_login");
    }
    Ok(link)
}

// 专用匿名客户端。不共享浏览器配置、不执行脚本、不跟随认证重定向。
pub async fn inspect_jwts() -> Result<Url> {
    let client = reqwest::Client::builder()
        .redirect(reqwest::redirect::Policy::none())
        .no_proxy()
        .timeout(Duration::from_secs(8))
        .build()
        .map_err(|_| "client_failed")?;
    let mut response = client
        .get(JWTS)
        .send()
        .await
        .map_err(|_| "jwts_unreachable")?;
    if response.status() != 200 {
        return Err("unexpected_jwts_status");
    }
    let mut body = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|_| "jwts_read_failed")? {
        if body.len() + chunk.len() > 1024 * 1024 {
            return Err("jwts_oversize");
        }
        body.extend_from_slice(&chunk);
    }
    let link = jwts_link(&String::from_utf8_lossy(&body))?;
    if link.path() != "/loginCAS" {
        return Err("unexpected_jwts_login");
    }
    println!("JWTS_PUBLIC_LOGIN_FOUND");
    let response = client
        .get(link)
        .send()
        .await
        .map_err(|_| "jwts_link_failed")?;
    if response.status() != 302 {
        return Err("unexpected_jwts_redirect");
    }
    let location = response
        .headers()
        .get("location")
        .and_then(|h| h.to_str().ok())
        .ok_or("missing_location")?;
    let login = academic_login_url(location)?;
    println!("JWTS_IDS_REDIRECT");
    Ok(login)
}

// 匿名响应不是身份凭据。只有联合走查确认的认证路径和唯一回跳可以进入已有会话。
pub fn academic_login_url(location: &str) -> Result<Url> {
    let dest = service(location, "jwts.hitwh.edu.cn")?;
    let ids = Url::parse(location).map_err(|_| "invalid_login")?;
    if ids.path() != "/authserver/login"
        || ids.query_pairs().count() != 1
        || ids.fragment().is_some()
        || dest.path() != "/loginCAS"
        || dest.query().is_some()
        || dest.fragment().is_some()
    {
        return Err("unexpected_academic_route");
    }
    Ok(ids)
}

pub async fn academic_login(browser: &Browser, portal: &Page) -> Result<Page> {
    let tab = open_academic_app(browser, portal).await?;
    student_tab(tab).await
}

// 关窗后教务域会话 Cookie 可能消失。先用校方正常门户重建会话，再进入教务。
pub async fn restore_portal(browser: &Browser) -> Result<Page> {
    let page = browser
        .new_page("https://i.hitwh.edu.cn/mhsy/index")
        .await
        .map_err(|_| "portal_unavailable")?;
    let mut ticks = page_checks();
    let started = tokio::time::Instant::now();
    while started.elapsed() < Duration::from_secs(12) {
        ticks.tick().await;
        match observe(&page).await {
            Ok("PORTAL_READY") => return Ok(page),
            Ok("WAITING_LOGIN")
                if started.elapsed() >= Duration::from_millis(2100)
                    && remember(&page).await.is_ok() =>
            {
                let _ = page.close().await;
                return Err("verification");
            }
            Ok("WAITING_MFA" | "WAITING_DEVICE_TRUST") => return Err("verification"),
            _ => (),
        }
    }
    Err("portal_not_confirmed")
}

// 仅用于已经核实身份的本机配置。校方可能直接恢复学生页，也可能仍需单击统一认证。
pub async fn resume(browser: &Browser) -> Result<Page> {
    let tab = browser
        .new_page(JWTS)
        .await
        .map_err(|_| "jwts_unavailable")?;
    let result = student_tab(tab.clone()).await;
    if result.is_err() {
        let _ = tab.close().await;
    }
    result
}

// 教务网这条路径必须忽略 HTTPS 警告，否则无头 Chromium 可能只显示空白错误页。
// 和日常 API 的 HttpAllowlist 同步。仅允许这五个精确主机，不改变认证表单和回跳校验。
pub(crate) const ACADEMIC_HOSTS: [&str; 5] = [
    "www.hitwh.edu.cn",
    "webvpn.hitwh.edu.cn",
    IDS,
    PORTAL,
    "jwts.hitwh.edu.cn",
];

fn academic_certificate_page(document: &str, failed: Option<&str>) -> bool {
    document == "chrome-error://chromewebdata/"
        && failed.is_some_and(|raw| {
            Url::parse(raw).is_ok_and(|url| ACADEMIC_HOSTS.iter().any(|host| trusted(&url, host)))
        })
}

pub(crate) fn academic_policy_enabled() -> bool {
    const POLICY: &str = "/etc/chromium/policies/managed/youpu-academic.json";
    cfg!(target_os = "linux")
        && std::fs::read(POLICY)
            .ok()
            .and_then(|bytes| serde_json::from_slice::<serde_json::Value>(&bytes).ok())
            .is_some_and(|policy| policy == serde_json::json!({"HttpAllowlist": ACADEMIC_HOSTS}))
}

// 先绑定错误页的原生链接，再核对浏览器主帧。即使随后发生跳转，旧元素也不能点击新页面。
async fn continue_academic_certificate(page: &Page) -> Result<()> {
    use chromiumoxide::cdp::browser_protocol::page::GetFrameTreeParams;
    if !academic_policy_enabled() {
        return Err("school_tls_error");
    }
    // 官网 goto 可能在 Chromium 绘制证书警告页之前就返回了证书错误。
    let link = timeout(Duration::from_secs(2), async {
        let mut ticks = page_checks();
        loop {
            ticks.tick().await;
            if let Ok(link) = page
                .find_element("body.ssl #proceed-link:not(.hidden)")
                .await
            {
                return link;
            }
        }
    })
    .await
    .map_err(|_| "school_tls_error")?;
    let frame = page
        .execute(GetFrameTreeParams::default())
        .await
        .map_err(|_| "school_tls_error")?
        .result
        .frame_tree
        .frame;
    if !academic_certificate_page(&frame.url, frame.unreachable_url.as_deref()) {
        return Err("school_tls_error");
    }
    let proceed = r#"function() {
    if (location.href !== 'chrome-error://chromewebdata/' ||
        document.documentURI !== location.href || !this.isConnected ||
        window.loadTimeDataRaw?.overridable !== true || this.dataset.continued) return false;
    this.dataset.continued = '1';
    this.click();
    return true;
}"#;
    if !link
        .call_js_fn(proceed, false)
        .await
        .is_ok_and(|r| r.result.value.and_then(|v| v.as_bool()) == Some(true))
    {
        return Err("school_tls_error");
    }
    println!("SCHOOL_CERTIFICATE_CONTINUE");
    // 等旧错误文档离开，期间既不再次放行，也不点击统一认证。
    let mut ticks = page_checks();
    timeout(Duration::from_secs(5), async {
        loop {
            ticks.tick().await;
            if page
                .execute(GetFrameTreeParams::default())
                .await
                .is_ok_and(|tree| tree.result.frame_tree.frame.loader_id != frame.loader_id)
            {
                break;
            }
        }
    })
    .await
    .map_err(|_| "school_tls_error")
}

// 只提取浏览器错误类别。地址、票据和页面内容不返回给服务端。
async fn check_interstitial(page: &Page) -> Result<bool> {
    const CLASSIFY: &str = r#"(() => {
        const errorPage = location.protocol==='chrome-error:' ||
            document.documentURI.startsWith('chrome-error:') ||
            document.querySelector('#main-frame-error,#interstitial-wrapper,body.ssl,body.https-only,body.neterror');
        if (!errorPage) return '';
        // 不同 Chromium 版本把错误码放在标题、详情或普通文本中。只返回固定分类。
        const code=[...document.querySelectorAll('.error-code,#error-code')].map(e=>e.textContent).join(' ')
            +' '+(document.body?.innerText||'');
        if (/ERR_(CERT_|SSL_|TLS_)/.test(code) || (location.protocol==='chrome-error:' && document.body?.matches('body.ssl'))) return 'tls';
        if (/ERR_CONNECTION_RESET/.test(code)) return 'reset';
        if (/ERR_CONNECTION_CLOSED/.test(code)) return 'closed';
        if (/ERR_(CONNECTION_TIMED_OUT|TIMED_OUT)/.test(code)) return 'timeout';
        if (/ERR_NAME_NOT_RESOLVED/.test(code)) return 'dns';
        if (/ERR_(PROXY_CONNECTION_FAILED|TUNNEL_CONNECTION_FAILED)/.test(code)) return 'proxy';
        if (/ERR_CONNECTION_REFUSED/.test(code)) return 'refused';
        const message = document.body?.innerText || '';
        if (/ERR_HTTPS_ONLY/.test(code) || document.querySelector('body.https-only') ||
            /不支持安全连接|不支持 HTTPS|doesn.t support (?:a secure connection|HTTPS)/i.test(message) ||
            /HTTPS|安全连接|secure connection/i.test(document.querySelector('#main-message,h1,#heading')?.innerText || '')) return 'https';
        if (/ERR_(EMPTY_RESPONSE|INVALID_RESPONSE|HTTP_RESPONSE_CODE_FAILURE)/.test(code)) return 'response';
        if (/ERR_(ADDRESS_UNREACHABLE|NETWORK_CHANGED|INTERNET_DISCONNECTED|CONNECTION_FAILED)/.test(code)) return 'unreachable';
        if (/ERR_TOO_MANY_REDIRECTS/.test(code)) return 'redirect';
        if (/ERR_(BLOCKED_BY|BLOCKED_PORT|UNSAFE_PORT|ACCESS_DENIED)/.test(code)) return 'blocked';
        return 'browser';
    })()"#;
    let classify = || async {
        page.evaluate(CLASSIFY)
            .await
            .ok()
            .and_then(|v| v.into_value::<String>().ok())
    };
    let mut reason = classify().await;
    // Chrome 可能先提交错误文档，再绘制标题。仅补读错误类别，不在警告页操作。
    if reason.as_deref() == Some("browser") {
        for _ in 0..8 {
            sleep(Duration::from_millis(100)).await;
            if let Some(code) = classify().await
                && code != "browser"
            {
                reason = Some(code);
                break;
            }
        }
    }
    match reason.as_deref() {
        Some("tls") => {
            continue_academic_certificate(page).await?;
            Ok(true)
        }
        Some("https") => Err("school_https_warning"),
        Some("reset") => Err("jwts_connection_reset"),
        Some("closed") => Err("jwts_connection_closed"),
        Some("refused") => Err("jwts_connection_refused"),
        Some("timeout") => Err("school_network_timeout"),
        Some("dns") => Err("school_dns_error"),
        Some("proxy") => Err("school_proxy_error"),
        Some("response" | "unreachable" | "redirect" | "blocked") => {
            println!("JWTS_ERROR {}", reason.as_deref().unwrap_or("browser"));
            Err("jwts_browser_error")
        }
        Some("browser") => Err("jwts_browser_error"),
        _ => Ok(false),
    }
}

const JWTS_LOGIN: &str = r#"(() => {
        if (!['https://jwts.hitwh.edu.cn','http://jwts.hitwh.edu.cn'].includes(location.origin)) return 'waiting';
        if ([...document.links].some(e=>e.origin===location.origin &&
            e.getClientRects().length && e.textContent.replace(/\s/g,'')==='个人信息')) return 'student';
        const links = [...document.links].filter(e => e.getClientRects().length &&
            e.innerText.trim()==='统一身份认证登录' &&
            e.origin===location.origin &&
            e.pathname==='/loginCAS' && !e.search && !e.hash && !e.username && !e.password);
        if (links.length !== 1) return 'waiting';
        links[0].click();
        return 'clicked';
    })()"#;

async fn student_tab(tab: Page) -> Result<Page> {
    let stage = timeout(Duration::from_secs(15), async {
        loop {
            if check_interstitial(&tab).await? {
                continue;
            }
            let Ok(result) = tab.evaluate(JWTS_LOGIN).await else {
                // 页面切换可能早于点击回执。只观察后续页面，不重复派发。
                return Result::Ok("JWTS_SSO_UNCONFIRMED");
            };
            match result
                .into_value::<String>()
                .map_err(|_| "jwts_click_unconfirmed")?
                .as_str()
            {
                "clicked" => return Ok("JWTS_SSO_CLICK_SENT"),
                "student" => return Ok("JWTS_STUDENT_RESTORED"),
                "waiting" => sleep(Duration::from_millis(100)).await,
                _ => return Err("jwts_click_unconfirmed"),
            }
        }
    })
    .await
    .map_err(|_| "jwts_login_link_missing")??;
    println!("{stage}");
    let mut ticks = page_checks();
    let deadline = tokio::time::Instant::now() + Duration::from_secs(20);
    while tokio::time::Instant::now() < deadline {
        ticks.tick().await;
        if check_interstitial(&tab).await? {
            continue;
        }
        let Ok(result) = tab.evaluate(r#"(() => {
        if (location.protocol === 'chrome-error:') return 'JWTS_BROWSER_ERROR';
        if (location.origin === 'https://ids.hit.edu.cn') return 'JWTS_AT_IDS';
        if (!['https://jwts.hitwh.edu.cn','http://jwts.hitwh.edu.cn'].includes(location.origin)) return 'JWTS_UNCONFIRMED';
        const links = [...document.links].filter(e=>e.getClientRects().length && e.textContent.replace(/\s/g,'')==='个人信息');
        return links.length===1 && links[0].origin===location.origin && !links[0].onclick &&
            [...document.querySelectorAll('iframe')].filter(f=>f.name && f.name===links[0].target).length===1
            ? 'JWTS_PROFILE_LINK_VISIBLE' : 'JWTS_CHECK_STUDENT_PAGE';
    })()"#).await else {continue};
        let result = result
            .into_value::<String>()
            .map_err(|_| "jwts_inspection_failed")?;
        match result.as_str() {
            "JWTS_PROFILE_LINK_VISIBLE" => {
                println!("JWTS_PROFILE_LINK_VISIBLE");
                return Ok(tab);
            }
            "JWTS_BROWSER_ERROR" => return Err("jwts_browser_error"),
            "JWTS_AT_IDS"
                if tab
                    .evaluate("!!document.querySelector('input[type=password]')")
                    .await
                    .ok()
                    .and_then(|v| v.into_value::<bool>().ok())
                    == Some(true) =>
            {
                return Err("verification");
            }
            _ => continue,
        }
    }
    Err("jwts_check_student_page")
}

pub async fn open_grade_query(tab: &Page) -> Result<crate::grades::Grades> {
    tab.bring_to_front().await.map_err(|_| "grade_tab_closed")?;
    let clicked=tab.evaluate(r#"(() => {
        if (!['http://jwts.hitwh.edu.cn','https://jwts.hitwh.edu.cn'].includes(location.origin)) return false;
        if (!document.body.innerText.includes('学生') || !document.body.innerText.includes('个人信息')) return false;
        const links=[...document.links].filter(e=>e.innerText.trim()==='学分绩查询' && e.getClientRects().length);
        if (links.length!==1) return false;
        const a=links[0];
        if (!a.target || a.origin!==location.origin || ![...document.querySelectorAll('iframe')].some(f=>f.name===a.target)) return false;
        a.scrollIntoView({block:'center',behavior:'instant'});
        a.click();
        return true;
    })()"#).await.map_err(|_|"grade_click_unconfirmed")?;
    if !clicked.into_value::<bool>().unwrap_or(false) {
        return Err("grade_link_not_confirmed");
    }
    println!("GRADE_QUERY_CLICKED");
    // 学校会在同一个 iframe 中跳转，最终地址与链接不同。等同源结果表，不重复点击。
    timeout(Duration::from_secs(30), async {
        loop {
            match crate::grades::read(tab).await {
                Err("grade_frame_pending") => sleep(Duration::from_millis(100)).await,
                result => return result,
            }
        }
    })
    .await
    .map_err(|_| "grade_frame_not_confirmed")?
}

fn trusted(url: &Url, host: &str) -> bool {
    url.scheme() == "https" && exact_host(url, host)
}

fn exact_host(url: &Url, host: &str) -> bool {
    url.host_str() == Some(host)
        && url.port().is_none()
        && url.username().is_empty()
        && url.password().is_none()
}

fn service(raw: &str, host: &str) -> Result<Url> {
    let url = Url::parse(raw).map_err(|_| "invalid_login")?;
    if !trusted(&url, IDS) {
        return Err("unexpected_login_origin");
    }
    let mut services = url.query_pairs().filter(|(name, _)| name == "service");
    let (_, value) = services.next().ok_or("missing_callback")?;
    if services.next().is_some() {
        return Err("ambiguous_callback");
    }
    let dest = Url::parse(&value).map_err(|_| "invalid_callback")?;
    if !matches!(dest.scheme(), "https" | "http") || !exact_host(&dest, host) {
        return Err("unexpected_callback");
    }
    Ok(dest)
}

#[derive(Debug, PartialEq, Eq)]
pub enum Callback {
    Https,
    NeedsUpgrade,
}

// 回跳诊断只返回固定类别。导航是否就绪由 classify 和 app_point 单独核对。
pub(crate) fn navigation_target(raw: &str) -> &'static str {
    let Ok(url) = Url::parse(raw) else {
        return "OTHER";
    };
    match (url.scheme(), url.path()) {
        ("http", _) if exact_host(&url, IDS) => "HTTP_IDS",
        ("https", _) if exact_host(&url, IDS) => "HTTPS_IDS",
        _ if !exact_host(&url, PORTAL) => "OTHER",
        ("http", "/common/casLogin") => "HTTP_CALLBACK",
        ("https", "/common/casLogin") => "HTTPS_CALLBACK",
        ("http", "/mhsy/index" | "/mhsy/yyzx") => "HTTP_PORTAL_NAV",
        ("https", "/mhsy/index" | "/mhsy/yyzx") => "HTTPS_PORTAL_NAV",
        ("http", path) if path.starts_with("/mhsy/") => "HTTP_PORTAL_SECTION",
        ("https", path) if path.starts_with("/mhsy/") => "HTTPS_PORTAL_SECTION",
        ("http", _) => "HTTP_PORTAL_OTHER",
        ("https", _) => "HTTPS_PORTAL_OTHER",
        _ => "OTHER",
    }
}

// 仅记录门户路由名。丢弃查询、片段和分号参数，遇到疑似标识或票据时隐藏剩余路径。
pub(crate) fn portal_log_path(raw: &str) -> Option<String> {
    let url = Url::parse(raw).ok()?;
    if !matches!(url.scheme(), "http" | "https") || !exact_host(&url, PORTAL) {
        return None;
    }
    let mut path = String::from("/mhsy");
    for part in url.path().strip_prefix("/mhsy/")?.split('/') {
        let name = part.split(';').next()?;
        let lower = name.to_ascii_lowercase();
        if path.len() + name.len() > 128
            || name.len() > 32
            || !name
                .bytes()
                .all(|c| c.is_ascii_alphanumeric() || b"-_.".contains(&c))
            || name.bytes().filter(u8::is_ascii_digit).count() > 2
            || lower.starts_with("st-")
            || ["ticket", "token", "session", "password", "secret"]
                .iter()
                .any(|key| lower.contains(key))
            || matches!(
                lower.as_str(),
                "id" | "uid" | "code" | "user" | "student" | "account"
            )
        {
            path.push_str("/[redacted]");
            break;
        }
        path.push('/');
        path.push_str(name);
    }
    Some(path)
}

pub fn classify(raw: &str, mfa: bool, trust: bool, nav: bool) -> &'static str {
    let Ok(url) = Url::parse(raw) else {
        return "CHECK_ORIGIN";
    };
    if trusted(&url, IDS) {
        return if trust {
            "WAITING_DEVICE_TRUST"
        } else if mfa {
            "WAITING_MFA"
        } else {
            "WAITING_LOGIN"
        };
    }
    // 校方可能回跳到 HTTP 门户。只对精确门户站点接受两种协议，统一认证仍要求 HTTPS。
    if matches!(url.scheme(), "http" | "https") && exact_host(&url, PORTAL) {
        if url.path() == "/mhsy/yyzx" && nav {
            return "APPS_READY";
        }
        return if url.path() == "/mhsy/index" {
            if nav {
                "PORTAL_READY"
            } else {
                "PORTAL_ARRIVED"
            }
        } else {
            "NAVIGATING"
        };
    }
    if url.scheme() == "https" {
        "CHECK_ORIGIN"
    } else {
        "CHECK_TRANSPORT"
    }
}

const APP_POINT: &str = r#"(() => {
    if (!['http://i.hitwh.edu.cn','https://i.hitwh.edu.cn'].includes(location.origin) ||
        location.username || location.password || !location.pathname.startsWith('/mhsy/')) return null;
    const visible=e=>e.getClientRects().length && getComputedStyle(e).visibility==='visible';
    const label=e=>e.innerText?.replace(/\s/g,'');
    const links=[...document.querySelectorAll('a')].filter(e=>visible(e) && label(e)==='应用');
    let target;
    if (links.length) {
        if (location.pathname!=='/mhsy/index' || links.length!==1) return null;
        target=links[0];
    } else {
        const nodes=[...document.querySelectorAll('div')].filter(visible);
        const labels=new Set(nodes.map(label));
        if (!['首页','服务','应用','我的'].every(t=>labels.has(t))) return null;
        // 图标和文字可能包在同名容器中，只取实际显示文字的内层节点。
        const tiles=nodes.filter(e=>label(e)==='新教务平台' &&
            ![...e.children].some(c=>visible(c) && label(c)==='新教务平台'));
        if (tiles.length!==1) return null;
        target=tiles[0];
    }
    target.scrollIntoView({block:'nearest',inline:'nearest',behavior:'instant'});
    const r=target.getBoundingClientRect(), x=r.left+r.width/2, y=r.top+r.height/2;
    return target.contains(document.elementFromPoint(x,y)) ? [x,y,!links.length] : null;
})()"#;

async fn app_point(page: &Page) -> Option<(f64, f64, bool)> {
    page.evaluate(APP_POINT).await.ok()?.into_value().ok()
}

// 仅在浏览器内匹配可见结构，不提取账号、验证码或带票据的查询串。
pub async fn observe(page: &Page) -> Result<&'static str> {
    observe_navigation(page, None).await
}

pub(crate) async fn observe_navigation(
    page: &Page,
    last_path: Option<&mut String>,
) -> Result<&'static str> {
    let (url, mfa, trust, nav) = page
        .evaluate(OBSERVE)
        .await
        .map_err(|_| "navigation_pending")?
        .into_value::<(String, bool, bool, bool)>()
        .map_err(|_| "navigation_pending")?;
    match url.as_str() {
        "HTTP_404" => Err("school_http_404"),
        "PROXY_ERROR" => Err("school_proxy_error"),
        "NETWORK_TIMEOUT" => Err("school_network_timeout"),
        "WARNING_LOADING" => Err("navigation_pending"),
        "TLS_ERROR" => {
            continue_academic_certificate(page).await?;
            Err("navigation_pending")
        }
        "DNS_ERROR" => Err("school_dns_error"),
        "BROWSER_ERROR" => Err("school_browser_error"),
        _ => {
            // 页面脚本可通过 history 更改路径而不再请求主文档。只在可见路径变化时输出。
            if let Some(last) = last_path
                && let Some(path) = portal_log_path(&url)
                && *last != path
            {
                println!("AUTH_PORTAL_PATH {path}");
                *last = path;
            }
            let state = classify(&url, mfa, trust, nav);
            if state == "CHECK_TRANSPORT" {
                let target = navigation_target(&url);
                if target != "OTHER" {
                    return Ok(target);
                }
            }
            if matches!(state, "NAVIGATING" | "PORTAL_ARRIVED")
                && matches!(app_point(page).await, Some((_, _, true)))
            {
                return Ok("PORTAL_READY");
            }
            Ok(state)
        }
    }
}

const OBSERVE: &str = r#"(() => {
        if (location.protocol === 'chrome-error:') {
            const code = document.querySelector('.error-code, #error-code')?.textContent || '';
            if (/ERR_(?:PROXY_CONNECTION_FAILED|TUNNEL_CONNECTION_FAILED)/.test(code)) return ['PROXY_ERROR',false,false,false];
            if (/ERR_(?:CONNECTION_TIMED_OUT|TIMED_OUT)/.test(code)) return ['NETWORK_TIMEOUT',false,false,false];
            if (/ERR_(?:CERT_|SSL_)/.test(code) || document.body?.matches('body.ssl')) return ['TLS_ERROR',false,false,false];
            // 新标签刚提交错误文档时，证书页的正文和错误码可能还没绘制。
            if (!code && performance.now() < 800) return ['WARNING_LOADING',false,false,false];
            if (/ERR_NAME_NOT_RESOLVED/.test(code)) return ['DNS_ERROR',false,false,false];
            return [/\b404\b/.test(code) ? 'HTTP_404' : 'BROWSER_ERROR', false, false, false];
        }
        if (location.username || location.password) return ['INVALID_ORIGIN',false,false,false];
        const labels = new Set([...document.querySelectorAll('a,button,span,li,p,[role=tab],[role=button]')]
            .filter(e=>e.getClientRects().length && getComputedStyle(e).visibility==='visible')
            .map(e=>e.innerText?.replace(/\s/g,'')));
        return [location.origin+location.pathname,
            (labels.has('哈工大APP验证码')||labels.has('短信验证码')) &&
                [...document.querySelectorAll('input[placeholder="请输入"]')].some(e=>e.getClientRects().length && !e.disabled),
            [...labels].some(t=>t?.startsWith('信任此设备')) || !!document.body?.innerText.replace(/\s/g,'').includes('是否信任此登录设备'),
            [...document.querySelectorAll('a')].filter(e=>e.getClientRects().length &&
                getComputedStyle(e).visibility==='visible' && e.innerText.replace(/\s/g,'')==='应用').length===1 ||
                (location.pathname==='/mhsy/yyzx' && !!document.querySelector('[id=yyckdz]'))];
    })()"#;

pub async fn remember(page: &Page) -> Result<()> {
    let checked = page
        .evaluate(include_str!("remember.js"))
        .await
        .ok()
        .and_then(|r| r.into_value::<bool>().ok());
    if checked != Some(true) {
        return Err("remember_not_checked");
    }
    Ok(())
}

pub fn check_callback(page: &str, form: &str) -> Result<Callback> {
    let dest = service(page, PORTAL)?;
    if dest != service(form, PORTAL)? {
        return Err("callback_mismatch");
    }
    Ok(if dest.scheme() == "https" {
        Callback::Https
    } else {
        Callback::NeedsUpgrade
    })
}

// 在 Rust 端等位置稳定，避免后台页面的定时器和 IntersectionObserver 暂停。
pub(crate) async fn target_point(
    element: &chromiumoxide::Element,
) -> Option<chromiumoxide::layout::Point> {
    let mut last = None;
    for _ in 0..20 {
        let value = element
            .call_js_fn(
                r#"function(){
            if (!this.isConnected || !this.getClientRects().length || this.disabled ||
                this.getAttribute('aria-disabled')==='true') return null;
            const box=this.getBoundingClientRect();
            if (box.top<0 || box.bottom>innerHeight || box.left<0 || box.right>innerWidth)
                this.scrollIntoView({block:'center',inline:'nearest',behavior:'instant'});
            const r=this.getBoundingClientRect();
            const x=r.left+r.width/2, y=r.top+r.height/2;
            return this.checkVisibility({checkOpacity:true,checkVisibilityCSS:true}) &&
                r.width>0 && r.height>0 && this.contains(document.elementFromPoint(x,y))
                ? JSON.stringify([x,y]) : null;
        }"#,
                false,
            )
            .await
            .ok()?
            .result
            .value;
        let point = value.and_then(|v| serde_json::from_str::<[f64; 2]>(v.as_str()?).ok());
        if let Some([x, y]) = point
            && point == last
        {
            return Some(chromiumoxide::layout::Point::new(x, y));
        }
        last = point;
        sleep(Duration::from_millis(50)).await;
    }
    None
}

pub async fn visible_vpn(home: &Page) -> Result<chromiumoxide::Element> {
    // 无头也可能有后台标签。只激活本次流程持有的标签，无需桌面焦点。
    home.bring_to_front().await.map_err(|_| "home_failed")?;
    // 仅在服务内记住公开首页的视口和滚动距离。入口还没占位时，用同尺寸的上次位置唤起延迟加载。
    static LAST_SCROLL: std::sync::Mutex<Option<[i32; 3]>> = std::sync::Mutex::new(None);
    let saved = LAST_SCROLL.lock().ok().and_then(|slot| *slot);
    if let Some([width, height, top]) = saved {
        let _ = home
            .evaluate(format!(
                r#"
            if (innerWidth==={width} && innerHeight==={height} && !scrollY &&
                ![...document.querySelectorAll('a[target="_blank"][href*="webvpn.hitwh.edu.cn"]')]
                    .some(a=>a.getClientRects().length)) {{
                window.scrollTo({{top:{top},behavior:'instant'}});
            }}"#
            ))
            .await;
    }
    let mut read_failed = false;
    timeout(Duration::from_secs(6), async {
        loop {
            // 渲染期间 CDP 节点可能失效。只重读链接，不刷新页面或重复点击。
            let links = match home
                .find_elements("a[target='_blank'][href*='webvpn.hitwh.edu.cn']")
                .await
            {
                Ok(links) if !links.is_empty() => links,
                result => {
                    if result.is_err() && !read_failed {
                        println!("VPN_LOOKUP_PENDING");
                        read_failed = true;
                    }
                    if controls_expired(home).await {
                        return Err("no_entry");
                    }
                    sleep(Duration::from_millis(100)).await;
                    continue;
                }
            };
            let dest = crate::vpn_entry(&home.content().await.map_err(|_| "home_unreadable")?)
                .map_err(|_| "check_vpn_entry")?;
            for link in links {
                // 属性中可能省略末尾斜线。按浏览器解析后的绝对 URL 精确核对。
                if link.string_property("href").await.ok().flatten().as_ref() == Some(&dest)
                    && link
                        .inner_text()
                        .await
                        .ok()
                        .flatten()
                        .is_some_and(|s| s.split_whitespace().collect::<String>() == "数据库VPN")
                    && target_point(&link).await.is_some()
                {
                    if let Ok(position) = home
                        .evaluate("[innerWidth,innerHeight,Math.round(scrollY)]")
                        .await
                        && let Ok(view) = position.into_value::<[i32; 3]>()
                        && view[2] > 0
                        && let Ok(mut slot) = LAST_SCROLL.lock()
                    {
                        *slot = Some(view);
                    }
                    return Result::Ok(link);
                }
            }
            if controls_expired(home).await {
                return Err("no_visible_vpn");
            }
            sleep(Duration::from_millis(100)).await;
        }
    })
    .await
    .map_err(|_| {
        if read_failed {
            "no_entry"
        } else {
            "no_visible_vpn"
        }
    })?
}

pub async fn login_page(browser: &Browser) -> Result<Page> {
    let (page, step) = vpn_page(browser, |_| {}).await?;
    if step != VpnStep::Password {
        return Err("login_page_not_expected");
    }
    Ok(page)
}

#[derive(Debug, PartialEq, Eq)]
pub(crate) enum VpnStep {
    Password,
    Verification,
    Portal,
}

fn vpn_step(state: &str, has_password: bool) -> Option<VpnStep> {
    match state {
        // 首次访问也可能短暂经过门户首页，等导航加载后再认定为已有会话。
        "PORTAL_READY" | "APPS_READY" => Some(VpnStep::Portal),
        "WAITING_MFA" | "WAITING_DEVICE_TRUST" => Some(VpnStep::Verification),
        "WAITING_LOGIN" if has_password => Some(VpnStep::Password),
        _ => None,
    }
}

// 只复用启动空白页，已有业务页不改动。CDP 的 new_page(url) 会等整页 load，
// 官网图片较慢时，应在入口真实可用后立即继续。
async fn homepage_vpn(browser: &Browser, address: &str) -> Result<(Page, chromiumoxide::Element)> {
    println!("HOME_OPEN");
    let home = timeout(Duration::from_secs(8), async {
        for page in browser.pages().await.map_err(|_| "browser_closed")? {
            if matches!(
                page.url().await.ok().flatten().as_deref(),
                Some("about:blank" | "chrome://newtab/" | "chrome://new-tab-page/")
            ) {
                return Ok(page);
            }
        }
        browser
            .new_page("about:blank")
            .await
            .map_err(|_| "home_failed")
    })
    .await
    .map_err(|_| "home_tab_timeout")??;
    home.bring_to_front().await.map_err(|_| "home_failed")?;
    println!("HOME_NAVIGATE");
    let navigate = home.goto(address.to_owned());
    let ready = async {
        loop {
            if home.url().await.ok().flatten().as_deref()==Some(address)
                && home.evaluate(r#"document.querySelector('a[target="_blank"][href*="webvpn.hitwh.edu.cn"]') !== null"#)
                    .await.is_ok_and(|v| v.into_value::<bool>().ok()==Some(true)) {
                break;
            }
            sleep(Duration::from_millis(150)).await;
        }
    };
    let link = timeout(Duration::from_secs(20), async {
        tokio::select! {
            result=navigate => match result {
                Ok(_) => {}
                Err(chromiumoxide::error::CdpError::ChromeMessage(code))
                    if code.starts_with("net::ERR_CERT_") && address == HOME => {
                        continue_academic_certificate(&home).await?;
                    }
                Err(_) => return Err("home_failed"),
            },
            _=ready => {}
        }
        if home.url().await.ok().flatten().as_deref() != Some(address) {
            return Err("check_home");
        }
        println!("HOME_CONFIRMED");
        let link = visible_vpn(&home).await?;
        if home.url().await.ok().flatten().as_deref() != Some(address) {
            return Err("check_home");
        }
        Ok(link)
    })
    .await
    .map_err(|_| "home_timeout")??;
    Ok((home, link))
}

// 仅用于公开入口的独立只读检查。没有 Cookie、登录凭据或自动重定向。
async fn http_vpn_link(url: &str) -> Result<String> {
    let client = reqwest::Client::builder()
        .redirect(reqwest::redirect::Policy::none())
        .timeout(Duration::from_secs(8))
        .build()
        .map_err(|_| "client_failed")?;
    let mut response = client.get(url).send().await.map_err(|_| "home_failed")?;
    match response.status().as_u16() {
        200 => {}
        429 => return Err("school_rate_limited"),
        _ => return Err("school_unavailable"),
    }
    let mut body = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|_| "home_unreadable")? {
        if body.len() + chunk.len() > 2 * 1024 * 1024 {
            return Err("home_oversize");
        }
        body.extend_from_slice(&chunk);
    }
    crate::vpn_entry(std::str::from_utf8(&body).map_err(|_| "home_unreadable")?)
        .map_err(|_| "check_vpn_entry")
}

pub async fn check_http_homepage() -> Result<()> {
    http_vpn_link(HOME).await?;
    println!("HTTP_VPN_LINK_VERIFIED");
    Ok(())
}

// 仅检查公开入口，不点击、不进入认证或教务系统。
pub async fn check_homepage(browser: &Browser) -> Result<()> {
    homepage_vpn(browser, HOME).await?;
    println!("VPN_VISIBLE");
    Ok(())
}

async fn click_vpn(home: &Page, link: &chromiumoxide::Element) -> Result<()> {
    let point = link
        .clickable_point()
        .await
        .map_err(|_| "vpn_position_failed")?;
    // 复核实际派发点，防止迟到的图片或悬浮层改变点击目标。
    let hit = format!(
        r#"function() {{
        return this.href==='https://webvpn.hitwh.edu.cn/' && this.target==='_blank' &&
            this.checkVisibility({{checkOpacity:true,checkVisibilityCSS:true}}) &&
            this.contains(document.elementFromPoint({},{}));
    }}"#,
        point.x, point.y
    );
    if !link
        .call_js_fn(hit, false)
        .await
        .is_ok_and(|r| r.result.value.and_then(|v| v.as_bool()) == Some(true))
    {
        return Err("vpn_position_failed");
    }
    // 新标签可能已打开而点击回执仍未到。只派发一次，以目标页确认结果。
    if !matches!(
        timeout(Duration::from_secs(3), home.click(point)).await,
        Ok(Ok(_))
    ) {
        println!("VPN_CLICK_UNCONFIRMED");
    } else {
        println!("VPN_CLICK_SENT");
    }
    Ok(())
}

// 导航等待与控件等待分开。用当前文档的 loadEventEnd，跳转重置，检查下一组控件不重新计时。
async fn controls_expired(page: &Page) -> bool {
    page.evaluate(r#"(() => {
        const nav = performance.getEntriesByType('navigation')[0];
        return document.readyState === 'complete' && performance.now() - (nav?.loadEventEnd || 0) >= 2000;
    })()"#).await.is_ok_and(|r| r.into_value::<bool>().unwrap_or(false))
}

// 仅在已核实的统一认证页调用，验证码和设备信任由 observe 优先识别。
async fn login_form(page: &Page) -> Result<bool> {
    let visible = page
        .evaluate(
            r#"[...document.querySelectorAll('input[type=password]')].some(e =>
        e.getClientRects().length && !e.disabled && getComputedStyle(e).visibility === 'visible')"#,
        )
        .await
        .is_ok_and(|r| r.into_value::<bool>().unwrap_or(false));
    if !visible && controls_expired(page).await {
        return Err("login_form_unavailable");
    }
    Ok(visible)
}

pub(crate) async fn vpn_page(
    browser: &Browser,
    progress: impl Fn(&'static str),
) -> Result<(Page, VpnStep)> {
    progress("homepage");
    let (home, link) = homepage_vpn(browser, HOME).await?;
    let old = browser.pages().await.map_err(|_| "browser_closed")?;
    println!("VPN_VISIBLE");
    click_vpn(&home, &link).await?;
    // 只观察这次点击打开的新标签，重定向由浏览器处理。
    let mut activated = None;
    let mut previous = None;
    let mut last_path = String::new();
    progress("vpn");
    timeout(Duration::from_secs(12), async {
        loop {
            for page in browser.pages().await.map_err(|_| "browser_closed")? {
                if old.iter().any(|p| p.target_id() == page.target_id()) {
                    continue;
                }
                if activated.as_ref() != Some(page.target_id()) {
                    page.bring_to_front().await.map_err(|_| "browser_closed")?;
                    activated = Some(page.target_id().clone());
                }
                let state = match observe_navigation(&page, Some(&mut last_path)).await {
                    Err("navigation_pending") => continue,
                    result => result?,
                };
                // 只记录固定阶段与主文档状态码，不保存地址、Cookie 或页面内容。
                let status = if state == "WAITING_LOGIN" {
                    page.evaluate(
                        "performance.getEntriesByType('navigation')[0]?.responseStatus || 0",
                    )
                    .await
                    .ok()
                    .and_then(|r| r.into_value::<u16>().ok())
                    .unwrap_or(0)
                } else {
                    0
                };
                if previous != Some((state, status)) {
                    println!("VPN_TAB {state}");
                    if state == "WAITING_LOGIN" {
                        progress("form");
                    }
                    if status != 0 {
                        println!("VPN_IDS_STATUS {status}");
                    }
                    previous = Some((state, status));
                }
                if status == 429 {
                    return Err("school_rate_limited");
                }
                if status >= 400 {
                    return Err(if status == 404 {
                        "school_http_404"
                    } else {
                        "school_browser_error"
                    });
                }
                // 仅记录文档是否加载完成以及表单是否可见，不返回地址、页面文字或 Cookie。
                let password = state == "WAITING_LOGIN" && login_form(&page).await?;
                if let Some(step) = vpn_step(state, password) {
                    return Ok((page, step));
                }
            }
            sleep(Duration::from_millis(100)).await;
        }
    })
    .await
    .map_err(|_| "login_page_timeout")?
}

pub struct Layout {
    pub width: u32,
    pub height: u32,
    pub overflow: bool,
    pub reachable: bool,
    pub callback: Result<Callback>,
}

pub async fn inspect(page: &Page) -> Result<Layout> {
    inspect_controls(page, false).await
}

// 人工输入可能耗时数十秒，复查时给临时遮罩和布局变动独立的等待时间。
pub(crate) async fn recheck_login(page: &Page) -> Result<Layout> {
    inspect_controls(page, true).await
}

async fn inspect_controls(page: &Page, after_input: bool) -> Result<Layout> {
    let seconds = if after_input { 2 } else { 12 };
    timeout(Duration::from_secs(seconds), async {
        loop {
            match inspect_once(page).await {
                Err("login_controls_pending" | "layout_unavailable") => (),
                Ok(report) if !report.reachable => (),
                result => return result,
            }
            if !after_input && controls_expired(page).await {
                return Err("login_controls_timeout");
            }
            sleep(Duration::from_millis(100)).await;
        }
    })
    .await
    .map_err(|_| "login_controls_timeout")?
}

async fn inspect_once(page: &Page) -> Result<Layout> {
    // 只取布局和回跳用于检查，不取表单输入值、二维码或整页文本。
    let data=page.evaluate(r#"(() => {
        const user=document.querySelector('input[placeholder="请输入学号/工号"]');
        const pass=document.querySelector('input[type=password][placeholder="请输入密码"]');
        const remember=document.querySelector('input[id=rememberMe][type=checkbox]');
        const submit=[...document.links].find(a=>a.innerText.replace(/\s/g,'')==='登录' && a.getClientRects().length);
        if(!user||!pass||!remember||!submit||!pass.form) return null;
        const within=e=>{
            const r=e.getBoundingClientRect();
            const top=document.elementFromPoint(r.x+r.width/2,r.y+r.height/2);
            return e.checkVisibility({checkOpacity:true,checkVisibilityCSS:true}) && !e.disabled &&
                r.width>0 && r.height>0 && r.x>=0 && r.y>=0 &&
                r.right<=innerWidth && r.bottom<=innerHeight && (e.contains(top)||top?.control===e);
        };
        const root=document.documentElement;
        return [innerWidth,innerHeight,root.scrollWidth>root.clientWidth,
            [user,pass,remember,submit].every(within),location.href,pass.form.action,pass.form.method];
    })()"#).await.map_err(|_| "layout_unavailable")?;
    // Chromiumoxide 会把 JS null 解析成没有 value 的 RemoteObject。
    data.value().ok_or("login_controls_pending")?;
    let (width, height, overflow, reachable, url, action, method) = data
        .into_value::<Option<(u32, u32, bool, bool, String, String, String)>>()
        .map_err(|_| "login_controls_changed")?
        .ok_or("login_controls_pending")?;
    if method != "post" {
        return Err("check_form_method");
    }
    Ok(Layout {
        width,
        height,
        overflow,
        reachable,
        callback: check_callback(&url, &action),
    })
}

#[cfg(test)]
mod navigation_tests {
    use super::*;
    #[tokio::test]
    async fn public_http_check_only_reads_one_anonymous_document() {
        use std::io::{Read, Write};
        let server = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}/", server.local_addr().unwrap());
        let mock = std::thread::spawn(move || {
            let (mut stream, _) = server.accept().unwrap();
            let mut buf = [0; 4096];
            let len = stream.read(&mut buf).unwrap();
            let req = String::from_utf8_lossy(&buf[..len]).to_lowercase();
            assert!(req.starts_with("get / "));
            assert!(!req.contains("cookie:") && !req.contains("authorization:"));
            let body = r#"<a href="https://webvpn.hitwh.edu.cn/">数据库 VPN</a>"#;
            write!(
                stream,
                "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                body.len()
            )
            .unwrap();
        });
        assert_eq!(
            http_vpn_link(&url).await.unwrap(),
            "https://webvpn.hitwh.edu.cn/"
        );
        mock.join().unwrap();
    }

    #[tokio::test]
    #[ignore = "local Chromium only"]
    async fn qr_only_login_requires_a_stable_missing_password_form() {
        if std::env::var_os("YOUPU_CHROMIUM").is_none() {
            return;
        }
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let session = crate::browser::Profile::fresh(&root).open().await.unwrap();
        let page = session.browser().new_page("about:blank").await.unwrap();
        page.set_content(
            r#"<input type="password" hidden><div>哈工大 APP 扫码登录</div>
          <span>国家网络身份认证</span><a>账号激活</a><a>忘记密码？</a>"#,
        )
        .await
        .unwrap();
        // 在离线样例中固定页面时钟，避免并行启动多个 Chrome 时调度延迟影响断言。
        page.evaluate("performance.now = () => (performance.getEntriesByType('navigation')[0]?.loadEventEnd || 0) + 1999")
            .await.unwrap();
        assert_eq!(login_form(&page).await, Ok(false));
        page.evaluate("performance.now = () => (performance.getEntriesByType('navigation')[0]?.loadEventEnd || 0) + 2000")
            .await.unwrap();
        assert_eq!(login_form(&page).await, Err("login_form_unavailable"));
        page.evaluate("document.querySelector('input').hidden=false")
            .await
            .unwrap();
        assert_eq!(login_form(&page).await, Ok(true));
        assert_eq!(inspect(&page).await.err(), Some("login_controls_timeout"));
        session.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn vpn_does_not_mistake_an_intermediate_redirect_for_a_session() {
        assert_eq!(vpn_step("PORTAL_ARRIVED", false), None);
        assert_eq!(vpn_step("PORTAL_READY", false), Some(VpnStep::Portal));
        assert_eq!(vpn_step("WAITING_LOGIN", false), None);
        assert_eq!(vpn_step("WAITING_LOGIN", true), Some(VpnStep::Password));
        assert_eq!(vpn_step("WAITING_MFA", true), Some(VpnStep::Verification));
        assert_eq!(vpn_step("CHECK_ORIGIN", true), None);
    }

    #[test]
    fn portal_log_only_exposes_route_names() {
        for scheme in ["http", "https"] {
            let root = format!("{scheme}://i.hitwh.edu.cn/mhsy/");
            for (suffix, shown) in [
                (
                    "mobile/index2.html?ticket=secret#private",
                    "mobile/index2.html",
                ),
                ("index;jsessionid=secret", "index"),
                ("profile/123456789", "profile/[redacted]"),
                ("token/secret", "[redacted]"),
                ("index%0Aprivate", "[redacted]"),
                ("ST-123456-private", "[redacted]"),
            ] {
                assert_eq!(
                    portal_log_path(&format!("{root}{suffix}")),
                    Some(format!("/mhsy/{shown}"))
                );
            }
        }
        for other in [
            "https://i.hitwh.edu.cn/common/casLogin?ticket=secret",
            "https://i.hitwh.edu.cn.invalid/mhsy/index",
            "https://other@i.hitwh.edu.cn/mhsy/index",
            "http://i.hitwh.edu.cn:8080/mhsy/index",
            "https://ids.hit.edu.cn/mhsy/index",
        ] {
            assert_eq!(portal_log_path(other), None);
        }
    }

    #[test]
    fn only_academic_hosts_can_continue_native_certificate_warning() {
        let error = "chrome-error://chromewebdata/";
        let target = "https://jwts.hitwh.edu.cn/loginCAS";
        assert!(academic_certificate_page(error, Some(target)));
        assert!(!academic_certificate_page(target, Some(target)));
        assert!(!academic_certificate_page(error, None));
        let compose = include_str!("../../../../infra/linux/https.yaml");
        let expected = serde_json::json!({"HttpAllowlist": ACADEMIC_HOSTS});
        assert!(compose.contains(&format!("content: '{expected}'")));
        for host in ACADEMIC_HOSTS {
            assert!(academic_certificate_page(
                error,
                Some(&format!("https://{host}/"))
            ));
        }
        for other in [
            "https://other.hitwh.edu.cn/",
            "https://ids.hit.edu.cn.invalid/",
            "http://jwts.hitwh.edu.cn/",
            "https://jwts.hitwh.edu.cn:8443/",
            "https://other@jwts.hitwh.edu.cn/",
            "https://jwts.hitwh.edu.cn.invalid/",
        ] {
            assert!(!academic_certificate_page(error, Some(other)));
        }
    }

    #[test]
    fn academic_tab_accepts_either_school_protocol_only() {
        for scheme in ["http", "https"] {
            assert!(academic_tab(&format!("{scheme}://jwts.hitwh.edu.cn/")));
        }
        assert!(!academic_tab("https://jwts.hitwh.edu.cn.invalid/"));
        assert!(!academic_tab("https://jwts.hitwh.edu.cn@other.invalid/"));
    }

    #[tokio::test]
    #[ignore = "local Chromium only"]
    async fn login_click_rechecks_controls_after_student_input() {
        if std::env::var_os("YOUPU_CHROMIUM").is_none() {
            return;
        }
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let session = crate::browser::Profile::fresh(&root).open().await.unwrap();
        let page = session.browser().new_page("about:blank").await.unwrap();
        page.set_content(r#"<form method="post">
          <input placeholder="请输入学号/工号"><input type="password" placeholder="请输入密码">
          <input type="checkbox" id="rememberMe"><a href="about:blank">登录</a></form>
          <div id="overlay" style="position:fixed;inset:0"></div>
          <script>
          performance.now=()=>(performance.getEntriesByType('navigation')[0]?.loadEventEnd||0)+43000;
          </script>"#).await.unwrap();
        assert!(controls_expired(&page).await);
        page.evaluate("setTimeout(()=>document.getElementById('overlay').remove(),250);true")
            .await
            .unwrap();
        let checked = recheck_login(&page).await;
        session.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
        let layout = checked.unwrap();
        assert!(layout.reachable);
        assert!(layout.callback.is_err(), "离线页不能通过回跳检查");
    }

    #[tokio::test]
    #[ignore = "local Chromium only"]
    async fn unattended_vpn_does_not_depend_on_page_timers() {
        if std::env::var_os("YOUPU_CHROMIUM").is_none() {
            return;
        }
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let session = crate::browser::Profile::fresh(&root)
            .launch_mobile(false)
            .await
            .unwrap();
        let page = session.browser().new_page("about:blank").await.unwrap();
        page.set_content(
            r#"<a target="_blank" href="https://webvpn.hitwh.edu.cn/">数据库 VPN</a>
          <script>
            window.setTimeout=()=>0;
            window.clicks=0;
            document.links[0].onclick=e=>{e.preventDefault();if(e.isTrusted) clicks++};
          </script>"#,
        )
        .await
        .unwrap();
        let _other = session.browser().new_page("about:blank").await.unwrap();
        let result = timeout(Duration::from_secs(2), async {
            let link = visible_vpn(&page).await?;
            click_vpn(&page, &link).await?;
            page.evaluate("window.clicks")
                .await
                .map_err(|_| "page")?
                .into_value::<i32>()
                .map_err(|_| "clicks")
        })
        .await;
        session.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
        assert_eq!(result.unwrap(), Ok(1));
    }

    #[tokio::test]
    #[ignore = "local Chromium only"]
    async fn unattended_hover_opens_delayed_academic_target_once() {
        if std::env::var_os("YOUPU_CHROMIUM").is_none() {
            return;
        }
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let session = crate::browser::Profile::fresh(&root)
            .launch_mobile(false)
            .await
            .unwrap();
        let page = session.browser().new_page("about:blank").await.unwrap();
        page.set_content(r#"<div style="height:4000px"></div>
          <ul><li><div>新教务平台</div><div id="launch" style="width:160px;height:70px">
          悬停打开<div id="yyckdz" hidden>进入</div></div></li></ul>
          <script>
          window.IntersectionObserver=class{observe(){}};
          window.clicks=0;
          const target=document.getElementById('yyckdz');
          document.getElementById('launch').onmouseenter=()=>setTimeout(()=>target.hidden=false,150);
          target.onclick=e=>{if(e.isTrusted) clicks++};
          </script>"#).await.unwrap();
        let outcome = click_academic_app(&page).await;
        let clicks = page
            .evaluate("window.clicks")
            .await
            .unwrap()
            .into_value::<u32>()
            .unwrap();
        session.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
        assert_eq!(outcome, Ok(()));
        assert_eq!(clicks, 1);
    }

    #[tokio::test]
    #[ignore = "local Chromium only"]
    async fn unattended_jwts_reports_browser_warning_instead_of_missing_link() {
        if std::env::var_os("YOUPU_CHROMIUM").is_none() {
            return;
        }
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let session = crate::browser::Profile::fresh(&root).open().await.unwrap();
        for (code, expected) in [
            ("NET::ERR_CERT_AUTHORITY_INVALID", "school_tls_error"),
            ("ERR_HTTPS_ONLY", "school_https_warning"),
            ("ERR_EMPTY_RESPONSE", "jwts_browser_error"),
            ("ERR_ADDRESS_UNREACHABLE", "jwts_browser_error"),
            ("ERR_CONNECTION_RESET", "jwts_connection_reset"),
            ("ERR_CONNECTION_CLOSED", "jwts_connection_closed"),
            ("ERR_CONNECTION_TIMED_OUT", "school_network_timeout"),
            ("ERR_NAME_NOT_RESOLVED", "school_dns_error"),
        ] {
            let tab = session.browser().new_page("about:blank").await.unwrap();
            tab.set_content(format!(r#"<body class="ssl"><main id="main-frame-error"><div id="error-code">{code}</div></main></body>"#)).await.unwrap();
            let error = timeout(Duration::from_secs(2), student_tab(tab))
                .await
                .unwrap()
                .err();
            assert_eq!(error, Some(expected));
        }
        session.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
    }

    #[tokio::test]
    #[ignore = "local Chromium only"]
    async fn portal_app_link_on_mobile_requires_one_visible_tile_and_navigation() {
        if std::env::var_os("YOUPU_CHROMIUM").is_none() {
            return;
        }
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let session = crate::browser::Profile::fresh(&root).open().await.unwrap();
        let tab = session.browser().new_page("about:blank").await.unwrap();
        let point = APP_POINT.replace("location.pathname", "'/mhsy/fixture'");
        let nav = "<div>首页</div><div>服务</div><div>应用</div><div>我的</div>";
        let tile = r#"<div onclick="window.taps++"><div>新教务平台</div></div>"#;
        for (html, expected) in [
            (format!("{nav}{tile}"), true),
            (format!("{nav}{tile}<div hidden>{tile}</div>"), true),
            (format!("{nav}{tile}{tile}"), false),
            (format!("{nav}<div hidden>{tile}</div>"), false),
            (tile.to_owned(), false),
        ] {
            tab.set_content(html).await.unwrap();
            tab.evaluate("window.taps=0").await.unwrap();
            let http = tab
                .evaluate(point.replace("location.origin", "'http://i.hitwh.edu.cn'"))
                .await
                .unwrap()
                .into_value::<(f64, f64, bool)>()
                .ok();
            let hit = tab
                .evaluate(point.replace("location.origin", "'https://i.hitwh.edu.cn'"))
                .await
                .unwrap()
                .into_value::<(f64, f64, bool)>()
                .ok();
            assert_eq!(http, hit);
            assert_eq!(hit.is_some(), expected);
            assert!(
                tab.evaluate(APP_POINT)
                    .await
                    .unwrap()
                    .into_value::<(f64, f64, bool)>()
                    .is_err()
            );
            if let Some((x, y, direct)) = hit {
                assert!(direct);
                tab.click(chromiumoxide::layout::Point::new(x, y))
                    .await
                    .unwrap();
                assert_eq!(
                    tab.evaluate("window.taps")
                        .await
                        .unwrap()
                        .into_value::<u32>()
                        .unwrap(),
                    1
                );
            }
        }
        session.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
    }

    #[tokio::test]
    #[ignore = "local Chromium only"]
    async fn portal_app_link_does_not_require_the_service_menu() {
        if std::env::var_os("YOUPU_CHROMIUM").is_none() {
            return;
        }
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let session = crate::browser::Profile::fresh(&root).open().await.unwrap();
        let tab = session.browser().new_page("about:blank").await.unwrap();
        let script = OBSERVE.replace(
            "location.origin+location.pathname",
            "'https://i.hitwh.edu.cn/mhsy/index'",
        );
        for (html, expected) in [
            ("<a hidden>应用</a>", "PORTAL_ARRIVED"),
            ("<a>应 用</a>", "PORTAL_READY"),
            ("<a><span hidden>菜单</span>应 用</a>", "PORTAL_READY"),
            ("<a>应用</a><a>应用</a>", "PORTAL_ARRIVED"),
            ("<div>应用</div>", "PORTAL_ARRIVED"),
        ] {
            tab.set_content(html).await.unwrap();
            let (url, mfa, trust, nav) = tab
                .evaluate(script.as_str())
                .await
                .unwrap()
                .into_value::<(String, bool, bool, bool)>()
                .unwrap();
            assert_eq!(classify(&url, mfa, trust, nav), expected);
            let point = APP_POINT
                .replace("location.origin", "'https://i.hitwh.edu.cn'")
                .replace("location.pathname", "'/mhsy/index'");
            assert_eq!(
                tab.evaluate(point)
                    .await
                    .unwrap()
                    .into_value::<(f64, f64, bool)>()
                    .is_ok_and(|(_, _, tile)| !tile),
                expected == "PORTAL_READY"
            );
            assert!(
                tab.evaluate(APP_POINT)
                    .await
                    .unwrap()
                    .into_value::<(f64, f64, bool)>()
                    .is_err()
            );
            assert_eq!(
                classify("https://other.invalid/mhsy/index", mfa, trust, nav),
                "CHECK_ORIGIN"
            );
        }
        session.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
    }

    #[tokio::test]
    #[ignore = "local Chromium only"]
    async fn jwts_login_distinguishes_click_from_existing_student_page() {
        if std::env::var_os("YOUPU_CHROMIUM").is_none() {
            return;
        }
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let session = crate::browser::Profile::fresh(&root).open().await.unwrap();
        let tab = session.browser().new_page("about:blank").await.unwrap();
        tab.set_content(r#"<base href="https://jwts.hitwh.edu.cn/">
            <a href="/loginCAS">统一身份认证登录</a>
            <a href="https://example.invalid/loginCAS">统一身份认证登录</a>
            <script>
            window.clicks=0;
            document.addEventListener("click",e=>{
                e.preventDefault(); clicks++;
                document.body.insertAdjacentHTML("beforeend",'<div>学生</div><a href="/profile" target="form">个人信息</a><iframe name="form"></iframe>');
            });
            </script>"#).await.unwrap();
        let run = async |script: &str| {
            tab.evaluate(script.to_owned())
                .await
                .unwrap()
                .into_value::<String>()
                .unwrap()
        };
        let unknown = run(JWTS_LOGIN).await;
        let fixture = JWTS_LOGIN.replace("location.origin", "new URL(document.baseURI).origin");
        let click = run(&fixture).await;
        let restored = run(&fixture).await;
        let count = tab
            .evaluate("window.clicks")
            .await
            .unwrap()
            .into_value::<u32>()
            .unwrap();
        session.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
        assert_eq!(unknown, "waiting");
        assert_eq!(click, "clicked");
        assert_eq!(restored, "student");
        assert_eq!(count, 1);
    }

    #[tokio::test]
    #[ignore = "local Chromium only"]
    async fn delayed_https_warning_is_not_a_login_or_generic_error() {
        if std::env::var_os("YOUPU_CHROMIUM").is_none() {
            return;
        }
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let session = crate::browser::Profile::fresh(&root).open().await.unwrap();
        let tab = session.browser().new_page("about:blank").await.unwrap();
        tab.set_content(r#"<body class="neterror"><div id="heading"></div>
          <button onclick="window.clicks++">继续访问网站</button>
          <script>window.clicks=0;setTimeout(()=>document.getElementById('heading').textContent='此网站不支持安全连接',150)</script>"#).await.unwrap();
        let result = timeout(Duration::from_secs(2), student_tab(tab.clone())).await;
        let clicks = tab
            .evaluate("window.clicks")
            .await
            .unwrap()
            .into_value::<u32>()
            .unwrap();
        session.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
        assert_eq!(clicks, 0);
        assert_eq!(result.unwrap().err(), Some("school_https_warning"));
    }

    #[tokio::test]
    #[ignore = "local Chromium only"]
    async fn vpn_scroll_once_waits_for_the_button_before_one_click() {
        if std::env::var_os("YOUPU_CHROMIUM").is_none() {
            return;
        }
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let session = crate::browser::Profile::fresh(&root).open().await.unwrap();
        let page = session.browser().new_page("about:blank").await.unwrap();
        page.set_content(
            r#"<div style="height:4000px"></div>
            <a target="_blank" href="https://webvpn.hitwh.edu.cn/"><span>数据库VPN</span></a>
            <div style="height:2000px"></div>
            <script>
            window.moves=0; window.clicks=0; window.finished=false;
            const button=document.querySelector('a');
            button.style.opacity='0';
            addEventListener('scroll',()=>{
                moves++;finished=false;
                setTimeout(()=>button.style.opacity='1',180);
            });
            addEventListener('scrollend',()=>{finished=true});
            document.querySelector('a').onclick=e=>{
                e.preventDefault();
                if(e.isTrusted && finished && button.style.opacity==='1') clicks++;
            };
            </script>"#,
        )
        .await
        .unwrap();
        let start = std::time::Instant::now();
        let link = visible_vpn(&page).await.unwrap();
        click_vpn(&page, &link).await.unwrap();
        println!("VPN_SCROLL_MS {}", start.elapsed().as_millis());
        page.evaluate("document.querySelector('a').style.pointerEvents='none';true")
            .await
            .unwrap();
        assert_eq!(click_vpn(&page, &link).await, Err("vpn_position_failed"));
        let result = page
            .evaluate("[window.moves,window.clicks]")
            .await
            .unwrap()
            .into_value::<[i32; 2]>()
            .unwrap();
        // 同一窗口尺寸，入口直到滚动至上次位置后才会显示。
        let lazy = session.browser().new_page("about:blank").await.unwrap();
        lazy.set_content(r#"<div style="height:4000px"></div>
            <div id="slot"></div><div style="height:2000px"></div>
            <script>addEventListener('scroll',()=>{
                if(scrollY>2500) setTimeout(()=>{
                    document.getElementById('slot').innerHTML='<a target="_blank" href="https://webvpn.hitwh.edu.cn/">数据库VPN</a>';
                },100);
            },{once:true})</script>"#).await.unwrap();
        let restored = visible_vpn(&lazy).await.is_ok();
        session.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
        assert_eq!(result, [1, 1], "一次滚动到位，按钮可见后点击一次");
        assert!(restored, "延迟显示时应复用相同视口上次的距离");
    }

    #[tokio::test]
    #[ignore = "local Chromium and loopback only"]
    async fn homepage_vpn_does_not_wait_for_slow_resources() {
        use std::io::{Read, Write};
        if std::env::var_os("YOUPU_CHROMIUM").is_none() {
            return;
        }
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let browser = crate::browser::Profile::fresh(&root)
            .launch_mobile(false)
            .await
            .unwrap();
        let server = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let address = format!("http://{}/", server.local_addr().unwrap());
        let (done, stop) = std::sync::mpsc::channel();
        let slow = std::thread::spawn(move || {
            server.set_nonblocking(true).unwrap();
            let mut client = loop {
                let Ok((mut client, _)) = server.accept() else {
                    if stop.recv_timeout(Duration::from_millis(25)).is_ok() {
                        return;
                    }
                    continue;
                };
                client.set_nonblocking(false).unwrap();
                client
                    .set_read_timeout(Some(Duration::from_millis(500)))
                    .unwrap();
                let mut request = [0; 1024];
                if client.read(&mut request).unwrap_or(0) > 0 {
                    break client;
                }
            };
            let body = r#"<meta charset="utf-8"><a target="_blank" href="https://webvpn.hitwh.edu.cn/">数据库VPN</a><img src="/slow.png">"#;
            write!(client,"HTTP/1.1 200 OK\r\nContent-Type: text/html;charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",body.len()).unwrap();
            drop(client);
            let _ = stop.recv_timeout(Duration::from_secs(8));
            drop(server);
        });
        let result = timeout(
            Duration::from_secs(5),
            homepage_vpn(browser.browser(), &address),
        )
        .await;
        let _ = done.send(());
        slow.join().unwrap();
        browser.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
        assert!(matches!(result, Ok(Ok(_))), "入口已可见，不能再等图片加载");
    }
}
