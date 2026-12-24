use youpu_school::{notice_list, vpn_entry};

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
