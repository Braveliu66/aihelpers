use super::*;
use std::collections::HashMap;
use std::fmt::Write;
use sysinfo::{Disks, Networks, ProcessesToUpdate, System};
use tokio::time::{interval, timeout};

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
async fn containers() -> Option<Vec<Value>> {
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
fn export(v: &Value) -> String {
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
        .get("http://127.0.0.1:18768/metrics")
        .bearer_auth(secret)
        .send()
        .await
        .ok()?
        .error_for_status()
        .ok()?
        .text()
        .await
        .ok()?;
    let mut v = json!({});
    for line in raw.lines() {
        if let Some((k, x)) = line.split_once(' ')
            && let Ok(value) = x.parse::<u64>()
            && matches!(
                k,
                "youpu_api_pid" | "youpu_pool_idle" | "youpu_pool_size" | "youpu_inflight_now"
            )
        {
            v[k] = json!(value);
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
        let (db, api, docker) = tokio::join!(database(&s.db), api(&s, &secret), containers());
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
    let series=query(s,"http://127.0.0.1:18790/api/v1/query_range",&[
 ("query",r#"{__name__=~"youpu_(cpu|memory|disk|rx|tx|read|write|failed|wait|connections|api_cpu|api_memory|inflight_now)|youpu:(qps|p50|p95|p99|avg|error_percent)"}"#.into()),
 ("start",(end-span).to_string()),("end",end.to_string()),("step",step.to_string())]).await?;
    let stats=query(s,"http://127.0.0.1:18790/api/v1/query",&[("query",format!(r#"sum by(status)(increase(youpu_http_total[{span}s])) or topk(10,sum by(route)(increase(youpu_http_seconds_sum[{span}s])) / sum by(route)(increase(youpu_http_seconds_count[{span}s])))"#))]).await?;
    Ok(json!({"series":series["data"]["result"],"stats":stats["data"]["result"]}))
}
// 数据库短时中断期间，保持只读告警并暂存新事件，重连后补写。
async fn sync_alerts(s: &Service, pending: &mut HashMap<String, Value>) -> Result<()> {
    let list = query(s, "http://127.0.0.1:18793/api/v2/alerts", &[]).await?;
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
    let listener = tokio::net::TcpListener::bind("127.0.0.1:18767").await?;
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
    let discovery = s.clone();
    let server = Router::new()
        .route("/metrics", get(move || async move { export(&*s.samples.read().await) }))
        .route("/targets", get(move || async move {
            let period = format!("{}s", cadence(&discovery).await);
            Json(json!([
                {"targets":["127.0.0.1:18767"],"labels":{"job":"host","__scrape_interval__":period}},
                {"targets":["127.0.0.1:18768"],"labels":{"job":"api","__scrape_interval__":period}}
            ]))
        }))
        .layer(axum::middleware::from_fn(move |req: axum::extract::Request, next: axum::middleware::Next| {
            let allowed = req.headers().get("authorization").and_then(|x| x.to_str().ok()) == Some(&format!("Bearer {secret}"));
            async move {
                if !allowed { return Err(Code::FORBIDDEN); }
                Ok(next.run(req).await)
            }
        }));
    tokio::spawn(async move {
        let _ = axum::serve(listener, server).await;
    });
    Ok(())
}
