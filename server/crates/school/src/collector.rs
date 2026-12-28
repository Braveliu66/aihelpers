//! 授权专用账号。数据库仅存密文，服务器本地密钥按浏览器和验证请求分离。
use crate::{
    academic::Result,
    entry,
    mobile::{self, Action, Stage},
};
use aes_gcm::{
    Aes256Gcm, KeyInit, Nonce,
    aead::{Aead, AeadCore, OsRng, Payload},
};
use sqlx::PgPool;
use std::{fs, io::Write, time::Duration};
use tokio::sync::{mpsc, watch};
use uuid::Uuid;

const DB: &str = "collector_db";
const KEY: &str = "collector_key";
const STALE: &str = "permission_changed";
// 命令行逐栏任务和定时服务可能属于不同进程。锁随句柄关闭释放。
pub(crate) fn lock(id: Uuid) -> Result<Option<fs::File>> {
    let dir = std::path::Path::new(crate::rooms::PROFILE_ROOT).join(id.to_string());
    fs::create_dir_all(&dir).map_err(|_| "collector_lock")?;
    let lock = fs::OpenOptions::new()
        .create(true)
        .truncate(false)
        .write(true)
        .open(dir.join("collector.lock"))
        .map_err(|_| "collector_lock")?;
    match lock.try_lock() {
        Ok(()) => Ok(Some(lock)),
        Err(std::fs::TryLockError::WouldBlock) => Ok(None),
        Err(_) => Err("collector_lock"),
    }
}

fn path(id: Uuid) -> std::path::PathBuf {
    std::path::Path::new(".local/collector-keys").join(id.to_string())
}
pub fn forget(id: Uuid) -> Result<()> {
    match fs::remove_file(path(id)) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
        _ => Err(KEY),
    }
}
fn cipher(id: Uuid, create: bool) -> Result<Aes256Gcm> {
    let file = path(id);
    if create && !file.exists() {
        fs::create_dir_all(file.parent().unwrap()).map_err(|_| KEY)?;
        let mut options = fs::OpenOptions::new();
        options.create_new(true).write(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600);
        }
        options
            .open(&file)
            .and_then(|mut f| f.write_all(&Aes256Gcm::generate_key(&mut OsRng)))
            .map_err(|_| KEY)?;
    }
    Aes256Gcm::new_from_slice(&fs::read(file).map_err(|_| KEY)?).map_err(|_| KEY)
}
fn seal(id: Uuid, tag: &str, msg: &[u8], create: bool) -> Result<Vec<u8>> {
    let nonce = Aes256Gcm::generate_nonce(&mut OsRng);
    let data = cipher(id, create)?
        .encrypt(
            &nonce,
            Payload {
                msg,
                aad: tag.as_bytes(),
            },
        )
        .map_err(|_| KEY)?;
    Ok([&nonce[..], &data].concat())
}
fn open(id: Uuid, tag: &str, data: &[u8]) -> Result<Vec<u8>> {
    let (nonce, msg) = data.split_at_checked(12).ok_or(KEY)?;
    cipher(id, false)?
        .decrypt(
            Nonce::from_slice(nonce),
            Payload {
                msg,
                aad: tag.as_bytes(),
            },
        )
        .map_err(|_| KEY)
}
pub fn credentials(profile: &str, student: &str, password: &str) -> Result<Vec<u8>> {
    if !(4..=32).contains(&student.len())
        || !student.bytes().all(|b| b.is_ascii_digit())
        || password.is_empty()
        || password.len() > 512
    {
        return Err("invalid_credentials");
    }
    seal(
        profile.parse().map_err(|_| KEY)?,
        "login",
        &serde_json::to_vec(&(student, password)).map_err(|_| KEY)?,
        true,
    )
}

#[test]
fn isolated_secrets_and_steps() {
    let id = Uuid::new_v4();
    let raw = credentials(&id.to_string(), "123456", "fixture").unwrap();
    assert!(!raw.windows(7).any(|w| w == b"fixture"));
    assert!(open(id, "login", &raw).is_ok());
    assert!(open(id, "reply", &raw).is_err());
    assert!(open(Uuid::new_v4(), "login", &raw).is_err());
    forget(id).unwrap();
    assert!(open(id, "login", &raw).is_err());
}

fn allowed(stage: &str, answer: &str) -> bool {
    match answer {
        "app" | "sms" => stage == "choose",
        "send" => matches!(stage, "selected" | "retry"),
        s => {
            matches!(stage, "code" | "retry")
                && s.len() == 6
                && s.bytes().all(|c| c.is_ascii_digit())
        }
    }
}
#[test]
fn explicit_mfa() {
    assert!(!allowed("choose", "send"));
    assert!(allowed("choose", "sms"));
    assert!(allowed("selected", "send"));
    assert!(!allowed("selected", "123456"));
    assert!(allowed("retry", "123456"));
    assert!(!allowed("code", "send"));
    assert!(!allowed("code", "00000a"));
}

const CURRENT: &str = " FROM management.collector_challenge c
 JOIN management.collector_login l USING(profile)
 JOIN management.public_collector p USING(profile)
 JOIN app_account a ON a.id=l.recipient
 WHERE a.id=$1 AND NOT a.disabled AND c.notice=$2::uuid AND c.revision=p.revision
 AND p.state IN ('verifying','enabled') AND c.expires>now()";

pub async fn challenge(
    db: &PgPool,
    owner: i64,
    notice: Uuid,
    reply: Option<(&str, &str)>,
) -> Result<serde_json::Value> {
    let row: Option<(String, String, Option<Vec<u8>>, bool)> = sqlx::query_as(&format!(
        "SELECT c.step::text,c.stage,c.hint,c.reply IS NOT NULL {CURRENT}"
    ))
    .bind(owner)
    .bind(notice.to_string())
    .fetch_optional(db)
    .await
    .map_err(|_| DB)?;
    let Some((step, stage, hint, busy)) = row else {
        return Ok(serde_json::json!({"state":"closed"}));
    };
    if let Some((token, value)) = reply {
        if busy || step != token || !allowed(&stage, value) {
            return Err(STALE);
        }
        let data = seal(notice, &step, value.as_bytes(), false)?;
        let result=sqlx::query(&format!("UPDATE management.collector_challenge SET reply=$3 WHERE step::text=$4 AND reply IS NULL AND step IN (SELECT c.step {CURRENT})"))
            .bind(owner).bind(notice.to_string()).bind(data).bind(step).execute(db).await.map_err(|_|DB)?;
        if result.rows_affected() != 1 {
            return Err(STALE);
        }
        return Ok(serde_json::json!({"state":"waiting"}));
    }
    if busy {
        return Ok(serde_json::json!({"state":"waiting"}));
    }
    let hint = hint
        .map(|v| open(notice, "hint", &v).and_then(|v| String::from_utf8(v).map_err(|_| KEY)))
        .transpose()?;
    Ok(serde_json::json!({"state":stage,"step":step,"hint":hint}))
}

pub(crate) async fn clear(db: &PgPool, profile: &str) -> Result<()> {
    let notice: Option<String> = sqlx::query_scalar(
        "DELETE FROM management.collector_challenge WHERE profile=$1::uuid RETURNING notice::text",
    )
    .bind(profile)
    .fetch_optional(db)
    .await
    .map_err(|_| DB)?;
    if let Some(n) = notice {
        forget(n.parse().map_err(|_| KEY)?)?;
    }
    Ok(())
}
pub(crate) async fn expire(db: &PgPool) -> Result<()> {
    let expired: Vec<String> = sqlx::query_scalar(
        "DELETE FROM management.collector_challenge WHERE expires<=now() RETURNING notice::text",
    )
    .fetch_all(db)
    .await
    .map_err(|_| DB)?;
    for n in expired {
        forget(n.parse().map_err(|_| KEY)?)?;
    }
    Ok(())
}

async fn begin(db: &PgPool, profile: &str, revision: i64, notice: Uuid) -> Result<()> {
    let mut tx = db.begin().await.map_err(|_| DB)?;
    let owner:i64=sqlx::query_scalar("SELECT a.id FROM management.collector_login l JOIN management.public_collector p USING(profile)
        JOIN app_account a ON a.id=l.recipient WHERE profile=$1::uuid AND revision=$2 AND NOT a.disabled FOR UPDATE OF p")
        .bind(profile).bind(revision).fetch_optional(&mut *tx).await.map_err(|_|DB)?.ok_or("recipient_unavailable")?;
    let id = notice.to_string();
    sqlx::query("INSERT INTO management.notice(id,actor,title,body,audience)
        VALUES($1::uuid,'collector','公共采集需要教务验证','请在 15 分钟内打开本条消息完成验证。未授权的请求请勿操作。',jsonb_build_object('mode','accounts','accounts',jsonb_build_array($2::bigint)))")
        .bind(&id).bind(owner).execute(&mut *tx).await.map_err(|_|DB)?;
    sqlx::query("INSERT INTO management.notice_recipient(notice,account) VALUES($1::uuid,$2)")
        .bind(&id)
        .bind(owner)
        .execute(&mut *tx)
        .await
        .map_err(|_| DB)?;
    sqlx::query(
        "INSERT INTO management.collector_challenge(profile,revision,notice,stage,expires)
        VALUES($1::uuid,$2,$3::uuid,'choose',now()+interval '15 minutes')",
    )
    .bind(profile)
    .bind(revision)
    .bind(&id)
    .execute(&mut *tx)
    .await
    .map_err(|_| DB)?;
    sqlx::query("SELECT pg_notify('youpu_live',$1)")
        .bind(format!("{owner}:notices"))
        .execute(&mut *tx)
        .await
        .map_err(|_| DB)?;
    cipher(notice, true)?;
    if tx.commit().await.is_err() {
        forget(notice)?;
        return Err(DB);
    }
    Ok(())
}

async fn answer(db: &PgPool, notice: Uuid, stage: &str, hint: &str) -> Result<Action> {
    let id = notice.to_string();
    let step: String = if stage == "choose" {
        sqlx::query_scalar(
            "SELECT step::text FROM management.collector_challenge WHERE notice=$1::uuid",
        )
        .bind(&id)
        .fetch_one(db)
        .await
        .map_err(|_| DB)?
    } else {
        sqlx::query_scalar("UPDATE management.collector_challenge SET stage=$2,hint=$3,step=gen_random_uuid(),reply=NULL
        WHERE notice=$1::uuid RETURNING step::text")
        .bind(&id).bind(stage).bind(seal(notice,"hint",hint.as_bytes(),false)?).fetch_one(db).await.map_err(|_|DB)?
    };
    loop {
        tokio::time::sleep(Duration::from_millis(600)).await;
        let data: Option<Vec<u8>> = sqlx::query_scalar(
            "SELECT reply FROM management.collector_challenge c
            JOIN management.public_collector p USING(profile)
            JOIN management.collector_login l USING(profile) JOIN app_account a ON a.id=l.recipient
            WHERE notice=$1::uuid AND NOT a.disabled AND c.revision=p.revision AND expires>now()",
        )
        .bind(&id)
        .fetch_optional(db)
        .await
        .map_err(|_| DB)?
        .ok_or("login_timeout")?;
        if let Some(data) = data {
            let reply = String::from_utf8(open(notice, &step, &data)?).map_err(|_| KEY)?;
            if !allowed(stage, &reply) {
                return Err(STALE);
            }
            return Ok(match reply.as_str() {
                "app" => Action::App,
                "sms" => Action::Sms,
                "send" => Action::Send,
                _ => Action::Code(reply),
            });
        }
    }
}

pub(crate) async fn login(
    db: &PgPool,
    profile: Uuid,
    revision: i64,
    data: &[u8],
    browser: &chromiumoxide::Browser,
) -> Result<(chromiumoxide::Page, String)> {
    let (student, password): (String, String) =
        serde_json::from_slice(&open(profile, "login", data)?).map_err(|_| KEY)?;
    let id = profile.to_string();
    let valid:bool=sqlx::query_scalar("SELECT EXISTS(SELECT FROM management.public_collector p JOIN management.collector_login l USING(profile)
        JOIN app_account a ON a.id=l.recipient WHERE profile=$1::uuid AND revision=$2 AND NOT a.disabled)
        AND NOT EXISTS(SELECT FROM school_identity WHERE school='hitwh' AND student=$3)")
        .bind(&id).bind(revision).bind(&student).fetch_one(db).await.map_err(|_|DB)?;
    if !valid {
        return Err("collector_denied");
    }
    // 已绑定的专用浏览器不能用另一账号试登。
    if std::path::Path::new(crate::rooms::PROFILE_ROOT)
        .join(&id)
        .join("room-owner")
        .exists()
    {
        crate::rooms::verify_profile(db, profile, &student, false).await?;
    }
    let (portal, step) = entry::vpn_page(browser, |_| {}).await?;
    if step != entry::VpnStep::Portal {
        let (tx, mut stages) = watch::channel(Stage::Portal);
        let (actions, mut rx) = mpsc::channel(1);
        let notice = Uuid::new_v4();
        let drive = async {
            let mut password = Some(password);
            while stages.changed().await.is_ok() {
                let stage = stages.borrow_and_update().clone();
                let action = match stage {
                    Stage::Password => Action::Password(password.take().ok_or(STALE)?),
                    Stage::Choose => {
                        begin(db, &id, revision, notice).await?;
                        answer(db, notice, "choose", "").await?
                    }
                    Stage::Selected(h) => answer(db, notice, "selected", &h).await?,
                    Stage::Sent(h) => answer(db, notice, "code", &h).await?,
                    Stage::RetryCode(h) => answer(db, notice, "retry", &h).await?,
                    _ => continue,
                };
                actions.send(action).await.map_err(|_| STALE)?;
            }
            Err::<(), _>(STALE)
        };
        tokio::select! {
            r=mobile::authenticate(&portal,&student,step,&tx,&mut rx)=>r?,
            r=drive=>r?,
        }
    }
    for _ in 0..100 {
        if matches!(
            entry::observe(&portal).await,
            Ok("PORTAL_READY" | "APPS_READY")
        ) {
            break;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    Ok((entry::academic_login(browser, &portal).await?, student))
}

#[tokio::test]
#[ignore = "requires isolated aihelper_test"]
async fn only_recipient_can_answer_once_before_revocation() {
    let db = PgPool::connect(&std::env::var("DATABASE_URL").unwrap())
        .await
        .unwrap();
    assert_eq!(db.connect_options().get_database(), Some("aihelper_test"));
    crate::sync::init(&db).await.unwrap();
    let owner:i64=sqlx::query_scalar("INSERT INTO app_account(username,password_hash) VALUES(uuidv7()::text,'test') RETURNING id").fetch_one(&db).await.unwrap();
    let profile:String=sqlx::query_scalar("INSERT INTO management.public_collector(alias) VALUES('mfa-fixture') RETURNING profile::text").fetch_one(&db).await.unwrap();
    sqlx::query("INSERT INTO management.collector_login(profile,recipient,sealed) VALUES($1::uuid,$2,'test')").bind(&profile).bind(owner).execute(&db).await.unwrap();
    sqlx::query("UPDATE management.public_collector SET state='verifying' WHERE profile=$1::uuid")
        .bind(&profile)
        .execute(&db)
        .await
        .unwrap();
    let notice = Uuid::new_v4();
    begin(&db, &profile, 1, notice).await.unwrap();
    assert_eq!(
        challenge(&db, owner + 1, notice, None).await.unwrap()["state"],
        "closed"
    );
    let item = challenge(&db, owner, notice, None).await.unwrap();
    let reply = Some((item["step"].as_str().unwrap(), "sms"));
    assert!(challenge(&db, owner, notice, reply).await.is_ok());
    assert!(challenge(&db, owner, notice, reply).await.is_err());
    assert!(matches!(
        answer(&db, notice, "choose", "").await.unwrap(),
        Action::Sms
    ));
    for (stage, value) in [
        ("selected", "send"),
        ("code", "123456"),
        ("retry", "654321"),
    ] {
        let submit = async {
            loop {
                tokio::time::sleep(Duration::from_millis(20)).await;
                let item = challenge(&db, owner, notice, None).await.unwrap();
                if item["state"] == stage {
                    assert_eq!(item["hint"], "test***");
                    assert!(challenge(&db, owner, notice, reply).await.is_err());
                    challenge(
                        &db,
                        owner,
                        notice,
                        Some((item["step"].as_str().unwrap(), value)),
                    )
                    .await
                    .unwrap();
                    break;
                }
            }
        };
        let (received, ()) = tokio::time::timeout(Duration::from_secs(5), async {
            tokio::join!(answer(&db, notice, stage, "test***"), submit)
        })
        .await
        .unwrap();
        match received.unwrap() {
            Action::Send => assert_eq!(value, "send"),
            Action::Code(c) => assert_eq!(c, value),
            _ => panic!("unexpected action"),
        }
    }
    sqlx::query("UPDATE management.collector_challenge SET expires=now() WHERE notice=$1::uuid")
        .bind(notice.to_string())
        .execute(&db)
        .await
        .unwrap();
    assert_eq!(
        challenge(&db, owner, notice, None).await.unwrap()["state"],
        "closed"
    );
    sqlx::query("UPDATE management.collector_challenge SET expires=now()+interval '1 minute' WHERE notice=$1::uuid")
        .bind(notice.to_string()).execute(&db).await.unwrap();
    sqlx::query(
        "UPDATE management.public_collector SET revision=revision+1 WHERE profile=$1::uuid",
    )
    .bind(&profile)
    .execute(&db)
    .await
    .unwrap();
    assert_eq!(
        challenge(&db, owner, notice, None).await.unwrap()["state"],
        "closed"
    );
    clear(&db, &profile).await.unwrap();
    sqlx::query("DELETE FROM management.public_collector WHERE profile=$1::uuid")
        .bind(profile)
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("DELETE FROM management.notice WHERE id=$1::uuid")
        .bind(notice.to_string())
        .execute(&db)
        .await
        .unwrap();
    sqlx::query("DELETE FROM app_account WHERE id=$1")
        .bind(owner)
        .execute(&db)
        .await
        .unwrap();
}
