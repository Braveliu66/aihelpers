use youpu_school::browser::Profile;

#[tokio::test]
#[ignore = "requires local Chromium"]
async fn walkthrough_tabs_open_http_without_prompt() {
    use chromiumoxide::cdp::browser_protocol::browser::GetBrowserCommandLineParams;
    use std::io::{BufRead, BufReader, Write};
    let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
    let mobile = Profile::fresh(&root).launch_mobile(false).await.unwrap();
    let args = mobile
        .browser()
        .execute(GetBrowserCommandLineParams::default())
        .await
        .unwrap()
        .result
        .arguments;
    assert!(!args.iter().any(|arg| {
        arg.contains("HttpsUpgrades")
            || arg.starts_with("--proxy-")
            || arg == "--no-proxy-server"
            || arg.starts_with("--ignore-certificate-errors")
    }));
    let session = Profile::fresh(&root).launch_walk(false).await.unwrap();
    for browser in [mobile.browser(), session.browser(), session.browser()] {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}/", listener.local_addr().unwrap());
        let server = std::thread::spawn(move || {
            loop {
                let (mut socket, _) = listener.accept().unwrap();
                socket
                    .set_read_timeout(Some(std::time::Duration::from_millis(500)))
                    .unwrap();
                let mut lines = BufReader::new(&socket).lines();
                // Chromium 预连接可能在发送请求前就关闭。
                let Some(Ok(first)) = lines.next() else {
                    continue;
                };
                assert!(first.starts_with("GET / "));
                for line in lines {
                    if line.unwrap().is_empty() {
                        break;
                    }
                }
                socket.write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 17\r\nConnection: close\r\n\r\n<title>OK</title>").unwrap();
                break;
            }
        });
        let page = tokio::time::timeout(std::time::Duration::from_secs(10), browser.new_page(url))
            .await
            .unwrap()
            .unwrap();
        assert_eq!(page.get_title().await.unwrap().as_deref(), Some("OK"));
        server.join().unwrap();
    }
    mobile.close().await.unwrap();
    session.close().await.unwrap();
    std::fs::remove_dir_all(root).unwrap();
}

#[tokio::test]
#[ignore = "requires a local Chromium executable in YOUPU_CHROMIUM"]
async fn login_tab_blocks_plaintext_before_sending() {
    use std::{io::ErrorKind, net::TcpListener, time::Duration};
    let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
    let session = Profile::fresh(&root).open().await.unwrap();
    let page = session.browser().new_page("about:blank").await.unwrap();
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    listener.set_nonblocking(true).unwrap();
    let url = format!("http://{}/", listener.local_addr().unwrap());
    let _ = tokio::time::timeout(Duration::from_secs(2), page.goto(url)).await;
    let sent = listener.accept();
    session.close().await.unwrap();
    std::fs::remove_dir_all(root).unwrap();
    assert_eq!(sent.unwrap_err().kind(), ErrorKind::WouldBlock);
}

#[tokio::test]
#[ignore = "visible desktop required"]
async fn visible_tabs_follow_the_native_window() {
    let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
    let profile = Profile::fresh(&root);
    let session = profile.launch_walk(true).await.unwrap();
    for _ in 0..2 {
        let page = session.browser().new_page("about:blank").await.unwrap();
        let [inner, available] = page
            .evaluate("[innerWidth,screen.availWidth]")
            .await
            .unwrap()
            .into_value::<[u32; 2]>()
            .unwrap();
        assert!(
            inner.abs_diff(available) < 50,
            "inner={inner} available={available}"
        );
    }
    use chromiumoxide::cdp::browser_protocol::network::{CookieParam, TimeSinceEpoch};
    let cookie = |name: &str| {
        CookieParam::builder()
            .name(name)
            .value("offline")
            .domain("identity.fixture.invalid")
            .path("/")
            .secure(true)
            .http_only(true)
            .expires(TimeSinceEpoch::new(2_000_000_000.0))
            .build()
            .unwrap()
    };
    session
        .browser()
        .set_cookies(vec![cookie("from_visible")])
        .await
        .unwrap();
    session.close().await.unwrap();
    profile.finish_walk(true).unwrap();
    let hidden = profile.launch_walk(false).await.unwrap();
    assert!(
        hidden
            .browser()
            .get_cookies()
            .await
            .unwrap()
            .iter()
            .any(|c| c.name == "from_visible" && c.secure && c.http_only && !c.session)
    );
    hidden
        .browser()
        .set_cookies(vec![cookie("from_headless")])
        .await
        .unwrap();
    hidden.close().await.unwrap();
    profile.finish_walk(true).unwrap();
    let visible = profile.launch_walk(true).await.unwrap();
    let restored = visible.browser().get_cookies().await.unwrap();
    for name in ["from_visible", "from_headless"] {
        assert!(
            restored
                .iter()
                .any(|c| c.name == name && c.secure && c.http_only && !c.session)
        );
    }
    visible.close().await.unwrap();
    std::fs::remove_dir_all(root).unwrap();
}

#[tokio::test]
#[ignore = "requires a local Chromium executable in YOUPU_CHROMIUM"]
async fn ordinary_profiles_are_isolated_and_wrong_password_resets_only_one() {
    let root = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
    let a = Profile::fresh(&root);
    let b = Profile::fresh(&root);
    let first = a.open().await.unwrap();
    assert!(!first.browser().is_incognito());
    assert!(first.browser().get_cookies().await.unwrap().is_empty());
    let blank = first.browser().new_page("about:blank").await.unwrap();
    // 首页和 VPN 新标签均应报告同一桌面屏幕，不能叠加驱动的触摸模拟。
    let second = first.browser().new_page("about:blank").await.unwrap();
    let mut height = 0;
    for page in [&second, &blank] {
        let [w, h, sw, sh, touch, coarse] = page
            .evaluate("[innerWidth,innerHeight,screen.width,screen.height,navigator.maxTouchPoints,Number(matchMedia('(pointer:coarse)').matches)]")
            .await
            .unwrap()
            .into_value::<[u32; 6]>()
            .unwrap();
        assert_eq!([sw, sh, coarse], [1680, 1120, 0]);
        // Windows 触摸屏会报告真实硬件。采集容器无触摸设备。
        if cfg!(target_os = "linux") {
            assert_eq!(touch, 0);
        }
        assert!(w.abs_diff(sw) < 50 && (900..=sh).contains(&h), "{w}×{h}");
        height = h;
    }
    second.close().await.unwrap();
    blank
        .set_content(
            r#"<a hidden target="_blank" href="https://webvpn.hitwh.edu.cn/">数据库VPN</a>
        <div style="height:4000px"></div>
        <a target="_blank" href="https://webvpn.hitwh.edu.cn/"><span>数据库VPN</span></a>"#,
        )
        .await
        .unwrap();
    let vpn = youpu_school::entry::visible_vpn(&blank).await.unwrap();
    let center = vpn.clickable_point().await.unwrap();
    assert!(center.y > 0. && center.y < f64::from(height));
    assert!(
        blank
            .evaluate("scrollY > 0")
            .await
            .unwrap()
            .into_value::<bool>()
            .unwrap()
    );
    // 首次执行检查时表单尚未就绪。
    blank.evaluate(
            r#"setTimeout(() => document.body.innerHTML = `<form method="post"><input placeholder="请输入学号/工号">
      <input type="password" placeholder="请输入密码"><input type="checkbox" id="rememberMe">
      <a href="about:blank">登 录</a></form>`, 250); true"#,
        )
        .await
        .unwrap();
    let report = youpu_school::entry::inspect(&blank).await.unwrap();
    assert!(report.reachable && !report.overflow);
    assert_eq!(report.callback, Err("unexpected_login_origin"));
    // 离线检查首次/续登共用的校方勾选逻辑，包括表单序列化及重复调用。
    assert!(youpu_school::entry::remember(&blank).await.is_err());
    blank.evaluate("document.querySelector('#rememberMe').name='rememberMe'; window.checks=0; document.querySelector('#rememberMe').onclick=()=>window.checks++;true").await.unwrap();
    let remember = include_str!("../src/remember.js").replace("https://ids.hit.edu.cn", "null");
    for _ in 0..2 {
        assert!(
            blank
                .evaluate(remember.clone())
                .await
                .unwrap()
                .into_value::<bool>()
                .unwrap()
        );
    }
    assert_eq!(
        blank
            .evaluate("window.checks")
            .await
            .unwrap()
            .into_value::<u32>()
            .unwrap(),
        1
    );
    blank
        .evaluate("document.querySelector('#rememberMe').disabled=true;true")
        .await
        .unwrap();
    assert!(
        !blank
            .evaluate(remember)
            .await
            .unwrap()
            .into_value::<bool>()
            .unwrap()
    );
    assert!(youpu_school::entry::open_grade_query(&blank).await.is_err());
    // 即使其他站点复制校方控件，也不能发码或信任设备。
    let mut mfa = youpu_school::mfa::Verification::new(Some(youpu_school::mfa::Method::Sms));
    assert!(mfa.advance(&blank, "WAITING_MFA").await.is_err());
    assert!(mfa.advance(&blank, "WAITING_DEVICE_TRUST").await.is_err());
    // 仅在离线空白标签中检查控件事件，不提交网络请求。
    blank
        .set_content(
            r#"<div id="tab_3"><span>短信验证码</span></div>
        <span>哈工大APP验证码</span><input disabled><input placeholder="请输入">
        <button>获取验证码</button><button>登录</button>
        <p>是否信任此登录设备</p><button>信任此设备</button>"#,
        )
        .await
        .unwrap();
    blank
        .evaluate("window.clicks=0;document.addEventListener('click',()=>window.clicks++);true")
        .await
        .unwrap();
    for (action, expected) in [
        ("sms", true),
        ("send_sms", false),
        ("submit", false),
        ("app", true),
    ] {
        let script = include_str!("../src/mfa.js")
            .replace("https://ids.hit.edu.cn", "null")
            .replace("__ACTION__", action);
        assert_eq!(
            blank
                .evaluate(script)
                .await
                .unwrap()
                .into_value::<bool>()
                .unwrap(),
            expected
        );
    }
    assert_eq!(
        blank
            .evaluate("window.clicks")
            .await
            .unwrap()
            .into_value::<u32>()
            .unwrap(),
        2
    );
    // 同名推荐项没有对应的启动控件。
    blank
        .set_content(
            r#"<ul><li><span>新教务平台</span></li>
        <li><div id="fixture"><div id="yyckdz" hidden></div></div><div>新教务平台</div></li></ul>"#,
        )
        .await
        .unwrap();
    let tile = youpu_school::entry::find_academic_app(&blank)
        .await
        .unwrap();
    assert!(tile.find_element(":scope > [id=yyckdz]").await.is_ok());
    blank.evaluate("document.querySelector('ul').append(document.querySelector('li:last-child').cloneNode(true));true").await.unwrap();
    assert!(
        youpu_school::entry::find_academic_app(&blank)
            .await
            .is_err()
    );
    let cookie = chromiumoxide::cdp::browser_protocol::network::CookieParam::builder()
        .name("probe")
        .value("offline")
        .domain("fixture.invalid")
        .expires(
            chromiumoxide::cdp::browser_protocol::network::TimeSinceEpoch::new(2_000_000_000.0),
        )
        .build()
        .unwrap();
    first
        .browser()
        .set_cookies(vec![cookie.clone()])
        .await
        .unwrap();
    first.close().await.unwrap();
    let other = b.open().await.unwrap();
    assert!(other.browser().get_cookies().await.unwrap().is_empty());
    other
        .browser()
        .set_cookies(vec![cookie.clone()])
        .await
        .unwrap();
    other.close().await.unwrap();
    let mut first = a.open().await.unwrap();
    // Chromium 的新标签页可能额外写入浏览器服务 Cookie。只统计测试域。
    assert_eq!(
        first
            .browser()
            .get_cookies()
            .await
            .unwrap()
            .iter()
            .filter(|c| c.domain == "fixture.invalid")
            .count(),
        1
    );
    first.reset_after_wrong_password().await.unwrap();
    assert!(first.browser().get_cookies().await.unwrap().is_empty());
    first.browser().set_cookies(vec![cookie]).await.unwrap();
    first.close().await.unwrap();
    // 用户已经关窗，CDP 不可用，未完成登录的持久 Cookie 仍须清掉。
    a.finish_walk(false).unwrap();
    a.finish_walk(false).unwrap();
    let reopened = a.open().await.unwrap();
    assert!(
        !reopened
            .browser()
            .get_cookies()
            .await
            .unwrap()
            .iter()
            .any(|c| c.domain == "fixture.invalid")
    );
    reopened.close().await.unwrap();
    // 登录成功以后，后续页面解析或查询失败不应清除该身份 Cookie。
    b.finish_walk(true).unwrap();
    let other = b.open().await.unwrap();
    assert_eq!(
        other
            .browser()
            .get_cookies()
            .await
            .unwrap()
            .iter()
            .filter(|c| c.domain == "fixture.invalid")
            .count(),
        1
    );
    other.close().await.unwrap();
    std::fs::remove_dir_all(root).unwrap();
}
