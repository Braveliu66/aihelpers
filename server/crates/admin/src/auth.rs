use super::*;
use aes_gcm::{Aes256Gcm, KeyInit, Nonce, aead::Aead};
use argon2::{Argon2, PasswordHash, PasswordHasher, PasswordVerifier, password_hash::SaltString};
use rand::{RngCore, rngs::OsRng};
use sha2::{Digest, Sha256};
use std::collections::{HashMap, VecDeque};
use totp_rs::{Algorithm, TOTP};
const LOGIN: Error = Error(Code::FORBIDDEN, "账号、密码或动态码无效，请使用新的动态码");
const COOKIE: &str = "__Host-youpu-admin=";
type DigestKey = [u8; 32];
#[derive(Default)]
pub struct Auth {
    sessions: HashMap<DigestKey, (String, Instant)>,
    attempts: VecDeque<Instant>,
    pending: Option<(DigestKey, Vec<u8>, Instant)>,
}
fn token(headers: &HeaderMap) -> Result<DigestKey> {
    let v = headers
        .get(header::COOKIE)
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.split(';').find_map(|k| k.trim().strip_prefix(COOKIE)))
        .ok_or(DENIED)?;
    Ok(Sha256::digest(v).into())
}
impl Auth {
    pub fn current(&mut self, h: &HeaderMap) -> Result<String> {
        self.sessions
            .retain(|_, (_, t)| t.elapsed() < Duration::from_secs(8 * 3600));
        Ok(self.sessions.get(&token(h)?).ok_or(DENIED)?.0.clone())
    }
    fn throttle(&mut self) -> Result<()> {
        self.attempts
            .retain(|t| t.elapsed() < Duration::from_secs(60));
        if self.attempts.len() >= 8 {
            return Err(Error(Code::TOO_MANY_REQUESTS, "请稍后重试"));
        }
        self.attempts.push_back(Instant::now());
        Ok(())
    }
}
fn random<const N: usize>() -> [u8; N] {
    let mut x = [0; N];
    OsRng.fill_bytes(&mut x);
    x
}
fn seal(key: &[u8; 32], raw: &[u8]) -> Vec<u8> {
    let nonce = random::<12>();
    let encrypted = Aes256Gcm::new(key.into())
        .encrypt(Nonce::from_slice(&nonce), raw)
        .expect("secret length");
    [nonce.to_vec(), encrypted].concat()
}
fn otp(name: &str, raw: Vec<u8>) -> TOTP {
    TOTP::new(
        Algorithm::SHA1,
        6,
        0,
        30,
        raw,
        Some("Youpu".into()),
        name.into(),
    )
    .expect("validated owner")
}
fn hash(pass: &str) -> Option<String> {
    if !(8..=128).contains(&pass.chars().count()) || pass.trim().is_empty() {
        return None;
    }
    Some(
        Argon2::default()
            .hash_password(pass.as_bytes(), &SaltString::generate(&mut OsRng))
            .ok()?
            .to_string(),
    )
}
pub async fn init(
    db: &PgPool,
    key: &[u8; 32],
) -> std::result::Result<(), Box<dyn std::error::Error>> {
    if sqlx::query_scalar::<_, bool>("SELECT EXISTS(SELECT 1 FROM management.owner)")
        .fetch_one(db)
        .await?
    {
        return Err("管理员已创建".into());
    }
    println!("管理员用户名（3–32 位字母、数字或下划线）");
    let mut line = String::new();
    std::io::stdin().read_line(&mut line)?;
    let name = line.trim();
    if !(3..=32).contains(&name.len())
        || !name.chars().all(|c| c.is_ascii_alphanumeric() || c == '_')
    {
        return Err("无效用户名".into());
    }
    let password = rpassword::prompt_password("管理员密码（8–128 位） ")?;
    let encoded = hash(&password).ok_or("密码长度不符")?;
    if rpassword::prompt_password("重复密码 ")? != password {
        return Err("密码不一致".into());
    }
    let raw = random::<20>();
    let t = otp(name, raw.to_vec());
    let qr = qrcode::QrCode::new(t.get_url())?;
    println!(
        "请使用验证器扫码绑定，勿保存或分享此二维码\n{}",
        qr.render::<qrcode::render::unicode::Dense1x2>().build()
    );
    let code = rpassword::prompt_password("验证器动态码 ")?;
    if !t.check_current(code.trim())? {
        return Err("动态码无效".into());
    }
    sqlx::query("INSERT INTO management.owner(username,hash,secret) VALUES($1,$2,$3)")
        .bind(name)
        .bind(encoded)
        .bind(seal(key, &raw))
        .execute(db)
        .await?;
    data::audit(db, name, "auth/init", "", "初始化", true)
        .await
        .map_err(|_| "audit failed")?;
    print!("\x1b[2J\x1b[3J\x1b[H");
    Ok(())
}
async fn verify(s: &Service, name: &str, v: &Value) -> Result<()> {
    let (encoded, encrypted): (String, Vec<u8>) =
        sqlx::query_as("SELECT hash,secret FROM management.owner WHERE username=$1")
            .bind(name)
            .fetch_optional(&s.db)
            .await?
            .ok_or(LOGIN)?;
    let pass = field(v, "password")?.to_owned();
    let valid = tokio::task::spawn_blocking(move || {
        PasswordHash::new(&encoded).is_ok_and(|h| {
            Argon2::default()
                .verify_password(pass.as_bytes(), &h)
                .is_ok()
        })
    })
    .await
    .unwrap_or(false);
    if !valid || encrypted.len() < 28 {
        return Err(LOGIN);
    }
    let raw = Aes256Gcm::new((&s.key).into())
        .decrypt(Nonce::from_slice(&encrypted[..12]), &encrypted[12..])
        .map_err(|_| LOGIN)?;
    let now = chrono::Utc::now().timestamp();
    if !otp(name, raw).check(field(v, "code")?, now as u64) {
        return Err(LOGIN);
    }
    if sqlx::query("UPDATE management.owner SET last_step=$1 WHERE last_step<$1")
        .bind(now / 30)
        .execute(&s.db)
        .await?
        .rows_affected()
        != 1
    {
        return Err(LOGIN);
    }
    Ok(())
}
pub async fn handle(s: &Service, h: &HeaderMap, path: &str, v: Value) -> Result<Response> {
    let mut auth = s.auth.lock().await;
    let login = path == "auth/login";
    let name = if login {
        field(&v, "username")?.to_string()
    } else {
        auth.current(h)?
    };
    let mut cookie = String::new();
    let mut body = json!({"username":name});
    if !matches!(
        path,
        "auth/login"
            | "auth/logout"
            | "auth/enroll"
            | "auth/password"
            | "auth/confirm"
            | "auth/review-device"
    ) {
        return Err(INVALID);
    }
    if path != "auth/logout" {
        auth.throttle()?;
        if path != "auth/confirm"
            && let Err(e) = verify(s, &name, &v).await
        {
            data::audit(&s.db, "—", "auth/verify", "", "验证失败", false).await?;
            return Err(e);
        }
    }
    match path {
        "auth/review-device" => {
            return Ok(Json(issue_device(&s.db, &name, &v).await?).into_response());
        }
        "auth/login" => {
            let raw = hex::encode(random::<32>());
            auth.sessions
                .insert(Sha256::digest(&raw).into(), (name.clone(), Instant::now()));
            cookie = raw;
        }
        "auth/logout" => {
            auth.sessions.remove(&token(h)?);
        }
        "auth/password" => {
            let pass = field(&v, "nextPassword")?.to_owned();
            let encoded = tokio::task::spawn_blocking(move || hash(&pass))
                .await
                .map_err(|_| INVALID)?
                .ok_or(INVALID)?;
            sqlx::query("UPDATE management.owner SET hash=$1")
                .bind(encoded)
                .execute(&s.db)
                .await?;
            auth.sessions.clear();
            auth.pending = None;
        }
        "auth/enroll" => {
            let raw = random::<20>().to_vec();
            let qr = qrcode::QrCode::new(otp(&name, raw.clone()).get_url()).map_err(|_| INVALID)?;
            body = json!({"qr":qr.render::<qrcode::render::svg::Color>().build()});
            auth.pending = Some((token(h)?, raw, Instant::now()));
        }
        "auth/confirm" => {
            let (owner, raw, created) = auth.pending.as_ref().ok_or(CONFLICT)?;
            if *owner != token(h)? || created.elapsed().as_secs() > 300 {
                return Err(CONFLICT);
            }
            let now = chrono::Utc::now().timestamp();
            if !otp(&name, raw.clone()).check(field(&v, "code")?, now as u64) {
                return Err(LOGIN);
            }
            sqlx::query("UPDATE management.owner SET secret=$1,last_step=$2")
                .bind(seal(&s.key, raw))
                .bind(now / 30)
                .execute(&s.db)
                .await?;
            auth.sessions.clear();
            auth.pending = None;
        }
        _ => return Err(INVALID),
    }
    data::audit(&s.db, &name, path, "", "", true).await?;
    let mut response = Json(body).into_response();
    if path != "auth/enroll" {
        let age = if login { 28800 } else { 0 };
        response.headers_mut().insert(
            header::SET_COOKIE,
            format!("{COOKIE}{cookie}; Secure; HttpOnly; SameSite=Strict; Path=/; Max-Age={age}")
                .parse()
                .unwrap(),
        );
    }
    Ok(response)
}

async fn issue_device(db: &PgPool, owner: &str, v: &Value) -> Result<Value> {
    let label = field(v, "label")?.trim();
    let role = match v.get("role") {
        None => "admin",
        Some(value) => value.as_str().ok_or(INVALID)?,
    };
    let account = match v.get("account") {
        Some(_) => field(v, "account")?.trim(),
        None if role == "super_admin" => owner,
        None => label,
    };
    if [label, account]
        .iter()
        .any(|v| v.chars().count() > 40 || v.chars().any(char::is_control))
    {
        return Err(INVALID);
    }
    let reason = match role {
        "admin" if !account.eq_ignore_ascii_case(owner) => "签发普通管理员配对码",
        "super_admin" if account == owner => "签发本人超级管理员配对码",
        _ => return Err(INVALID),
    };
    let code = hex::encode(random::<16>());
    let mut tx = db.begin().await?;
    // 同名账号只能复用原角色。签发配对码不能变更权限。
    sqlx::query(
        "INSERT INTO management.mobile_admin(name,role) VALUES($1,$2) ON CONFLICT DO NOTHING",
    )
    .bind(account)
    .bind(role)
    .execute(&mut *tx)
    .await?;
    let id: String = sqlx::query_scalar(
        "INSERT INTO management.review_device(actor,label,pair_digest,admin_id)
         SELECT $1,$2,$3,id FROM management.mobile_admin WHERE name=$4 AND role=$5
         RETURNING id::text",
    )
    .bind(owner)
    .bind(label)
    .bind(Sha256::digest(&code).to_vec())
    .bind(account)
    .bind(role)
    .fetch_optional(&mut *tx)
    .await?
    .ok_or(CONFLICT)?;
    data::audit(&mut *tx, owner, "auth/review-device", &id, reason, true).await?;
    tx.commit().await?;
    Ok(json!({"id":id,"code":code}))
}

pub async fn devices(db: &PgPool, actor: &str) -> Result<Value> {
    let items: Vec<Value> = sqlx::query_scalar(
        "SELECT jsonb_build_object('id',d.id,'label',d.label,'created',d.created,'paired',d.paired,
         'account',a.name,'role',coalesce(a.role,'admin'))
         FROM management.review_device d LEFT JOIN management.mobile_admin a ON a.id=d.admin_id
         WHERE d.actor=$1 AND d.revoked IS NULL
         AND (d.paired IS NOT NULL OR d.created>now()-interval '5 minutes') ORDER BY d.created DESC",
    )
    .bind(actor)
    .fetch_all(db)
    .await?;
    Ok(json!({"items":items}))
}

pub async fn revoke_device(db: &PgPool, actor: &str, v: &Value) -> Result<Response> {
    let id = field(v, "id")?;
    let reason = field(v, "reason")?;
    if reason.chars().count() > 150 || reason.contains('\0') {
        return Err(INVALID);
    }
    let mut tx = db.begin().await?;
    let n = sqlx::query(
        "UPDATE management.review_device SET revoked=now()
         WHERE id::text=$1 AND actor=$2 AND revoked IS NULL",
    )
    .bind(id)
    .bind(actor)
    .execute(&mut *tx)
    .await?;
    if n.rows_affected() != 1 {
        return Err(CONFLICT);
    }
    data::audit(&mut *tx, actor, "review-devices/revoke", id, reason, true).await?;
    tx.commit().await?;
    Ok(Json(json!({"ok":true})).into_response())
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn review_device_requires_origin_fresh_password_and_otp_then_revokes() {
    let db = crate::data::friendship_tests::review_db().await;
    let name = "review_fixture";
    let password = hex::encode(random::<16>());
    let secret = random::<20>();
    let key = random::<32>();
    sqlx::query("INSERT INTO management.owner(username,hash,secret) VALUES($1,$2,$3)")
        .bind(name)
        .bind(hash(&password).unwrap())
        .bind(seal(&key, &secret))
        .execute(&db)
        .await
        .unwrap();
    let mut auth = Auth::default();
    let raw = hex::encode(random::<32>());
    auth.sessions
        .insert(Sha256::digest(&raw).into(), (name.into(), Instant::now()));
    let s = Arc::new(Service {
        endpoints: monitor::Endpoints::new(false),
        db: db.clone(),
        auth: Mutex::new(auth),
        key,
        samples: RwLock::new(Value::Null),
        last_view: RwLock::new(None),
        alerts: RwLock::new(Value::Null),
        http: reqwest::Client::new(),
        metrics_password: String::new(),
    });
    let mut headers = HeaderMap::new();
    headers.insert(header::COOKIE, format!("{COOKIE}{raw}").parse().unwrap());
    let path = || Path("auth/review-device".to_string());
    let input = |pass: &str| {
        Json(json!({"label":"审核测试","password":pass,
        "code":otp(name,secret.to_vec()).generate_current().unwrap()}))
    };
    assert!(matches!(
        write(State(s.clone()), headers.clone(), path(), input(&password)).await,
        Err(Error(Code::FORBIDDEN, _))
    ));
    headers.insert(header::ORIGIN, ORIGIN.parse().unwrap());
    assert!(matches!(
        write(State(s.clone()), headers.clone(), path(), input("invalid")).await,
        Err(Error(Code::FORBIDDEN, _))
    ));
    // 避开本机验证密码时恰好跨过动态码窗口，保持与正式入口相同的零容差。
    let remaining = 30 - chrono::Utc::now().timestamp().rem_euclid(30);
    if remaining < 6 {
        tokio::time::sleep(Duration::from_secs(remaining as u64)).await;
    }
    let pair = input(&password);
    let response = write(State(s.clone()), headers.clone(), path(), pair.clone())
        .await
        .map_err(|e| e.0)
        .unwrap();
    assert!(!response.headers().contains_key(header::SET_COOKIE));
    assert!(matches!(
        write(State(s.clone()), headers.clone(), path(), pair).await,
        Err(Error(Code::FORBIDDEN, _))
    ));
    let bytes = axum::body::to_bytes(response.into_body(), 2048)
        .await
        .unwrap();
    let body: Value = serde_json::from_slice(&bytes).unwrap();
    let listed = devices(&db, name).await.map_err(|e| e.0).unwrap();
    assert_eq!(listed["items"][0]["id"], body["id"]);
    assert_eq!(listed["items"][0]["account"], "审核测试");
    assert_eq!(listed["items"][0]["role"], "admin");
    assert!(!listed.to_string().contains(body["code"].as_str().unwrap()));
    let revoke = Json(json!({"id":body["id"],"reason":"撤销合成手机"}));
    assert!(
        write(
            State(s),
            headers,
            Path("review-devices/revoke".into()),
            revoke
        )
        .await
        .is_ok()
    );
    assert!(
        devices(&db, name).await.map_err(|e| e.0).unwrap()["items"]
            .as_array()
            .unwrap()
            .is_empty()
    );
    for invalid in [
        json!({"label":"本人","role":"owner"}),
        json!({"label":"本人","role":"super_admin","account":"审核测试"}),
        json!({"label":name}),
        json!({"label":"冒用","role":"admin","account":name.to_ascii_uppercase()}),
    ] {
        assert!(matches!(
            issue_device(&db, name, &invalid).await,
            Err(Error(Code::BAD_REQUEST, _))
        ));
    }
    for label in ["第一台", "第二台"] {
        issue_device(&db, name, &json!({"label":label,"role":"super_admin"}))
            .await
            .map_err(|e| e.0)
            .unwrap();
    }
    let listed = devices(&db, name).await.map_err(|e| e.0).unwrap();
    let items = listed["items"].as_array().unwrap();
    assert_eq!(items.len(), 2);
    assert!(
        items
            .iter()
            .all(|d| d["role"] == "super_admin" && d["account"] == name)
    );
    sqlx::query("DELETE FROM management.review_device WHERE actor=$1")
        .bind(name)
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("DELETE FROM management.mobile_admin WHERE name IN ($1,'审核测试')")
        .bind(name)
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("DELETE FROM management.owner WHERE username=$1")
        .bind(name)
        .execute(&db)
        .await
        .unwrap();
}

#[test]
fn admin_password_accepts_eight_to_128_characters() {
    assert!(hash(&"a".repeat(7)).is_none());
    assert!(hash(&"a".repeat(8)).is_some());
    assert!(hash(&"a".repeat(128)).is_some());
    assert!(hash(&"a".repeat(129)).is_none());
    assert!(hash(&" ".repeat(8)).is_none());
}
