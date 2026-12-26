use axum::http::StatusCode;
use futures_util::TryStreamExt;
use rand::{RngCore, rngs::OsRng};
use ring::aead::{AES_256_GCM, Aad, LessSafeKey, Nonce, UnboundKey};
use sqlx::{
    Executor, PgPool,
    postgres::{PgConnectOptions, PgPoolOptions},
};
use std::{
    collections::{HashMap, HashSet},
    env,
    sync::Arc,
    time::Duration,
};
use tokio::sync::OnceCell;
use uuid::Uuid;

// 按字节分批，避免一次加载 100 张照片。
pub(super) const BATCH_BYTES: usize = 1024 * 1024;
type ResultCode<T> = Result<T, StatusCode>;
const UNAVAILABLE: StatusCode = StatusCode::SERVICE_UNAVAILABLE;

#[derive(Clone, Default)]
pub struct Relays(Arc<HashMap<String, School>>);

struct School {
    pool: PgPool,
    ready: OnceCell<()>,
    key: LessSafeKey,
}

impl Relays {
    pub fn from_env(main: &PgPool) -> Result<Self, String> {
        match env::var("YOUPU_MARKET_RELAYS") {
            Ok(raw) => Self::configure(
                main,
                &raw,
                &env::var("YOUPU_MARKET_KEY").unwrap_or_default(),
            ),
            Err(env::VarError::NotPresent) => Ok(Self::default()),
            Err(_) => Err("invalid YOUPU_MARKET_RELAYS".into()),
        }
    }

    fn configure(main: &PgPool, raw: &str, key: &str) -> Result<Self, String> {
        let config: HashMap<String, String> =
            serde_json::from_str(raw).map_err(|_| "invalid YOUPU_MARKET_RELAYS")?;
        if config.is_empty() {
            return Ok(Self::default());
        }
        let mut bytes = [0; 32];
        hex::decode_to_slice(key, &mut bytes).map_err(|_| "invalid YOUPU_MARKET_KEY")?;
        let mut names = HashSet::new();
        let primary = main.connect_options();
        names.insert(
            primary
                .get_database()
                .unwrap_or(primary.get_username())
                .to_owned(),
        );
        let mut schools = HashMap::new();
        for (school, url) in config {
            let options: PgConnectOptions = url.parse().map_err(|_| "invalid relay URL")?;
            let name = options.get_database().ok_or("missing relay database")?;
            if school.trim().is_empty() || name.is_empty() || !names.insert(name.to_owned()) {
                return Err("a distinct relay database is required per school".into());
            }
            let pool = PgPoolOptions::new()
                .max_connections(4)
                .acquire_timeout(Duration::from_secs(5))
                .connect_lazy_with(options);
            let key = UnboundKey::new(&AES_256_GCM, &bytes).map_err(|_| "invalid relay key")?;
            schools.insert(
                school,
                School {
                    pool,
                    ready: OnceCell::new(),
                    key: LessSafeKey::new(key),
                },
            );
        }
        Ok(Self(Arc::new(schools)))
    }

    pub fn enabled(&self, school: &str) -> bool {
        self.0.contains_key(school)
    }

    pub async fn init(&self) -> Result<(), String> {
        let mut result = Ok(());
        for school in self.0.keys() {
            if self.school(school).await.is_err() {
                result = Err("market relay initialization failed".into());
            }
        }
        result
    }

    // 首次连接校验库归属。即使路由误改，也不能把旧校数据库重新标记为别的学校。
    async fn school(&self, school: &str) -> ResultCode<&School> {
        let target = self.0.get(school).ok_or(UNAVAILABLE)?;
        target
            .ready
            .get_or_try_init(|| async {
                let mut tx = target.pool.begin().await.map_err(|_| UNAVAILABLE)?;
                tx.execute(include_str!("relay/schema.sql"))
                    .await
                    .map_err(|_| UNAVAILABLE)?;
                sqlx::query(
                    "INSERT INTO market_relay_owner(school) VALUES ($1) ON CONFLICT DO NOTHING",
                )
                .bind(school)
                .execute(&mut *tx)
                .await
                .map_err(|_| UNAVAILABLE)?;
                let owner: String = sqlx::query_scalar("SELECT school FROM market_relay_owner")
                    .fetch_one(&mut *tx)
                    .await
                    .map_err(|_| UNAVAILABLE)?;
                if owner != school {
                    return Err(UNAVAILABLE);
                }
                tx.commit().await.map_err(|_| UNAVAILABLE)
            })
            .await?;
        Ok(target)
    }

    pub async fn put(
        &self,
        school: &str,
        id: Uuid,
        thread: Uuid,
        sender: i64,
        recipient: i64,
        body: &str,
    ) -> ResultCode<()> {
        let relay = self.school(school).await?;
        let aad = format!("{school}:{id}:{thread}:{sender}:{recipient}");
        let mut nonce = [0; 12];
        OsRng.try_fill_bytes(&mut nonce).map_err(|_| UNAVAILABLE)?;
        let mut sealed = body.as_bytes().to_vec();
        relay
            .key
            .seal_in_place_append_tag(
                Nonce::assume_unique_for_key(nonce),
                Aad::from(aad.as_bytes()),
                &mut sealed,
            )
            .map_err(|_| UNAVAILABLE)?;
        let inserted = sqlx::query(
            "INSERT INTO market_transfer(id,thread,sender,recipient,nonce,payload)
                VALUES ($1,$2,$3,$4,$5,$6) ON CONFLICT DO NOTHING",
        )
        .bind(id)
        .bind(thread)
        .bind(sender)
        .bind(recipient)
        .bind(nonce.as_slice())
        .bind(sealed)
        .execute(&relay.pool)
        .await
        .map_err(|_| UNAVAILABLE)?;
        if inserted.rows_affected() == 0 {
            // 重试不刷新过期时间，也不能复用同一 ID 偷换收件人或内容。
            let (nonce,payload):(Vec<u8>,Vec<u8>) = sqlx::query_as(
                "SELECT nonce,payload FROM market_transfer WHERE id=$1 AND thread=$2 AND sender=$3 AND recipient=$4 AND expires_at>now()")
                .bind(id).bind(thread).bind(sender).bind(recipient).fetch_optional(&relay.pool).await
                .map_err(|_| UNAVAILABLE)?.ok_or(StatusCode::CONFLICT)?;
            if relay.open(&aad, nonce, payload)? != body {
                return Err(StatusCode::CONFLICT);
            }
        }
        Ok(())
    }

    pub async fn get(
        &self,
        school: &str,
        recipient: i64,
        ids: &[Uuid],
    ) -> ResultCode<Vec<(Uuid, String)>> {
        let relay = self.school(school).await?;
        type Envelope = (Uuid, Uuid, i64, Vec<u8>, Vec<u8>);
        let mut rows = sqlx::query_as::<_, Envelope>(
            "SELECT id,thread,sender,nonce,payload FROM market_transfer
             WHERE recipient=$1 AND id=ANY($2) AND expires_at>now() ORDER BY created_at,id",
        )
        .bind(recipient)
        .bind(ids)
        .fetch(&relay.pool);
        let mut batch = Vec::new();
        let mut size = 0;
        while let Some((id, thread, sender, nonce, payload)) =
            rows.try_next().await.map_err(|_| UNAVAILABLE)?
        {
            let aad = format!("{school}:{id}:{thread}:{sender}:{recipient}");
            let body = relay.open(&aad, nonce, payload)?;
            size += body.len();
            batch.push((id, body));
            if size >= BATCH_BYTES {
                break;
            }
        }
        Ok(batch)
    }

    pub async fn remove(&self, school: &str, ids: &[Uuid]) -> ResultCode<()> {
        sqlx::query("DELETE FROM market_transfer WHERE id=ANY($1)")
            .bind(ids)
            .execute(&self.school(school).await?.pool)
            .await
            .map_err(|_| UNAVAILABLE)?;
        Ok(())
    }

    pub async fn cleanup(&self) -> ResultCode<()> {
        let mut result = Ok(());
        for school in self.0.keys() {
            let Ok(relay) = self.school(school).await else {
                result = Err(UNAVAILABLE);
                continue;
            };
            if sqlx::query("DELETE FROM market_transfer WHERE expires_at<=now()")
                .execute(&relay.pool)
                .await
                .is_err()
            {
                result = Err(UNAVAILABLE);
            }
        }
        result
    }

    #[cfg(test)]
    pub async fn for_test(main: &PgPool) -> Self {
        use sqlx::ConnectOptions;
        let options = main.connect_options();
        assert_eq!(options.get_host(), "127.0.0.1");
        assert_eq!(options.get_database(), Some("aihelper_test"));
        assert_eq!(
            sqlx::query_scalar::<_, String>("SELECT current_database()")
                .fetch_one(main)
                .await
                .unwrap(),
            "aihelper_test"
        );
        let mut routes = HashMap::new();
        for school in ["hitwh", "sdu"] {
            let name = format!("market_test_{school}_{}", Uuid::new_v4().simple());
            sqlx::query(&format!("CREATE DATABASE {name}"))
                .execute(main)
                .await
                .unwrap();
            let url = options.as_ref().clone().database(&name).to_url_lossy();
            routes.insert(school, url.to_string());
        }
        let relays = Self::configure(
            main,
            &serde_json::to_string(&routes).unwrap(),
            &"31".repeat(32),
        )
        .unwrap();
        relays.init().await.unwrap();
        relays
    }
}

impl School {
    fn open(&self, aad: &str, nonce: Vec<u8>, mut payload: Vec<u8>) -> ResultCode<String> {
        let nonce = Nonce::try_assume_unique_for_key(&nonce).map_err(|_| UNAVAILABLE)?;
        let plain = self
            .key
            .open_in_place(nonce, Aad::from(aad.as_bytes()), &mut payload)
            .map_err(|_| UNAVAILABLE)?;
        String::from_utf8(plain.to_vec()).map_err(|_| UNAVAILABLE)
    }
}

#[cfg(test)]
#[path = "relay/tests.rs"]
mod tests;
