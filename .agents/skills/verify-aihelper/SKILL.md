---
name: verify-aihelper
description: 在交付 AIHelper 服务、Android 或 OpenAPI 变更时复现构建与跨端验证。
---

先核对 `git status` 和变更范围。按[本地开发](../../../docs/06-本地开发.md)执行受影响的检查，启动测试环境前确认学校来源关闭和测试库隔离。

- 涉及服务端时从仓库根目录运行 `./scripts/verify-campus.ps1` 验证 Rust、Clippy 和离线浏览器，留意脚本报告的跳过项。数据库测试仅使用隔离的 `aihelper_test`。压测使用独立的 `aihelper_load`，禁止对学校压测。
- Android 变更按开发说明构建。涉及设备行为时用同一构建真机验证。联调沿用对应的 USB 反向转发或局域网配置，核对服务地址和 HTTPS 证书。按[核心用户流程](../../../docs/05-测试与验收.md)核对相关功能、权限拒绝与恢复、断线重连，区分候选场景和正式回归。
- 涉及接口时对照 [OpenAPI](../../../contracts/openapi/aihelper.yaml) 检查服务与客户端。记录命令、环境、结果和未测原因，附到关联 PR。
