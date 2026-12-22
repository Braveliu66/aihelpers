use api::{Snapshot, router};
use axum::{
    body::{Body, to_bytes},
    http::Request,
};
use std::sync::Arc;
use tower::ServiceExt;

#[tokio::test]
async fn one_source_can_expire_without_poisoning_the_other_or_reusing_an_old_etag() {
    use campus::{Channel, Section, Status};
    let cache = Arc::new(Snapshot::default());
    let app = router(cache.clone());
    let head = || Section {
        status: Status::Current,
        ..Default::default()
    };
    cache.publish(Channel::Notices, head(), None);
    cache.publish(Channel::Lectures, head(), None);
    let request = || Request::get("/api/v1/feed");
    let first = app
        .clone()
        .oneshot(request().body(Body::empty()).unwrap())
        .await
        .unwrap();
    let etag = first.headers()["etag"].clone();
    let conditional = || {
        request()
            .header("If-None-Match", etag.clone())
            .body(Body::empty())
            .unwrap()
    };
    assert_eq!(
        app.clone().oneshot(conditional()).await.unwrap().status(),
        304
    );
    cache.publish(Channel::Lectures, head(), Some(chrono::Utc::now()));
    let second = app.oneshot(conditional()).await.unwrap();
    assert_eq!(second.status(), 200);
    let json: serde_json::Value =
        serde_json::from_slice(&to_bytes(second.into_body(), 8192).await.unwrap()).unwrap();
    assert_eq!(json["lectures"]["status"], "disabled");
    assert_eq!(json["notices"]["status"], "current");
}

#[tokio::test]
async fn disabled_by_default_and_pagination_validated() {
    let app = router(Arc::new(Snapshot::default()));
    for (url, expected) in [
        ("/health", 200),
        ("/api/v1/feed", 200),
        ("/api/v1/notices?page=0", 400),
        ("/api/v1/lectures?size=101", 400),
        ("/api/v1/lectures", 200),
        ("/api/v1/refresh", 404),
    ] {
        let response = app
            .clone()
            .oneshot(Request::get(url).body(Body::empty()).unwrap())
            .await
            .unwrap();
        assert_eq!(response.status(), expected);
        if url.ends_with("/feed") {
            let doc: serde_json::Value =
                serde_json::from_slice(&to_bytes(response.into_body(), 8192).await.unwrap())
                    .unwrap();
            assert_eq!(doc["notices"]["status"], "disabled");
            assert!(doc["lectures"]["items"].as_array().unwrap().is_empty());
        }
    }
}
