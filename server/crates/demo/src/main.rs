mod auth;
mod campus;
mod daily;
mod experience;
mod friendship;
mod library;
mod library_web;
mod market;
mod metrics;
mod mobile;
mod notices;
mod paired;
mod school;
mod shares;
use sqlx::PgPool;
#[cfg(test)]
#[path = "tests.rs"]
mod auth_tests;
#[cfg(test)]
mod library_tests;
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

// Only finite JSON reads participate. Always run the handler (including its
// visibility checks) before comparing the exact representation for this viewer.
async fn conditional_content(request: Request, next: Next) -> Response {
    use axum::{
        body::{Body, to_bytes},
        http::{Method, StatusCode, header},
        response::IntoResponse,
    };
    use sha2::{Digest, Sha256};
    let path = request.uri().path();
    if request.method() != Method::GET
        || !(path.starts_with("/api/v1/campus/")
            || matches!(
                path,
                "/api/v1/market/items"
                    | "/api/v1/shares"
                    | "/api/v1/experiences"
                    | "/api/v1/experiences/me"
            )
            || (path.starts_with("/api/v1/shares/") && path.matches('/').count() == 4))
    {
        return next.run(request).await;
    }
    let previous = request.headers().get(header::IF_NONE_MATCH).cloned();
    let response = next.run(request).await;
    if response.status() != StatusCode::OK {
        return response;
    }
    let (mut parts, body) = response.into_parts();
    let Ok(bytes) = to_bytes(body, usize::MAX).await else {
        return StatusCode::INTERNAL_SERVER_ERROR.into_response();
    };
    let tag = format!(r#""{:x}""#, Sha256::digest(&bytes));
    parts.headers.insert(header::ETAG, tag.parse().unwrap());
    if previous
        .as_ref()
        .and_then(|h| h.to_str().ok())
        .is_some_and(|s| {
            s.split(',')
                .map(str::trim)
                .any(|t| t == "*" || t.trim_start_matches("W/") == tag)
        })
    {
        parts.status = StatusCode::NOT_MODIFIED;
        parts.headers.remove(header::CONTENT_LENGTH);
        return Response::from_parts(parts, Body::empty());
    }
    Response::from_parts(parts, Body::from(bytes))
}

async fn monitor(request: Request, next: Next) -> Response {
    let start = Instant::now();
    let method = request.method().clone();
    let route = request.extensions().get::<MatchedPath>().cloned();
    let _guard = metrics::inflight();
    let mut response = next.run(request).await;
    let policy = if response.headers().contains_key("etag") {
        response.headers_mut().append(
            "vary",
            axum::http::HeaderValue::from_static("Authorization"),
        );
        "private, no-cache, must-revalidate"
    } else {
        "no-store"
    };
    response.headers_mut().insert(
        "cache-control",
        axum::http::HeaderValue::from_static(policy),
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
    friendship::init(db).await?;
    let mut tx = db.begin().await?;
    sqlx::query("SELECT pg_advisory_xact_lock(710024)")
        .execute(&mut *tx)
        .await?;
    if !sqlx::query_scalar::<_, bool>(
        "SELECT to_regprocedure('public.youpu_live_change()') IS NOT NULL",
    )
    .fetch_one(&mut *tx)
    .await?
    {
        sqlx::raw_sql(include_str!("../../../migrations/024_live.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if !sqlx::query_scalar::<_, bool>(
        "SELECT to_regprocedure('management.notify_activity()') IS NOT NULL",
    )
    .fetch_one(&mut *tx)
    .await?
    {
        sqlx::raw_sql(include_str!("../../../migrations/026_activity.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('library.space') IS NOT NULL")
        .fetch_one(&mut *tx)
        .await?
    {
        sqlx::raw_sql(include_str!("../../../migrations/028_library.sql"))
            .execute(&mut *tx)
            .await?;
    }
    tx.commit().await
}

#[cfg(test)]
fn api(db: PgPool) -> Router {
    api_with_market(
        auth::Accounts::new(db.clone(), false),
        market::Market::offline(db),
        false,
    )
}

fn api_with_market(accounts: auth::Accounts, market: market::Market, paired: bool) -> Router {
    let routes = if paired {
        Router::new().route("/api/v1/health", get(paired::health))
    } else {
        Router::new().route("/api/v1/auth/register", post(auth::register))
    };
    let private = routes.merge(library::routes()).merge(library_web::routes());
    shared_api(accounts, market, private)
}

fn shared_api(
    accounts: auth::Accounts,
    market: market::Market,
    routes: Router<auth::Accounts>,
) -> Router {
    routes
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
        .merge(notices::routes())
        .merge(shares::routes())
        .merge(experience::routes())
        .with_state(accounts)
        .merge(friendship::routes(market.clone()))
        .merge(market.routes())
        .layer(middleware::from_fn(conditional_content))
        .layer(middleware::from_fn(monitor))
}

fn student_api(accounts: auth::Accounts, market: market::Market) -> Router {
    let routes = Router::new()
        .route("/api/v1/health", get(paired::health))
        .route("/api/v1/auth/register", post(auth::register));
    let app = shared_api(accounts, market, routes);
    Router::new().nest("/student", app)
}

#[tokio::main(flavor = "multi_thread", worker_threads = 4)]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let usb = std::env::var("YOUPU_USB").as_deref() == Ok("1");
    let container = std::env::var("YOUPU_CONTAINER").as_deref() == Ok("1");
    let probe = cfg!(debug_assertions)
        && usb
        && std::env::var_os("YOUPU_CHROME_TESTING_ONCE").is_some()
        && std::env::var("YOUPU_SCHOOL_PROBE").as_deref() == Ok("1");
    let public = paired::load(container, usb, probe, std::env::var_os("YOUPU_PUBLIC_DIR"))?;
    let db = PgPool::connect(&std::env::var("DATABASE_URL")?).await?;
    init(&db).await?;
    let market = if probe {
        market::Market::offline(db.clone())
    } else {
        let market = market::Market::start(db.clone()).await?;
        friendship::start(market.clone());
        friendship::worker(db.clone());
        metrics::start(db.clone(), container).await?;
        // 过期清理独立于来源开关，外部请求仅在显式启用后运行。
        tokio::spawn(youpu_school::campus::run(db.clone()));
        // 管理端空教室账号和个人任务分别授权，调度器本身不授予任何采集权限。
        tokio::spawn(youpu_school::scheduler::run(db.clone()));
        market
    };
    // 两个入口共享账号限流、会话、连接池和所有后台任务。
    let accounts = auth::Accounts::new(db.clone(), usb || public.is_some());
    if let Some((addr, tls)) = public {
        let app = api_with_market(accounts.clone(), market.clone(), true);
        let gateway = paired::Gateway {
            tls: axum_server::tls_rustls::RustlsAcceptor::new(tls),
            students: paired::students_enabled(container)
                .then(|| student_api(accounts.clone(), market.clone())),
        };
        let serve = axum_server::bind(addr)
            .acceptor(gateway)
            .serve(app.into_make_service());
        println!("Youpu mTLS https://{addr}");
        if container {
            return Ok(serve.await?);
        }
        tokio::try_join!(serve, serve_local(db, accounts, market, usb, probe))?;
    } else {
        serve_local(db, accounts, market, usb, probe).await?;
    }
    Ok(())
}

async fn serve_local(
    db: PgPool,
    accounts: auth::Accounts,
    market: market::Market,
    usb: bool,
    probe: bool,
) -> std::io::Result<()> {
    let dir = std::path::Path::new(if usb {
        ".local/demo-usb"
    } else {
        ".local/demo"
    });
    let host: Ipv4Addr = std::fs::read_to_string(dir.join("public/host.txt"))?
        .trim()
        .parse()
        .map_err(std::io::Error::other)?;
    if if usb {
        host != Ipv4Addr::LOCALHOST
    } else {
        !host.is_private()
    } {
        return Err(std::io::Error::other("Expected a private LAN IPv4 address"));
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
        .serve(api_with_market(accounts, market, false).into_make_service())
        .await
}
