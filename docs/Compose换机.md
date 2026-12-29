# 把当前 Compose 服务迁到新电脑

适用范围是 Windows 11 x64、Docker Desktop 的本机 Linux 容器、默认 `youpu-daily` 配置和同一条 Cloudflare 隧道。手机继续用原 App 和 `https://appa.braveniu.top`。换电脑不需要改 DNS、重签 APK 或创建隧道。迁移期间安排一次停机，旧机保留到新机验收完毕。

## 1. 不停机准备

- 新机安装 Git、Python 3.11 或以上版本和含 Compose v2 的 Docker Desktop，选 Linux 容器。确认 `docker info`、`docker compose version` 和 `python --version` 正常。两台机器都使用本机 Docker 上下文。新机使用空白部署目录，不要先拉镜像或启动 Compose。
- 在新机用有仓库权限的账号执行下列命令。示例在 D 盘，可换路径。旧机运行目录用实际路径。事先确认能在 Cloudflare 控制台取到**原隧道**的当前令牌。

```powershell
git clone https://github.com/Braveliu66/aihelpers.git D:\aihelper-compose
```

- 在旧机部署根目录执行预检。另备容量足够、支持大文件且已加密的移动硬盘，以下用 `E:\youpu-move` 表示一个**尚不存在**的目录。预检只读，不检查可用空间和磁盘加密。迁移包包含明文凭据、私钥、会话及业务数据，勿放进 Git、聊天或网盘。校验和只能发现意外损坏，只使用自己保管的可信备份。

```powershell
python scripts/move-compose.py check
docker system df -v
```

脚本按当前提交、6 个本机镜像标签、8 个卷及 `.local/daily` 中指定的凭据和证书迁移。两个 PostgreSQL 19 数据目录、Redis 卷、三个浏览器卷、监控和告警卷都会复制。Redis 关闭了自动持久化，以下先手动保存一次缓存，业务数据以数据库为准。不复制隧道令牌、旧日志、旧版 Windows 环境、签名库或 Clash 订阅。如果还要迁开发环境，另行离线保管 Android 正式签名库和密码。

## 2. 旧机停写并导出

以下命令逐条执行，任一步失败就停下排查。先停连接器、业务和后台，保存缓存，再正常停库。不要退出 Docker Desktop。不要用 `down -v` 或清理卷。

```powershell
docker compose -f infra/linux/https.yaml --profile admin stop cloudflared appa admin prometheus alertmanager
docker compose -f infra/linux/https.yaml exec -T cache redis-cli SAVE
python scripts/windows-server.py stop
python scripts/move-compose.py export E:\youpu-move
```

看到 `Export complete` 再安全弹出硬盘。脚本要求两库正常退出、卷无运行中容器占用，按 Linux 数字用户和权限打包。旧机继续保持停止。导出失败时保留原机数据，确认新机尚未启用后，可在旧机执行 `python scripts/windows-server.py start` 恢复服务。下次迁移重新完整导出。

## 3. 新机还原，先不接入公网

新机接入并解锁移动硬盘。如盘符变化，调整下列路径。

```powershell
Set-Location D:\aihelper-compose
git fetch origin
git switch --detach (Get-Content -LiteralPath E:\youpu-move\revision.txt)
python scripts/move-compose.py restore E:\youpu-move
docker compose -f infra/linux/https.yaml up -d --no-build --pull never --wait appa
python scripts/windows-server.py status
```

还原前检查提交、所有文件的 SHA-256、目标卷、镜像标签、项目容器及本机配置。已有同名资源就停止，避免覆盖。还原中断时不要盲目清理或反复运行，先核对新机上本次创建的资源。脚本重新生成 `.local/compose-root`，限制本机凭据目录权限。此时只应看到 appa、db、relay、cache 四个容器健康，业务容器健康检查包含回源 TLS 校验。若不健康，先排查证书有效期、文件权限、数据库版本及挂载。此时业务后台任务可能已启动，旧机必须保持停止。

## 4. 切换和验收

在 Cloudflare 检查原隧道的已发布应用仍为 `appa.braveniu.top` → `https://appa:18772`，路径和 Origin Server Name 留空，保持证书验证。确认旧机已停，再在新机运行下列命令。令牌只粘贴到本地隐藏提示中。

```powershell
powershell.exe -NoProfile -File scripts\set-tunnel.ps1
python scripts/windows-server.py status
python scripts/windows-server.py check
```

- 正常目标为连接器注册 4/4，5 个常驻容器在线，容器和公网健康端点均为 200，匿名个人资料为 401。用手机流量检查原账号和历史数据。根路径没有首页。
- 打开 Docker Desktop 登录自启以及 Windows 启动应用中的 Docker Desktop Launcher。重启、登录并复查。后台仍用 `python scripts/windows-server.py admin-start` 和 `admin-stop` 按需启停。
- 如使用 Clash，另迁移已核对的全局直连脚本与 TUN 地址排除项，保留 ChatGPT 和 OpenAI 例外。先关闭 Clash 验证，再开启复测。不要直接复制整份订阅。部署本身不依赖 Clash。
- 旧机与新机不能同时接入隧道并各自写库。回退时先在新机执行 `python scripts/windows-server.py stop`，确认没有新增写入且原令牌仍有效，才在旧机执行 `python scripts/windows-server.py start` 和 `check`。如已产生新数据，先停写、保留两端并核对差异，避免旧快照覆盖新记录。验收后离线保管备份，退役旧机前更换隧道令牌并处理旧凭据。

此流程固定使用原镜像与冷备卷。跨 CPU 架构或 PostgreSQL 大版本另做逻辑备份与隔离还原演练。参考 [Docker Desktop 备份与恢复](https://docs.docker.com/desktop/settings-and-maintenance/backup-and-restore/)、[PostgreSQL 逻辑备份](https://www.postgresql.org/docs/current/backup-file.html)和 [Cloudflare 隧道令牌](https://developers.cloudflare.com/tunnel/reference/tunnel-tokens/)。
