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

pub async fn open_academic_app(browser: &Browser, page: &Page) -> Result<Page> {
    let state = observe(page).await?;
    if state == "PORTAL_READY" {
        let links = page
            .find_xpaths("//a[normalize-space(.)='应用']")
            .await
            .map_err(|_| "apps_unavailable")?;
        let [link] = links.as_slice() else {
            return Err("check_app_navigation");
        };
        // 导航可能先于 CDP 返回点击回执。只点击一次，用目标列表验收。
        let _ = timeout(Duration::from_secs(3), link.click()).await;
    } else if state != "APPS_READY" {
        return Err("portal_not_confirmed");
    }
    let app = timeout(Duration::from_secs(8), async {
        loop {
            match find_academic_app(page).await {
                // Chromium 在 XPath 暂无匹配时也可能返回查询区间错误。
                Err("app_missing" | "apps_unavailable") => sleep(Duration::from_millis(250)).await,
                result => return result,
            }
        }
    })
    .await
    .map_err(|_| "app_missing")??;
    app.hover().await.map_err(|_| "app_hover_failed")?;
    let target = app
        .find_element(":scope > [id=yyckdz]")
        .await
        .map_err(|_| "app_target_missing")?;
    let old = browser.pages().await.map_err(|_| "browser_closed")?;
    let _ = timeout(Duration::from_secs(3), target.click()).await;
    timeout(Duration::from_secs(10), async {
        loop {
            for tab in browser.pages().await.map_err(|_| "browser_closed")? {
                if old.iter().any(|p| p.target_id() == tab.target_id()) {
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
                if academic_tab(&info.url) && info.opener_id.as_ref() == Some(page.target_id()) {
                    println!("JWTS_PUBLIC_TAB");
                    return Ok(tab);
                }
            }
            sleep(Duration::from_millis(250)).await;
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
    for i in 0..40 {
        sleep(Duration::from_millis(300)).await;
        match observe(&page).await {
            Ok("PORTAL_READY") => return Ok(page),
            Ok("WAITING_LOGIN") if i >= 6 && remember(&page).await.is_ok() => {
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

async fn student_tab(tab: Page) -> Result<Page> {
    timeout(Duration::from_secs(15), async {
        loop {
            let clicked = tab.evaluate(r#"(() => {
                if (!['https://jwts.hitwh.edu.cn','http://jwts.hitwh.edu.cn'].includes(location.origin)) return false;
                if (document.body?.innerText.includes('个人信息') &&
                    [...document.links].some(e=>e.innerText.trim()==='学分绩查询'))return true;
                const links = [...document.links].filter(e => e.getClientRects().length &&
                    e.innerText.trim()==='统一身份认证登录' &&
                    ['https://jwts.hitwh.edu.cn','http://jwts.hitwh.edu.cn'].includes(e.origin) &&
                    e.pathname==='/loginCAS' && !e.username && !e.password);
                if (links.length !== 1) return false;
                links[0].click();
                return true;
            })()"#).await;
            let Ok(clicked)=clicked else {break Result::Ok(())};
            if clicked.into_value::<bool>().map_err(|_|"jwts_click_unconfirmed")? {return Result::Ok(())}
            sleep(Duration::from_millis(400)).await;
        }
    }).await.map_err(|_|"jwts_login_link_missing")??;
    println!("JWTS_SSO_START");
    for _ in 0..40 {
        sleep(Duration::from_millis(500)).await;
        let Ok(result) = tab.evaluate(r#"(() => {
        if (location.protocol === 'chrome-error:') return 'JWTS_BROWSER_ERROR';
        if (location.origin === 'https://ids.hit.edu.cn') return 'JWTS_AT_IDS';
        if (!['https://jwts.hitwh.edu.cn','http://jwts.hitwh.edu.cn'].includes(location.origin)) return 'JWTS_UNCONFIRMED';
        const links = [...document.links].filter(e => e.getClientRects().length && e.innerText.trim()==='学分绩查询');
        const student=document.body?.innerText.includes('学生') && document.body.innerText.includes('个人信息');
        return student && links.length===1 && links[0].origin===location.origin &&
            [...document.querySelectorAll('iframe')].some(f=>f.name && f.name===links[0].target)
            ? 'JWTS_GRADE_LINK_VISIBLE' : 'JWTS_CHECK_STUDENT_PAGE';
    })()"#).await else {continue};
        let result = result
            .into_value::<String>()
            .map_err(|_| "jwts_inspection_failed")?;
        match result.as_str() {
            "JWTS_GRADE_LINK_VISIBLE" => {
                println!("JWTS_GRADE_LINK_VISIBLE");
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
                Err("grade_frame_pending") => sleep(Duration::from_millis(250)).await,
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

pub fn classify(raw: &str, mfa: bool, trust: bool, nav: bool) -> &'static str {
    let Ok(url) = Url::parse(raw) else {
        return "CHECK_ORIGIN";
    };
    if url.scheme() != "https" {
        return "CHECK_TRANSPORT";
    }
    if trusted(&url, IDS) {
        return if trust {
            "WAITING_DEVICE_TRUST"
        } else if mfa {
            "WAITING_MFA"
        } else {
            "WAITING_LOGIN"
        };
    }
    if trusted(&url, PORTAL) {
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
    "CHECK_ORIGIN"
}

// 仅在浏览器内匹配可见结构，不提取账号、验证码或带票据的查询串。
pub async fn observe(page: &Page) -> Result<&'static str> {
    let (url, mfa, trust, nav) = page.evaluate(r#"(() => {
        if (location.protocol === 'chrome-error:') {
            const code = document.querySelector('.error-code, #error-code')?.textContent || '';
            return [/\b404\b/.test(code) ? 'HTTP_404' : 'BROWSER_ERROR', false, false, false];
        }
        const labels = new Set([...document.querySelectorAll('a,button,span,li,p,[role=tab],[role=button]')]
            .filter(e=>e.getClientRects().length && getComputedStyle(e).visibility==='visible')
            .map(e=>e.innerText?.replace(/\s/g,'')));
        return [location.origin+location.pathname,
            (labels.has('哈工大APP验证码')||labels.has('短信验证码')) &&
                [...document.querySelectorAll('input[placeholder="请输入"]')].some(e=>e.getClientRects().length && !e.disabled),
            [...labels].some(t=>t?.startsWith('信任此设备')) || !!document.body?.innerText.replace(/\s/g,'').includes('是否信任此登录设备'),
            ['首页','服务','应用'].every(s=>labels.has(s))];
    })()"#).await.map_err(|_| "navigation_pending")?
        .into_value::<(String,bool,bool,bool)>().map_err(|_| "navigation_pending")?;
    match url.as_str() {
        "HTTP_404" => Err("school_http_404"),
        "BROWSER_ERROR" => Err("school_browser_error"),
        _ => Ok(classify(&url, mfa, trust, nav)),
    }
}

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

pub async fn visible_vpn(home: &Page) -> Result<chromiumoxide::Element> {
    let dest = crate::vpn_entry(&home.content().await.map_err(|_| "home_unreadable")?)
        .map_err(|_| "check_vpn_entry")?;
    timeout(Duration::from_secs(6), async {
            loop {
                let links = home
                    .find_elements("a[target='_blank'][href*='webvpn.hitwh.edu.cn']")
                    .await
                    .map_err(|_| "no_entry")?;
                for link in links {
                    // 属性中可能省略末尾斜线。按浏览器解析后的绝对 URL 精确核对。
                    if link.string_property("href").await.ok().flatten().as_ref() == Some(&dest)
                        && link.inner_text().await.ok().flatten().is_some_and(|s| {
                            s.split_whitespace().collect::<String>() == "数据库VPN"
                        })
                        && link.call_js_fn(r#"function() {
                            if (!this.getClientRects().length) return false;
                            this.scrollIntoView({block:'center',inline:'center',behavior:'instant'});
                            const r=this.getBoundingClientRect();
                            return r.width>0 && r.height>0 && r.top>=0 && r.bottom<=innerHeight &&
                                this.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2));
                        }"#,false).await.is_ok_and(|r|r.result.value.and_then(|v|v.as_bool())==Some(true))
                    {
                        return Result::Ok(link);
                    }
                }
                sleep(Duration::from_millis(300)).await;
            }
        })
        .await
        .map_err(|_| "no_visible_vpn")?
}

pub async fn login_page(browser: &Browser) -> Result<Page> {
    let (page, step) = vpn_page(browser).await?;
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

pub(crate) async fn vpn_page(browser: &Browser) -> Result<(Page, VpnStep)> {
    let home = browser.new_page(HOME).await.map_err(|_| "home_failed")?;
    if home.url().await.ok().flatten().as_deref() != Some(HOME) {
        return Err("check_home");
    }
    let link = visible_vpn(&home).await?;
    let old = browser.pages().await.map_err(|_| "browser_closed")?;
    println!("VPN_VISIBLE");
    let point = link
        .clickable_point()
        .await
        .map_err(|_| "vpn_position_failed")?;
    // 新标签可能已打开而点击回执仍未到。只派发一次，以目标页确认结果。
    if !matches!(
        timeout(Duration::from_secs(3), home.click(point)).await,
        Ok(Ok(_))
    ) {
        println!("VPN_CLICK_UNCONFIRMED");
    }
    // 只观察这次点击打开的新标签，重定向由浏览器处理。
    timeout(Duration::from_secs(25), async {
        loop {
            for page in browser.pages().await.map_err(|_| "browser_closed")? {
                if old.iter().any(|p| p.target_id() == page.target_id()) {
                    continue;
                }
                let state = match observe(&page).await {
                    Err("navigation_pending") => continue,
                    result => result?,
                };
                let password = state == "WAITING_LOGIN"
                    && page
                        .evaluate(r#"[...document.querySelectorAll('input[type=password]')].some(e => e.getClientRects().length && !e.disabled)"#)
                        .await
                        .is_ok_and(|r| r.into_value::<bool>().ok() == Some(true));
                if let Some(step) = vpn_step(state, password) {
                    return Ok((page, step));
                }
            }
            sleep(Duration::from_millis(300)).await;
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
    timeout(Duration::from_secs(25), async {
        loop {
            match inspect_once(page).await {
                Err("login_controls_pending" | "layout_unavailable") => (),
                Ok(report) if !report.reachable => (),
                result => return result,
            }
            sleep(Duration::from_millis(300)).await;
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
            return r.width>0 && r.height>0 && r.x>=0 && r.y>=0 &&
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
    fn academic_tab_accepts_either_school_protocol_only() {
        for scheme in ["http", "https"] {
            assert!(academic_tab(&format!("{scheme}://jwts.hitwh.edu.cn/")));
        }
        assert!(!academic_tab("https://jwts.hitwh.edu.cn.invalid/"));
        assert!(!academic_tab("https://jwts.hitwh.edu.cn@other.invalid/"));
    }
}
