//! 只导出路由模板和聚合值，不导出路径参数、令牌或 SQL。
use axum::{
    Router,
    http::{HeaderMap, StatusCode},
    routing::get,
};
use prometheus::{HistogramVec, IntCounterVec, IntGauge, TextEncoder};
use sqlx::PgPool;
use std::{sync::LazyLock, time::Duration};

static REQUESTS: LazyLock<IntCounterVec> = LazyLock::new(|| {
    prometheus::register_int_counter_vec!(
        "youpu_http_total",
        "Completed requests",
        &["route", "status"]
    )
    .unwrap()
});
static LATENCY: LazyLock<HistogramVec> = LazyLock::new(|| {
    prometheus::register_histogram_vec!(
        "youpu_http_seconds",
        "Response latency",
        &["route"],
        vec![
            0.001, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1., 2., 3., 5., 10., 30., 60.
        ]
    )
    .unwrap()
});
static ACTIVE: LazyLock<IntGauge> =
    LazyLock::new(|| prometheus::register_int_gauge!("youpu_inflight", "Active requests").unwrap());
pub struct Guard;
impl Drop for Guard {
    fn drop(&mut self) {
        ACTIVE.dec()
    }
}
pub fn inflight() -> Guard {
    ACTIVE.inc();
    Guard
}
pub fn record(route: &str, code: StatusCode, elapsed: Duration) {
    REQUESTS.with_label_values(&[route, code.as_str()]).inc();
    LATENCY
        .with_label_values(&[route])
        .observe(elapsed.as_secs_f64());
}
pub async fn start(pool: PgPool) -> std::io::Result<()> {
    let Ok(key) = std::fs::read_to_string(".local/admin/scrape") else {
        return Ok(());
    };
    if key.trim().len() < 32 {
        return Ok(());
    }
    let Ok(listener) = tokio::net::TcpListener::bind("127.0.0.1:18768").await else {
        eprintln!("API metrics port unavailable");
        return Ok(());
    };
    let app = Router::new().route(
        "/metrics",
        get(move |headers: HeaderMap| async move {
            if headers.get("authorization").and_then(|x| x.to_str().ok())
                != Some(&format!("Bearer {}", key.trim()))
            {
                return Err(StatusCode::FORBIDDEN);
            }
            let mut data = TextEncoder::new()
                .encode_to_string(&prometheus::gather())
                .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?;
            data.push_str(&format!(
                "youpu_api_pid {}\nyoupu_pool_size {}\nyoupu_pool_idle {}\nyoupu_inflight_now {}\n",
                std::process::id(),
                pool.size(),
                pool.num_idle(),
                ACTIVE.get()
            ));
            Ok(data)
        }),
    );
    tokio::spawn(async move {
        let _ = axum::serve(listener, app).await;
    });
    Ok(())
}
