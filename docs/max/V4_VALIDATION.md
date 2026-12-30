# Data Agent Max v4 最终验证报告

> 验收日期：2026-12-30（Asia/Shanghai）。当前实例：`http://127.0.0.1:8066`。本报告区分真实本地执行、DEMO、loopback 测试和外部系统实网认证。

## 1. 自动化结果

| 范围 | 实际结果 | 证据 |
|---|---:|---|
| Java 后端 | **260/260 通过，0 失败、0 错误、0 跳过** | `data-agent-max-app/target/surefire-reports/` |
| 前端函数与契约 | **38/38 通过** | `src/test/ui/scripts/run-tests.mjs` |
| JavaScript 模块与缓存 | **34/34 通过** | `src/test/ui/scripts/check.mjs` |
| 统一测试脚本 | **All discovered backend and UI tests passed.** | `scripts/test.ps1` |
| v4 无头浏览器 | **29/29 检查通过** | `docs/max/assets/browser-v4-results.json` |
| 浏览器错误 | **0 脚本异常、0 控制台错误、0 失败业务响应** | Playwright pageerror/console/response 监听 |

最终源码已生成 `data-agent-max-app/target/data-agent-max.jar`，启动后健康状态为 UP，JDK 21.0.13.1，保留 120000 订单、419692 明细及既有模型和权限配置。

## 2. 七模块真实验收

### 自主 Agent 与执行轨迹

- 开放问题“2025年7月销售为什么下降”完成 9 个持久化步骤：INTENT、PLAN、SEMANTIC_QUERY、COMPARISON、三个 DRILLDOWN、VALIDATION、DELIVERY。
- 实际执行当前/基期/去年同期汇总、同环比、地区/渠道/品类下钻、空结果/截断/汇总一致性校验。
- 页面显示结论、贡献排名、至少 4 组 SQL/Trace 和完整 9 步轨迹。
- 为处理 12 万订单和 42 万明细，品类分析使用由真实 `order_item + sales_order + product` 生成的 **26160 行**日期/品类/区域聚合，RLS 和总额对账仍生效；不是手工 DEMO 结果。
- 人工审核、一次安全纠错、FAILED 有界重试、独立 replay 和 owner-or-admin 均有测试。

### 语义层

- 4 个版本化 DEMO 语义视图，编译返回 SQL、guardedSql、版本、指标定义、解释和假设。
- 查询返回真实结果，继续经过 QueryGuard、只读连接、RLS 和行数上限。
- `viewId/viewCode` 同时提交时校验一致性，不匹配才拒绝；白名单指标/维度、危险表达式和非法日期均被测试。

### 跨源融合

- 2 个本地 H2 DEMO 数据集，订单到客户的有界 INNER Join 返回 **13 条真实匹配**，左右各 200 行，最大扇出 1，包含双 SQL Trace。
- 集成测试覆盖 INNER/LEFT、空键、重复键、截断、扇出、恶意 SQL、所有权和历史危险配置。
- 未声明真实外部 MySQL/PostgreSQL/Hive 已连接成功。

### RAG 与领域隔离

- GLOBAL、SALES、FINANCE、HR 四域及成员 ACL 初始化完成。
- “净销售额的统计口径”返回 2 条引用，包含 GLOBAL 公共术语和 SALES 业务规则，引用有合法 `[D…C…]` 标记。
- 默认本地模式为 `EXTRACTIVE_DETERMINISTIC`；可选模型只有合法引用且真实成功才返回 `MODEL_GROUNDED_RESPONSE/SUCCESS`，否则降级。
- 使用 analyst 在 SALES 域检索 HR 私有 canary，未发生内容或 HR chunk 泄漏。
- RAG 会话按 id+userId 隔离，ADMIN 也不能读取其他用户会话。

### 交付与预测

- HTML、Markdown、JSON、PPTX 均验证真实内容和转义。
- PPTX 使用 Apache POI 生成，下载为真实 `PK\x03\x04` OOXML、大于 10KB、正确 presentation MIME，固定 5 页且可重新读取。
- 统计预测返回 24 个实际点和 3 个预测点，包含 taskId、traceId 和 `STATISTICAL_FORECAST` 假设。
- 未完成任务、跨用户任务、非法月份和不足 6 个非零点均被拒绝。

### 技能与通知

- 3 个 DEMO 技能、2 个未配置渠道，DEMO 不发生外发。
- 真实运行验证：ADMIN 自审返回 403，独立管理员审批成功，技能运行 SUCCEEDED 且带 Trace；测试技能与审批账号已清理。
- 调度原子认领、失败重跑、owner+RLS、编辑回 DRAFT、禁止自审均有测试。
- loopback webhook 验证真实响应和自动 delivery；未配置/dryRun 请求数为 0，页面不显示投递成功。
- EMAIL 仅支持 EMAIL_GATEWAY，不声称直接 SMTP。

## 3. 浏览器检查清单

29 项检查覆盖：

1. agent、semantic、fusion、deliverables、skills、traces、domains 七个工作台及分页。
2. 24×14=336 项权限矩阵。
3. 开放任务九步闭环、结论边界、SQL/Trace 和完整轨迹。
4. 语义 guardedSql、口径证据和真实结果。
5. Join 匹配、质量统计和双 Trace。
6. RAG 本地回答、chunk 引用与合法 marker。
7. READY PPT 和真实 OOXML 下载。
8. 24 个实际点和 3 个预测点。
9. 未配置通知不伪称投递。
10. 四类业务域和 390px 移动端无横向溢出。
11. 0 脚本异常、0 控制台错误、0 失败业务响应。

截图：

- [权限矩阵](assets/v4-01-permission-matrix.png)
- [自主 Agent 九步闭环](assets/v4-02-agent-closed-loop.png)
- [跨源 Join](assets/v4-03-fusion-join.png)
- [RAG 引用](assets/v4-04-rag-citations.png)
- [交付与预测](assets/v4-05-deliverables-forecast.png)
- [领域隔离](assets/v4-06-domain-isolation.png)
- [移动端 Agent](assets/v4-07-mobile-agent.png)

## 4. 权限与安全

- 新增 7 类资源，权限矩阵为 **24 资源 × 14 动作 = 336 项**；ADMIN 全部允许且不可锁死。
- 所有新 endpoint 均显式映射，replay/rerun/forecast/publish/approval/domain manage 均有精确断言。
- 任务、交付、技能、渠道、RAG 会话均有 owner/ADMIN 或 id+userId 校验，区域 RLS 不下放给前端自行执行。
- 跨源 SQL 使用独立 AST，自动技能不接收 SQL，自主任务没有隐式写入或生产发布。
- 项目源码与文档未写入用户提供的模型明文 Key。

## 5. 文档

- [v4 七模块使用与运维指南](V4_GUIDE.md)
- [v4 接口与安全契约](V4_CONTRACT.md)
- README、项目指南、演示指南和源码教学指南均链接到 v4 文档。

## 6. 明确边界

- 自主执行是受控只读分析，不是无约束通用智能体或生产操作代理。
- 跨源 Join 是注册数据集的有界内存 Join，不是任意联邦 SQL。
- 默认 RAG 是本地特征哈希向量与摘录，不是外部 embedding；模型调用需要真实配置。
- 品类聚合是源数据启动快照；业务数据变化后需刷新聚合，不能把它当作实时增量数仓。
- 预测是最小二乘统计外推，不是 AI 预测或经营承诺。
- 外部数据库、模型、DingTalk/Feishu/WeCom/EMAIL 网关需要独立实网验收；loopback 与 DEMO 不等于生产认证。
- 当前没有直接 SMTP、原生音视频转写、自动 Hive Hook 列血缘或真实 CM 状态变更能力。
