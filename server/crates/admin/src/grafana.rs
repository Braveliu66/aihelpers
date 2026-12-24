use super::App;
use crate::runtime::log;
use std::time::Duration;
use tokio::{
    io::{AsyncWriteExt, copy},
    net::{TcpListener, TcpStream},
    task::JoinSet,
    time::{sleep, timeout},
};

const IDLE: Duration = Duration::from_secs(300);
const BACKEND: &str = "127.0.0.1:18731";

async fn compose(s: &App, project: &str, args: &[&str]) -> bool {
    let mut cmd = tokio::process::Command::new("docker");
    #[cfg(windows)]
    cmd.creation_flags(0x08000000);
    let result = cmd
        .env_remove("DATABASE_URL")
        .env("YOUPU_METRICS_PASSWORD", &s.metrics_password)
        .args(["compose", "-p", project, "-f", "infra/monitor/compose.yaml"])
        .args(args)
        .arg("grafana")
        .kill_on_drop(true)
        .output();
    matches!(timeout(Duration::from_secs(120), result).await, Ok(Ok(out)) if out.status.success())
}

async fn ready(s: &App) -> bool {
    for _ in 0..60 {
        if s.http
            .get(format!("http://{BACKEND}/api/health"))
            .send()
            .await
            .is_ok_and(|r| r.status().is_success())
        {
            return true;
        }
        sleep(Duration::from_millis(250)).await;
    }
    false
}

// 保留原网址。串行启停避免多个标签页重复拉起容器，连接透传保留 Grafana 登录和 WebSocket。
pub async fn serve(s: App, project: String) -> std::io::Result<()> {
    let listener = TcpListener::bind("127.0.0.1:18730").await?;
    let mut clients = JoinSet::new();
    let mut running = false;
    loop {
        let mut incoming = tokio::select! {
            result = listener.accept() => result?.0,
            _ = clients.join_next(), if !clients.is_empty() => continue,
            _ = sleep(IDLE), if running && clients.is_empty() => {
                if compose(&s, &project, &["stop"]).await {
                    running = false;
                    log("Grafana 空闲，已停止");
                } else {
                    log("Grafana 停止失败，稍后重试");
                }
                continue;
            }
        };
        // 仅探测端口或浏览器预连接不应唤醒容器。
        if !matches!(
            timeout(Duration::from_secs(2), incoming.peek(&mut [0])).await,
            Ok(Ok(1))
        ) {
            continue;
        }
        let mut upstream = None;
        if running {
            upstream = TcpStream::connect(BACKEND).await.ok();
        }
        if upstream.is_none() {
            running = compose(&s, &project, &["up", "-d", "--no-deps"]).await;
            if running && ready(&s).await {
                upstream = TcpStream::connect(BACKEND).await.ok();
            }
        }
        if let Some(mut backend) = upstream {
            clients.spawn(async move {
                // 一端关闭就释放两个套接字，避免 Docker 端半开连接拖延空闲回收。
                let (mut read_client, mut write_client) = incoming.split();
                let (mut read_server, mut write_server) = backend.split();
                tokio::select! {
                    _ = copy(&mut read_client, &mut write_server) => {}
                    _ = copy(&mut read_server, &mut write_client) => {}
                }
            });
        } else {
            log("Grafana 启动失败，请检查 Docker 和监控容器");
            let _ = incoming.write_all(b"HTTP/1.1 503 Service Unavailable\r\nConnection: close\r\nRetry-After: 5\r\n\r\nGrafana unavailable").await;
        }
    }
}
