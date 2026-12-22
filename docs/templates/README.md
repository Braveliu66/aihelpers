# 研发模板库

模板保留空白，另存副本再填写。每份正式记录都应能找到负责人、状态、日期、相关专题和证据。不要把模板里的示例或勾选项视为实际结论。

| 要做的事 | 使用模板 | 建议保存位置 |
|---|---|---|
| 登记想法 | [飞书需求池](飞书需求池.csv) | 飞书多维表格，按[平台配置](../00-project/平台配置.md)设置字段 |
| 开始模块讨论 | [模块目录](module/README.md) | 复制到 `docs/03-modules/已确认的模块名/` |
| 结束一次对话 | [专题交接](专题交接.md) | `docs/12-reviews/专题号-主题-轮次.md` |
| 需求、技术或联合评审 | [评审记录](评审记录.md) | `docs/12-reviews/` |
| 作出架构选择 | [ADR](ADR.md) | `docs/09-decisions/` |
| 学习、实验与面试复述 | [学习记录](学习记录.md) | `docs/11-learning/`，论文调研可关联 `docs/10-research/` |
| 候选版本验收 | [发布验收](发布验收.md) | `docs/06-testing/`，生产结果关联 Releases |
| 故障分析 | [故障复盘](故障复盘.md) | `docs/12-reviews/`，恢复手册放入 `docs/07-operations/` |
| 拆分工作和审查变更 | [协作指南](../../CONTRIBUTING.md) | GitHub Issues 与 PR |

其余资料随专题开展后再创建。产品资料、整体架构、设计规范、接口契约和安全文档分别使用 `docs/01-product/`、`docs/02-architecture/`、`docs/04-design/`、`docs/05-contracts/` 和 `docs/08-security/`。不在空目录中预填产品决策。
