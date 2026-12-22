---
name: verify-aihelper
description: 在交付 AIHelper 服务、Android 或 OpenAPI 变更时复现构建与跨端验证。
---

先核对 git status、变更范围、来源默认关闭和测试库隔离。按 README 的步骤运行 scripts/verify.ps1。仅在回环地址的双栏关闭实例上使用 -Live。数据库测试只使用 aihelper_test。性能测试使用 scripts/load.ps1 和 aihelper_load，禁止对真实学校发压测。Android 真机按双栏切换、权限拒绝与恢复、服务断线重连的顺序检查。记录实际命令、环境、结果和未测原因，附到关联 PR。
