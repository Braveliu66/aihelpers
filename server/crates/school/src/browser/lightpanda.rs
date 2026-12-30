//! One CDP server per profile. Only the child knows the browser's cookie format.
use super::Result;
use chromiumoxide::{Browser, Handler};
use std::{io::ErrorKind, path::Path, process::Stdio, time::Duration};
use tokio::{
    io::{AsyncBufReadExt, BufReader},
    process::{Child, Command},
    time::timeout,
};

pub(super) const JAR: &str = "lightpanda.json";

pub(super) fn clear(root: &Path) -> Result<()> {
    match std::fs::remove_file(root.join(JAR)) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == ErrorKind::NotFound => Ok(()),
        Err(_) => Err("cookie_clear_failed"),
    }
}

pub(super) async fn start(exe: &Path, root: &Path) -> Result<((Browser, Handler), Child)> {
    let root = std::path::absolute(root).map_err(|_| "profile_unavailable")?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(&root, std::fs::Permissions::from_mode(0o700))
            .map_err(|_| "profile_unavailable")?;
    }
    let jar = root.join(JAR);
    let mut command = Command::new(exe);
    command.arg("serve");
    if jar.try_exists().map_err(|_| "profile_unavailable")? {
        command.arg("--cookie").arg(&jar);
    }
    let mut child = command
        .args([
            "--host",
            "127.0.0.1",
            "--port",
            "0",
            "--cdp-max-connections",
            "1",
            "--locale",
            "zh-CN",
            "--load-resources",
            "iframe",
            "--load-resources",
            "stylesheet",
            "--log-level",
            "fatal",
            "--disable-metrics",
            "--cookie-jar",
        ])
        .arg(&jar)
        .env("LIGHTPANDA_DISABLE_TELEMETRY", "true")
        .kill_on_drop(true)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|_| "browser_launch_failed")?;
    // Let the OS bind an ephemeral port. Never send child output (possibly URLs) to logs.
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
        Browser::connect(format!("ws://127.0.0.1:{port}/"))
            .await
            .map_err(|_| "browser_launch_failed")
    })
    .await
    .map_err(|_| "browser_launch_failed")??;
    Ok((connection, child))
}

// Browser.close is not a Lightpanda server command. SIGTERM flushes its private jar.
pub(super) async fn stop(child: &mut Child) -> Result<()> {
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
        Ok(())
    } else {
        let _ = child.kill().await;
        Err(error)
    }
}

#[cfg(test)]
mod tests {
    use super::super::{Profile, lightpanda_path};
    use chromiumoxide::cdp::browser_protocol::network::{CookieParam, TimeSinceEpoch};

    #[tokio::test]
    #[ignore = "requires Linux Lightpanda in YOUPU_LIGHTPANDA"]
    async fn lightpanda_restores_only_the_same_profile_until_logout() {
        if lightpanda_path().is_none() {
            return;
        }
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
            // Lightpanda omits CDP Cookie.priority. Verify the new export from
            // this process, not a leftover file from the previous session.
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
