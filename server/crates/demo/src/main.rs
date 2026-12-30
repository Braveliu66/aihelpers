mod moderation;
mod recalls;
mod appearance;
mod auth;
mod tasks;
mod browse;
mod campus;
mod daily;
mod errands;
mod events;
mod experience;
mod feedback;
#[cfg(test)]
mod feedback_tests;
mod teams;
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

// Only finite reads participate. Check the current viewer before returning 304.
async fn conditional_content(request: Request, next: Next) -> Response {
    use axum::{
        body::{Body, to_bytes},
        http::{Method, StatusCode, header},
        response::IntoResponse,
    };
    use sha2::{Digest, Sha256};
    let path = request.uri().path();
    let relative = path.strip_prefix("/api/v1/").unwrap_or("");
    if request.method() != Method::GET || !browse::conditional(relative) {
        return next.run(request).await;
    }
    let timed = relative == "friendship/status";
    let previous = request.headers().get(header::IF_NONE_MATCH).cloned();
    let response = next.run(request).await;
    if response.status() != StatusCode::OK {
        return response;
    }
    if let Some(tag) = response.headers().get(header::ETAG).cloned() {
        return check_tag(response, previous.as_ref(), tag.to_str().unwrap());
    }
    let (mut parts, body) = response.into_parts();
    let Ok(bytes) = to_bytes(body, usize::MAX).await else {
        return StatusCode::INTERNAL_SERVER_ERROR.into_response();
    };
    // The clock advances even when the authorized profile and matching status do not.
    let tag = if timed {
        let Ok(mut data) =
            serde_json::from_slice::<serde_json::Map<String, serde_json::Value>>(&bytes)
        else {
            return StatusCode::INTERNAL_SERVER_ERROR.into_response();
        };
        let Some(clock) = data.remove("serverTime").and_then(|v| v.as_i64()) else {
            return StatusCode::INTERNAL_SERVER_ERROR.into_response();
        };
        parts.headers.insert("x-youpu-time", clock.into());
        format!(
            r#"W/"{:x}""#,
            Sha256::digest(serde_json::to_vec(&data).unwrap())
        )
    } else {
        format!(r#""{:x}""#, Sha256::digest(&bytes))
    };
    parts.headers.insert(header::ETAG, tag.parse().unwrap());
    check_tag(
        Response::from_parts(parts, Body::from(bytes)),
        previous.as_ref(),
        &tag,
    )
}

fn check_tag(
    mut response: Response,
    previous: Option<&axum::http::HeaderValue>,
    tag: &str,
) -> Response {
    use axum::{
        body::Body,
        http::{StatusCode, header},
    };
    if previous.and_then(|h| h.to_str().ok()).is_some_and(|s| {
        s.split(',')
            .map(str::trim)
            .any(|t| t == "*" || t.trim_start_matches("W/") == tag.trim_start_matches("W/"))
    }) {
        *response.status_mut() = StatusCode::NOT_MODIFIED;
        response.headers_mut().remove(header::CONTENT_LENGTH);
        *response.body_mut() = Body::empty();
    }
    response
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
        if !cfg!(test) {
            println!(
                "{method} {} {} {}ms",
                route.as_str(),
                response.status().as_u16(),
                start.elapsed().as_millis()
            );
        }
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
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('campus.browse_version') IS NOT NULL")
        .fetch_one(&mut *tx)
        .await?
    {
        sqlx::raw_sql(include_str!("../../../migrations/029_browse_cache.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('planner.space') IS NOT NULL")
        .fetch_one(&mut *tx).await? {
        sqlx::raw_sql(include_str!("../../../migrations/031_tasks.sql")).execute(&mut *tx).await?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('teams.room') IS NOT NULL").fetch_one(&mut *tx).await? {
        sqlx::raw_sql(include_str!("../../../migrations/033_teams.sql")).execute(&mut *tx).await?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT EXISTS(SELECT FROM campus.browse_version WHERE kind='feed-home')")
        .fetch_one(&mut *tx).await? {
        sqlx::raw_sql(include_str!("../../../migrations/036_browse_versions.sql")).execute(&mut *tx).await?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regprocedure('academic.profile_version(bigint)') IS NOT NULL")
        .fetch_one(&mut *tx).await? {
        sqlx::raw_sql(include_str!("../../../migrations/038_identity.sql")).execute(&mut *tx).await?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('campus.profile_revision') IS NOT NULL")
        .fetch_one(&mut *tx).await? {
        sqlx::raw_sql(include_str!("../../../migrations/039_appearance.sql")).execute(&mut *tx).await?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('teams.publisher') IS NOT NULL")
        .fetch_one(&mut *tx).await? {
        sqlx::raw_sql(include_str!("../../../migrations/040_pairing.sql")).execute(&mut *tx).await?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('management.review_device') IS NOT NULL")
        .fetch_one(&mut *tx).await? {
        sqlx::raw_sql(include_str!("../../../migrations/041_moderation.sql")).execute(&mut *tx).await?;
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('management.feedback_read') IS NOT NULL")
        .fetch_one(&mut *tx)
        .await?
    {
        sqlx::raw_sql(include_str!("../../../migrations/045_mobile_feedback.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if !sqlx::query_scalar::<_, bool>(
        "SELECT EXISTS(SELECT FROM pg_attribute WHERE attrelid='sharing.post'::regclass
         AND attname='hidden' AND NOT attisdropped)",
    )
    .fetch_one(&mut *tx)
    .await?
    {
        sqlx::raw_sql(include_str!("../../../migrations/046_post_visibility.sql"))
            .execute(&mut *tx)
            .await?;
    }
    // 手机审核队列基于原举报视图，先建立来源表，再扩展支持的类别。
    for (relation, script) in [
        (
            "management.report_queue",
            include_str!("../../../migrations/047_mobile_reports.sql"),
        ),
        (
            "errands.job",
            include_str!("../../../migrations/049_errands.sql"),
        ),
        (
            "management.mobile_review_queue",
            include_str!("../../../migrations/050_errand_review.sql"),
        ),
        (
            "errands.accepted_by_job",
            include_str!("../../../migrations/052_errand_capacity.sql"),
        ),
    ] {
        if sqlx::query_scalar::<_, bool>("SELECT to_regclass($1) IS NULL")
            .bind(relation)
            .fetch_one(&mut *tx)
            .await?
        {
            sqlx::raw_sql(script).execute(&mut *tx).await?;
        }
    }
    if !sqlx::query_scalar::<_, bool>("SELECT to_regclass('market.market_recalls') IS NOT NULL")
        .fetch_one(&mut *tx)
        .await?
    {
        sqlx::raw_sql(include_str!("../../../migrations/048_chat_recall.sql"))
            .execute(&mut *tx)
            .await?;
    }
    if sqlx::query_scalar::<_, bool>("SELECT to_regclass('friendship.latest_chat') IS NULL")
        .fetch_one(&mut *tx)
        .await?
    {
        sqlx::raw_sql(include_str!("../../../migrations/054_latest_chat.sql"))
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
    shared_api(accounts, market, private, true)
}

fn shared_api(
    accounts: auth::Accounts,
    market: market::Market,
    routes: Router<auth::Accounts>,
    enable_teams: bool,
) -> Router {
    let routes = routes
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
        .route(
            "/api/v1/campus/article-titles",
            post(campus::titles).layer(DefaultBodyLimit::max(8192)),
        )
        .route("/api/v1/feedback", post(feedback::submit).layer(DefaultBodyLimit::max(16 * 1024)))
        .merge(appearance::routes())
        .merge(tasks::routes())
        .merge(events::routes())
        .merge(errands::routes())
        .merge(notices::routes())
        .merge(shares::routes())
        .merge(experience::routes());
    // 单独控制学生入口，组队头像沿用组队路由自己的请求大小上限。
    let routes = if enable_teams {
        routes.merge(teams::routes())
    } else {
        routes
    };
    routes
        .with_state(accounts.clone())
        .merge(friendship::routes(market.clone()))
        .merge(market.routes().layer(axum::Extension(accounts.browse.clone())))
        .layer(middleware::from_fn_with_state(accounts, browse::shared))
        .layer(middleware::from_fn(conditional_content))
        .layer(middleware::from_fn(monitor))
}

fn https_api(accounts: auth::Accounts, market: market::Market, enable_teams: bool) -> Router {
    let routes = Router::new()
        .route("/api/v1/health", get(paired::health))
        .route("/api/v1/auth/register", post(auth::register))
        .merge(library::account_routes());
    shared_api(accounts, market, routes, enable_teams)
}

fn student_api(accounts: auth::Accounts, market: market::Market, enable_teams: bool) -> Router {
    let routes = Router::new()
        .route("/api/v1/health", get(paired::health))
        .route("/api/v1/auth/register", post(auth::register));
    let app = shared_api(accounts, market, routes, enable_teams);
    Router::new().nest("/student", app)
}

fn origin_host(container: bool, usb: bool) -> Result<Ipv4Addr, &'static str> {
    match (container, usb) {
        (true, false) if cfg!(target_os = "linux") => Ok(Ipv4Addr::UNSPECIFIED),
        (false, true) => Ok(Ipv4Addr::LOCALHOST),
        _ => Err("HTTPS requires Linux container mode or a local USB host"),
    }
}

#[tokio::main(flavor = "multi_thread", worker_threads = 4)]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let usb = std::env::var("YOUPU_USB").as_deref() == Ok("1");
    let container = std::env::var("YOUPU_CONTAINER").as_deref() == Ok("1");
    let probe = cfg!(debug_assertions)
        && usb
        && std::env::var_os("YOUPU_CHROME_TESTING_ONCE").is_some()
        && std::env::var("YOUPU_SCHOOL_PROBE").as_deref() == Ok("1");
    let pair = std::env::var_os("YOUPU_PUBLIC_DIR");
    let origin = std::env::var_os("YOUPU_HTTPS_DIR").map(std::path::PathBuf::from);
    let (origin, public) = if let Some(dir) = origin {
        if !dir.is_absolute() || probe || pair.is_some() {
            return Err("HTTPS origin requires a dedicated configuration".into());
        }
        (Some((dir, origin_host(container, usb)?)), None)
    } else {
        (None, paired::load(container, usb, probe, pair)?)
    };
    let db = database(&std::env::var("DATABASE_URL")?).await?;
    init(&db).await?;
    let market = if probe {
        market::Market::offline(db.clone())
    } else {
        let market = market::Market::start(db.clone()).await?;
        friendship::start(market.clone());
        friendship::worker(db.clone());
        tokio::spawn(teams::sweep(db.clone()));
        tokio::spawn(daily::run(db.clone()));
        metrics::start(db.clone(), container).await?;
        // 过期清理独立于来源开关，外部请求仅在显式启用后运行。
        tokio::spawn(youpu_school::campus::run(db.clone()));
        // 仅调度个人授权任务和历史配置清理。空教室复用当天首个学生端会话。
        tokio::spawn(youpu_school::scheduler::run(db.clone()));
        market
    };
    // 两个入口共享账号限流、会话、连接池和所有后台任务。
    let accounts = auth::Accounts::new(db.clone(), usb || public.is_some() || origin.is_some());
    if let Some((dir, host)) = origin {
        // Only cloudflared should reach this listener. No phone certificate or desktop UI.
        let config = RustlsConfig::from_pem_file(dir.join("server.pem"), dir.join("key.pem")).await?;
        let teams = std::env::var("YOUPU_STUDENT_TEAMS").as_deref() == Ok("1");
        let app = https_api(accounts.clone(), market.clone(), teams);
        let app = if std::env::var("YOUPU_MOBILE_MODERATION").as_deref() == Ok("1") {
            app.merge(moderation::routes(db.clone()))
        } else {
            app
        };
        let addr = std::net::SocketAddr::from((host, 18772));
        let serve = axum_server::tls_rustls::bind_rustls(addr, config)
            .serve(app.into_make_service());
        if container {
            return Ok(serve.await?);
        }
        tokio::try_join!(serve, serve_local(db, accounts, market, usb, probe))?;
    } else if let Some((addr, tls)) = public {
        let app = api_with_market(accounts.clone(), market.clone(), true);
        let gateway = paired::Gateway {
            tls: axum_server::tls_rustls::RustlsAcceptor::new(tls),
            students: paired::students_enabled(container).then(|| {
                let teams = std::env::var("YOUPU_STUDENT_TEAMS").as_deref() == Ok("1");
                student_api(accounts.clone(), market.clone(), teams)
            }),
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

async fn database(url: &str) -> Result<PgPool, sqlx::Error> {
    sqlx::postgres::PgPoolOptions::new()
        .max_connections(12)
        .acquire_timeout(std::time::Duration::from_millis(500))
        // Avoid a second database round trip on every hot identity lookup.
        .test_before_acquire(false)
        .before_acquire(|conn, meta| {
            Box::pin(async move {
                if meta.idle_for >= std::time::Duration::from_secs(1) {
                    sqlx::Connection::ping(conn).await?;
                }
                Ok(true)
            })
        })
        .connect(url)
        .await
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
