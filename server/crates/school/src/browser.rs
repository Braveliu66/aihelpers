use chromiumoxide::cdp::browser_protocol::browser::{PermissionSetting, SetPermissionParams};
use chromiumoxide::{Browser, BrowserConfig};
use futures_util::StreamExt;
use std::{
    path::{Path, PathBuf},
    time::Duration,
};
use tokio::{task::JoinHandle, time::timeout};
use uuid::Uuid;

mod lightpanda;

pub(crate) fn lightpanda_path() -> Option<PathBuf> {
    std::env::var_os("YOUPU_LIGHTPANDA")
        .filter(|value| !value.is_empty() && cfg!(target_os = "linux"))
        .map(PathBuf::from)
}

// 诊断只返回固定类别。CDP 原始错误可能包含带票据的 URL。
type Result<T> = std::result::Result<T, &'static str>;

#[derive(Clone)]
pub struct Profile {
    root: PathBuf,
    testing_chrome: Option<PathBuf>,
}

pub(crate) struct LoginAttempt<'a> {
    profile: &'a Profile,
    finished: bool,
}

impl LoginAttempt<'_> {
    pub(crate) fn finish(mut self, keep: bool) -> Result<()> {
        self.profile.finish_login(keep)?;
        self.finished = true;
        Ok(())
    }
}

impl Drop for LoginAttempt<'_> {
    fn drop(&mut self) {
        // 租约丢失或任务被取消时，异步收尾可能没有执行。保留未完成标记，防止进程迟写。
        if !self.finished && self.profile.finish_walk(false).is_err() {
            eprintln!("MOBILE_LOGIN cookie_clear_failed");
        }
    }
}

#[derive(Clone, Copy)]
enum Mode {
    Offline,
    Walk,
    Mobile,
}

// Windows 日常手机登录使用已验证的 Playwright 构建，缺失时不换浏览器。
fn daily_chrome() -> Option<PathBuf> {
    let path = PathBuf::from(std::env::var_os("LOCALAPPDATA")?)
        .join("ms-playwright/chromium-1260/chrome-win64/chrome.exe");
    path.is_file().then_some(path)
}

impl Profile {
    pub fn fresh(root: &Path) -> Self {
        Self::for_identity(root, Uuid::new_v4())
    }

    // 只接受服务端已核实关联的配置编号，不使用用户提交的学号作为路径。
    pub fn for_identity(root: &Path, id: Uuid) -> Self {
        Self {
            root: root.join(id.to_string()),
            testing_chrome: None,
        }
    }

    // 单人联调仅替换可执行文件，仍独占本账号、本设备的应用配置。
    pub(crate) fn chrome_testing(root: &Path, id: Uuid, executable: PathBuf) -> Result<Self> {
        static USED: std::sync::OnceLock<()> = std::sync::OnceLock::new();
        USED.set(()).map_err(|_| "profile_already_used")?;
        Ok(Self {
            testing_chrome: Some(executable),
            ..Self::for_identity(root, id)
        })
    }

    pub async fn open(&self) -> Result<Session> {
        self.launch(false).await
    }

    pub(crate) fn has_mobile_profile(&self) -> bool {
        if lightpanda_path().is_some() {
            self.root.join(lightpanda::JAR).is_file()
        } else {
            self.root.join("Default").is_dir()
        }
    }

    // 两种引擎的配置都按设备清理，切换引擎不能恢复已退出设备的登录。
    pub fn finish_walk(&self, academic_login_complete: bool) -> Result<()> {
        if academic_login_complete {
            return Ok(());
        }
        lightpanda::clear(&self.root)?;
        let default = self.root.join("Default");
        for dir in [default.join("Network"), default] {
            for file in ["Cookies", "Cookies-journal", "Cookies-wal", "Cookies-shm"] {
                match std::fs::remove_file(dir.join(file)) {
                    Ok(()) => (),
                    Err(e) if e.kind() == std::io::ErrorKind::NotFound => (),
                    Err(_) => return Err("cookie_clear_failed"),
                }
            }
        }
        Ok(())
    }

    // 进程被强制结束时来不及清理，下一次打开前必须先处理未完成的登录。
    pub(crate) fn login_pending(&self) -> Result<bool> {
        self.root
            .join("login.pending")
            .try_exists()
            .map_err(|_| "profile_unavailable")
    }

    pub(crate) fn finish_logout(&self) -> Result<()> {
        let marker = self.root.join("logout.pending");
        if marker.try_exists().map_err(|_| "profile_unavailable")? {
            self.finish_walk(false)?;
            match std::fs::remove_file(marker) {
                Ok(()) => (),
                Err(e) if e.kind() == std::io::ErrorKind::NotFound => (),
                Err(_) => return Err("cookie_clear_failed"),
            }
        }
        Ok(())
    }

    // 退出可能与浏览器关闭交错。若进程仍在运行，等它释放 Cookie 文件后再清理。
    pub(crate) fn logout(&self) -> Result<()> {
        if self.root.try_exists().map_err(|_| "profile_unavailable")? {
            std::fs::write(self.root.join("logout.pending"), [])
                .map_err(|_| "cookie_clear_failed")?;
            if !self.login_pending()? {
                self.finish_logout()?;
            }
        }
        Ok(())
    }

    pub(crate) fn login_attempt(&self) -> Result<LoginAttempt<'_>> {
        self.begin_login()?;
        Ok(LoginAttempt {
            profile: self,
            finished: false,
        })
    }

    pub(crate) fn begin_login(&self) -> Result<()> {
        self.finish_logout()?;
        if self.login_pending()? {
            self.finish_walk(false)?;
        }
        std::fs::create_dir_all(&self.root).map_err(|_| "profile_unavailable")?;
        std::fs::write(self.root.join("login.pending"), []).map_err(|_| "profile_unavailable")
    }

    pub(crate) fn finish_login(&self, keep: bool) -> Result<()> {
        self.finish_walk(keep)?;
        std::fs::remove_file(self.root.join("login.pending")).map_err(|_| "profile_unavailable")?;
        self.finish_logout()
    }

    pub async fn launch(&self, visible: bool) -> Result<Session> {
        self.start(visible, Mode::Offline).await
    }

    pub async fn launch_walk(&self, visible: bool) -> Result<Session> {
        self.start(visible, Mode::Walk).await
    }

    pub async fn launch_mobile(&self, visible: bool) -> Result<Session> {
        self.start(visible, Mode::Mobile).await
    }

    async fn start(&self, visible: bool, mode: Mode) -> Result<Session> {
        std::fs::create_dir_all(&self.root).map_err(|_| "profile_unavailable")?;
        if matches!(mode, Mode::Mobile)
            && !visible
            && self.testing_chrome.is_none()
            && let Some(path) = lightpanda_path()
        {
            let (browser, child) = lightpanda::start(&path, &self.root).await?;
            return self
                .attach(browser, Some(child), visible, mode, false)
                .await;
        }
        let mut config = BrowserConfig::builder()
            .user_data_dir(std::path::absolute(&self.root).map_err(|_| "profile_unavailable")?)
            .disable_default_args()
            .args([
                "no-first-run",
                "no-default-browser-check",
                "disable-background-networking",
                "disable-sync",
                "disable-save-password-bubble",
                "enable-automation",
            ])
            .request_timeout(Duration::from_secs(15));
        if self.testing_chrome.is_some() {
            config = config
                .arg(("profile-directory", "Default"))
                .disable_https_first();
        }
        // 校方按 Accept-Language 返回登录表单。旧配置会保留首次启动时的英语偏好。
        if matches!(mode, Mode::Mobile | Mode::Walk) {
            config = config.arg(("accept-lang", "zh-CN,zh"));
        }
        config = match mode {
            // 手机登录沿用浏览器的系统代理、证书校验和跳转行为。
            Mode::Mobile => config.respect_https_errors().args([
                "disable-background-timer-throttling",
                "disable-renderer-backgrounding",
                "disable-backgrounding-occluded-windows",
            ]),
            Mode::Walk => config.arg((
                "disable-features",
                "HttpsUpgrades,HttpsFirstBalancedModeAutoEnable",
            )),
            Mode::Offline => config
                .respect_https_errors()
                .arg(("proxy-server", "http=blocked.invalid:80"))
                .arg(("host-resolver-rules", "MAP blocked.invalid ~NOTFOUND"))
                .arg(("proxy-bypass-list", "<-loopback>")),
        };

        let mut executable = self
            .testing_chrome
            .clone()
            .or_else(|| std::env::var_os("YOUPU_CHROMIUM").map(PathBuf::from));
        let daily = cfg!(windows) && matches!(mode, Mode::Mobile) && executable.is_none();
        if daily {
            executable = Some(daily_chrome().ok_or("browser_not_found")?);
        }
        if let Some(exe) = executable {
            // Edge 兼容层重启进程后，驱动会把原进程退出当作启动失败。
            if exe.ends_with("msedge.exe") {
                config = config.arg("edge-skip-compat-layer-relaunch");
            }
            config = config.chrome_executable(exe);
        }
        if visible {
            config = config.arg("start-maximized");
        }
        // 同时设置虚拟屏幕和窗口。单设窗口仍会报告 800×600，驱动的显式视口还会启用触摸模拟。
        config = if visible {
            config.with_head()
        } else {
            config
                .new_headless_mode()
                .arg(("screen-info", "{1680x1120}"))
                .window_size(1680, 1120)
        }
        .viewport(None);
        let connection = Browser::launch(config.build().map_err(|_| "browser_not_found")?)
            .await
            .map_err(|_| "browser_launch_failed")?;
        self.attach(connection, None, visible, mode, daily).await
    }

    async fn attach(
        &self,
        (browser, mut events): (Browser, chromiumoxide::Handler),
        child: Option<tokio::process::Child>,
        visible: bool,
        mode: Mode,
        daily: bool,
    ) -> Result<Session> {
        let pump = tokio::spawn(async move { while let Some(Ok(_)) = events.next().await {} });
        let session = Session {
            browser,
            child,
            pump,
            profile: self.clone(),
            visible,
            mode,
        };
        if daily
            && !session
                .browser
                .version()
                .await
                .is_ok_and(|v| v.product.starts_with("Chrome/161."))
        {
            session.close().await?;
            return Err("browser_version_mismatch");
        }
        session
            .browser
            .execute(SetPermissionParams::new(
                "geolocation",
                PermissionSetting::Denied,
            ))
            .await
            .map_err(|_| "permission_failed")?;
        // Lightpanda 在创建首个标签时才加载 Cookie，官网入口将复用此空白页。
        if session.child.is_some() {
            session
                .browser
                .new_page("about:blank")
                .await
                .map_err(|_| "browser_launch_failed")?;
        }
        Ok(session)
    }
}

pub struct Session {
    browser: Browser,
    child: Option<tokio::process::Child>,
    pump: JoinHandle<()>,
    profile: Profile,
    visible: bool,
    mode: Mode,
}

impl Session {
    pub fn browser(&self) -> &Browser {
        &self.browser
    }

    // 等手机验证码时没有页面操作，也需要响应本人手动关窗。
    pub(crate) async fn disconnected(&self) {
        while !self.pump.is_finished() {
            tokio::time::sleep(Duration::from_millis(250)).await;
        }
    }

    async fn stop(&mut self) -> Result<()> {
        if let Some(child) = self.child.as_mut() {
            return lightpanda::stop(child, &self.profile.root).await;
        }
        if self.browser.try_wait().ok().flatten().is_some() {
            return Ok(());
        }
        let closed = timeout(Duration::from_secs(5), async {
            let _ = self.browser.close().await;
            self.browser.wait().await.map_err(|_| "wait_failed")
        })
        .await;
        if !matches!(closed, Ok(Ok(_))) {
            let _ = self.browser.kill().await;
            return Err("browser_shutdown_failed");
        }
        Ok(())
    }

    pub async fn close(mut self) -> Result<()> {
        self.stop().await
    }

    pub(crate) async fn close_login(mut self, keep: bool) -> Result<()> {
        // Lightpanda 正常关闭会导出 Cookie。放弃本次登录时直接结束其独占进程，不写回。
        if !keep && let Some(child) = self.child.as_mut() {
            return child.kill().await.map_err(|_| "browser_shutdown_failed");
        }
        self.stop().await
    }

    // 只在校方明确提示密码错误时执行，不重发凭据，不用于重置多因子验证。
    pub async fn reset_after_wrong_password(&mut self) -> Result<()> {
        if self.profile.testing_chrome.is_some() {
            return Err("profile_already_used");
        }
        self.browser
            .clear_cookies()
            .await
            .map_err(|_| "cookie_clear_failed")?;
        self.stop().await?;
        if self.child.is_some() {
            lightpanda::clear(&self.profile.root)?;
        }
        *self = self.profile.start(self.visible, self.mode).await?;
        if !self
            .browser
            .get_cookies()
            .await
            .map_err(|_| "cookie_check_failed")?
            .is_empty()
        {
            return Err("cookie_clear_failed");
        }
        Ok(())
    }
}

impl Drop for Session {
    fn drop(&mut self) {
        self.pump.abort();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[cfg(windows)]
    #[tokio::test]
    #[ignore = "requires default Windows Chrome for Testing 161"]
    async fn daily_chrome161_reuses_only_its_own_cookie_until_logout() {
        use chromiumoxide::cdp::browser_protocol::network::{CookieParam, TimeSinceEpoch};
        let Some(chrome) = daily_chrome() else { return };
        if std::env::var_os("YOUPU_CHROMIUM").is_some_and(|exe| Path::new(&exe) != chrome) {
            return;
        }
        let root = std::env::temp_dir().join(Uuid::new_v4().to_string());
        let id = Uuid::new_v4();
        let a = Profile::for_identity(&root, id);
        a.begin_login().unwrap();
        let session = a.launch_mobile(false).await.unwrap();
        let version = session.browser().version().await.unwrap();
        let cookie = CookieParam::builder()
            .name("probe")
            .value("offline")
            .domain("fixture.invalid")
            .expires(TimeSinceEpoch::new(2_000_000_000.0))
            .build()
            .unwrap();
        session.browser().set_cookies(vec![cookie]).await.unwrap();
        session.close().await.unwrap();
        a.finish_login(true).unwrap();
        assert!(
            version.product.starts_with("Chrome/161."),
            "{}",
            version.product
        );
        assert!(!version.user_agent.contains("Edg/"));
        for (profile, expected) in [
            (Profile::fresh(&root), false),
            (Profile::for_identity(&root, id), true),
            (Profile::for_identity(&root, id), false),
        ] {
            profile.begin_login().unwrap();
            let session = profile.launch_mobile(false).await.unwrap();
            let cookies = session.browser().get_cookies().await.unwrap();
            session.close().await.unwrap();
            profile.finish_login(true).unwrap();
            assert_eq!(cookies.iter().any(|c| c.name == "probe"), expected);
            if expected {
                profile.logout().unwrap();
            }
        }
        std::fs::remove_dir_all(root).unwrap();
    }

    #[tokio::test]
    #[ignore = "requires local Chromium"]
    async fn mobile_login_uses_chinese_even_with_a_saved_english_profile() {
        if std::env::var_os("YOUPU_CHROMIUM").is_none() {
            return;
        }
        let root = std::env::temp_dir().join(Uuid::new_v4().to_string());
        let profile = Profile::fresh(&root);
        let default = profile.root.join("Default");
        std::fs::create_dir_all(&default).unwrap();
        std::fs::write(
            default.join("Preferences"),
            r#"{"intl":{"accept_languages":"en-US,en","selected_languages":"en-US,en"}}"#,
        )
        .unwrap();
        let session = profile.launch_mobile(false).await.unwrap();
        let tab = session.browser().new_page("about:blank").await.unwrap();
        let locale = tab
            .evaluate("navigator.language")
            .await
            .unwrap()
            .into_value::<String>()
            .unwrap();
        session.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
        assert_eq!(locale, "zh-CN");
    }

    #[tokio::test]
    #[ignore = "requires local Chromium"]
    async fn closing_browser_during_verification_removes_persistent_cookie() {
        if std::env::var_os("YOUPU_CHROMIUM").is_none() {
            return;
        }
        let root = std::env::temp_dir().join(Uuid::new_v4().to_string());
        let profile = Profile::fresh(&root);
        profile.begin_login().unwrap();
        let mut session = profile.open().await.unwrap();
        use chromiumoxide::cdp::browser_protocol::network::{CookieParam, TimeSinceEpoch};
        let cookie = CookieParam::builder()
            .name("probe")
            .value("offline")
            .domain("fixture.invalid")
            .expires(TimeSinceEpoch::new(2_000_000_000.0))
            .build()
            .unwrap();
        session.browser().set_cookies(vec![cookie]).await.unwrap();
        assert!(
            session
                .browser()
                .get_cookies()
                .await
                .unwrap()
                .iter()
                .any(|c| c.name == "probe")
        );
        let _ = session.browser.close().await;
        timeout(Duration::from_secs(8), session.disconnected())
            .await
            .unwrap();
        session.close().await.unwrap();
        profile.finish_login(false).unwrap();
        let reopened = profile.open().await.unwrap();
        assert!(
            !reopened
                .browser()
                .get_cookies()
                .await
                .unwrap()
                .iter()
                .any(|c| c.name == "probe")
        );
        reopened.close().await.unwrap();
        std::fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn logout_clears_only_the_selected_profile_even_during_shutdown() {
        let root = std::env::temp_dir().join(Uuid::new_v4().to_string());
        let a = Profile::fresh(&root);
        let other = Profile::fresh(&root);
        for profile in [&a, &other] {
            profile.begin_login().unwrap();
            let network = profile.root.join("Default/Network");
            std::fs::create_dir_all(&network).unwrap();
            std::fs::write(network.join("Cookies"), b"fixture").unwrap();
            std::fs::write(profile.root.join(lightpanda::JAR), b"fixture").unwrap();
            profile.finish_login(true).unwrap();
        }
        a.logout().unwrap();
        assert!(!a.root.join(lightpanda::JAR).exists());
        assert!(other.root.join(lightpanda::JAR).exists());
        assert!(!a.root.join("Default/Network/Cookies").exists());
        assert!(other.root.join("Default/Network/Cookies").exists());
        other.begin_login().unwrap();
        other.logout().unwrap();
        other.finish_login(true).unwrap();
        assert!(!other.root.join(lightpanda::JAR).exists());
        assert!(!other.root.join("Default/Network/Cookies").exists());
        other.logout().unwrap();
        std::fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn interrupted_attempt_clears_only_its_own_cookies_before_reopen() {
        let root = std::env::temp_dir().join(Uuid::new_v4().to_string());
        let a = Profile::fresh(&root);
        let other = Profile::fresh(&root);
        for profile in [&a, &other] {
            std::fs::create_dir_all(profile.root.join("Default")).unwrap();
            for file in [lightpanda::JAR, "lightpanda.json", "Default/Cookies"] {
                std::fs::write(profile.root.join(file), b"fixture").unwrap();
            }
        }
        drop(a.login_attempt().unwrap());
        for file in [lightpanda::JAR, "lightpanda.json", "Default/Cookies"] {
            assert!(!a.root.join(file).exists());
            assert!(other.root.join(file).exists());
        }
        assert!(a.login_pending().unwrap());
        // 异常退出的进程可能在稍后写回，重开前仍要复查。
        std::fs::write(a.root.join(lightpanda::JAR), b"late").unwrap();
        let next = a.login_attempt().unwrap();
        assert!(!a.root.join(lightpanda::JAR).exists());
        std::fs::write(a.root.join(lightpanda::JAR), b"confirmed").unwrap();
        next.finish(true).unwrap();
        assert!(a.root.join(lightpanda::JAR).exists());
        assert!(!a.login_pending().unwrap());
        std::fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn unfinished_login_cannot_reuse_cookies_after_restart() {
        let root = std::env::temp_dir().join(Uuid::new_v4().to_string());
        let id = Uuid::new_v4();
        let a = Profile::for_identity(&root, id);
        let b = Profile::fresh(&root);
        for profile in [&a, &b] {
            profile.begin_login().unwrap();
            let network = profile.root.join("Default/Network");
            std::fs::create_dir_all(&network).unwrap();
            for name in ["Cookies", "Cookies-wal", "Cookies-shm", "Cookies-journal"] {
                std::fs::write(network.join(name), b"fixture").unwrap();
            }
            std::fs::write(profile.root.join("lightpanda.json"), b"fixture").unwrap();
            std::fs::write(profile.root.join(lightpanda::JAR), b"fixture").unwrap();
            profile.finish_login(true).unwrap();
        }
        a.begin_login().unwrap();
        assert!(a.root.join("Default/Network/Cookies").exists());
        let reopened = Profile::for_identity(&root, id);
        assert!(reopened.login_pending().unwrap());
        reopened.begin_login().unwrap();
        assert!(!reopened.root.join("lightpanda.json").exists());
        assert!(!reopened.root.join(lightpanda::JAR).exists());
        assert!(b.root.join("lightpanda.json").exists());
        assert_eq!(
            std::fs::read_dir(a.root.join("Default/Network"))
                .unwrap()
                .count(),
            0
        );
        assert!(b.root.join("Default/Network/Cookies").exists());
        reopened.finish_login(false).unwrap();
        assert!(!reopened.login_pending().unwrap());
        std::fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn chrome_testing_uses_isolated_profile_and_clears_cookies_on_failure() {
        let local = std::env::temp_dir().join(Uuid::new_v4().to_string());
        let root = local.join("Google/Chrome for Testing/User Data");
        let network = root.join("Default/Network");
        std::fs::create_dir_all(&network).unwrap();
        let cookies = network.join("Cookies");
        std::fs::write(&cookies, b"fixture").unwrap();
        let id = Uuid::new_v4();
        let profile = Profile::chrome_testing(&local, id, local.join("chrome.exe")).unwrap();
        assert_ne!(profile.root, root, "不能复用 Chrome 默认配置");
        assert!(Profile::chrome_testing(&local, id, local.join("chrome.exe")).is_err());
        let owned = profile.root.join("Default/Network");
        std::fs::create_dir_all(&owned).unwrap();
        std::fs::write(owned.join("Cookies"), b"private").unwrap();
        profile.begin_login().unwrap();
        profile.finish_login(false).unwrap();
        assert!(!owned.join("Cookies").exists());
        assert_eq!(std::fs::read(&cookies).unwrap(), b"fixture");
        std::fs::remove_dir_all(local).unwrap();
    }
}
