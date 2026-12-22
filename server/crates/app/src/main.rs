use api::Snapshot;
use axum::{
    extract::{ConnectInfo, Request},
    http::StatusCode,
    middleware::{self, Next},
};
use axum_server::tls_rustls::RustlsConfig;
use campus::{Channel, Policy, Section};
use chrono::{DateTime, Duration, Utc};
use serde::Deserialize;
use std::{
    collections::HashMap, env, error::Error, net::SocketAddr, sync::Arc, time::Duration as Wait,
};
use storage::Store;
mod admin;
mod collector;
mod monitor;
#[cfg(test)]
mod pipeline;

type Result<T> = std::result::Result<T, Box<dyn Error + Send + Sync>>;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Config {
    sources: HashMap<String, Policy>,
}

fn config() -> Result<Config> {
    let filename = env::var("AIHELPER_CONFIG").unwrap_or_else(|_| "sources.toml".into());
    let data = std::fs::read_to_string(filename)?;
    Ok(toml::from_str(&data)?)
}

async fn refresh(
    store: &Store,
    snapshot: &Snapshot,
    c: Channel,
    p: &Policy,
) -> Result<DateTime<Utc>> {
    let now = Utc::now();
    let retention = Duration::hours(i64::from(p.retain_hours));
    store.withdraw(c, &p.withdrawn).await?;
    store.prune(c, now - retention).await?;
    let section = store.read(c, now - retention).await?;
    let until = section
        .items
        .iter()
        .map(|i| i.verified_at + retention)
        .fold(p.allowed_until.unwrap(), std::cmp::min);
    let until = store.expiry(c).await?.unwrap_or(until).min(until);
    snapshot.publish(c, section, Some(until));
    Ok(until)
}

#[tokio::main]
async fn main() -> Result<()> {
    tracing_subscriber::fmt().init();
    let args: Vec<_> = env::args().skip(1).collect();
    let load = match args.as_slice() {
        [] => false,
        [flag] if flag == "--load-test" => true,
        [cmd, name] => return collector::command(cmd, name).await,
        _ => return Err("usage: aihelper [preview|collect notices|lectures]".into()),
    };
    let url = env::var(if load {
        "LOAD_DATABASE_URL"
    } else {
        "DATABASE_URL"
    })?;
    if load && !url.ends_with("/aihelper_load") {
        return Err("isolated load database required".into());
    }
    let container = env::var("AIHELPER_CONTAINER").is_ok_and(|v| v == "1");
    let addr: SocketAddr = env::var("AIHELPER_BIND")
        .unwrap_or_else(|_| {
            if container {
                "0.0.0.0:8443"
            } else {
                "127.0.0.1:8443"
            }
            .into()
        })
        .parse()?;
    if !matches!(addr.ip(),std::net::IpAddr::V4(v) if v.is_loopback() || v.is_private() || (container && v.is_unspecified()))
    {
        return Err("bind a specific private IPv4 or loopback address".into());
    }
    let peer = if !addr.ip().is_loopback() && !container {
        let mobile: std::net::Ipv4Addr = env::var("AIHELPER_PHONE_IP")?.parse()?;
        if load || !mobile.is_private() {
            return Err("private phone IP required; load tests are local only".into());
        }
        Some(mobile)
    } else {
        None
    };
    let cert = RustlsConfig::from_pem_file("../.local/cert.pem", "../.local/server.key").await?;
    let store = Store::connect(&url).await?;
    let snapshot = Arc::new(Snapshot::default());
    if load {
        for c in Channel::ALL {
            let data = store.read(c, DateTime::<Utc>::UNIX_EPOCH).await?;
            snapshot.publish(c, data, None);
        }
    } else {
        config().map_err(|_| "invalid or missing sources.toml")?;
        for c in Channel::ALL {
            let (db, cache) = (store.clone(), snapshot.clone());
            tokio::spawn(async move {
                loop {
                    if collector::worker(db.clone(), cache.clone(), c)
                        .await
                        .is_err()
                    {
                        cache.publish(c, Section::default(), None);
                        tracing::error!(channel = c.name(), "worker unavailable; retry in 30s");
                        tokio::time::sleep(Wait::from_secs(30)).await;
                    }
                }
            });
        }
    }
    tracing::info!(%addr,load,"AIHelper HTTPS ready");
    let mut routes = api::router(snapshot.clone());
    if !load {
        routes = monitor::attach(routes, store, snapshot, container).await?;
    }
    if let Some(allowed) = peer {
        routes =
            routes.layer(middleware::from_fn(
                move |ConnectInfo(remote): ConnectInfo<SocketAddr>,
                      request: Request,
                      next: Next| async move {
                    if remote.ip() != allowed {
                        return Err(StatusCode::FORBIDDEN);
                    }
                    Ok(next.run(request).await)
                },
            ));
    }
    axum_server::bind_rustls(addr, cert)
        .serve(routes.into_make_service_with_connect_info::<SocketAddr>())
        .await?;
    Ok(())
}
