//! Monitoring and authenticated operator tools on a separate, host-local listener.
use super::{Channel, Snapshot, Store};
use axum::{
    Json, Router,
    extract::{MatchedPath, Request, State},
    http::header,
    middleware::{self, Next},
    response::{Html, Response},
    routing::get,
};
use chrono::Utc;
use serde::Serialize;
use serde_json::{Value, json};
use std::{
    collections::VecDeque,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};

#[derive(Clone)]
struct Monitor {
    metrics: Arc<Mutex<Metrics>>,
    store: Store,
    snapshot: Arc<Snapshot>,
    started: Instant,
    container: bool,
}

#[derive(Default)]
struct Metrics {
    requests: u64,
    failures: u64,
    duration_us: u128,
    // One count per second and the most recent 20 responses. No URLs or IPs.
    buckets: VecDeque<(i64, u64)>,
    recent: VecDeque<Event>,
}

#[derive(Serialize)]
struct Event {
    time: i64,
    route: String,
    status: u16,
    duration_us: u128,
}

async fn observe(State(m): State<Monitor>, req: Request, next: Next) -> Response {
    let started = Instant::now();
    let route = req
        .extensions()
        .get::<MatchedPath>()
        .map_or("unknown", MatchedPath::as_str)
        .to_owned();
    let response = next.run(req).await;
    let duration_us = started.elapsed().as_micros();
    let status = response.status().as_u16();
    let time = Utc::now().timestamp();
    let mut data = m.metrics.lock().unwrap();
    data.requests += 1;
    data.failures += u64::from(status >= 400);
    data.duration_us += duration_us;
    if let Some((last, count)) = data.buckets.back_mut()
        && *last == time
    {
        *count += 1;
    } else {
        data.buckets.push_back((time, 1));
        if data.buckets.len() > 60 {
            data.buckets.pop_front();
        }
    }
    data.recent.push_front(Event {
        time,
        route,
        status,
        duration_us,
    });
    data.recent.truncate(20);
    response
}

async fn status(State(m): State<Monitor>) -> Json<Value> {
    let mut database = true;
    let mut sources = Vec::new();
    let policies = super::config().ok();
    for c in Channel::ALL {
        let (checked, error) =
            match tokio::time::timeout(Duration::from_secs(1), m.store.attempt(c)).await {
                Ok(Ok(Some((when, reason)))) => (Some(when), reason),
                Ok(Ok(None)) => (None, None),
                _ => {
                    database = false;
                    (None, None)
                }
            };
        let (state, last_success, total) = m.snapshot.status(c);
        let policy = policies.as_ref().and_then(|p| p.sources.get(c.name()));
        let blocked = policy.map_or(Some("未配置此栏目"), |p| p.blocked_reason(Utc::now()));
        let manual = policy.is_some_and(|p| p.manual_only);
        let detail = blocked.unwrap_or_else(|| match error.as_deref() {
            Some("running")
                if checked.is_some_and(|t| Utc::now() - t > chrono::Duration::seconds(15)) =>
            {
                "上次采集中断"
            }
            Some("running") => "采集中",
            Some("timeout") => "请求超时",
            Some("network" | "read") => "网络读取失败",
            Some("restricted") => "来源限制访问",
            Some("rate_limited") => "来源限制频率",
            Some("unrecognized_list") => "未识别到列表条目",
            Some("encoding") => "网页编码异常",
            Some("oversize") => "响应超出大小限制",
            Some("policy_changed" | "expired") => "配置已变更，丢弃结果",
            Some(_) => "来源响应异常",
            None if manual => "仅手动采集",
            None => "按间隔采集",
        });
        sources.push(
            json!({"name":c.name(),"status":state,"last_success":last_success,
            "checked":checked,"items":total,"enabled":blocked.is_none(),"detail":detail}),
        );
    }
    let data = m.metrics.lock().unwrap();
    Json(json!({
        "now":Utc::now().timestamp(),"uptime":m.started.elapsed().as_secs(),
        "version":env!("CARGO_PKG_VERSION"),"container":m.container,
        "database":database,"sources":sources,"config_valid":policies.is_some(),
        "requests":data.requests,"failures":data.failures,
        "mean_us":data.duration_us.checked_div(data.requests.into()),
        "buckets":data.buckets,"recent":data.recent
    }))
}

pub async fn attach(
    routes: Router,
    store: Store,
    snapshot: Arc<Snapshot>,
    container: bool,
) -> std::io::Result<Router> {
    let bind = if container {
        "0.0.0.0:8080"
    } else {
        "127.0.0.1:8080"
    };
    let listener = tokio::net::TcpListener::bind(bind).await?;
    let monitor = Monitor {
        metrics: Default::default(),
        store,
        snapshot,
        started: Instant::now(),
        container,
    };
    let ui = Router::new()
        .route(
            "/",
            get(|| async { Html(include_str!("../monitor/index.html")) }),
        )
        .route(
            "/monitor.css",
            get(|| async {
                (
                    [(header::CONTENT_TYPE, "text/css; charset=utf-8")],
                    include_str!("../monitor/monitor.css"),
                )
            }),
        )
        .route(
            "/monitor.js",
            get(|| async {
                (
                    [(header::CONTENT_TYPE, "text/javascript; charset=utf-8")],
                    include_str!("../monitor/monitor.js"),
                )
            }),
        )
        .route("/status", get(status))
        .with_state(monitor.clone())
        .merge(super::admin::routes(monitor.store.clone()))
        .layer(middleware::map_response(|mut res: Response| async move {
            res.headers_mut()
                .insert(header::CACHE_CONTROL, "no-store".parse().unwrap());
            res.headers_mut().insert(
                header::CONTENT_SECURITY_POLICY,
                "default-src 'self'; frame-ancestors 'none'; base-uri 'none'"
                    .parse()
                    .unwrap(),
            );
            res
        }));
    tokio::spawn(async move {
        if axum::serve(listener, ui).await.is_err() {
            tracing::error!("monitor stopped")
        }
    });
    Ok(routes.layer(middleware::from_fn_with_state(monitor, observe)))
}
