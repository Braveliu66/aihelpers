# AIHelper 项目工作指引

## 项目依据

通过 [项目首页](README.md) 查找协作指南、常用术语、工具配置和模板。

先读 [当前项目状态](docs/00-project/当前项目状态.md) 和 [研发管理规范](docs/00-project/研发管理规范.md)，按 [讨论索引](docs/00-project/模块讨论索引.md) 找到最近的交接记录。阅读 [产品与架构入口](docs/AIHelper-产品与架构设计.md) 中与任务相关的章节、相关模块文档及已接受的架构决策。区分已确定、待讨论、未来规划和待验证事项。避免将草案直接视为已实现功能。保留用户已有修改。

每个模块独立讨论，一次优先解决一个关键问题。范围、体验、架构、技术选型、数据授权、成本和发布由项目负责人最终确认。AI 的检查标为 AI 自审，不能代签人工评审。讨论阶段不自行进入业务开发。

## 工作流程

根据任务选择 skills 下的技能，先读取对应 SKILL.md 并遵循其步骤。技能也可由用户直接点名调用。

| 场景 | 技能 |
|---|---|
| 需求有关键歧义 | skills/grill-me/SKILL.md |
| 需要核对目标 | skills/in-your-own-words/SKILL.md |
| 体验反馈笼统 | skills/reframe/SKILL.md |
| 探索多个设计 | skills/prototype/SKILL.md |
| 深入调查和验收 | skills/sharpen/SKILL.md |
| 测试驱动实现 | skills/tdd/SKILL.md |
| 拆分交付 | skills/to-tickets/SKILL.md |
| 多阶段任务验收 | skills/poteto-mode/SKILL.md |
| 缺陷修复 | skills/diagnosing-bugs/SKILL.md |
| 重复纠正 | skills/correct/SKILL.md |

简单任务直接完成，按风险和范围使用适当流程。涉及用户数据时遵循产品文档中的授权、隐私和来源要求。

## 工程开发

主会话负责需求与验收、共享契约、合并检查和交接。[角色配置](.codex/agents/)按职责分配文件。同一共享文件指定一名编写者。角色说明不替代运行权限。一个短期分支关联一个明确交付目标，面向 `main` 建立草稿 PR。

服务与客户端共同遵守 [OpenAPI](contracts/openapi/aihelper.yaml)。来源按栏核实，默认禁用。开发、测试与压测库独立，禁止对学校压测。工程检查使用 [verify-aihelper](.agents/skills/verify-aihelper/SKILL.md)，审查使用 [review-aihelper](.agents/skills/review-aihelper/SKILL.md)。按 [开发说明](docs/00-project/本地开发.md)复现。

## 交付

明确任务的可观察验收标准。实施后运行适用测试和检查，记录实际结果。缺陷修复尽可能先取得失败复现，再验证修复。无法验证时说明原因和未验证范围。对长期任务持续交付可演示的功能切片。

专题讨论结束时按 [交接模板](docs/templates/专题交接.md) 总结已确认事项、未决问题、影响和下一步。在允许写入的范围内更新当前项目状态、讨论索引和相关正式文档。仅讨论时交付可保存的交接摘要。
