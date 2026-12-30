# 架构工作台 2.0

[系统架构](../02-系统架构.md)按业务组织正文和图入口。[系统边界](../../.arch/context.mmd)标出访问入口与外部服务，[业务依赖](../../.arch/domains.mmd)的箭头从使用方指向能力提供方。按图核对实现，再从 Git 变更反查遗漏。沿用[六步流程](../../CONTRIBUTING.md)和[架构图维护规则](../guides/按需协作.md#架构图维护)。

## 打开与更新

在 Git 工作树根目录使用 Node.js 22.13 或更新版本。Windows 双击 [open.cmd](open.cmd)。首次需要 npm 联网下载 Mermaid，后续使用本地依赖。其他平台执行以下命令。

```sh
npm install --prefix .local/arch-preview --no-save --ignore-scripts --no-audit --no-fund mermaid@11.17.2
node docs/architecture/build.mjs
```

浏览器打开 `.local/arch-preview/index.html`。保留相对目录结构，页面从本地加载资源和链接，不启动服务。改图、切分支或更新测试结果后重新生成，再刷新页面。生成物不提交。不要把含内部路径或私有图源的页面当公开站点分发。

## 按任务选读

按当前任务确定专题，跨窗口续接时可查[流沙交接](../guides/平台配置.md#流沙交接)。在「架构图谱 → 专题阅读」按名查找，也可在本地页面地址末尾加 `#topic/奶蛙推荐`。详情里能打开需求、验收和关联图，或复制命令。比如奶蛙推荐和组织认证共用活动日历主图，前者要查外发和费用，后者要查组织身份和审核。网页和命令只读仓库材料，不连接流沙。

```sh
node docs/architecture/build.mjs --context 奶蛙推荐
node docs/architecture/build.mjs --context 奶蛙推荐 --full
node docs/architecture/build.mjs --context TaskSync.kt --brief --depth 跨端
node docs/architecture/build.mjs --context TaskSync.kt --json
node docs/architecture/build.mjs --context 奶蛙记忆 --tokens
node docs/architecture/build.mjs --check
node docs/architecture/build.mjs --check --base origin/main
node docs/architecture/build.mjs --base HEAD^ --head HEAD
```

- 选读和检查无需 Mermaid。专题默认列出关键约束、正式章节、关联图、相邻依赖与验证缺口。也可按业务域、图路径、文件名、仓库路径或中文关键词找图，默认附图源。未命中时查[业务入口](../02-系统架构.md)。
- `--brief` 只列提要，`--full` 展开全部命中图及其源码路径、测试声明。普通检索先选最多六张，专题、授权、跨端、架构或 `--full` 不受此限。`--json` 提供选中图、用例状态和复核提示。
- `--depth` 可指定咨询、界面、功能、跨端、授权或架构。按任务措辞与图中线索追加跨端或敏感数据检查。架构调整补两张总图。提示仅用于定位，仍须按[理解校验](../guides/按需协作.md#理解校验)核实实际范围，证据不足就继续查原文、代码和测试。
- `--tokens` 可选，依赖 Python 和 `tiktoken`，首次获取 `o200k_base` 词表可能需要联网。字符和 Token 比较均只统计图路径与图源文本，不含流沙、提要和完整会话，不能据此推算总费用。
- 默认比较本地 main（缺失时取 origin/main）与 HEAD 的共同祖先到工作区，含暂存、未暂存及筛选后的未跟踪图源、代码、文档和工作流。干净 main 显示最近一次交付。指定 `--base` 固定起点，再加 `--head` 时只比较两个提交。Windows 命令提示符中给 `"HEAD^"` 加引号。
- 最后一条生成历史对比页面。**变更范围与图源前后版本**来自指定提交，**目录、反查依据和本地测试**始终来自当前工作树。运行普通构建即可回到默认范围。

## 从查看到决策

| 入口 | 操作与判断 |
|---|---|
| 架构图谱 | 按 `/` 搜索，点总图节点进主流程，从详情追到依赖方、机制、源码、契约、ADR 和用例。可拖动、缩放、查看图源和导出 SVG。手机竖屏可逐条读总图连接。 |
| 变更分析 | 对照前后图和增删行。检查未改图的关联路径及未直接关联的业务文件。新增行的授权、存储、网络请求和跨端同步关键词仅供定位。删除、改序和间接调用仍需看原始差异。 |
| 验证中心 | 按文件和完整用例名去重。分开记录通过、失败、过期、跳过和无报告。核对用例是否真正覆盖图中约束。 |
| 多端对照 | 只展示已标注的业务。未核对的端不推断支持程度。 |
| 共性分析 | 分开列出图中标注与跨域关键词候选。对比授权范围、数据归属、生命周期和失败语义，再决定是否复用。 |
| 演进沙盘 | 从当前图试改，填写理由、代价和验收条件，比较两图并导出 Markdown 提案。连线数仅供参考。重大架构、授权等关键取舍等负责人确认，日常按六步流程继续。 |

沙盘按图在当前浏览器保存草稿。浏览器禁止本地存储时仅保留在当前页面。重新生成后若基线变化，先核对提示。用「恢复现状」清除单图草稿。提案不回写仓库，确认并实现后再手工更新正式图。放弃方案时保留原图，已交付版本按 Git 历史追溯。

## 维护图源

主流程放在 `.arch/<域>/flow.mmd`，复杂机制放在同域 `impl/`。每张图只在[系统架构](../02-系统架构.md)中链接一次。业务依赖总图的节点 ID 采用首字母大写的域名，使用独立的 `A --> B` 或 `A -->|说明| B`。新增域同时补节点和主流程。系统边界图的定制布局见 [workbench.js](workbench.js)，布局不匹配时使用普通 Mermaid。

保留文件开头的 Mermaid 标题、核对依据和至少一条测试或验证缺口。参见[授权机制](../../.arch/assistant/impl/consent.mmd)。以下注释放在图类型之前，路径相对仓库根目录。

```text
%% 核对依据（仓库根目录） 源码路径 契约路径
%% @test 测试路径 | 完整用例名 | 被验证的业务约束
%% @gap 尚未验证的具体场景
%% @adr 已接受决策的文档路径
%% @platform Android | 该端可用范围和限制
%% @pattern 共性名称 | 本域的适用条件和例外
%% @topic 专题名 | docs/需求.md#章节原题 | docs/验收.md#章节原题 | 域/flow.mmd 域/impl/机制.mmd | 本题关键约束
```

一个专题只在最直接的主图或机制图上声明一次。关联图路径相对 `.arch/`，空格分隔，不能指回自身。章节使用完整标题，构建会核对唯一性和路径。变更分析按文件反查专题需求、验收和关联图，涉及同一文档的其他章节时需人工判断影响。参见[同图多专题](../../.arch/events/flow.mmd)。

端名使用 Android、鸿蒙、学生 Web。测试声明按项目现有 Kotlin、Rust 和 Node 测试写法核对。引入其他写法时同时补识别规则及用例。图源注释只作数据，不能提供可执行命令。

## 续谈准确性回放

运行 `node --test docs/architecture/reading.test.mjs docs/architecture/replay.test.mjs`。先按专题记录结论，再对照正式要求、原图、实现和用例。检查已实现、已验证、待验证与暂缓是否分清。旧交接与实现冲突时追查对应提交，不能用排序代替核对。自动检查覆盖已列明的约束、章节、源码片段和用例引用，仍需复核语义与实际测试结果。授权、隐私、费用或数据边界漏掉任何一项即失败。

首轮在仅 AIHelper 活跃时逐题比较流沙接口返回的文本字符数。原读法为默认 `get_project` 加对应 `get_note`，精简读法为 `list_projects` 加唯一标记的 `search_notes(limit=3)`。每题独立计数，常规续谈目标为减少 70% 以上。多项目、补读历史或核对仓库证据需另计。

| 专题 | 原读法 | 精简读法 | 减少 |
|---|---:|---:|---:|
| 奶蛙推荐 | 8,603 | 1,031 | 88.0% |
| 账号同步 | 7,134 | 1,069 | 85.0% |
| 教务采集 | 21,796 | 1,017 | 95.3% |
| 组织认证 | 8,603 | 1,071 | 87.6% |
| 跨端待办 | 7,134 | 1,023 | 85.7% |
| 模型授权 | 8,947 | 1,069 | 88.1% |

## 验证与边界

普通构建不替你跑业务测试。需要更新证据时在可信工作树运行适用命令，再重建页面。

```sh
./Android/gradlew -p Android --offline :app:testDebugUnitTest
node docs/architecture/evidence.mjs harmony
node docs/architecture/evidence.mjs rust
node --test docs/architecture/*.test.mjs
node docs/architecture/build.mjs
python docs/architecture/smoke.py
```

Windows 用 `Android\gradlew.bat`。Android 读取 Debug 单测 JUnit XML，按输入文件时间保守判断过期。鸿蒙命令只运行 [evidence.mjs](evidence.mjs) 指定的离线测试，记录用例和源码摘要。Rust 命令需要 PowerShell 7、Docker、Cargo 和 Python，调用[隔离检查脚本](../../scripts/verify-campus.ps1)，使用临时测试库和两个测试线程，避免并发注册争用处理名额。按[本地开发](../06-本地开发.md)设置有效的 `YOUPU_CHROMIUM` 可加跑离线浏览器场景。只关联能从 Cargo 输出唯一定位回声明文件的用例，保存源码摘要和结果。报告缺失、损坏、名称不唯一或未接入的用例显示无报告。通过仅表示对应本地用例通过。真机、联调与人工验收另见[验收记录](../05-测试与验收.md)。

浏览器检查需 Python Playwright 和 Chromium，安装命令见[只读权限工作流](../../.github/workflows/architecture.yml)。推送与 PR 触发工具测试、目录和引用检查、逐图解析渲染、下钻及沙盘冒烟测试。结构错误会使检查失败。风险词、相似性、覆盖缺口和未改图提示需要审阅，不自动裁定架构是否正确。仓库是否要求检查通过才可合并，由分支保护设置决定。
