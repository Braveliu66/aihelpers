use super::{Code, HeaderMap, Json, Reply, Service, State, Value, json, super_admin, unavailable};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use sysinfo::{DiskRefreshKind, Disks, ProcessesToUpdate, System};
use tokio::sync::Mutex;

// 只缓存一份与身份无关的数值快照。每次读取（包括命中缓存）都先检查设备和角色。
static LAST: Mutex<Option<(Instant, Value)>> = Mutex::const_new(None);

pub(super) async fn snapshot(State(s): State<Service>, h: HeaderMap) -> Reply {
    let (tx, _) = super_admin(&s.db, &h).await?;
    tx.commit().await.map_err(unavailable)?;
    // 等待系统采样时释放数据库连接。返回前复核期间发生的降级和撤权。
    let mut sample = latest().await?;
    let size = s.db.size();
    sample["pool_size"] = json!(size);
    sample["pool_idle"] = json!(s.db.num_idle().min(size as usize));
    let (tx, _) = super_admin(&s.db, &h).await?;
    tx.commit().await.map_err(unavailable)?;
    Ok(Json(sample))
}

async fn latest() -> Result<Value, Code> {
    let mut last = LAST.lock().await;
    if let Some((at, sample)) = &*last
        && at.elapsed() < Duration::from_secs(5)
    {
        return Ok(sample.clone());
    }
    let sample = tokio::task::spawn_blocking(measure)
        .await
        .map_err(|_| Code::SERVICE_UNAVAILABLE)?;
    *last = Some((Instant::now(), sample.clone()));
    Ok(sample)
}

fn measure() -> Value {
    let mut system = System::new();
    system.refresh_cpu_usage();
    // CPU 使用率需要两次读数。只在查看时采样，不向手机开放监控后台。
    std::thread::sleep(sysinfo::MINIMUM_CPU_UPDATE_INTERVAL);
    system.refresh_cpu_usage();
    system.refresh_memory();
    let pid = sysinfo::Pid::from_u32(std::process::id());
    system.refresh_processes(ProcessesToUpdate::Some(&[pid]), true);
    let api = system.process(pid);
    let memory = system.total_memory();
    let disks = Disks::new_with_refreshed_list_specifics(DiskRefreshKind::nothing().with_storage());
    let disk = std::env::current_dir().ok().and_then(|dir| {
        disks
            .iter()
            .filter(|d| d.total_space() > 0 && dir.starts_with(d.mount_point()))
            .max_by_key(|d| d.mount_point().components().count())
    });
    let container = std::env::var("YOUPU_CONTAINER").as_deref() == Ok("1");
    json!({
        "sampled_at": SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_secs(),
        "scope": if container { "container" } else { "host" },
        "cpu_percent": (!system.cpus().is_empty()).then(|| system.global_cpu_usage().clamp(0., 100.)),
        "memory_used_bytes": (memory > 0).then(|| system.used_memory()),
        "memory_total_bytes": (memory > 0).then_some(memory),
        "disk_used_bytes": disk.map(|d| d.total_space().saturating_sub(d.available_space())),
        "disk_total_bytes": disk.map(|d| d.total_space()),
        "api_memory_bytes": api.map(|p| p.memory()),
        "uptime_seconds": api.map(|p| p.run_time()),
    })
}
