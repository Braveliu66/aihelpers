use youpu_school::{notice_list, vpn_entry};

#[test]
fn second_login_only_accepts_the_observed_school_route() {
    use youpu_school::entry::academic_login_url;
    let ids =
        "https://ids.hit.edu.cn/authserver/login?service=http%3A%2F%2Fjwts.hitwh.edu.cn%2FloginCAS";
    assert!(academic_login_url(ids).is_ok());
    assert!(academic_login_url(&ids.replace("service=http", "service=https")).is_ok());
    for bad in [
        ids.replace("loginCAS", "other"),
        ids.replace("jwts.hitwh.edu.cn", "jwts.hitwh.edu.cn.invalid"),
        ids.replace("authserver/login", "authserver/other"),
        format!("{ids}&other=test"),
        format!("{ids}%3Fnext%3Dtest"),
        format!("{ids}#other"),
    ] {
        assert!(academic_login_url(&bad).is_err());
    }
}

#[test]
fn jwts_public_entry_must_be_a_single_local_path() {
    use youpu_school::entry::jwts_link;
    let page = r#"<a href="/login">统一身份认证登录</a>"#;
    assert_eq!(
        jwts_link(page).unwrap().as_str(),
        "http://jwts.hitwh.edu.cn/login"
    );
    for href in [
        "//other.invalid/",
        "/login?ticket=x",
        "javascript:void(0)",
        "/login#x",
        "http://else.invalid",
    ] {
        assert!(jwts_link(&page.replace("/login", href)).is_err());
    }
    assert!(jwts_link(&page.repeat(2)).is_err());
}

#[test]
fn only_recognize_mfa_and_portal_on_their_own_origins() {
    use youpu_school::entry::classify;
    let ids = "https://ids.hit.edu.cn/login";
    let portal = "https://i.hitwh.edu.cn/mhsy/index";
    assert_eq!(classify(ids, true, false, false), "WAITING_MFA");
    assert_eq!(classify(ids, true, true, false), "WAITING_DEVICE_TRUST");
    assert_eq!(classify(ids, false, false, true), "WAITING_LOGIN");
    assert_eq!(classify(portal, false, false, false), "PORTAL_ARRIVED");
    assert_eq!(
        classify("https://i.hitwh.edu.cn/mhsy/indexother", false, false, true),
        "NAVIGATING"
    );
    assert_eq!(classify(portal, false, false, true), "PORTAL_READY");
    assert_eq!(
        classify("https://i.hitwh.edu.cn/mhsy/yyzx", false, false, true),
        "APPS_READY"
    );
    let http = "http://i.hitwh.edu.cn/mhsy/index";
    assert_eq!(classify(http, false, false, false), "PORTAL_ARRIVED");
    assert_eq!(classify(http, false, false, true), "PORTAL_READY");
    assert_eq!(
        classify("http://i.hitwh.edu.cn/mhsy/yyzx", false, false, true),
        "APPS_READY"
    );
    assert_eq!(
        classify("http://i.hitwh.edu.cn/common/casLogin", false, false, true),
        "NAVIGATING"
    );
    for bad in [
        "http://ids.hit.edu.cn/login",
        "http://i.hitwh.edu.cn.invalid/mhsy/index",
        "http://i.hitwh.edu.cn:8080/mhsy/index",
        "http://other@i.hitwh.edu.cn/mhsy/index",
        "ftp://i.hitwh.edu.cn/mhsy/index",
    ] {
        assert_eq!(classify(bad, true, true, true), "CHECK_TRANSPORT");
    }
    assert_eq!(
        classify("https://ids.hit.edu.cn.invalid/", true, true, false),
        "CHECK_ORIGIN"
    );
}

#[test]
fn login_requires_matching_portal_in_page_and_form() {
    use youpu_school::entry::{Callback, check_callback};
    let login = "https://ids.hit.edu.cn/login?service=https%3A%2F%2Fi.hitwh.edu.cn%2F";
    assert_eq!(check_callback(login, login), Ok(Callback::Https));
    let insecure = login.replace("service=https", "service=http");
    assert_eq!(
        check_callback(&insecure, &insecure),
        Ok(Callback::NeedsUpgrade)
    );
    assert_eq!(check_callback(login, &insecure), Err("callback_mismatch"));
    for invalid in [
        insecure.replace("i.hitwh.edu.cn", "i.hitwh.edu.cn.invalid"),
        insecure.replace("i.hitwh.edu.cn", "i.hitwh.edu.cn:8080"),
        insecure.replace("i.hitwh.edu.cn", "other@i.hitwh.edu.cn"),
        insecure.replace("service=http", "service=ftp"),
        login.replacen("https:", "http:", 1),
        login.replace("i.hitwh.edu.cn", "i.hitwh.edu.cn.invalid"),
        login.replace("ids.hit.edu.cn", "ids.hit.edu.cn.invalid"),
        format!("{login}&service=http://i.hitwh.edu.cn/"),
        "https://ids.hit.edu.cn/".to_owned(),
    ] {
        assert!(check_callback(&invalid, &invalid).is_err());
        assert!(check_callback(login, &invalid).is_err());
    }
}

#[test]
fn only_the_school_database_vpn_is_accepted() {
    let page = r#"<a href="https://ivpn.hitwh.edu.cn/">VPN</a>
        <a href="https://webvpn.hitwh.edu.cn/"><span>数据库</span> VPN</a>"#;
    assert_eq!(vpn_entry(page).unwrap(), "https://webvpn.hitwh.edu.cn/");
    for href in [
        "http://webvpn.hitwh.edu.cn",
        "https://webvpn.hitwh.edu.cn.example.org/",
        "https://webvpn.hitwh.edu.cn/?secret=1",
        "https://webvpn.hitwh.edu.cn:8001/",
    ] {
        assert!(vpn_entry(&format!(r#"<a href="{href}">数据库VPN</a>"#)).is_err());
    }
}

#[test]
fn public_list_is_deduplicated_and_does_not_collect_private_links() {
    let row = r#"<li><a href="/2026/0101/c1024a123/page.htm" title="示例通知">短标题</a>
                   <span class="news-time2">2026-01-01</span></li>"#;
    let html = format!(r#"<ul class="list_list_wrap">{row}{row}</ul>"#);
    let items = notice_list(&html).unwrap();
    assert_eq!(items.len(), 1);
    assert_eq!(items[0].title, "示例通知");
    assert_eq!(
        items[0].link,
        "https://today.hitwh.edu.cn/2026/0101/c1024a123/page.htm"
    );
    for bad in [
        "",
        "<form>需要登录</form>",
        &html.replace("page.htm", "page.htm?token=bad"),
        &html.replace("c1024", "c1452"),
        &html.replace("/2026/", "https://other.example/2026/"),
    ] {
        assert!(notice_list(bad).is_err());
    }
}
