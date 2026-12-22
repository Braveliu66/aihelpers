use campus::{Channel, Item};
use chrono::{Duration, Utc};
use storage::Store;

#[tokio::test]
#[ignore = "requires isolated TEST_DATABASE_URL"]
async fn history_and_withdrawal() {
    let url = std::env::var("TEST_DATABASE_URL").unwrap();
    assert!(url.ends_with("/aihelper_test"));
    let store = Store::connect(&url).await.unwrap();
    let channel = Channel::Notices;
    let now = Utc::now()
        .max(store.checked(channel).await.unwrap().unwrap_or_default() + Duration::seconds(61));
    let mut item = sample(now.timestamp_micros());
    let key = item.id.clone();
    let expiry = now + Duration::hours(1);
    assert!(store.reserve(channel, now, 60).await.unwrap());
    assert!(!store.reserve(channel, now, 60).await.unwrap());
    store
        .commit(channel, now, &[item.clone()], expiry)
        .await
        .unwrap();
    store
        .commit(channel, now, &[item.clone()], expiry)
        .await
        .unwrap();
    item.title = "更正".into();
    store
        .commit(channel, now + Duration::seconds(1), &[item], expiry)
        .await
        .unwrap();
    store
        .commit(channel, now, &[sample(now.timestamp_micros())], expiry)
        .await
        .unwrap();
    let rows = store.read(channel, now - Duration::hours(1)).await.unwrap();
    assert_eq!(rows.items.iter().filter(|i| i.id == key).count(), 1);
    assert_eq!(
        rows.items.iter().find(|i| i.id == key).unwrap().title,
        "更正"
    );
    store
        .failed(channel, now + Duration::milliseconds(1500), "timeout")
        .await
        .unwrap();
    let failed = store.read(channel, now - Duration::hours(1)).await.unwrap();
    assert!(failed.status == campus::Status::Failed);
    assert_eq!(failed.last_success, rows.last_success);
    assert_eq!(failed.items[0].id, key);
    store
        .withdraw(channel, std::slice::from_ref(&key))
        .await
        .unwrap();
    store
        .commit(
            channel,
            now + Duration::seconds(2),
            &[sample(now.timestamp_micros())],
            expiry,
        )
        .await
        .unwrap();
    assert!(
        !store
            .read(channel, now - Duration::hours(1))
            .await
            .unwrap()
            .items
            .iter()
            .any(|i| i.id == key)
    );
    let expired = sample(now.timestamp_micros() + 1);
    let expired_id = expired.id.clone();
    store
        .commit(
            channel,
            now + Duration::seconds(3),
            &[expired],
            Utc::now() - Duration::seconds(1),
        )
        .await
        .unwrap();
    assert!(
        !store
            .read(channel, now - Duration::hours(1))
            .await
            .unwrap()
            .items
            .iter()
            .any(|i| i.id == expired_id)
    );
}

fn sample(n: i64) -> Item {
    Item {
        id: format!("notices-{n}"),
        channel: "notices".into(),
        title: "示例".into(),
        published_on: Utc::now().date_naive(),
        publisher: None,
        url: format!("https://today.hitwh.edu.cn/2026/1022/c1024a{n}/page.htm"),
        verified_at: Utc::now(),
    }
}
