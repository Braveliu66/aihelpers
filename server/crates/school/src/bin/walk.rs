//! 仅本人在校方窗口输入凭据，不从命令行接收。
use std::{path::Path, time::Duration};
use tokio::time::sleep;
use youpu_school::mfa::{Method, Verification};
use youpu_school::{browser::Profile, entry};

#[tokio::main(flavor = "current_thread")]
async fn main() -> Result<(), &'static str> {
    let mut args = std::env::args_os().skip(1).collect::<Vec<_>>();
    if matches!(args.as_slice(), [flag] if flag=="--http-home") {
        return entry::check_http_homepage().await;
    }
    if matches!(args.as_slice(), [flag] if flag=="--home") {
        let profile = Profile::fresh(Path::new(".local/school-walk"));
        let session = profile.launch_mobile(false).await?;
        let result = entry::check_homepage(session.browser()).await;
        session.close().await?;
        return result;
    }
    let login_mode = args.first().is_some_and(|s| s == "--login");
    let grades = login_mode && args.last().is_some_and(|s| s == "--grades");
    let inventory = login_mode && args.last().is_some_and(|s| s == "--inventory");
    if grades || inventory {
        args.pop();
    }
    let (visible, login, method) = match args.as_slice() {
        [] => (false, false, None),
        [flag] if flag == "--visible" => (true, false, None),
        [flag] if flag == "--login" => (true, true, None),
        [flag, mode] if flag == "--login" && mode == "sms" => (true, true, Some(Method::Sms)),
        [flag, mode] if flag == "--login" && mode == "app" => (true, true, Some(Method::App)),
        [flag] if flag == "--inspect-jwts" => return entry::inspect_jwts().await.map(|_| ()),
        _ => {
            return Err(
                "usage: walk [--http-home|--home|--visible|--login [sms|app] [--grades|--inventory]|--inspect-jwts]",
            );
        }
    };
    let profile = Profile::fresh(Path::new(".local/school-walk"));
    let session = match profile.launch_walk(visible).await {
        Ok(session) => session,
        Err(reason) => {
            profile.finish_walk(false)?;
            return Err(reason);
        }
    };
    let browser = session.browser();
    let mut logged_in = false;
    let walk = async {
        if !browser
            .get_cookies()
            .await
            .map_err(|_| "cookie_check_failed")?
            .is_empty()
        {
            return Err("unexpected_cookies");
        }
        println!("EMPTY_PROFILE");
        let page = entry::login_page(browser).await?;
        println!("LOGIN_PAGE_HTTPS");
        let report = entry::inspect(&page).await?;
        println!(
            "VIEWPORT {}x{} overflow={} controls_reachable={}",
            report.width, report.height, report.overflow, report.reachable
        );
        report.callback?;
        if report.overflow || !report.reachable {
            return Err("check_layout");
        }
        if visible {
            if login {
                page.bring_to_front().await.map_err(|_| "focus_failed")?;
                entry::remember(&page).await?;
                println!("READY_FOR_PERSONAL_LOGIN");
            } else {
                println!("INSPECTION_ONLY");
            }
            let mut last = "";
            let mut verification = Verification::new(method);
            for _ in 0..900 {
                sleep(Duration::from_secs(1)).await;
                if !browser
                    .pages()
                    .await
                    .is_ok_and(|pages| pages.iter().any(|p| p.target_id() == page.target_id()))
                {
                    return if login {
                        Err("login_tab_closed")
                    } else {
                        Ok(())
                    };
                }
                if login && let Ok(state) = entry::observe(&page).await {
                    if state != last {
                        println!("{state}");
                        last = state;
                    }
                    if let Some(action) = verification.advance(&page, state).await? {
                        println!("{action}");
                    }
                    if state == "PORTAL_READY" {
                        let tab = entry::academic_login(browser, &page).await?;
                        logged_in = true;
                        let result = if grades {
                            entry::open_grade_query(&tab).await.map(|_| ())
                        } else if inventory {
                            youpu_school::inventory::inspect(&tab).await
                        } else {
                            Ok(())
                        };
                        if let Err(reason) = result {
                            println!("JWTS_CHECK {reason}");
                        }
                        // 保留本次已验证的门户供联合走查，不重发凭据或验证码。
                        println!("JWTS_INSPECTION");
                        for _ in 0..900 {
                            sleep(Duration::from_secs(1)).await;
                            if !browser.pages().await.is_ok_and(|tabs| {
                                tabs.iter().any(|p| p.target_id() == page.target_id())
                            }) {
                                break;
                            }
                        }
                        return result;
                    }
                }
            }
            if login {
                return Err("portal_not_confirmed");
            }
        }
        Ok(())
    };
    let outcome = tokio::select! {
        result = walk => result,
        _ = tokio::signal::ctrl_c() => Err("walk_cancelled"),
    };
    // 查询是否成功和是否登录成功分开。登录后即便取消查询也保留该配置。
    let closed = session.close().await;
    let keep = logged_in
        && closed.is_ok()
        && !matches!(
            outcome,
            Err("walk_cancelled" | "browser_closed" | "login_tab_closed")
        );
    profile.finish_walk(keep)?;
    if keep {
        println!("PROFILE_RETAINED")
    } else {
        println!("COOKIES_CLEARED")
    }
    closed?;
    outcome
}
