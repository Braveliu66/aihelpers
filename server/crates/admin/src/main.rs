mod auth;
mod data;
mod grafana;
mod monitor;
mod review;
mod runtime;
use axum::{
    Json, Router,
    extract::{DefaultBodyLimit, Path, Query, State},
    http::{HeaderMap, StatusCode as Code, header},
    response::{IntoResponse, Response},
    routing::get,
};
use serde_json::{Value, json};
use sqlx::{PgPool, postgres::PgPoolOptions};
use std::{
    sync::Arc,
    time::{Duration, Instant},
};
use tokio::sync::{Mutex, RwLock};

type App = Arc<Service>;
struct Service {
    endpoints: monitor::Endpoints,
    db: PgPool,
    auth: Mutex<auth::Auth>,
    key: [u8; 32],
    samples: RwLock<Value>,
    last_view: RwLock<Option<Instant>>,
    alerts: RwLock<Value>,
    http: reqwest::Client,
    metrics_password: String,
}
const ORIGIN: &str = "https://127.0.0.1:18766";
struct Error(Code, &'static str);
impl IntoResponse for Error {
    fn into_response(self) -> Response {
        (self.0, Json(json!({"error":self.1}))).into_response()
    }
}
impl From<sqlx::Error> for Error {
    fn from(e: sqlx::Error) -> Self {
        if let Some(err) = e.as_database_error() {
            runtime::log(&format!("admin db: {:?}", err.code()))
        }
        Self(Code::SERVICE_UNAVAILABLE, "数据库暂不可用")
    }
}
type Result<T> = std::result::Result<T, Error>;
const INVALID: Error = Error(Code::BAD_REQUEST, "请检查输入内容");
const DENIED: Error = Error(Code::UNAUTHORIZED, "请重新登录");
const CONFLICT: Error = Error(Code::CONFLICT, "状态已变化或操作不允许，请刷新");
const UNAVAILABLE: Error = Error(Code::SERVICE_UNAVAILABLE, "监控服务暂不可用");
fn field<'a>(v: &'a Value, k: &str) -> Result<&'a str> {
    v[k].as_str()
        .filter(|x| !x.trim().is_empty() && x.len() <= 512)
        .ok_or(INVALID)
}
async fn read(
    State(s): State<App>,
    headers: HeaderMap,
    Path(path): Path<String>,
    Query(q): Query<data::Filter>,
) -> Result<Json<Value>> {
    let user = s.auth.lock().await.current(&headers)?;
    let result = match path.as_str() {
        "auth/session" => json!({"username":user}),
        "review-devices" => auth::devices(&s.db, &user).await?,
        "resources" => {
            if q.live {
                *s.last_view.write().await = Some(Instant::now());
            }
            s.samples.read().await.clone()
        }
        "history" => monitor::history(&s, &q.range).await?,
        "alerts" if q.status != "resolved" => match data::read(&s.db, &path, q).await {
            Ok(v) => v,
            Err(e) => {
                let cached = s.alerts.read().await.clone();
                if cached.is_null() {
                    return Err(e);
                }
                cached
            }
        },
        _ => data::read(&s.db, &path, q).await?,
    };
    Ok(Json(result))
}
async fn write(
    State(s): State<App>,
    headers: HeaderMap,
    Path(path): Path<String>,
    Json(v): Json<Value>,
) -> Result<Response> {
    if headers.get("origin").and_then(|x| x.to_str().ok()) != Some(ORIGIN) {
        return Err(Error(Code::FORBIDDEN, "请求来源无效"));
    }
    if path.starts_with("auth/") {
        return auth::handle(&s, &headers, &path, v).await;
    }
    let actor = s.auth.lock().await.current(&headers)?;
    if path == "review-devices/revoke" {
        return auth::revoke_device(&s.db, &actor, &v).await;
    }
    let outcome = data::change(&s.db, &actor, &path, &v).await;
    if outcome.is_err() {
        data::audit(&s.db, &actor, &path, "", "操作未执行", false).await?;
    }
    outcome.map(|r| Json(r).into_response())
}
#[tokio::test]
async fn deployed_admin_includes_team_and_event_moderation() {
    let response = asset(Path("app.js".to_owned()))
        .await
        .map_err(|e| e.0)
        .unwrap();
    let body = axum::body::to_bytes(response.into_body(), 2_000_000)
        .await
        .unwrap();
    let script = std::str::from_utf8(&body).unwrap();
    assert!(script.contains("临时组队") && script.contains("校园活动"));
    assert!(script.contains("问题反馈"));
    assert!(script.contains("./events.js"));
    assert!(asset(Path("events.js".to_owned())).await.is_ok());
}

async fn asset(Path(file): Path<String>) -> Result<Response> {
    // 审核入口和样式与服务端 API 同步发布，不能随启动目录切换。
    let (content, kind) = match file.as_str() {
        "style.css" => (include_str!("../web/style.css"), "text/css"),
        "app.js" => (include_str!("../web/app.js"), "text/javascript"),
        "friendship.js" => (include_str!("../web/friendship.js"), "text/javascript"),
        "events.js" => (include_str!("../web/events.js"), "text/javascript"),
        "notices.js" => (include_str!("../web/notices.js"), "text/javascript"),
        "charts.js" => (include_str!("../web/charts.js"), "text/javascript"),
        "echarts.js" => {
            let bytes = tokio::fs::read(".local/admin-tools/node_modules/echarts/dist/echarts.min.js")
                .await
                .map_err(|_| UNAVAILABLE)?;
            return Ok(([(header::CONTENT_TYPE, "text/javascript")], bytes).into_response());
        }
        _ => return Err(INVALID),
    };
    Ok(([(header::CONTENT_TYPE, kind)], content).into_response())
}
fn router(s: App) -> Router {
    Router::new().route("/",get(||async{axum::response::Html(include_str!("../web/index.html"))}))
 .route("/assets/{file}",get(asset)).route("/api/v1/admin/{*path}",get(read).post(write))
 .layer(DefaultBodyLimit::max(16*1024))
 .layer(axum::middleware::map_response(|mut r:Response|async move{
 let h=r.headers_mut();
 h.insert(header::CACHE_CONTROL,"no-store".parse().unwrap());
 h.insert(header::CONTENT_SECURITY_POLICY,"default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'".parse().unwrap());
 h.insert(header::X_CONTENT_TYPE_OPTIONS,"nosniff".parse().unwrap());r
 })).with_state(s)
}
fn local(name: &str) -> std::io::Result<String> {
    std::fs::read_to_string(format!(".local/admin/{name}")).map(|x| x.trim().to_owned())
}
#[tokio::main]
async fn main() -> std::result::Result<(), Box<dyn std::error::Error>> {
    let mode = std::env::args().nth(1).unwrap_or_default();
    let container = std::env::var("YOUPU_CONTAINER").as_deref() == Ok("1");
    let password = local("monitor-password")?;
    if mode == "web-config" {
        std::fs::write(
            ".local/admin/web.yml",
            format!(
                "basic_auth_users:\n  youpu: {}\n",
                bcrypt::hash(&password, 10)?
            ),
        )?;
        return Ok(());
    }
    let db = PgPoolOptions::new()
        .max_connections(6)
        .acquire_timeout(Duration::from_secs(3))
        .connect(&std::env::var("DATABASE_URL")?)
        .await?;
    youpu_school::sync::init(&db)
        .await
        .map_err(std::io::Error::other)?;
    let key = hex::decode(local("master")?)?
        .try_into()
        .map_err(|_| "missing key")?;
    if mode == "setup"
        && sqlx::query_scalar::<_, bool>("SELECT EXISTS(SELECT FROM management.owner)")
            .fetch_one(&db)
            .await?
    {
        return Ok(());
    }
    if mode == "setup" || mode == "init" {
        return auth::init(&db, &key).await;
    }
    if mode == "migrate" {
        return Ok(());
    }
    let app = Arc::new(Service {
        endpoints: monitor::Endpoints::new(container),
        db,
        auth: Mutex::new(auth::Auth::default()),
        key,
        samples: RwLock::new(json!({})),
        last_view: RwLock::new(None),
        alerts: RwLock::new(Value::Null),
        http: reqwest::Client::builder()
            .no_proxy()
            .timeout(Duration::from_secs(4))
            .build()?,
        metrics_password: password,
    });
    let tls = axum_server::tls_rustls::RustlsConfig::from_pem_file(
        ".local/admin/server.pem",
        ".local/admin/key.pem",
    )
    .await?;
    monitor::start(app.clone(), local("scrape")?).await?;
    if !container && matches!(mode.as_str(), "youpu-monitor" | "youpu-monitor-test") {
        let exe = std::env::args().nth(2).ok_or("missing Agent path")?;
        runtime::start_agent(&exe, &mode)?;
        let service = app.clone();
        tokio::spawn(async move {
            if grafana::serve(service, mode).await.is_err() {
                runtime::log("Grafana 入口不可用，请检查本机端口 18730");
            }
        });
    }
    runtime::log(&format!("有谱管理后台 {ORIGIN}"));
    let address = std::net::SocketAddr::from((app.endpoints.bind, 18766));
    axum_server::tls_rustls::bind_rustls(address, tls)
        .serve(router(app).into_make_service())
        .await?;
    Ok(())
}
