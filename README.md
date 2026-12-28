# 问小懂 · aihelper

面向在校学生的个人助理，从哈尔滨工业大学（威海）的校园信息和个人规划做起。

**接着上次工作，只需先看 [当前项目状态](docs/00-当前项目状态.md)。** 这里记录当前目标、最近一次实际结果和下一步。查架构先看[系统边界](.arch/context.mmd)和[业务依赖](.arch/domains.mmd)，再到[系统架构](docs/02-系统架构.md)按业务找主流程、关键机制、源码和验收。

**本地架构图网页**　Windows 安装 Node.js 22 或更新版本后，双击 [docs/architecture/open.cmd](docs/architecture/open.cmd)。首次通过 npm 下载固定版本的 Mermaid，后续离线生成并打开页面。可搜索业务、机制和源码名，点击图源或核对依据查看文件。改图后重新运行即可。

其他平台在仓库根目录执行以下命令，再用浏览器打开 `.local/arch-preview/index.html`。生成目录不提交，页面不启动服务、不上传图源。

```sh
npm install --prefix .local/arch-preview --no-save --ignore-scripts --no-audit --no-fund mermaid@11.17.2
node docs/architecture/build.mjs
```

| 要解决的问题 | 维护位置 |
|---|---|
| 首版做什么，页面是什么样 | [产品需求](docs/01-产品需求.md) |
| 客户端、服务器、学校如何协作 | [系统架构](docs/02-系统架构.md) |
| 数据由谁写，能保存到哪里 | [数据库设计](docs/03-数据库设计.md) |
| 先交付什么 | [开发路线图](docs/04-开发路线图.md) |
| 怎么判断功能可用 | [测试与验收](docs/05-测试与验收.md) |
| 怎么使用问小懂电脑端 | [学生 Web 端](web/README.md) |
| 怎么启动服务、安装到真机 | [本地开发](docs/06-本地开发.md) |
| 服务端和 App 怎么通信 | [OpenAPI](contracts/openapi/aihelper.yaml) |

开发按[协作流程](CONTRIBUTING.md)进行。AI 读取[工作指引](AGENTS.md)。[变更记录](CHANGELOG.md)区分未发布和已发布版本。

按需查阅 [项目章程](docs/guides/项目章程.md) · [术语](docs/guides/术语表.md) · [模板](docs/templates/README.md) · [历史与学习资料](docs/archive/README.md)。旧版验收不能计入当前工程。
