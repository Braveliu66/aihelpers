//! 每次登录独占一个本机 CDP 进程。仅在同一配置内恢复有明确有效期的 Cookie。
use super::Result;
use chromiumoxide::{Browser, Handler, handler::HandlerConfig};
use std::{io::ErrorKind, path::Path, process::Stdio, time::Duration};
use tokio::{
    io::{AsyncBufReadExt, BufReader},
    process::{Child, Command},
    time::timeout,
};

pub(super) const JAR: &str = "lightpanda-persistent.json";
// 旧版导出文件含会话 Cookie，不能作为新进程的输入。
const EXPORT: &str = "lightpanda.json";

pub(super) fn clear(root: &Path) -> Result<()> {
    remove(&root.join(JAR))?;
    remove(&root.join(EXPORT))
}

fn remove(path: &Path) -> Result<()> {
    match std::fs::remove_file(path) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == ErrorKind::NotFound => Ok(()),
        Err(_) => Err("cookie_clear_failed"),
    }
}

fn save_persistent(root: &Path) -> Result<()> {
    let export = root.join(EXPORT);
    let error = "cookie_save_failed";
    let data = std::fs::read(&export).map_err(|_| error)?;
    let mut cookies: Vec<serde_json::Value> = serde_json::from_slice(&data).map_err(|_| error)?;
    let now = std::time::UNIX_EPOCH
        .elapsed()
        .map_err(|_| error)?
        .as_secs_f64();
    cookies.retain(|c| c["expires"].as_f64().is_some_and(|expiry| expiry > now));
    let data = serde_json::to_vec(&cookies).map_err(|_| error)?;
    std::fs::write(&export, data).map_err(|_| error)?;
    std::fs::rename(export, root.join(JAR)).map_err(|_| error)
}

pub(super) async fn start(exe: &Path, root: &Path) -> Result<((Browser, Handler), Child)> {
    if !exe.is_absolute() {
        return Err("browser_not_found");
    }
    let root = std::path::absolute(root).map_err(|_| "profile_unavailable")?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(&root, std::fs::Permissions::from_mode(0o700))
            .map_err(|_| "profile_unavailable")?;
    }
    let jar = root.join(JAR);
    let export = root.join(EXPORT);
    remove(&export)?;
    let mut command = Command::new(exe);
    command.arg("serve");
    // Lightpanda 的证书开关作用于整个进程。仅在教务专用进程使用，并将 HTTPS 请求限于原策略的站点。
    let academic_policy = crate::entry::academic_policy_enabled();
    if academic_policy {
        let rules = root.join("academic-https.txt");
        let mut filters = String::from("|https://\n|wss://\n");
        for host in crate::entry::ACADEMIC_HOSTS {
            filters.push_str(&format!("@@|https://{host}/\n@@|wss://{host}/\n"));
        }
        std::fs::write(&rules, filters).map_err(|_| "profile_unavailable")?;
        command
            .arg("--adblock-lists")
            .arg(rules)
            .arg("--insecure-disable-tls-host-verification");
    }
    if jar.try_exists().map_err(|_| "profile_unavailable")? {
        command.arg("--cookie").arg(&jar);
    }
    let mut child = command
        // 浏览器不需要访问平台数据库和中转服务。
        .env_remove("DATABASE_URL")
        .env_remove("YOUPU_MARKET_KEY")
        .env_remove("YOUPU_MARKET_RELAYS")
        .env_remove("YOUPU_TASK_KEY")
        .env_remove("YOUPU_REDIS_URL")
        .args([
            "--host",
            "127.0.0.1",
            "--port",
            "0",
            "--cdp-max-connections",
            "1",
            "--locale",
            "zh-CN",
            // 保留 Lightpanda 身份，追加与镜像内 Chromium 主版本一致的兼容标记。
            "--user-agent-suffix",
            "Chrome/141.0.0.0",
            "--load-resources",
            "iframe",
            "--load-resources",
            "stylesheet",
            "--log-level",
            "fatal",
            "--disable-metrics",
            "--cookie-jar",
        ])
        .arg(export)
        .env("LIGHTPANDA_DISABLE_TELEMETRY", "true")
        .kill_on_drop(true)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|_| "browser_launch_failed")?;
    // 端口由系统分配。浏览器输出可能含 URL，只读取端口，不转发到日志。
    let mut log = BufReader::new(child.stderr.take().ok_or("browser_launch_failed")?);
    let connection = timeout(Duration::from_secs(15), async {
        let mut line = String::new();
        let port = loop {
            line.clear();
            if log.read_line(&mut line).await.unwrap_or(0) == 0 {
                return Err("browser_launch_failed");
            }
            if let Some((_, rest)) = line.split_once("address=127.0.0.1:")
                && let Some(n) = rest
                    .split_whitespace()
                    .next()
                    .and_then(|s| s.parse::<u16>().ok())
            {
                break n;
            }
        };
        tokio::spawn(async move {
            let _ = tokio::io::copy(&mut log, &mut tokio::io::sink()).await;
        });
        let config = HandlerConfig {
            ignore_https_errors: academic_policy,
            request_timeout: Duration::from_secs(15),
            ..Default::default()
        };
        Browser::connect_with_config(format!("ws://127.0.0.1:{port}/"), config)
            .await
            .map_err(|_| "browser_launch_failed")
    })
    .await
    .map_err(|_| "browser_launch_failed")??;
    Ok((connection, child))
}

// Lightpanda 的 CDP 服务通过 SIGTERM 退出并写回 Cookie，不使用 Browser.close。
pub(super) async fn stop(child: &mut Child, root: &Path) -> Result<()> {
    let error = "browser_shutdown_failed";
    let pid = child.id().ok_or(error)?;
    let result = timeout(Duration::from_secs(5), async {
        let signal = Command::new("/usr/bin/kill")
            .args(["-TERM", &pid.to_string()])
            .stderr(Stdio::null())
            .status()
            .await?;
        if !signal.success() {
            return Ok(false);
        }
        child.wait().await.map(|status| status.success())
    })
    .await;
    if matches!(result, Ok(Ok(true))) {
        save_persistent(root)
    } else {
        let _ = child.kill().await;
        Err(error)
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn session_cookies_and_expired_cookies_are_not_restored() {
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        std::fs::create_dir(&root).unwrap();
        let export = root.join(super::EXPORT);
        std::fs::write(
            &export,
            br#"[{},{"expires":-1},{"expires":1},{"expires":4102444800,"httpOnly":true}]"#,
        )
        .unwrap();
        super::save_persistent(&root).unwrap();
        let saved: serde_json::Value =
            serde_json::from_slice(&std::fs::read(root.join(super::JAR)).unwrap()).unwrap();
        assert_eq!(
            saved,
            serde_json::json!([{"expires":4102444800_u64,"httpOnly":true}])
        );
        assert!(!export.exists());
        assert_eq!(super::save_persistent(&root), Err("cookie_save_failed"));
        std::fs::remove_dir_all(root).unwrap();
    }

    #[cfg(target_os = "linux")]
    #[tokio::test]
    #[ignore = "requires Linux Lightpanda in YOUPU_LIGHTPANDA"]
    async fn lightpanda_restores_only_the_same_profile_until_logout() {
        use super::super::{Profile, lightpanda_path};
        use chromiumoxide::cdp::browser_protocol::network::{CookieParam, TimeSinceEpoch};
        assert!(lightpanda_path().is_some(), "set YOUPU_LIGHTPANDA");
        let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let a = Profile::fresh(&root);
        let b = Profile::fresh(&root);
        a.begin_login().unwrap();
        let session = a.launch_mobile(false).await.unwrap();
        assert!(session.child.is_some());
        let cookie = CookieParam::builder()
            .name("probe")
            .value("mock")
            .domain("fixture.invalid")
            .expires(TimeSinceEpoch::new(2_000_000_000.0))
            .http_only(true)
            .secure(true)
            .build()
            .unwrap();
        session
            .browser()
            .set_cookies(vec![cookie.clone()])
            .await
            .unwrap();
        session.close().await.unwrap();
        a.finish_login(true).unwrap();
        assert!(a.has_mobile_profile());
        assert!(!b.has_mobile_profile());
        // 中途取消时先关进程，确认它确实写回了本次 Cookie，再清理。另一配置保持不变。
        b.begin_login().unwrap();
        let session = b.launch_mobile(false).await.unwrap();
        session.browser().set_cookies(vec![cookie]).await.unwrap();
        session.close().await.unwrap();
        assert!(b.has_mobile_profile());
        b.finish_login(false).unwrap();
        assert!(!b.has_mobile_profile());
        assert!(!b.login_pending().unwrap());
        for (profile, expected) in [(&b, false), (&a, true), (&a, false)] {
            profile.begin_login().unwrap();
            let session = profile.launch_mobile(false).await.unwrap();
            // Lightpanda 的 CDP 未返回 Cookie.priority。直接检查新进程导出的文件。
            if expected {
                super::clear(&profile.root).unwrap();
            }
            session.close().await.unwrap();
            let cookies: Vec<serde_json::Value> =
                serde_json::from_slice(&std::fs::read(profile.root.join(super::JAR)).unwrap())
                    .unwrap();
            assert_eq!(cookies.len(), usize::from(expected));
            assert!(
                cookies
                    .iter()
                    .all(|c| c["name"] == "probe" && c["secure"] == true && c["httpOnly"] == true)
            );
            profile.finish_login(true).unwrap();
            if expected {
                profile.logout().unwrap();
                assert!(!profile.has_mobile_profile());
            }
        }
        a.begin_login().unwrap();
        let mut session = a.launch_mobile(false).await.unwrap();
        session.reset_after_wrong_password().await.unwrap();
        session.close().await.unwrap();
        a.finish_login(false).unwrap();
        assert!(!a.has_mobile_profile());
        std::fs::remove_dir_all(root).unwrap();
    }
}
