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
pub async fn start(pool: PgPool, container: bool) -> std::io::Result<()> {
    let Ok(key) = std::fs::read_to_string(".local/admin/scrape") else {
        return Ok(());
    };
    if key.trim().len() < 32 {
        return Ok(());
    }
    // Compose gives only the private network an "api" alias.
    let host = if !container {
        "127.0.0.1"
    } else if std::env::var("YOUPU_METRICS_HOST").as_deref() == Ok("api") {
        "api"
    } else {
        "0.0.0.0"
    };
    let Ok(listener) = tokio::net::TcpListener::bind((host, 18768)).await else {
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
            if container {
                process_metrics(&mut data);
            }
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

// 管理容器与业务容器 PID 隔离，业务进程仅向已鉴权的采集器导出自身数据。
fn process_metrics(data: &mut String) {
    use std::{fmt::Write, sync::Mutex};
    use sysinfo::{Pid, ProcessesToUpdate, System};
    static SYSTEM: LazyLock<Mutex<System>> = LazyLock::new(|| {
        let mut sys = System::new();
        sys.refresh_cpu_all();
        Mutex::new(sys)
    });
    let Ok(mut sys) = SYSTEM.lock() else { return };
    let pid = Pid::from_u32(std::process::id());
    sys.refresh_processes(ProcessesToUpdate::Some(&[pid]), true);
    if let Some(process) = sys.process(pid) {
        let cpu = process.cpu_usage() / sys.cpus().len().max(1) as f32;
        let _ = writeln!(
            data,
            "youpu_api_cpu {cpu}\nyoupu_api_memory {}\nyoupu_api_uptime {}",
            process.memory(),
            process.run_time()
        );
    }
}
