use super::*;
use sources::{SourceAdapter, Today};
use std::io::Read;

fn policy(c: Channel) -> Policy {
    config()
        .ok()
        .and_then(|mut cfg| cfg.sources.remove(c.name()))
        .unwrap_or_default()
}

pub async fn command(cmd: &str, name: &str) -> Result<()> {
    let c = Channel::ALL
        .into_iter()
        .find(|c| c.name() == name)
        .ok_or("unknown channel")?;
    if cmd == "preview" {
        let mut html = String::new();
        std::io::stdin().take(2_000_001).read_to_string(&mut html)?;
        if html.len() > 2_000_000 {
            return Err("oversize".into());
        }
        let rows = Today(c).parse(&html)?;
        println!("{name} 识别 {} 条，未写入数据库", rows.len());
        return Ok(());
    }
    if cmd != "collect" {
        return Err("unknown command".into());
    }
    let p = config()
        .map_err(|_| "来源配置无效")?
        .sources
        .remove(name)
        .ok_or("未配置此栏目")?;
    if let Some(reason) = p.blocked_reason(Utc::now()) {
        return Err(reason.into());
    }
    let store = Store::connect(&env::var("DATABASE_URL")?).await?;
    match once(&store, c, &p).await? {
        Outcome::Saved(count) => println!("{name} 本次解析 {count} 条，已去重并同步"),
        Outcome::Skipped => println!("{name} 正在采集或未到允许的检查时间，未重复请求"),
        Outcome::Failed(reason) => return Err(reason.into()),
    }
    Ok(())
}

enum Outcome {
    Saved(usize),
    Skipped,
    Failed(&'static str),
}

// Both the operator command and the scheduler use this path. No public HTTP trigger.
async fn once(store: &Store, c: Channel, p: &Policy) -> Result<Outcome> {
    let client = sources::client()?;
    let at = Utc::now();
    if !p.allowed(at) || policy(c) != *p {
        return Ok(Outcome::Failed("policy_changed"));
    }
    if !store.reserve(c, at, p.interval_seconds).await? {
        return Ok(Outcome::Skipped);
    }
    if !p.allowed(Utc::now()) || policy(c) != *p {
        store.failed(c, at, "policy_changed").await?;
        return Ok(Outcome::Failed("policy_changed"));
    }
    let result = sources::collect(&client, c, p).await;
    if !p.allowed(Utc::now()) || policy(c) != *p {
        store.failed(c, at, "policy_changed").await?;
        return Ok(Outcome::Failed("policy_changed"));
    }
    match result {
        Ok(items) => {
            let limit = p
                .allowed_until
                .unwrap()
                .min(at + Duration::hours(p.retain_hours.into()));
            if limit <= Utc::now() {
                store.failed(c, at, "expired").await?;
                return Ok(Outcome::Failed("expired"));
            }
            store.withdraw(c, &p.withdrawn).await?;
            store.commit(c, at, &items, limit).await?;
            Ok(Outcome::Saved(items.len()))
        }
        Err(reason) => {
            store.failed(c, at, reason).await?;
            Ok(Outcome::Failed(reason))
        }
    }
}

pub async fn worker(store: Store, snapshot: Arc<Snapshot>, c: Channel) -> Result<()> {
    let mut active = None;
    let mut seen = None;
    let mut expires = Utc::now();
    loop {
        let p = policy(c);
        let at = Utc::now();
        let allowed = p.allowed(at);
        let changed = active.as_ref() != Some(&(p.clone(), allowed));
        if changed {
            snapshot.publish(c, Section::default(), None);
            tracing::info!(
                channel = c.name(),
                enabled = allowed,
                manual_only = p.manual_only,
                "source policy applied"
            );
            active = Some((p.clone(), allowed));
        }
        if allowed {
            let attempt = store.attempt(c).await?;
            if changed || attempt != seen || at >= expires {
                expires = refresh(&store, &snapshot, c, &p).await?;
                seen = attempt;
            }
            let due = seen
                .as_ref()
                .is_none_or(|(last, _)| at >= *last + Duration::seconds(p.interval_seconds.into()));
            if !p.manual_only && due {
                match once(&store, c, &p).await? {
                    Outcome::Saved(count) => {
                        tracing::info!(channel = c.name(), count, "list synchronized");
                        continue;
                    }
                    Outcome::Failed(reason) => {
                        tracing::warn!(channel = c.name(), reason, "check failed");
                        continue;
                    }
                    Outcome::Skipped => {}
                }
            }
        } else if changed || at >= expires {
            store.withdraw(c, &p.withdrawn).await?;
            let cutoff = if p.allowed_until.is_some_and(|d| d <= at) {
                at
            } else {
                DateTime::<Utc>::UNIX_EPOCH
            };
            store.prune(c, cutoff).await?;
            expires = store.expiry(c).await?.unwrap_or(DateTime::<Utc>::MAX_UTC);
        }
        tokio::time::sleep(Wait::from_secs(2)).await;
    }
}
