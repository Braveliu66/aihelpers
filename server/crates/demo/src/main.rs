mod auth;
mod campus;
mod daily;
mod experience;
mod friendship;
mod market;
mod metrics;
mod mobile;
mod school;
mod shares;
use sqlx::PgPool;
#[cfg(test)]
#[path = "tests.rs"]
mod auth_tests;
#[cfg(test)]
mod load;
use axum::{
    Router,
    extract::{DefaultBodyLimit, MatchedPath, Request},
    middleware::{self, Next},
    response::Response,
    routing::{get, post, put},
};
use axum_server::tls_rustls::RustlsConfig;
use std::{net::Ipv4Addr, time::Instant};

async fn monitor(request: Request, next: Next) -> Response {
    let start = Instant::now();
    let method = request.method().clone();
    let route = request.extensions().get::<MatchedPath>().cloned();
    let _guard = metrics::inflight();
    let mut response = next.run(request).await;
    response.headers_mut().insert(
        "cache-control",
        axum::http::HeaderValue::from_static("no-store"),
    );
    if let Some(route) = route {
        metrics::record(route.as_str(), response.status(), start.elapsed());
        println!(
            "{method} {} {} {}ms",
            route.as_str(),
            response.status().as_u16(),
            start.elapsed().as_millis()
        );
    }
    response
}

async fn init(db: &PgPool) -> Result<(), sqlx::Error> {
    youpu_school::sync::init(db)
        .await
        .map_err(|_| sqlx::Error::Protocol("school schema".into()))?;
    market::init(db).await?;
    friendship::init(db).await
}

#[cfg(test)]
fn api(db: PgPool) -> Router {
    api_with_market(db.clone(), market::Market::offline(db))
}

fn api_with_market(db: PgPool, market: market::Market) -> Router {
    let accounts = auth::Accounts::new(db);
    Router::new()
        .route("/api/v1/auth/register", post(auth::register))
        .route("/api/v1/auth/login", post(auth::login))
        .route("/api/v1/auth/refresh", post(auth::refresh))
        .route("/api/v1/auth/school-session", post(auth::school_session))
        .route("/api/v1/auth/logout", post(auth::logout))
        .route("/api/v1/me", get(auth::me))
        .route("/api/v1/ai-daily/latest", get(daily::latest))
        .route(
            "/api/v1/ai-daily/subscription",
            get(daily::subscription).put(daily::subscribe),
        )
        .route("/api/v1/ai-daily/read", put(daily::finish))
        .route("/api/v1/ai-daily/favorites", get(daily::favorites))
        .route(
            "/api/v1/ai-daily/favorites/{item}",
            put(daily::save).delete(daily::remove),
        )
        .route("/api/v1/campus/sources", get(campus::sources))
        .route("/api/v1/campus/job-options", get(campus::job_options))
        .route("/api/v1/campus/articles", get(campus::articles))
        .route("/api/v1/campus/article-versions", get(campus::versions))
        .route("/api/v1/campus/articles/{id}", get(campus::article))
        .route(
            "/api/v1/school/login",
            get(mobile::status).post(mobile::start),
        )
        .route("/api/v1/school/login/verify", post(mobile::verify))
        .route(
            "/api/v1/school/profile/verification",
            get(school::verification).put(school::authorize_verification),
        )
        .route("/api/v1/school/schedule/snapshot", get(school::snapshot))
        .route("/api/v1/school/{section}", get(school::read))
        .route("/api/v1/school/{section}/refresh", post(school::refresh))
        .route("/api/v1/school/jobs/{job}/cancel", post(school::cancel))
        .layer(DefaultBodyLimit::max(2048))
        .merge(shares::routes())
        .merge(experience::routes())
        .with_state(accounts)
        .merge(friendship::routes(market.clone()))
        .merge(market.routes())
        .layer(middleware::from_fn(monitor))
}

#[tokio::main(flavor = "multi_thread", worker_threads = 4)]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let db = PgPool::connect(&std::env::var("DATABASE_URL")?).await?;
    init(&db).await?;
    let probe = cfg!(debug_assertions)
        && std::env::var("YOUPU_USB").as_deref() == Ok("1")
        && std::env::var_os("YOUPU_CHROME_TESTING_ONCE").is_some()
        && std::env::var("YOUPU_SCHOOL_PROBE").as_deref() == Ok("1");
    let market = if probe {
        market::Market::offline(db.clone())
    } else {
        let market = market::Market::start(db.clone()).await?;
        friendship::start(market.clone());
        friendship::worker(db.clone());
        metrics::start(db.clone()).await?;
        // 过期清理独立于来源开关，外部请求仅在显式启用后运行。
        tokio::spawn(youpu_school::campus::run(db.clone()));
        if std::env::var("YOUPU_ACADEMIC_WORKER").as_deref() == Ok("1") {
            tokio::spawn(youpu_school::scheduler::run(db.clone()));
        }
        market
    };
    let usb = std::env::var("YOUPU_USB").as_deref() == Ok("1");
    let dir = std::path::Path::new(if usb {
        ".local/demo-usb"
    } else {
        ".local/demo"
    });
    let host: Ipv4Addr = std::fs::read_to_string(dir.join("public/host.txt"))?
        .trim()
        .parse()?;
    if if usb {
        host != Ipv4Addr::LOCALHOST
    } else {
        !host.is_private()
    } {
        return Err("Expected a private LAN IPv4 address".into());
    }
    let config =
        RustlsConfig::from_pem_file(dir.join("public/server.pem"), dir.join("key.pem")).await?;
    // 与本机已运行的手机服务并存，隔离验收固定使用回环地址。
    let port = if probe && db.connect_options().get_database() == Some("youpu_campus_first_sync") {
        18771
    } else if probe {
        18770
    } else if usb && db.connect_options().get_database() == Some("aihelper_test") {
        18769
    } else {
        18765
    };
    let addr = std::net::SocketAddr::from((host, port));
    println!("Youpu https://{addr}");
    axum_server::tls_rustls::bind_rustls(addr, config)
        .serve(api_with_market(db, market).into_make_service())
        .await?;
    Ok(())
}
