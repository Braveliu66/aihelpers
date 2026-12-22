use campus::Channel;
use sources::{SourceAdapter, Today};

#[test]
fn extracts_only_public_list_metadata_for_its_channel() {
    let html = r#"<div class="list_list_wrap"><div id="wp_news_w10002"><ul>
      <li><span class="news-time2">2026-10-22</span><a href="/2026/1022/c1024a123/page.htm" title="通知示例">通知...</a>
      <div>PRIVATE_TEST_MARKER</div></li>
      <li><span class="news-time2">2026-10-22</span><a href="/2026/1022/c1452a124/page.htm">讲座</a></li>
      <li><span class="news-time2">2026-10-22</span><a href="https://fake.example/2026/1022/c1024a555/page.htm">外站</a></li>
      <li><span class="news-time2">2026-10-22</span><a href="/2026/1022/c1024a555/page.htm?token=x">拒绝</a></li>
      <li><span class="news-time2">2026-10-22</span><a href="/2026/1022/c1024a123/page.htm">重复</a></li></ul></div></div>"#;
    let records = Today(Channel::Notices).parse(html).unwrap();
    assert_eq!(records.len(), 1);
    assert_eq!(records[0].title, "通知示例");
    assert_eq!(records[0].published_on.to_string(), "2026-10-22");
    assert_eq!(Today(Channel::Lectures).parse(html).unwrap().len(), 1);
    assert!(
        Today(Channel::Lectures)
            .parse("<p>仅限校内访问</p>")
            .is_err()
    );
}

#[test]
fn publication_date_comes_from_list_not_article_path() {
    let html = r#"<div class="list_list_wrap"><ul><li><span class="news-time2">2026-10-23</span><a href="/2026/1022/c1024a123/page.htm">通知</a></li></ul></div>"#;
    let rows = Today(Channel::Notices).parse(html).unwrap();
    assert_eq!(rows[0].published_on.to_string(), "2026-10-23");
}

#[test]
fn disabled_source_never_fetches() {
    assert!(sources::plan(Channel::Notices, &Default::default()).is_none());
}
