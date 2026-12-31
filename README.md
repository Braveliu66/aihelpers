# 问小懂 · aihelper

面向在校学生的个人助理，从哈尔滨工业大学（威海）的校园信息和个人规划做起。

项目代码采用 [Apache License 2.0](LICENSE)。第三方依赖和素材遵循各自的许可条款。

**[当前项目状态](docs/00-当前项目状态.md)** 记录当前目标、最近一次实际结果和下一步。查架构可从[系统架构](docs/02-系统架构.md)按业务找主流程、关键机制、源码和验收。涉及整体架构时加看[系统边界](.arch/context.mmd)和[业务依赖](.arch/domains.mmd)。

**架构工作台 2.0**　Windows 双击 [open.cmd](docs/architecture/open.cmd)，首次需 Node.js 22 和 npm 联网下载 Mermaid。可沿依赖看源码和验证结果、对照三端、复核 Git 变更，在沙盘试改后导出提案。页面离线运行，图源、代码或报告变动后重新生成。其他系统、命令和证据口径见[工作台指南](docs/architecture/README.md)。

在仓库根目录运行 `node docs/architecture/build.mjs --context 奶蛙推荐`，先看专题约束、需求和验收入口，加 `--full` 展开相关图源。涉及业务逻辑、架构、接口或图源时，交付前用 `node docs/architecture/build.mjs --check` 反查受影响的图。这两步无需安装 Mermaid。

| 要解决的问题 | 维护位置 |
|---|---|
| 首版做什么，页面是什么样 | [产品需求](docs/01-产品需求.md) |
| 客户端、服务器、学校如何协作 | [系统架构](docs/02-系统架构.md) |
| 数据由谁写，能保存到哪里 | [数据库设计](docs/03-数据库设计.md) |
| 先交付什么 | [开发路线图](docs/04-开发路线图.md) |
| 怎么判断功能可用 | [测试与验收](docs/05-测试与验收.md) |
| 怎么使用问小懂电脑端 | [打开问小懂](https://wenxiaodong.braveniu.top/) · [学生 Web 部署与使用](web/README.md) |
| 怎么启动服务、安装到真机 | [本地开发](docs/06-本地开发.md) |
| 服务端和 App 怎么通信 | [OpenAPI](contracts/openapi/aihelper.yaml) |

开发按[协作流程](CONTRIBUTING.md)进行。AI 读取[工作指引](AGENTS.md)。[变更记录](CHANGELOG.md)区分未发布和已发布版本。

按需查阅 [项目章程](docs/guides/项目章程.md) · [术语](docs/guides/术语表.md) · [模板](docs/templates/README.md) · [历史与学习资料](docs/archive/README.md)。旧版验收不能计入当前工程。
