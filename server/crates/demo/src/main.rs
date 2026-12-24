mod auth;
use sqlx::PgPool;
#[cfg(test)]
#[path = "tests.rs"]
mod auth_tests;
use axum::{
    Router,
    extract::{DefaultBodyLimit, MatchedPath, Request},
    middleware::{self, Next},
    response::Response,
    routing::{get, post},
};
use axum_server::tls_rustls::RustlsConfig;
use std::{net::Ipv4Addr, time::Instant};

async fn monitor(request: Request, next: Next) -> Response {
    let start = Instant::now();
    let method = request.method().clone();
    let route = request.extensions().get::<MatchedPath>().cloned();
    let mut response = next.run(request).await;
    response.headers_mut().insert(
        "cache-control",
        axum::http::HeaderValue::from_static("no-store"),
    );
    if let Some(route) = route {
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
    sqlx::raw_sql(include_str!("../../../migrations/002_accounts.sql"))
        .execute(db)
        .await?;
    Ok(())
}

fn api(db: PgPool) -> Router {
    let accounts = auth::Accounts::new(db);
    Router::new()
        .route("/api/v1/auth/register", post(auth::register))
        .route("/api/v1/auth/login", post(auth::login))
        .route("/api/v1/auth/logout", post(auth::logout))
        .route("/api/v1/me", get(auth::me))
        .with_state(accounts)
        .layer(DefaultBodyLimit::max(2048))
        .layer(middleware::from_fn(monitor))
}

#[tokio::main(flavor = "current_thread")]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let db = PgPool::connect(&std::env::var("DATABASE_URL")?).await?;
    init(&db).await?;
    let host: Ipv4Addr = std::fs::read_to_string(".local/demo/public/host.txt")?
        .trim()
        .parse()?;
    if !host.is_private() {
        return Err("Expected a private LAN IPv4 address".into());
    }
    let config =
        RustlsConfig::from_pem_file(".local/demo/public/server.pem", ".local/demo/key.pem").await?;
    let addr = std::net::SocketAddr::from((host, 18765));
    println!("Youpu https://{addr}");
    axum_server::tls_rustls::bind_rustls(addr, config)
        .serve(api(db).into_make_service())
        .await?;
    Ok(())
}
