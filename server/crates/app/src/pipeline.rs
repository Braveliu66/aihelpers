use super::*;
use sources::{SourceAdapter, Today};

#[tokio::test]
#[ignore = "requires isolated TEST_DATABASE_URL"]
async fn parsed_lecture_reaches_feed_and_disappears_on_withdrawal() -> Result<()> {
    let url = env::var("TEST_DATABASE_URL")?;
    assert!(url.ends_with("/aihelper_test"));
    let store = Store::connect(&url).await?;
    let c = Channel::Lectures;
    let at =
        Utc::now().max(store.checked(c).await?.unwrap_or_default() + Duration::milliseconds(1));
    let until = at + Duration::hours(1);
    let mut policy = Policy {
        enabled: true,
        evidence: "local-fixture-only".into(),
        allowed_until: Some(until),
        interval_seconds: 60,
        retain_hours: 1,
        ..Default::default()
    };
    let html = format!(
        r#"<div class="list_list_wrap"><ul><li><span class="news-time2">2026-10-22</span><a href="/2026/1022/c1452a{}/page.htm">测试讲座</a></li></ul></div>"#,
        at.timestamp_micros()
    );
    let items = Today(c).parse(&html)?;
    store.commit(c, at, &items, until).await?;
    let snapshot = Arc::new(Snapshot::default());
    refresh(&store, &snapshot, c, &policy).await?;

    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await?;
    let feed = format!("http://{}/api/v1/feed", listener.local_addr()?);
    let routes = api::router(snapshot.clone());
    let server = tokio::spawn(async move { axum::serve(listener, routes).await });
    let client = sources::client()?;
    let before: serde_json::Value =
        serde_json::from_slice(&client.get(&feed).send().await?.bytes().await?)?;
    assert_eq!(before["notices"]["status"], "disabled");
    assert_eq!(before["lectures"]["items"][0]["id"], items[0].id);
    assert_eq!(before["lectures"]["items"][0]["title"], "测试讲座");

    policy.withdrawn.push(items[0].id.clone());
    refresh(&store, &snapshot, c, &policy).await?;
    let after: serde_json::Value =
        serde_json::from_slice(&client.get(&feed).send().await?.bytes().await?)?;
    server.abort();
    assert_eq!(after["lectures"]["total"], 0);
    assert_eq!(after["lectures"]["items"], serde_json::json!([]));
    Ok(())
}
