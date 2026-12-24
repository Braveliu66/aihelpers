use chromiumoxide::cdp::browser_protocol::browser::{PermissionSetting, SetPermissionParams};
use chromiumoxide::handler::viewport::Viewport;
use chromiumoxide::{Browser, BrowserConfig};
use futures_util::StreamExt;
use std::{
    path::{Path, PathBuf},
    time::Duration,
};
use tokio::{task::JoinHandle, time::timeout};
use uuid::Uuid;

// 诊断只返回固定类别。CDP 原始错误可能包含带票据的 URL。
type Result<T> = std::result::Result<T, &'static str>;

#[derive(Clone)]
pub struct Profile {
    root: PathBuf,
    testing_chrome: Option<PathBuf>,
}

#[derive(Clone, Copy)]
enum Mode {
    Offline,
    Walk,
    Mobile,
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

    // 单人联调只允许一次，避免下一台手机接手默认配置的登录态。
    pub(crate) fn chrome_testing(local: &Path, executable: PathBuf) -> Result<Self> {
        static USED: std::sync::OnceLock<()> = std::sync::OnceLock::new();
        USED.set(()).map_err(|_| "profile_already_used")?;
        Ok(Self {
            root: local.join("Google/Chrome for Testing/User Data"),
            testing_chrome: Some(executable),
        })
    }

    pub async fn open(&self) -> Result<Session> {
        self.launch(false).await
    }

    // 仅在独占的 Chromium 进程退出后调用。本人关窗后无法再用 CDP 清理。
    pub fn finish_walk(&self, academic_login_complete: bool) -> Result<()> {
        if academic_login_complete || self.testing_chrome.is_some() {
            return Ok(());
        }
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
        let mut config = BrowserConfig::builder()
            .user_data_dir(std::path::absolute(&self.root).map_err(|_| "profile_unavailable")?)
            .disable_default_args()
            .request_timeout(Duration::from_secs(15));
        if self.testing_chrome.is_some() {
            config = config
                .arg(("profile-directory", "Default"))
                .disable_https_first();
        } else {
            config = config.args([
                "no-first-run",
                "no-default-browser-check",
                "disable-background-networking",
                "disable-sync",
                "disable-save-password-bubble",
                "enable-automation",
            ]);
        }
        config = match mode {
            // 手机登录沿用浏览器的系统代理、证书校验和跳转行为。
            Mode::Mobile => config.respect_https_errors(),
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
        if matches!(mode, Mode::Mobile) && executable.is_none() {
            executable = std::env::var_os("ProgramFiles(x86)")
                .map(|root| PathBuf::from(root).join("Microsoft/Edge/Application/msedge.exe"))
                .filter(|path| path.is_file());
        }
        if let Some(exe) = executable {
            // Edge 兼容层重启进程后，驱动会把原进程退出当作启动失败。
            if exe.ends_with("msedge.exe") {
                config = config.arg("edge-skip-compat-layer-relaunch");
            }
            config = config.chrome_executable(exe);
        }
        if visible && self.testing_chrome.is_none() {
            config = config.arg("start-maximized");
        }
        // 可见窗口和弹出的新标签跟随系统 DPI，避免默认 800×600 视口裁切正文。
        config = if visible {
            config.with_head().viewport(None)
        } else {
            let (width, height) = (2520, 1680);
            config
                .new_headless_mode()
                .window_size(width, height)
                .viewport(Viewport {
                    width,
                    height,
                    is_landscape: true,
                    ..Default::default()
                })
        };
        let (browser, mut events) =
            Browser::launch(config.build().map_err(|_| "browser_not_found")?)
                .await
                .map_err(|_| "browser_launch_failed")?;
        let pump = tokio::spawn(async move { while let Some(Ok(_)) = events.next().await {} });
        let session = Session {
            browser,
            pump,
            profile: self.clone(),
            visible,
            mode,
        };
        session
            .browser
            .execute(SetPermissionParams::new(
                "geolocation",
                PermissionSetting::Denied,
            ))
            .await
            .map_err(|_| "permission_failed")?;
        Ok(session)
    }
}

pub struct Session {
    browser: Browser,
    pump: JoinHandle<()>,
    profile: Profile,
    visible: bool,
    mode: Mode,
}

impl Session {
    pub fn browser(&self) -> &Browser {
        &self.browser
    }

    async fn stop(&mut self) -> Result<()> {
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

    #[test]
    fn chrome_testing_uses_default_profile_and_preserves_cookies_on_failure() {
        let local = std::env::temp_dir().join(Uuid::new_v4().to_string());
        let root = local.join("Google/Chrome for Testing/User Data");
        let network = root.join("Default/Network");
        std::fs::create_dir_all(&network).unwrap();
        let cookies = network.join("Cookies");
        std::fs::write(&cookies, b"fixture").unwrap();
        let profile = Profile::chrome_testing(&local, local.join("chrome.exe")).unwrap();
        assert_eq!(profile.root, root);
        assert!(Profile::chrome_testing(&local, local.join("chrome.exe")).is_err());
        profile.finish_walk(false).unwrap();
        assert_eq!(std::fs::read(&cookies).unwrap(), b"fixture");
        std::fs::remove_dir_all(local).unwrap();
    }
}
