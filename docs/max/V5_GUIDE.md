# Data Agent Max v5 商业级大数据智能体全家桶指南

> v5 在 v4 的 Agent、语义、融合 RAG、交付、技能和治理底座上，新增集群运维、统一资产、数仓建模、调度编排和 AI 场景五个工作台。运行入口：`http://127.0.0.1:8066`。

## 1. 集群生态监控、诊断与巡检

进入 **集群运维 → 监控与巡检**。

### 使用流程

1. 在现有“集群管理”中登记 CDH 或其他技术集群。
2. 在集群运维中查看节点、服务和指标趋势，配置 Prometheus 只读采集源。
3. 执行采集或诊断，检查容量、可用性、延迟、错误和资源阈值。
4. 对活动告警和调优建议进行确认；确认只表示已阅，不会自动修改集群配置。
5. 生成专业巡检报告并下载 HTML，报告包含范围、指标、活动告警、诊断、建议、评分和证据。
6. 配置巡检间隔，Worker 按 nextRunAt 原子认领并保存独立报告。

### 边界

- 无 Prometheus/指标配置时返回 CONFIG_REQUIRED，不会用历史 DEMO 伪装实时采集。
- 诊断是阈值和相关性分析，不等于已证明的根因；调优建议不会自动执行。
- DEMO 指标、告警和报告均明确标识；真实 CDH、Kafka、Flink、Spark、Trino 等环境需要独立实网验收。

## 2. 统一数据资产与治理中心

进入 **数据资产 → 资产 360**。

### 资产同步与详情

- 同步 Hive 表、本地业务表和语义视图到统一 `asset_record`，稳定 key 幂等，保留人工 Owner、业务域、标签和认证状态。
- 资产详情包含技术元数据、业务口径、质量、字段策略、血缘、评审和问题记录。
- 健康分按可解释组件计算，质量 ERROR、字段覆盖不足和缺失 Owner 不会被隐藏。

### 治理工作流

- 新建问题，设置严重级别、负责人、截止日期和说明。
- 状态支持 OPEN、IN_PROGRESS、RESOLVED、VERIFIED、CLOSED；每次变化追加事件历史。
- 通过评审和认证记录形成责任闭环，订阅只影响当前用户的关注列表。
- 域 ACL 和动态资源权限同时生效，隐藏按钮不是安全边界。

## 3. 数仓建模开发

进入 **数据开发 → 数仓建模**。

### 三种方法

- **KIMBALL**：围绕明确事实粒度和一致性维度设计事实表、维度表及关系。
- **SNOWFLAKE**：规范化维度层级，检查父子维度、键和关系完整性。
- **DATA_VAULT**：Hub 承载业务键、Link 承载业务关系、Satellite 承载上下文，保留记录来源和加载时间。

### 开发与交付

1. 新建项目并选择方法、数据源和 Owner。
2. 编辑实体、字段、主键/业务键、粒度、分类、来源映射和关系。
3. 执行校验，处理重复名、缺失键、孤儿关系、环路或不完整 Data Vault 引用。
4. 可使用 auto-design 从真实 JDBC/Hive 元数据生成初始建议，所有假设都会保留。
5. 选择 H2、PostgreSQL 或 Hive 方言生成 DDL/文档并下载。

DDL 仅生成，不会自动执行。生产发布仍需数据库变更审核、测试和回滚方案。

## 4. 调度管理与智能编排

进入 **数据开发 → 调度编排**。

### 外部连接

- 支持 Airflow、DolphinScheduler 连接注册和只读测试/同步。
- 地址非 loopback 必须 HTTPS，禁用重定向，凭据加密且不回显，错误信息脱敏。
- Airflow 可使用明确的版本化 API；不支持的 DolphinScheduler 变更会返回 UNSUPPORTED_REMOTE_OPERATION。

### DAG 和生命周期

- 创建 workflow、task 和 dependency，服务端校验重复边、自环和多级回环。
- 任务血缘仅从通过 QueryGuard 的 SQL 提取表元数据，不会在解析时执行 SQL。
- 支持发布、启用、禁用、重试、下线和包含下游依赖任务的重试。
- 下游重试返回真实拓扑影响集合并保存新运行/操作记录，不覆盖旧运行。
- DEMO 或未配置连接器时仅允许 dryRun，不改变外部系统状态。

### 智能编排

智能 plan 根据目标生成阶段、节点、依赖和假设，供人工审核；不会自动发布生产 DAG。

## 5. 智能化取数与 AI 场景中心

进入 **智能分析 → AI 场景中心**。

### 内置场景

- ROOT_CAUSE：调用自主 Agent 完成多步归因和证据链。
- TREND / COMPARISON / TOPN：调用现有语义规划和只读查询。
- FORECAST：使用已完成任务的 RLS 历史点进行有界统计预测。
- COMPLIANCE_RAG：结合领域文档检索和引用，检查业务规则。
- REPORT：从真实任务证据生成可交付结果，未完成步骤不会被包装成报告。

每次运行保存场景、用户、业务域、问题、状态、答案、taskId、traceId、引用和限制。评测执行明确 golden questions，记录实际成功/失败/耗时/得分，不把本地确定性结果写成远端模型准确率。

## 6. 权限与可观测性

v5 新增 `cluster_ops`、`assets`、`modeling`、`orchestration`、`ai_scenarios` 五类资源，权限矩阵为 **29 资源 × 14 动作 = 406 项**。

- ADMIN 全部允许，其他角色按资源动作最小授权。
- 直接 URL/API 由服务端 PermissionInterceptor fail-closed，RLS/域 ACL/对象所有权继续生效。
- 所有新列表使用统一分页，外部连接、任务操作、诊断、评审和交付均有持久化记录。
- 所有相对 ES Module 导入使用 v5 缓存版本，避免旧浏览器继续使用旧工作台。

## 7. 商业软件调研与差距

详见 [v5 商业软件功能调研](V5_COMMERCIAL_RESEARCH.md)。调研只用于确定产品能力和工程方向，不表示与 Cloudera、Datadog、Collibra、Informatica、Alation、Airflow、DolphinScheduler、ThoughtSpot、Power BI、Snowflake、Databricks、Tableau、FineBI 或 Quick BI 完成商业认证或功能等价。

## 8. 主要 API

| 模块 | API 前缀 |
|---|---|
| 集群运维 | `/api/cluster-ops` |
| 数据资产 | `/api/assets` |
| 数仓建模 | `/api/modeling` |
| 调度编排 | `/api/orchestration` |
| AI 场景 | `/api/ai-scenarios` |

精确请求、响应和安全约束见 [v5 接口契约](V5_CONTRACT.md)，实际验收结果见 [v5 最终验证报告](V5_VALIDATION.md)。
