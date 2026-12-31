# Data Agent Max v5 最终验证报告

> 验收日期：2026-12-31（Asia/Shanghai）。当前实例：`http://127.0.0.1:8066`。本报告区分真实本地执行、DEMO/dry-run、loopback 测试与外部系统实网认证。

## 1. 最终自动化结果

| 范围 | 实际结果 | 证据 |
|---|---:|---|
| Java 后端全量回归 | **312/312 通过，0 失败、0 错误、0 跳过** | `data-agent-max-app/target/surefire-reports/` |
| 前端函数、权限与契约 | **50/50 通过** | `src/test/ui/scripts/run-tests.mjs` |
| JavaScript 模块与缓存版本 | **40/40 通过** | `src/test/ui/scripts/check.mjs` |
| v5 无头 Chrome 工作流 | **33/33 检查通过** | [browser-v5-results.json](assets/browser-v5-results.json) |
| 浏览器运行质量 | **0 脚本异常、0 控制台错误、0 失败业务响应、0 误导性红色提示** | Playwright 事件、响应及 Toast 监听 |

最终源码已打包为 `data-agent-max-app/target/data-agent-max.jar` 并重启。健康检查为 UP，JDK 21.0.13.1，保留 120000 订单、419692 明细、3600 客户、720 商品及既有权限和审计数据。

## 2. 五个工作台实时数据

最终实例已实际读取并核对：

- **集群运维**：1 个 DEMO CDH 集群，5 节点、8 服务、24 小时 576 条指标、2 个活动告警（1 个严重）、1 条开放建议。
- **统一资产 360**：47 项统一资产，覆盖 Hive、本地业务表和语义视图；同步幂等且保留人工元数据。
- **数仓建模**：3 个项目，分别使用 KIMBALL、SNOWFLAKE、DATA_VAULT。
- **调度编排**：3 个 DEMO 工作流、22 个任务、19 条依赖，拓扑、运行和操作记录分离。
- **AI 场景中心**：7 类可复用场景，运行与 Golden Question 评测保留真实结果。
- **权限**：29 资源 × 14 动作 = **406 项**，页面矩阵数量与 `/api/permissions/mine` 一致。

## 3. 真实浏览器工作流

### 集群监控、诊断与巡检

- 五个新路由均正常加载并显示统一分页。
- 诊断读取真实持久化指标，返回 `rootCauseConfirmed=false`；无异常发现时不伪造根因。
- 生成 READY 巡检报告，下载真实 HTML；报告包含容量、活动告警、建议与“相关性不证明根因”限制。
- 巡检计划使用 `intervalHours` 保存并生成 nextRunAt；验收后停用计划，避免后台持续新增演示报告。
- 未配置监控源仍显示 CONFIG_REQUIRED，不把 DEMO 采样写成实时 Prometheus 采集。

### 统一资产与治理闭环

- 同步返回 47 项资产且 created=0，验证稳定 source/key 幂等。
- 创建 APPROVED 评审并持久化认证结果。
- 创建 HIGH 问题，OPEN → IN_PROGRESS，追加 COMMENT；创建、状态变化和评论均保留为独立事件。
- 页面同时显示健康分和质量错误，不以认证徽章隐藏问题。
- 元数据表单使用真实 `certification`、用户 ID、`dueAt`、`comment`、`status` 和字符串标签契约。

### 数仓建模

- 三种方法的项目、实体与关系均可见。
- 执行服务端模型校验并保存校验历史。
- 生成 HIVE DDL，状态为 GENERATED；下载响应是真实 SQL 文本。
- 页面明确“只生成、不执行 DDL”，未宣称自动发布数据库变更。

### 调度与智能编排

- DAG 任务和依赖图真实渲染，统一分页可用。
- 智能 Plan 返回待评审阶段、节点、依赖和假设，不自动发布。
- 下游重试按真实拓扑返回影响任务，保存新操作记录；`dryRun=true`、`remoteChanged=false`，旧运行不被覆盖。
- DEMO、未配置与 UNSUPPORTED_REMOTE_OPERATION 均不显示远端成功。

### AI 场景与实测

- 七类场景完整展示。
- TopN 场景实际执行“销售额最高的前5个商品”，返回 SUCCEEDED、运行 ID、答案、SQL/Trace 与限制。
- Golden Question 评测实际执行 1 题，保存逐题结果、延迟、得分与 metricScope；不转换成远端模型准确率。
- 本地成功状态（OK、OPEN、APPROVED、GENERATED 等）不再被通用提示器误报为未确认；ACTION_REQUIRED、DEMO、dry-run 和远端未确认仍有独立边界。

## 4. 权限、安全与正确性回归

- 新 endpoint 均接入服务端动态权限，未知路径 fail-closed；RLS、业务域 ACL、Owner/ADMIN 和会话/CSRF 继续生效。
- 集群删除按巡检计划、巡检、诊断、告警、指标、监控源、操作/节点/服务的顺序清理，集成测试覆盖带运维数据的删除。
- 资产描述已纳入真实持久化；同步保留人工 Owner、域、标签、认证与描述。
- Prometheus 与调度连接器保留 HTTPS/loopback、禁重定向、超时、响应限长、凭据加密和错误脱敏。
- 前端导入统一 `?v=5.0.0`，390px 移动端无横向溢出。
- 测试使用 UTC 时钟匹配应用 Clock，不放宽生产端未来指标拒绝规则。
- 源码、文档和截图未写入用户模型明文 Key。

## 5. 截图

- [406 项权限矩阵](assets/v5-01-permission-matrix.png)
- [集群巡检报告](assets/v5-02-cluster-inspection.png)
- [资产问题与追加事件](assets/v5-03-asset-workflow.png)
- [模型校验与 DDL](assets/v5-04-modeling-ddl.png)
- [DAG、智能 Plan 与下游重试](assets/v5-05-orchestration-dag.png)
- [AI 场景运行与证据](assets/v5-06-ai-scenarios.png)
- [移动端集群运维](assets/v5-07-mobile-cluster-ops.png)

## 6. 文档交付

- [v5 使用与运维指南](V5_GUIDE.md)
- [v5 接口契约](V5_CONTRACT.md)
- [v5 商业软件功能调研](V5_COMMERCIAL_RESEARCH.md)
- README、项目指南、逐页演示指南和源码教学指南均已加入 v5 导航。

## 7. 明确边界

- 商业调研不等于厂商兼容认证、功能等价或生产环境验收。
- DEMO 指标、诊断、报告、DAG 与 dry-run 不代表真实外部集群或调度器变更成功。
- 诊断提供阈值/相关性证据，不证明根因；建议确认不会自动调优。
- 任务依赖图、数据血缘图和消费影响图语义不同，不能互相替代。
- Data Vault/Kimball/雪花 DDL 只生成不执行，生产发布仍需评审、测试、备份与回滚。
- 外部 CDH、Prometheus、Airflow、DolphinScheduler、JDBC/Hive 和商业 BI 能力需在各自真实环境独立验收。
