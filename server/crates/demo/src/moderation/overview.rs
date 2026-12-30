use super::{
    BAD, Code, HeaderMap, Json, PgPool, Query, QueryRejection, Reply, Service, State,
    history::{History, Range, STEP, Values, write_sample},
    json, super_admin, unavailable,
};
use serde::{Deserialize, Serialize};
use std::{
    fs::{self, File, OpenOptions},
    io::Read,
    path::{Path, PathBuf},
    sync::{Arc, RwLock},
    time::{Duration, Instant, UNIX_EPOCH},
};
use sysinfo::{Pid, ProcessRefreshKind, ProcessesToUpdate, System};

const UNAVAILABLE: Code = Code::SERVICE_UNAVAILABLE;
const LIMIT: u64 = 32 * 1024;

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct Drive {
    name: String,
    used_bytes: u64,
    total_bytes: u64,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct Host {
    sampled_at: u64,
    cpu_percent: Option<f64>,
    memory_used_bytes: u64,
    memory_total_bytes: u64,
    uptime_seconds: u64,
    rx_bps: Option<f64>,
    tx_bps: Option<f64>,
    read_bps: Option<f64>,
    write_bps: Option<f64>,
    drives: Vec<Drive>,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct Container {
    name: String,
    state: String,
    cpu_percent: Option<f64>,
    memory_bytes: Option<u64>,
    restarts: u64,
}

#[derive(Default, Deserialize)]
#[serde(deny_unknown_fields)]
struct Machine {
    host: Option<Host>,
    containers_at: Option<u64>,
    containers: Vec<Container>,
}

fn fresh(at: u64, now: u64, max_age: u64) -> bool {
    at <= now + 5 && now.saturating_sub(at) <= max_age
}

impl Machine {
    fn read(path: &Path, now: u64) -> Option<Self> {
        let mut bytes = Vec::new();
        File::open(path)
            .ok()?
            .take(LIMIT + 1)
            .read_to_end(&mut bytes)
            .ok()?;
        if bytes.len() > LIMIT as usize {
            return None;
        }
        Self::parse(&bytes, now)
    }

    fn parse(bytes: &[u8], now: u64) -> Option<Self> {
        let mut machine: Self = serde_json::from_slice(bytes).ok()?;
        machine.host = machine.host.filter(|h| {
            fresh(h.sampled_at, now, 45)
                && h.cpu_percent.is_none_or(|v| (0.0..=100.).contains(&v))
                && [h.rx_bps, h.tx_bps, h.read_bps, h.write_bps]
                    .into_iter()
                    .flatten()
                    .all(|v| v >= 0.)
                && h.memory_total_bytes > 0
                && h.memory_used_bytes <= h.memory_total_bytes
                && h.drives.len() <= 26
                && h.drives.iter().all(|d| {
                    matches!(d.name.as_bytes(), [b'A'..=b'Z', b':'])
                        && d.total_bytes > 0
                        && d.used_bytes <= d.total_bytes
                })
        });
        // 仅接受部署中已知的服务名和状态，不回传原始 Docker 元数据。
        let mut seen = std::collections::BTreeSet::new();
        if !machine.containers_at.is_some_and(|t| fresh(t, now, 90))
            || machine.containers.len() > 10
            || !machine.containers.iter().all(|c| {
                matches!(
                    c.name.as_str(),
                    "appa"
                        | "db"
                        | "relay"
                        | "cache"
                        | "cloudflared"
                        | "admin"
                        | "prometheus"
                        | "alertmanager"
                        | "frpc"
                        | "student-web"
                ) && seen.insert(&c.name)
                    && matches!(
                        c.state.as_str(),
                        "running"
                            | "paused"
                            | "exited"
                            | "restarting"
                            | "created"
                            | "dead"
                            | "removing"
                    )
                    && c.cpu_percent.is_none_or(|v| v >= 0.)
            })
        {
            machine.containers_at = None;
            machine.containers.clear();
        }
        Some(machine)
    }
}

#[derive(Serialize)]
struct Api {
    cpu_percent: Option<f32>,
    memory_bytes: u64,
    uptime_seconds: u64,
    pool_size: u32,
    pool_idle: u32,
}

impl Api {
    fn sample(sys: &mut System, db: &PgPool) -> Option<Self> {
        let pid = Pid::from_u32(std::process::id());
        let warmed = sys.process(pid).is_some();
        sys.refresh_processes_specifics(
            ProcessesToUpdate::Some(&[pid]),
            true,
            ProcessRefreshKind::nothing()
                .with_cpu()
                .with_memory()
                .without_tasks(),
        );
        let process = sys.process(pid)?;
        let pool_size = db.size();
        Some(Self {
            cpu_percent: warmed.then(|| process.cpu_usage().max(0.)),
            memory_bytes: process.memory(),
            uptime_seconds: process.run_time(),
            pool_size,
            pool_idle: db.num_idle().min(pool_size as usize) as u32,
        })
    }
}

#[derive(Default)]
struct Snapshot {
    at: u64,
    machine: Machine,
    service: Option<Api>,
}

#[derive(Default)]
struct SourceTimes {
    host: u64,
    docker: u64,
}

impl Snapshot {
    fn history_values(&self, seen: &mut SourceTimes) -> Values {
        let host = self.machine.host.as_ref();
        let api = self.service.as_ref();
        let running = self
            .machine
            .containers
            .iter()
            .filter(|c| c.state == "running");
        // 任何运行容器缺读数时，都不能拿局部值冒充总量。
        let total = |get: fn(&Container) -> Option<f64>| {
            if self.machine.containers_at.is_none() || self.machine.containers.is_empty() {
                return None;
            }
            running.clone().map(get).sum::<Option<f64>>()
        };
        let mut values = [
            host.and_then(|h| h.cpu_percent),
            host.map(|h| 100. * h.memory_used_bytes as f64 / h.memory_total_bytes as f64),
            host.and_then(|h| h.rx_bps),
            host.and_then(|h| h.tx_bps),
            host.and_then(|h| h.read_bps),
            host.and_then(|h| h.write_bps),
            total(|c| c.cpu_percent),
            total(|c| c.memory_bytes.map(|v| v as f64)),
            api.and_then(|s| s.cpu_percent.map(f64::from)),
            api.map(|s| s.memory_bytes as f64),
            api.map(|s| f64::from(s.pool_size - s.pool_idle)),
        ];
        // 卡片可以展示仍有效的上一份快照，曲线和分时均值只接收新的源读数。
        for (at, last, columns) in [
            (host.map(|h| h.sampled_at), &mut seen.host, 0..6),
            (self.machine.containers_at, &mut seen.docker, 6..8),
        ] {
            if let Some(t) = at.filter(|&t| t > *last || *last > self.at + 5) {
                *last = t;
            } else {
                values[columns].fill(None);
            }
        }
        values
    }
}

#[derive(Default)]
pub(super) struct StateData {
    latest: Snapshot,
    history: History,
}
pub(super) type Monitor = Arc<RwLock<StateData>>;

fn now() -> u64 {
    UNIX_EPOCH.elapsed().unwrap_or_default().as_secs()
}

pub(super) fn start(db: PgPool) -> Option<Monitor> {
    let dir = PathBuf::from(std::env::var_os("YOUPU_MONITOR_DIR").filter(|s| !s.is_empty())?);
    fs::create_dir_all(&dir).ok()?;
    let mut file = OpenOptions::new()
        .read(true)
        .write(true)
        .create(true)
        .truncate(false)
        .open(dir.join("samples-v1.bin"))
        .ok()?;
    let source = PathBuf::from(
        std::env::var_os("YOUPU_HOST_SNAPSHOT")
            .unwrap_or_else(|| "/run/host-monitor/current.json".into()),
    );
    let monitor = Monitor::default();
    let weak = Arc::downgrade(&monitor);
    // 隔离文件 I/O 和系统调用。只刷新 API 自身进程，不扫描进程列表，不连接 Docker。
    std::thread::Builder::new()
        .name("resource-sampler".into())
        .spawn(move || {
            let Ok(history) = History::restore(&mut file, now()) else {
                return;
            };
            if let Some(state) = weak.upgrade() {
                state.write().unwrap().history = history;
            }
            let mut sys = System::new();
            let mut disk_ok = true;
            let mut seen = SourceTimes::default();
            while let Some(state) = weak.upgrade() {
                let start = Instant::now();
                let at = now();
                let sample = Snapshot {
                    at,
                    machine: Machine::read(&source, at).unwrap_or_default(),
                    service: Api::sample(&mut sys, &db),
                };
                let values = sample.history_values(&mut seen);
                let recorded = {
                    let mut data = state.write().unwrap();
                    data.latest = sample;
                    data.history.record(at, values)
                };
                if recorded {
                    let ok = write_sample(&mut file, at, values).is_ok();
                    if disk_ok && !ok {
                        eprintln!("Resource history persistence unavailable");
                    }
                    disk_ok = ok;
                }
                drop(state);
                std::thread::sleep(Duration::from_secs(STEP).saturating_sub(start.elapsed()));
            }
        })
        .ok()?;
    Some(monitor)
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Request {
    #[serde(default)]
    range: Range,
}

pub(super) async fn get(
    State(s): State<Service>,
    h: HeaderMap,
    query: Result<Query<Request>, QueryRejection>,
) -> Reply {
    let (tx, _) = super_admin(&s.db, &h).await?;
    tx.commit().await.map_err(unavailable)?;
    let range = query.map_err(|_| BAD)?.0.range;
    let reply = {
        let data = s
            .monitor
            .as_ref()
            .ok_or(Code::NOT_FOUND)?
            .read()
            .map_err(|_| UNAVAILABLE)?;
        let latest = &data.latest;
        let now = now();
        if !fresh(latest.at, now, 45) {
            return Err(UNAVAILABLE);
        }
        let host = latest
            .machine
            .host
            .as_ref()
            .filter(|h| fresh(h.sampled_at, now, 45));
        let containers_at = latest.machine.containers_at.filter(|t| fresh(*t, now, 90));
        let containers = if containers_at.is_some() {
            latest.machine.containers.as_slice()
        } else {
            &[]
        };
        json!({"sampled_at":latest.at,"range":range,"step_seconds":range.step(),
            "host":host,"containers_at":containers_at,"containers":containers,
            "service":latest.service,"history":data.history.points(range,now)})
    };
    let (tx, _) = super_admin(&s.db, &h).await?;
    tx.commit().await.map_err(unavailable)?;
    Ok(Json(reply))
}

#[cfg(test)]
pub(super) fn sample_for_test(db: &PgPool) -> Monitor {
    let mut data = StateData::default();
    data.latest.at = now();
    data.latest.service = Api::sample(&mut System::new(), db);
    data.history.record(
        data.latest.at,
        data.latest.history_values(&mut SourceTimes::default()),
    );
    Arc::new(RwLock::new(data))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fixture() -> serde_json::Value {
        json!({
            "host":{"sampled_at":100,"cpu_percent":42,"memory_used_bytes":1,
              "memory_total_bytes":4,"uptime_seconds":60,"rx_bps":12.5,"tx_bps":0,
              "read_bps":null,"write_bps":11,"drives":[{"name":"C:","used_bytes":9,"total_bytes":20}]},
            "containers_at":95,"containers":[
              {"name":"appa","state":"running","cpu_percent":110,"memory_bytes":3,"restarts":0},
              {"name":"db","state":"running","cpu_percent":5,"memory_bytes":10,"restarts":1},
              {"name":"admin","state":"exited","cpu_percent":null,"memory_bytes":null,"restarts":0}
            ]
        })
    }

    #[test]
    fn host_and_docker_expire_independently_and_total_only_running_containers() {
        let input = fixture().to_string();
        let sample = |at| Snapshot {
            at,
            machine: Machine::parse(input.as_bytes(), at).unwrap(),
            service: None,
        };
        let row = sample(145).history_values(&mut SourceTimes::default());
        assert_eq!(
            row,
            [
                Some(42.),
                Some(25.),
                Some(12.5),
                Some(0.),
                None,
                Some(11.),
                Some(115.),
                Some(13.),
                None,
                None,
                None
            ]
        );
        assert!(sample(146).machine.host.is_none());
        assert_eq!(
            sample(185).history_values(&mut SourceTimes::default())[6],
            Some(115.)
        );
        assert!(sample(186).machine.containers.is_empty());
        assert_eq!(
            sample(186).history_values(&mut SourceTimes::default()),
            [None; 11]
        );
    }

    #[test]
    fn source_timestamps_do_not_repeat_old_data_between_samples() {
        let mut seen = SourceTimes::default();
        let mut history = History::default();
        let mut sample = Snapshot {
            at: 105,
            machine: Machine::parse(fixture().to_string().as_bytes(), 105).unwrap(),
            service: Some(Api {
                cpu_percent: Some(2.),
                memory_bytes: 5,
                uptime_seconds: 18,
                pool_size: 3,
                pool_idle: 1,
            }),
        };
        for at in [105, 120, 135, 150] {
            sample.at = at;
            if at == 120 {
                let host = sample.machine.host.as_mut().unwrap();
                host.sampled_at = 115;
                host.cpu_percent = Some(80.);
            }
            if at == 135 {
                sample.machine.containers_at = Some(125);
                sample.machine.containers[0].cpu_percent = Some(10.);
            }
            history.record(at, sample.history_values(&mut seen));
        }
        let rows = history.points(Range::Live, 150);
        assert_eq!(rows[1]["host_cpu"], 80.);
        assert!(rows[1]["docker_cpu"].is_null());
        assert!(rows[2]["host_cpu"].is_null());
        assert_eq!(rows[2]["docker_cpu"], 15.);
        assert!(rows[3]["docker_cpu"].is_null());
        assert!(rows.iter().all(|v| v["api_cpu"] == 2.));
        let day = history.points(Range::Day, 150);
        assert_eq!(day[0]["host_cpu"], 61.);
        assert_eq!(day[0]["docker_cpu"], 65.);
    }

    #[test]
    fn private_names_paths_and_unknown_metrics_are_not_returned() {
        let mut raw = fixture();
        raw["host"]["drives"][0]["name"] = json!("C:/private");
        raw["containers"][0]["name"] = json!("other-service");
        let machine = Machine::parse(raw.to_string().as_bytes(), 100).unwrap();
        assert!(machine.host.is_none());
        assert!(machine.containers_at.is_none());
        assert!(machine.containers.is_empty());
        raw["host"]["log"] = json!("unexpected");
        assert!(Machine::parse(raw.to_string().as_bytes(), 100).is_none());
    }
}
