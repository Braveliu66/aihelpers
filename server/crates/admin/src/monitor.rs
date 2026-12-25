use super::*;
use std::collections::HashMap;
use std::fmt::Write;
use std::net::Ipv4Addr;
use sysinfo::{Disks, Networks, ProcessesToUpdate, System};
use tokio::time::{interval, timeout};

// Compose 只在容器网络内提供监控服务。宿主机的管理入口仍为回环 HTTPS。
pub struct Endpoints {
    pub bind: Ipv4Addr,
    container: bool,
    admin: &'static str,
    api: &'static str,
    prometheus: &'static str,
    alertmanager: &'static str,
}

impl Endpoints {
    pub fn new(container: bool) -> Self {
        if container {
            Self {
                bind: Ipv4Addr::UNSPECIFIED,
                container,
                admin: "admin:18767",
                api: "api:18768",
                prometheus: "prometheus:9090",
                alertmanager: "alertmanager:9093",
            }
        } else {
            Self {
                bind: Ipv4Addr::LOCALHOST,
                container,
                admin: "127.0.0.1:18767",
                api: "127.0.0.1:18768",
                prometheus: "127.0.0.1:18790",
                alertmanager: "127.0.0.1:18793",
            }
        }
    }

    fn targets(&self, seconds: u64) -> Value {
        let period = format!("{seconds}s");
        json!([
            {"targets":[self.admin],"labels":{"job":"host","__scrape_interval__":period}},
            {"targets":[self.api],"labels":{"job":"api","__scrape_interval__":period}}
        ])
    }
}

async fn docker(args: &[&str]) -> Option<String> {
    let mut cmd = tokio::process::Command::new("docker");
    #[cfg(windows)]
    cmd.creation_flags(0x08000000);
    let out = timeout(
        Duration::from_secs(6),
        cmd.env_remove("DATABASE_URL")
            .args(args)
            .kill_on_drop(true)
            .output(),
    )
    .await
    .ok()?
    .ok()?;
    out.status
        .success()
        .then(|| String::from_utf8_lossy(&out.stdout).to_string())
}
async fn containers(container: bool) -> Option<Vec<Value>> {
    if container {
        // Docker 套接字不挂载进容器，仅展示宿主机近期写入的只读快照。
        let path = ".local/admin/containers.json";
        let meta = tokio::fs::metadata(path).await.ok()?;
        if meta.modified().ok()?.elapsed().ok()? > Duration::from_secs(120) {
            return None;
        }
        return serde_json::from_slice(&tokio::fs::read(path).await.ok()?).ok();
    }
    let names = docker(&["ps", "-a", "--format", "{{.Names}}"]).await?;
    let names: Vec<_> = names
        .lines()
        .filter(|n| {
            n.starts_with("youpu-campus-v2-")
                || n.starts_with("youpu-monitor-")
                || n.starts_with("youpu-admin-test-")
        })
        .collect();
    if names.is_empty() {
        return Some(vec![]);
    }
    let mut args = vec![
        "inspect",
        "--format",
        "{{.Name}} {{.State.Status}} {{.RestartCount}}",
    ];
    args.extend(&names);
    let mut stats = vec![
        "stats",
        "--no-stream",
        "--format",
        "{{.Name}} {{.CPUPerc}} {{.MemUsage}}",
    ];
    stats.extend(&names);
    let (details, usage) = tokio::join!(docker(&args), docker(&stats));
    let usage = usage.unwrap_or_default();
    Some(details?.lines().filter_map(|line|{
    let mut f=line.split_whitespace();
    let name=f.next()?.trim_start_matches('/');
    let row=usage.lines().find(|x|x.split_whitespace().next()==Some(name)).map(|x|x.split_whitespace().collect::<Vec<_>>()).unwrap_or_default();
    Some(json!({"name":name,"state":f.next(),"restarts":f.next(),"cpu":row.get(1),"memory":row.get(2)}))
 }).collect())
}
async fn database(db: &PgPool) -> Result<Value> {
    let t = Instant::now();
    sqlx::query("SELECT 1").execute(db).await?;
    let probe = t.elapsed().as_secs_f64() * 1000.;
    let mut v:Value=sqlx::query_scalar("SELECT jsonb_build_object(
 'size',pg_database_size(current_database()),'max',current_setting('max_connections')::int,
 'connections',(SELECT count(*) FROM pg_stat_activity WHERE backend_type='client backend'),
 'active',(SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND state='active'),
 'idle',(SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND state='idle'),
 'commits',xact_commit,'rollbacks',xact_rollback,'deadlocks',deadlocks,
 'locks',(SELECT count(*) FROM pg_locks WHERE NOT granted),
 'tables',(SELECT jsonb_agg(t) FROM (SELECT schemaname||'.'||relname AS name,pg_total_relation_size(relid) AS bytes FROM pg_stat_user_tables ORDER BY bytes DESC LIMIT 12)t),
 'failed',(SELECT count(*) FROM campus.feed_source WHERE last_error IS NOT NULL),
 'thresholds',(SELECT jsonb_object_agg(key,value) FROM management.threshold))
 FROM pg_stat_database WHERE datname=current_database()").fetch_one(db).await?;
    v["probe"] = json!(probe);
    v["jobs"] = sqlx::query_scalar(data::JOBS).fetch_one(db).await?;
    Ok(v)
}
fn n(v: &Value) -> f64 {
    v.as_f64().unwrap_or_default()
}
fn export(v: &Value, container: bool) -> String {
    let mut out = String::new();
    for name in [
        "cpu",
        "memory",
        "disk",
        "rx",
        "tx",
        "sample_time",
        "api_last_ok",
        "db_last_ok",
        "wait",
        "failed",
        "connections",
        "read",
        "write",
        "api_cpu",
        "api_memory",
    ] {
        // 容器模式下这些值由业务服务自身直接导出，避免重复时间序列。
        if container && matches!(name, "api_cpu" | "api_memory") {
            continue;
        }
        if let Some(x) = v[name].as_f64() {
            let _ = writeln!(out, "youpu_{name} {x}");
        }
    }
    if let Some(obj) = v["thresholds"].as_object() {
        for (key, value) in obj {
            let _ = writeln!(out, "youpu_threshold{{rule=\"{key}\"}} {value}");
        }
    }
    out
}
async fn api(s: &Service, secret: &str) -> Option<Value> {
    let raw = s
        .http
        .get(format!("http://{}/metrics", s.endpoints.api))
        .bearer_auth(secret)
        .send()
        .await
        .ok()?
        .error_for_status()
        .ok()?
        .text()
        .await
        .ok()?;
    parse_api(&raw)
}

fn parse_api(raw: &str) -> Option<Value> {
    let mut v = json!({});
    for line in raw.lines() {
        let Some((k, x)) = line.split_once(' ') else {
            continue;
        };
        match k {
            "youpu_api_cpu" => v[k] = json!(x.parse::<f64>().ok()),
            "youpu_api_pid" | "youpu_pool_idle" | "youpu_pool_size" | "youpu_inflight_now"
            | "youpu_api_memory" | "youpu_api_uptime" => v[k] = json!(x.parse::<u64>().ok()),
            _ => {}
        }
    }
    v["youpu_api_pid"].as_u64().map(|_| v)
}
fn sampling_seconds(age: Option<Duration>) -> u64 {
    if age.is_some_and(|v| v < Duration::from_secs(12)) {
        5
    } else {
        30
    }
}

async fn cadence(s: &Service) -> u64 {
    sampling_seconds(s.last_view.read().await.map(|t| t.elapsed()))
}

async fn expire_alerts(db: impl sqlx::PgExecutor<'_>) -> sqlx::Result<()> {
    sqlx::query("DELETE FROM management.alert WHERE resolved < now() - interval '90 days'")
        .execute(db)
        .await?;
    Ok(())
}

#[test]
fn live_sampling_expires_without_heartbeats() {
    assert_eq!(sampling_seconds(None), 30);
    assert_eq!(sampling_seconds(Some(Duration::from_secs(5))), 5);
    assert_eq!(sampling_seconds(Some(Duration::from_secs(12))), 30);
}

#[test]
fn container_targets_stay_on_the_compose_network() {
    let local = Endpoints::new(false);
    assert_eq!(local.bind, std::net::Ipv4Addr::LOCALHOST);
    assert_eq!(local.targets(30)[0]["targets"][0], "127.0.0.1:18767");
    assert_eq!(local.targets(30)[1]["targets"][0], "127.0.0.1:18768");
    assert_eq!(local.prometheus, "127.0.0.1:18790");
    assert_eq!(local.alertmanager, "127.0.0.1:18793");
    let network = Endpoints::new(true);
    assert_eq!(network.bind, std::net::Ipv4Addr::UNSPECIFIED);
    let targets = network.targets(5);
    assert_eq!(targets[0]["targets"][0], "admin:18767");
    assert_eq!(targets[1]["targets"][0], "api:18768");
    assert_eq!(targets[1]["labels"]["__scrape_interval__"], "5s");
    assert_eq!(network.prometheus, "prometheus:9090");
    assert_eq!(network.alertmanager, "alertmanager:9093");
}

#[test]
fn api_stats_are_parsed_from_the_other_pid_namespace() {
    let raw = "youpu_api_pid 1\nyoupu_pool_size 4\nyoupu_api_cpu 0.75\nyoupu_api_memory 512\nyoupu_api_uptime 19\nunknown 1\n";
    let v = parse_api(raw).unwrap();
    assert_eq!(v["youpu_pool_size"], 4);
    assert_eq!(v["youpu_api_cpu"], 0.75);
    assert_eq!(v["youpu_api_memory"], 512);
    assert_eq!(v["youpu_api_uptime"], 19);
    assert!(v.get("unknown").is_none());
    assert!(parse_api("youpu_api_memory 32").is_none());
    let sample = json!({"api_cpu":0.75,"api_memory":512,"sample_time":10});
    assert!(export(&sample, false).contains("youpu_api_cpu 0.75"));
    assert_eq!(export(&sample, true), "youpu_sample_time 10\n");
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn expire_only_old_resolved_alerts() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(
        sqlx::query_scalar::<_, String>("SELECT current_database()")
            .fetch_one(&db)
            .await
            .unwrap(),
        "aihelper_test"
    );
    youpu_school::sync::init(&db).await.unwrap();
    let mut tx = db.begin().await.unwrap();
    sqlx::query(
        "INSERT INTO management.alert(key,level,started,resolved)
        SELECT 'ttl_test', 'info', now()-interval '120 days', d
        FROM unnest(ARRAY[now()-interval '91 days', now()-interval '90 days', NULL]) d",
    )
    .execute(&mut *tx)
    .await
    .unwrap();
    sqlx::query(
        "INSERT INTO management.audit(at,actor,action,target,reason,success)
        VALUES(now()-interval '120 days','ttl_test','test','test','test',true)",
    )
    .execute(&mut *tx)
    .await
    .unwrap();
    expire_alerts(&mut *tx).await.unwrap();
    let result = sqlx::query_as::<_, (i64, i64, i64)>(
        "SELECT count(*),count(resolved),
        (SELECT count(*) FROM management.audit WHERE actor='ttl_test')
        FROM management.alert WHERE key='ttl_test'",
    )
    .fetch_one(&mut *tx)
    .await
    .unwrap();
    assert_eq!(result, (2, 1, 1));
    tx.rollback().await.unwrap();
}

async fn collect(s: App, secret: String) {
    let mut sys = System::new();
    let mut disks = Disks::new_with_refreshed_list();
    let mut net = Networks::new_with_refreshed_list();
    sys.refresh_cpu_all();
    let mut prev = Instant::now();
    let mut tick = interval(Duration::from_secs(5));
    let mut last_tick: Option<tokio::time::Instant> = None;
    tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    tokio::time::sleep(Duration::from_secs(1)).await;
    let mut db_ok = chrono::Utc::now().timestamp();
    let mut api_ok = db_ok;
    let mut rules = Value::Null;
    loop {
        let scheduled = tick.tick().await;
        let period = Duration::from_secs(cadence(&s).await);
        if last_tick.is_some_and(|t| scheduled - t < period) {
            continue;
        }
        last_tick = Some(scheduled);
        let (db, api, docker) = tokio::join!(
            database(&s.db),
            api(&s, &secret),
            containers(s.endpoints.container)
        );
        let now = chrono::Utc::now().timestamp();
        let elapsed = prev.elapsed().as_secs_f64();
        prev = Instant::now();
        sys.refresh_memory();
        sys.refresh_cpu_usage();
        net.refresh(true);
        disks.refresh(true);
        let mut rx = 0;
        let mut tx = 0;
        let mut total_rx = 0;
        let mut total_tx = 0;
        for (_, iface) in &net {
            rx += iface.received();
            tx += iface.transmitted();
            total_rx += iface.total_received();
            total_tx += iface.total_transmitted()
        }
        let mut read = 0;
        let mut write = 0;
        let mut max_disk = 0.0f64;
        let drives:Vec<_>=disks.iter().filter(|d|d.total_space()>0).map(|d|{
        let io=d.usage();read+=io.read_bytes;write+=io.written_bytes;
        let pct=100.*(1.-d.available_space() as f64/d.total_space() as f64);
        max_disk=max_disk.max(pct);
        json!({"name":d.mount_point(),"total":d.total_space(),"free":d.available_space(),"pct":pct,"read":io.read_bytes as f64/elapsed,"write":io.written_bytes as f64/elapsed})
    }).collect();
        let cores: Vec<_> = sys.cpus().iter().map(|c| c.cpu_usage()).collect();
        let mut v = json!({"sample_time":now,"cpu":sys.global_cpu_usage(),"cores":cores,"memory":100.*sys.used_memory() as f64/sys.total_memory() as f64,
    "total":sys.total_memory(),"used":sys.used_memory(),"free":sys.available_memory(),"os":System::long_os_version(),
    "uptime":System::uptime(),"boot":System::boot_time(),"drives":drives,"containers":docker,
    "rx":rx as f64/elapsed,"tx":tx as f64/elapsed,"totalRx":total_rx,"totalTx":total_tx,"api":api});
        if !drives.is_empty() {
            v["disk"] = json!(max_disk);
            v["read"] = json!(read as f64 / elapsed);
            v["write"] = json!(write as f64 / elapsed)
        }
        if let Some(pid) = v["api"]["youpu_api_pid"].as_u64() {
            api_ok = now;
            if s.endpoints.container {
                // 容器之间不共享 PID 命名空间，使用 API 自身上报的进程数据。
                for name in ["api_cpu", "api_memory", "api_uptime"] {
                    v[name] = v["api"][format!("youpu_{name}")].take();
                }
            } else {
                let pid = sysinfo::Pid::from_u32(pid as u32);
                sys.refresh_processes(ProcessesToUpdate::Some(&[pid]), true);
                if let Some(p) = sys.process(pid) {
                    if !cores.is_empty() {
                        v["api_cpu"] = json!(p.cpu_usage() / cores.len() as f32);
                    }
                    v["api_memory"] = json!(p.memory());
                    v["api_uptime"] = json!(p.run_time());
                }
            }
        }
        if let Some(obj) = v["api"].as_object_mut() {
            obj.remove("youpu_api_pid");
        }
        if let Ok(mut db) = db {
            db_ok = now;
            rules = db["thresholds"].take();
            v["connections"] = json!(100. * n(&db["connections"]) / n(&db["max"]));
            v["failed"] = db["failed"].clone();
            v["wait"] = db["jobs"]["oldest"].clone();
            v["db"] = db;
        }
        v["thresholds"] = rules.clone();
        v["api_last_ok"] = json!(api_ok);
        v["db_last_ok"] = json!(db_ok);
        *s.samples.write().await = v;
    }
}
async fn query(s: &Service, url: &str, params: &[(&str, String)]) -> Result<Value> {
    let r = s
        .http
        .get(url)
        .basic_auth("youpu", Some(&s.metrics_password))
        .query(params)
        .send()
        .await
        .map_err(|_| UNAVAILABLE)?;
    r.error_for_status()
        .map_err(|_| UNAVAILABLE)?
        .json()
        .await
        .map_err(|_| UNAVAILABLE)
}
pub async fn history(s: &Service, range: &str) -> Result<Value> {
    let span = match range {
        "15m" => 900,
        "1h" | "" => 3600,
        "6h" => 21600,
        "24h" => 86400,
        "7d" => 604800,
        "15d" => 1296000,
        "30d" => 30 * 86400,
        "90d" => 90 * 86400,
        _ => return Err(INVALID),
    };
    let end = chrono::Utc::now().timestamp();
    let step = (span / 360).max(5);
    let url = format!("http://{}/api/v1/query", s.endpoints.prometheus);
    let series=query(s,&format!("{url}_range"),&[
 ("query",r#"{__name__=~"youpu_(cpu|memory|disk|rx|tx|read|write|failed|wait|connections|api_cpu|api_memory|inflight_now)|youpu:(qps|p50|p95|p99|avg|error_percent)"}"#.into()),
 ("start",(end-span).to_string()),("end",end.to_string()),("step",step.to_string())]).await?;
    let stats=query(s,&url,&[("query",format!(r#"sum by(status)(increase(youpu_http_total[{span}s])) or topk(10,sum by(route)(increase(youpu_http_seconds_sum[{span}s])) / sum by(route)(increase(youpu_http_seconds_count[{span}s])))"#))]).await?;
    Ok(json!({"series":series["data"]["result"],"stats":stats["data"]["result"]}))
}
// 数据库短时中断期间，保持只读告警并暂存新事件，重连后补写。
async fn sync_alerts(s: &Service, pending: &mut HashMap<String, Value>) -> Result<()> {
    let url = format!("http://{}/api/v2/alerts", s.endpoints.alertmanager);
    let list = query(s, &url, &[]).await?;
    let mut active = vec![];
    for item in list.as_array().ok_or(UNAVAILABLE)? {
        let k = field(&item["labels"], "alertname")?;
        let row = json!({"key":k,"started":field(item,"startsAt")?,"level":field(&item["labels"],"severity")?});
        pending.entry(k.to_owned()).or_insert_with(|| row.clone());
        active.push(row);
    }
    *s.alerts.write().await = json!({"items":active,"offline":true});
    let keys: Vec<_> = active.iter().map(|a| a["key"].as_str().unwrap()).collect();
    let mut tx = s.db.begin().await?;
    for (key, a) in pending.iter() {
        sqlx::query("INSERT INTO management.alert(key,level,started) VALUES($1,$2,$3::text::timestamptz) ON CONFLICT DO NOTHING")
    .bind(key).bind(field(a,"level")?).bind(field(a,"started")?).execute(&mut *tx).await?;
    }
    sqlx::query(
        "UPDATE management.alert SET resolved=now() WHERE resolved IS NULL AND key<>'school_access' AND NOT(key=ANY($1))",
    )
    .bind(keys)
    .execute(&mut *tx)
    .await?;
    tx.commit().await?;
    pending.clear();
    Ok(())
}
pub async fn start(s: App, secret: String) -> std::io::Result<()> {
    if s.endpoints.container && secret.len() < 32 {
        return Err(std::io::Error::other("missing metrics token"));
    }
    let listener = tokio::net::TcpListener::bind((s.endpoints.bind, 18767)).await?;
    tokio::spawn(collect(s.clone(), secret.clone()));
    let db = s.db.clone();
    tokio::spawn(async move {
        loop {
            let delay = if expire_alerts(&db).await.is_ok() {
                86400
            } else {
                runtime::log("过期告警清理暂不可用");
                3600
            };
            tokio::time::sleep(Duration::from_secs(delay)).await;
        }
    });
    let alerts = s.clone();
    tokio::spawn(async move {
        let mut pending = HashMap::new();
        loop {
            if sync_alerts(&alerts, &mut pending).await.is_err() {
                runtime::log("告警同步暂不可用")
            }
            tokio::time::sleep(Duration::from_secs(15)).await;
        }
    });
    let server = monitoring_routes(s, secret);
    tokio::spawn(async move {
        let _ = axum::serve(listener, server).await;
    });
    Ok(())
}

fn monitoring_routes(s: App, secret: String) -> Router {
    let discovery = s.clone();
    Router::new()
        .route(
            "/metrics",
            get(move || async move { export(&*s.samples.read().await, s.endpoints.container) }),
        )
        .route(
            "/targets",
            get(
                move || async move { Json(discovery.endpoints.targets(cadence(&discovery).await)) },
            ),
        )
        .layer(axum::middleware::from_fn(
            move |req: axum::extract::Request, next: axum::middleware::Next| {
                let allowed = req
                    .headers()
                    .get("authorization")
                    .and_then(|x| x.to_str().ok())
                    == Some(&format!("Bearer {secret}"));
                async move {
                    if !allowed {
                        return Err(Code::FORBIDDEN);
                    }
                    Ok(next.run(req).await)
                }
            },
        ))
}

#[tokio::test]
async fn compose_discovery_and_metrics_require_the_scrape_token() {
    let http = reqwest::Client::builder().no_proxy().build().unwrap();
    let app = Arc::new(Service {
        endpoints: Endpoints::new(true),
        db: PgPoolOptions::new()
            .connect_lazy("postgres://127.0.0.1/aihelper_test")
            .unwrap(),
        auth: Mutex::new(auth::Auth::default()),
        key: [0; 32],
        samples: RwLock::new(json!({"sample_time":42})),
        last_view: RwLock::new(None),
        alerts: RwLock::new(Value::Null),
        http: http.clone(),
        metrics_password: String::new(),
    });
    assert!(start(app.clone(), String::new()).await.is_err());
    let secret = hex::encode(rand::random::<[u8; 32]>());
    let routes = monitoring_routes(app, secret.clone());
    let listener = tokio::net::TcpListener::bind((Ipv4Addr::LOCALHOST, 0))
        .await
        .unwrap();
    let addr = listener.local_addr().unwrap();
    let task = tokio::spawn(async move { axum::serve(listener, routes).await.unwrap() });
    for (path, expected) in [
        ("metrics", "youpu_sample_time 42"),
        ("targets", "api:18768"),
    ] {
        let url = format!("http://{addr}/{path}");
        assert_eq!(
            http.get(&url).send().await.unwrap().status(),
            Code::FORBIDDEN
        );
        let response = http.get(&url).bearer_auth(&secret).send().await.unwrap();
        assert_eq!(response.status(), Code::OK);
        assert!(response.text().await.unwrap().contains(expected));
    }
    task.abort();
}
