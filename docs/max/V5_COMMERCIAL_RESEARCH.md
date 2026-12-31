# Data Agent Max v5 商业产品与开源方法调研

> 本文依据公开官方文档、官方产品资料和项目自身的 [v5 合同](V5_CONTRACT.md)整理，用于产品设计与差距分析。
>
> **边界声明**：文中“v5 已有基础”仅指 v5 合同约定的设计基线，不替代实际部署验收；“可借鉴”“可映射”不表示已经接入对应厂商。本文不声称 Data Agent Max 与任何商业产品功能等价、性能相当、互相兼容，不声称获得厂商认证、适配认证或安全认证，也不把 DEMO、dry-run、连接测试或本地评测写成真实外部系统验收。

## 1. 调研口径与结论摘要

### 1.1 如何判断“已有”“可借鉴”和“差距”

- **v5 已有基础**：能在 v5 合同中找到相应资源、表或 API。例如真实 Prometheus 样本采集、资产问题闭环、三种建模方法、DAG 下游重试和 AI 场景评测。
- **实际可借鉴功能**：从产品官方资料中抽出的具体机制，可转化为字段、状态、流程、交互或验收项，而不是抄一个产品名称或宣传口号。
- **明确差距**：v5 合同没有承诺的连接器、执行器、算法、工作流、企业管控或规模能力。差距只能通过真实实现和证据关闭，不能靠页面按钮或状态文案关闭。
- **外部能力前提**：没有真实 HTTP/JDBC 响应，不得报告外部成功；未配置时返回 `CONFIG_REQUIRED`，不支持的操作返回 `UNSUPPORTED_REMOTE_OPERATION`。DEMO 指标、资产、DAG 和分析结果必须明确标识。

### 1.2 五类调研的核心结论

| 类别 | 最值得借鉴的机制 | v5 的主要落点 | 不能掩盖的关键差距 |
|---|---|---|---|
| 企业监控、诊断、巡检 | 健康检查与原始指标关联；告警分组/静默；调查笔记；动态基线；日志、链路和影响面证据 | `cluster_ops`、诊断、HTML 巡检报告、告警与建议确认 | 没有 Datadog 全栈遥测与 Watchdog，没有完整 CM/Alertmanager/Grafana 控制面，也没有自动修复能力 |
| 数据资产治理 | 业务术语、Owner、认证、质量、血缘、问题和订阅形成责任闭环；元数据采集要有来源和覆盖率 | `assets`、资产 360、评审/认证、问题事件、订阅、可解释健康分 | 没有 Collibra/Informatica/Alation 等商业连接器，没有通用采集框架、使用热度、权限申请和完整策略治理 |
| 数仓建模与开发 | 粒度先行、一致性维度、规范化雪花维、Data Vault 可审计历史、逻辑/物理模型和代码化测试文档 | `modeling`、KIMBALL/SNOWFLAKE/DATA_VAULT、校验、DDL/文档生成 | 不是 erwin/ER/Studio 企业模型库，不执行 dbt，不自动生成装载 ETL，不宣称完整 Data Vault 2.0 标准实现 |
| 编排与任务血缘 | DAG 无环、重试状态、触发规则、下游影响预览、历史保留、OpenLineage 运行时采集 | `orchestration`、本地 DAG、拓扑下游重试、静态 SQL 元数据血缘、连接器安全边界 | 任务依赖不等于数据血缘；无 Airflow 执行器/Python DAG 运行时、DolphinScheduler 全量变更适配和自动运行血缘 |
| 智能分析 | AI-ready 语义、指令、示例 SQL/已验证答案、答案解释、金标回归、权限继承和主动洞察 | `ai_scenarios`、语义视图、RAG/预测/报告服务、证据与限制、实际运行评测 | 没有各厂商托管模型、语义引擎和 BI 连接器；本地成功率/延迟不能换算成远端模型准确率 |

---

## 2. 企业监控、诊断与巡检

v5 基线包括 `cluster_monitor_source`、`cluster_metric`、`cluster_alert`、`cluster_diagnosis`、`cluster_inspection` 和巡检计划。Prometheus 采集只执行有界白名单查询并保存真实样本；诊断是带证据的确定性阈值/关联分析；巡检报告覆盖可用性、容量、健康、活动告警、发现、建议和证据。确认建议不等于执行调优。

### 2.1 分产品调研

| 对象与官方依据 | 实际可借鉴功能 | v5 映射 | 明确差距 |
|---|---|---|---|
| **Cloudera Manager / CDH**：[Health Tests](https://docs-archive.cloudera.com/documentation/enterprise/6/6.3/topics/cm_dg_health.html)、[Host Inspector](https://docs-archive.cloudera.com/documentation/enterprise/6/6.3/topics/cm_dg_host_inspector.html)、[Charting Time-Series Data](https://docs-archive.cloudera.com/documentation/enterprise/6/6.3/topics/cm_dg_chart_time_series_data.html)、[Running Diagnostic Commands for Roles](https://docs-archive.cloudera.com/documentation/enterprise/6/6.3/topics/cm_dg_diagnostic_commands.html) | ① 健康结论应定位到集群、服务、角色或主机，并显示检查项、阈值和抑制原因；② 把主机检查、网络检查、时间序列和角色诊断命令分开呈现；③ 从告警跳到对应时间窗指标、日志和配置证据；④ 巡检报告保留采集时间、对象范围及失败项。 | `cluster_metric.node/service/name/timestamp/source` 可承载分层证据；`POST /api/cluster-ops/clusters/{id}/diagnose` 可输出检查项与建议；`cluster_inspection` 和 HTML 下载可形成固定时间窗快照；通用集群注册可关联 CDH 资产。 | v5 合同未承诺读取 CM 健康测试、Host Inspector、角色诊断命令、日志或支持诊断包，也没有 CM 命令步骤跟踪、滚动重启和配置变更执行器。上述 Cloudera 6.3 文档用于说明机制，**不是当前 CDP/CDH 版本兼容证明**。 |
| **Datadog**：[Monitors](https://docs.datadoghq.com/monitors/)、[Watchdog](https://docs.datadoghq.com/watchdog/)、[Notebooks](https://docs.datadoghq.com/notebooks/) | ① Monitor 通知带负责人、排障说明、模板变量和快照，维护期使用 downtime 降低噪声；② Watchdog 以预期行为基线发现异常，并关联根因和用户影响；③ Notebook 将实时图表、文字、Runbook、调查/复盘、评论、权限和版本历史放在同一调查记录中。 | `cluster_alert` 可增加通知策略/维护窗口引用；`cluster_diagnosis` 可保存基线版本、影响范围和证据链接；`cluster_inspection` 可扩展为“指标图 + 发现 + 处置清单 + 复盘”的调查文档；`ai_scenarios.root_cause` 可复用证据，但仍须标明本地或远端执行方式。 | v5 没有 Datadog Agent、日志/APM/Trace/RUM 等全栈数据接入，没有 Watchdog 基线和根因算法，也没有多人实时协作 Notebook。静态阈值/关联发现不能称为 AI 根因分析，HTML 巡检不等于 Datadog Notebook。 |
| **Prometheus / Alertmanager**：[HTTP API](https://prometheus.io/docs/prometheus/latest/querying/api/)、[Recording rules](https://prometheus.io/docs/prometheus/latest/configuration/recording_rules/)、[Alerting rules](https://prometheus.io/docs/prometheus/latest/configuration/alerting_rules/)、[Alertmanager](https://prometheus.io/docs/alerting/latest/alertmanager/) | ① 区分 instant query 与 range query，并保存 PromQL、时间窗、step 和原始样本；② 对高频派生指标使用 recording rule，对告警保存 `expr`、`for`、labels、annotations；③ 用 Alertmanager 的分组、抑制、静默和接收者路由管理告警生命周期；④ 对规则做离线单元测试。 | 现有白名单采集与真实样本可扩展 `queryType/queryText/window/step` 证据；`cluster_alert` 可保存 pending/firing、标签和注解；巡检可展示规则评估时间。建议后续单独增加只读规则同步或 Alertmanager 连接，而不是把告警表当成 Alertmanager。 | v5 不开放任意 PromQL，未承诺 Prometheus recording/alerting rule 下发、规则测试工具、Alertmanager 通知路由/抑制/静默/HA，也未证明远端写入或长期存储能力。采集成功只代表一次查询收到真实样本。 |
| **Grafana**：[Alerting](https://grafana.com/docs/grafana/latest/alerting/)、[Dashboards](https://grafana.com/docs/grafana/latest/visualizations/dashboards/)、[Explore](https://grafana.com/docs/grafana/latest/visualizations/explore/) | ① 多数据源查询与表达式共同形成告警，通知和告警状态集中管理；② Dashboard 使用变量、面板、转换、链接和注释支持交互排障；③ Explore 无需先建仪表板即可查询，Query Inspector、日志、Trace 和 Correlations 用于下钻；④ 巡检报告提供可回到原时间窗和查询的深链接。 | `cluster_monitor_source` 可记录 Grafana/Prometheus 来源与外链模板；`cluster_metric` 和 `cluster_diagnosis` 可共享时间窗；巡检 HTML 可列出来源查询和只读深链接；`#/cluster-ops` 可复用变量式集群/服务/时间筛选。 | v5 未承诺 Grafana datasource/provisioning API、告警规则同步、SSO 嵌入、Dashboard JSON 导入导出、日志/Trace Correlations。生成的 HTML 和本地图表不是 Grafana 仪表板，也不构成 Grafana 插件兼容。 |

### 2.2 建议转化为 v5 验收项的具体功能

1. **证据可重放**：每条诊断保存规则 ID/版本、输入样本时间范围、来源、阈值和计算结果；下载报告后仍能解释为什么触发。
2. **未知状态不吞掉**：采集超时、权限不足、指标缺失、无监控端点分别呈现，不把 `UNKNOWN` 聚合为“健康”。
3. **告警降噪与责任**：后续可增加分组、静默、维护窗口、接收人、确认和升级策略；通知必须复用真实投递证据，未配置则明确失败。
4. **建议与变更隔离**：确认建议只改变建议状态。重启、扩容、配置修改等需独立高风险权限、审批、执行器和远端步骤证据。
5. **基线诚实标识**：固定阈值、同比/环比基线、统计异常检测和远端模型分析要使用不同 `method`；没有真实算法结果就不能标成 Watchdog 类智能诊断。

---

## 3. 数据资产治理

v5 基线把 Hive 表、本地业务表和语义视图同步为稳定身份的 `asset_record`，资产 360 汇总元数据、字段/策略、质量、血缘、Owner/Domain、认证、问题数和评审历史。同步幂等且保留人工元数据；问题支持负责人、到期日、完整状态和追加事件，健康分不能掩盖质量错误。

### 3.1 分产品调研

| 对象与官方依据 | 实际可借鉴功能 | v5 映射 | 明确差距 |
|---|---|---|---|
| **Collibra**：[Data Catalog](https://www.collibra.com/products/data-catalog)、[Data Governance](https://www.collibra.com/products/data-governance)、[Product Resource Center](https://productresources.collibra.com/) | ① 业务术语、资产、责任人、策略、质量和血缘共同构成治理上下文；② 认证不是孤立徽标，应有 Steward、评审、状态和有效期；③ 通过可配置工作流处理定义变更、问题、访问和认证；④ 让使用者从搜索结果进入资产详情并看到可信状态。 | `asset_review` 和 `PUT /api/assets/{assetType}/{id}` 可保存认证及 Owner/Domain/标签；`asset_issue_event` 可支撑问题审计；`asset_subscription` 可支撑关注；资产 360 可关联术语、质量和血缘。 | 没有 Collibra Connector/Edge/工作流引擎适配，没有可配置审批流、复杂 Steward 责任矩阵、策略治理和隐私工作流。v5 的认证记录是本地治理事实，不是 Collibra 认证或审批互认。 |
| **Informatica**：[Data Catalog](https://www.informatica.com/products/data-catalog.html)、[Data & AI Governance](https://www.informatica.com/products/data-governance.html) | ① 元数据扫描应形成可观察的采集作业：来源、开始/结束时间、成功率、错误、增量游标和覆盖率；② 将技术元数据、业务语义、血缘、质量和治理责任结合；③ 对自动推断的血缘、分类和业务关联保留来源与置信信息，便于人工复核。 | `POST /api/assets/sync` 可扩展同步批次、来源游标和错误明细；`asset_record` 可记录 `source/sourceKey`、采集版本、血缘来源；评审可接受或拒绝自动建议；健康分继续展示质量明细。 | v5 只约定 Hive、本地业务表和语义视图统一同步，未实现 IDMC/CDGC Scanner、CLAIRE 推断、MDM、商业质量规则和跨系统采集生态，也没有 Informatica 双向同步。 |
| **Alation**：[Data Catalog 官方产品入口](https://www.alation.com/product/data-catalog/)、[Alation Help Center](https://help.alation.com/) | ① 资产可信状态应同时表达认可、警告、弃用及原因，而不是只有“已认证”；② 将文章、对话、查询示例和专家经验附着在资产上；③ 结合使用行为帮助发现常用资产和专家；④ Steward 能持续处理待治理项。 | 认证字段可扩展状态、理由、审批人和有效期；`asset_issue` 可承载警告/弃用问题；订阅和评审可补充协作记录；资产 360 可展示已验证查询示例和知识文档引用。 | 没有 Alation Connector、查询日志/使用行为采集、协作文章和 Steward 工作队列的完整能力。v5 不应把种子访问次数或静态评分称为真实使用热度，也不声称 Alation Trust Check 兼容。 |
| **DataHub**：[What is DataHub](https://docs.datahub.com/docs/features)、[Lineage](https://docs.datahub.com/docs/features/feature-guides/lineage)、[Incidents](https://docs.datahub.com/docs/incidents/incidents) | ① 统一元数据图谱覆盖数据集、仪表板、图表、任务和管道；② 血缘支持列级、跨平台、影响分析，并区分自动摄取、UI 手工和 API 来源；③ Incident 有 active/resolved 生命周期，可标记不健康资产，并供自动质量任务或管道阻断使用；④ 搜索可筛选存在活动 Incident 的资产。 | `asset_record` 的稳定身份与 Domain/Owner 对应目录基础；`asset_issue` 状态机可映射 Incident 思路；`#/orchestration` 任务血缘和资产血缘可建立链接；血缘记录建议增加来源、观测时间和人工/自动标记。 | v5 没有 DataHub ingestion framework、Metadata Change Event、GraphQL API、Actions、跨 BI/ML 元数据图谱。现有 SQL 静态解析和人工血缘不能冒充自动全链路血缘；问题关闭也不会自动阻断外部管道。 |
| **OpenMetadata**：[Features](https://docs.open-metadata.org/latest/features)、[Data Quality](https://docs.open-metadata.org/latest/how-to-guides/data-quality-observability/quality)、[Data Lineage](https://docs.open-metadata.org/latest/how-to-guides/data-lineage) | ① 统一目录中结合 Domain、Owner、术语、分类、血缘和使用者协作；② Profiler 与表/列测试形成真实质量运行结果，而不是单一人为健康分；③ 血缘图可编辑并下钻字段，同时保留管道上下文；④ 质量失败可进入事件、通知和处置流程。 | 资产 360 可关联质量结果、术语和责任人；问题工作流可接收质量失败；`orchestration` 可关联质量任务；健康分应把“无质量运行”与“质量通过”分开。 | 未实现 OpenMetadata ingestion connector、Profiler/Data Quality 工作流、测试套件调度、Airflow 集成和事件通知体系。v5 的质量字段/健康分不等于已执行 OpenMetadata 测试。 |

### 3.2 治理闭环的优先补强点

- **来源与冲突**：技术元数据、人工维护、外部目录和自动推断必须分别记录来源及更新时间；同步不能覆盖人工字段，冲突应进入待评审状态。
- **认证有效期**：建议增加申请、评审、批准、拒绝、撤销、过期和复审事件；认证不得抵消未解决的高严重度质量问题。
- **质量运行证据**：保存规则版本、实际执行时间、样本/行数、失败行数、错误和趋势。没有执行记录时显示 `NOT_RUN` 或 `UNKNOWN`。
- **血缘可审计**：每条边记录来源、采集方式、首次/末次观测、任务/运行 ID 和置信状态；静态解析、运行时事件和人工维护不可混为一谈。
- **消费端覆盖**：后续应纳入任务、模型、语义视图、报告和看板，使问题可沿血缘定位受影响消费者；当前不要声称已覆盖所有 Notebook/BI 消费端。

---

## 4. 数仓建模方法与建模开发工具

v5 基线支持 `KIMBALL`、`SNOWFLAKE`、`DATA_VAULT` 三类项目，实体包含字段、键、粒度、来源映射、分类和描述；Data Vault 支持 HUB/LINK/SATELLITE、业务/Hash Key、装载时间和记录来源。校验覆盖重复标识、粒度/键、孤儿/循环关系、无效 Data Vault 引用和不完整事实定义。生成只产生安全 DDL/文档，**绝不自动执行**。

### 4.1 三种方法的准确映射

| 方法/对象与官方依据 | 实际可借鉴功能 | v5 映射 | 明确差距 |
|---|---|---|---|
| **Kimball 维度建模**：[Dimensional Modeling Techniques](https://www.kimballgroup.com/data-warehouse-business-intelligence-resources/kimball-techniques/dimensional-modeling-techniques/)、[Dimensional Modeling Tasks](https://www.kimballgroup.com/data-warehouse-business-intelligence-resources/kimball-techniques/kimball-data-warehouse-bus-architecture/) | ① 从业务过程、业务需求和数据现实出发，先声明事实表粒度；② 以一致性维度和总线架构支持跨事实复用；③ 明确代理键、退化维度、无事实事实表、缓慢变化维等设计；④ 对每个度量声明可加性。 | `model_entity.grain/fields/keys/sourceMapping` 与事实完整性校验可承载粒度和来源；关系图可表达事实—维度；DDL/文档可输出键、粒度和度量说明；自动设计必须列出从真实元数据观察到的内容与假设。 | 未承诺总线矩阵、一致性维度跨项目复用、SCD Type 0–7 完整策略、度量可加性校验、代理键生成和装载 ETL。生成星型 DDL 不等于完成 Kimball 企业总线架构或历史装载。 |
| **Snowflake schema（雪花模式，不是 Snowflake 云数据库认证）**：[Microsoft 官方星型/雪花维说明](https://learn.microsoft.com/en-us/power-bi/guidance/star-schema) | ① 雪花维是一个业务实体的一组规范化表，例如产品—子类—类别；② 显式表达层级和外键，检查每个事实是否仍处于一致粒度；③ 比较规范化减少重复与查询链路、存储、可用性之间的代价；④ 必要时提供反规范化消费视图。 | `SNOWFLAKE` 项目可用实体/关系表达规范化维度层级；校验可检查层级关系、孤儿键和循环；生成物可同时提供物理 DDL 与面向消费的视图草案，但执行仍需人工审批。 | v5 合同没有层级/基数优化器、规范化程度建议、反规范化视图生成和真实数据库性能比较。这里的 `SNOWFLAKE` 是建模方法枚举，不表示已适配 Snowflake Data Cloud 方言或获得 Snowflake 认证。 |
| **Data Vault**：[Data Vault Alliance 官方入口](https://datavaultalliance.com/)、[Snowflake 官方 Data Vault 建模文章](https://www.snowflake.com/en/blog/data-vault-modeling-snowflake/) | ① Hub 表达业务键所代表的核心实体，Link 表达业务关系，Satellite 保存随时间变化的描述上下文；② 记录来源、装载时间和 Hash Key，支持可审计、并行和可扩展装载；③ 业务键、关系和历史描述分别校验；④ 面向消费的 PIT/Bridge 等结构与原始 Vault 层分开。 | HUB/LINK/SATELLITE、business/hash keys、load timestamp、record source 和无效引用校验是直接映射；生成文档可列出来源映射与假设；安全 DDL 可供后续人工审查。 | 未承诺完整 Data Vault 2.0 方法、标准和自动化：多源业务键规则、Hash 算法/冲突处理、Effectivity/Multi-active Satellite、PIT/Bridge、增量装载、重放和并行装载仍需专项实现。不能仅凭三类实体宣称符合 Data Vault 标准或获得认证。 |

### 4.2 erwin、ER/Studio 与 dbt 的开发机制

| 工具与官方依据 | 实际可借鉴功能 | v5 映射 | 明确差距 |
|---|---|---|---|
| **erwin Data Modeler**：[Quest 官方产品页](https://www.quest.com/products/erwin-data-modeler/)、[erwin 官方文档入口](https://support.quest.com/erwin-data-modeler) | ① 概念、逻辑和物理模型分层，并维护模型到数据库的正向/反向工程；② 模型差异比较、命名/数据类型标准和完整报表；③ 企业数据字典与可复用域减少重复定义；④ 生成前检查目标方言和模型差异。 | `model_project/entity/relation` 可扩展模型层与版本；`model_validation` 可记录命名/域规则；`model_generation` 可保存方言、输入模型版本、DDL 与文档校验和；下载接口对应“审查后交付”。 | 没有 erwin 文件/模型库互通、Complete Compare、广泛数据库正反向工程、团队协作仓库和企业数据字典。H2/POSTGRESQL/HIVE DDL 生成不是 erwin 兼容，也不自动执行。 |
| **ER/Studio Data Architect**：[ER/Studio 官方站点](https://erstudio.com/) | ① 企业级逻辑/物理模型、业务数据对象和模型文档统一管理；② 比较合并、影响分析和团队模型库支持多人演进；③ 将命名标准、数据血缘和元数据发布纳入模型治理；④ 变更前展示受影响表、字段和下游对象。 | 可把 `model_generation` 与资产同步、血缘和问题流程关联；模型校验可加入命名/域规范；关系变化可生成影响清单并进入资产评审。 | 未实现 ER/Studio Repository、模型导入导出、Compare/Merge、企业发布和团队协作。v5 的本地实体关系图与静态校验不是 ER/Studio 的替代品。 |
| **dbt**：[Projects](https://docs.getdbt.com/docs/build/projects)、[Models/DAG](https://docs.getdbt.com/docs/build/models)、[Data tests](https://docs.getdbt.com/docs/build/data-tests)、[Documentation](https://docs.getdbt.com/docs/build/documentation) | ① SQL 模型通过 `ref`/`source` 构建可追踪 DAG；② sources、snapshots、metrics、exposures 等和模型同库管理；③ `unique/not_null/accepted_values/relationships` 及自定义测试形成可执行断言；④ 文档包含模型代码、DAG、测试、描述和仓库元数据；⑤ Git、构建产物和选择器支持开发/审查/部署。 | 可借鉴为版本化生成包：模型 SQL、来源声明、测试、文档和血缘清单；`model_validation` 对应生成前静态检查，`orchestration` 可表达任务依赖，`assets` 可接收生成模型的 Owner/术语。 | **v5 不运行 dbt**：没有 adapter、编译器、Jinja/macros/packages、materialization、snapshot、dbt test/docs、Git PR/CI、state/defer 或真实 warehouse 执行。生成“类似 dbt 的目录草案”也不能写成 dbt 项目已构建成功。 |

### 4.3 建模交付物的最低证据

1. 每次生成绑定模型版本、目标方言、生成时间、操作者和输入摘要；修改模型后旧生成物不可被覆盖成“最新”。
2. 自动设计逐项区分“从元数据观察”“规则推断”“用户假设”；不能从少量列名推断业务粒度后静默生成事实表。
3. DDL 只做静态安全检查与方言校验，不自动连接目标库执行；上线还需迁移评审、备份、锁/容量评估和回滚方案。
4. 后续若增加 dbt/erwin/ER/Studio 导入导出，必须用真实文件样例和对应工具版本验收，不能只验证文件名或 ZIP 扩展名。

---

## 5. Airflow / DolphinScheduler：DAG、重试、下游与血缘

v5 基线持久化工作流、任务、依赖、运行和操作，拒绝循环和重复边。下游重试返回真实拓扑影响任务并保留旧运行；智能计划只生成待审查节点、依赖和假设。外部连接器默认真实只读测试/同步，Airflow 变更仅在明确配置的版本化 API 上调用，不支持的 DolphinScheduler 变更明确返回不支持。

### 5.1 分系统调研

| 对象与官方依据 | 实际可借鉴功能 | v5 映射 | 明确差距 |
|---|---|---|---|
| **Apache Airflow**：[DAGs](https://airflow.apache.org/docs/apache-airflow/stable/core-concepts/dags.html)、[Tasks](https://airflow.apache.org/docs/apache-airflow/stable/core-concepts/tasks.html)、[Dag Runs](https://airflow.apache.org/docs/apache-airflow/stable/core-concepts/dag-run.html)、[OpenLineage Provider](https://airflow.apache.org/docs/apache-airflow-providers-openlineage/stable/index.html) | ① DAG 包含调度、任务、依赖、回调和运行参数，任务有明确状态机；② retries、retry delay、timeout、trigger rules、分支和传感器共同决定执行；③ Clear 任务可选择下游并产生新 try，旧日志/历史仍可见；④ OpenLineage Provider 通过单独组件采集运行血缘，并受支持范围和版本约束。 | `workflow_dependency` 无环校验与 Airflow 上下游概念对应；`retry-downstream` 可先返回拓扑影响集合并保留旧 run；`workflow_operation` 保存每次动作；同步可读取 DAG/运行快照；未来可增加 OpenLineage 接收端并关联 run ID。 | 不是 Airflow Scheduler/Executor：没有 Python DAG bundle、Operator/Sensor 全生态、XCom、pool、backfill、worker/triggerer、完整 trigger rules 和调度 HA。v5 未承诺 OpenLineage Provider 部署或事件接收，静态 SQL 血缘不等于 Airflow 运行血缘。 |
| **Apache DolphinScheduler**：[官方文档](https://dolphinscheduler.apache.org/en-us/docs)、[Dependent Task 官方源码文档](https://github.com/apache/dolphinscheduler/blob/dev/docs/docs/en/guide/task/dependent.md)、[Task Parameters Appendix 官方源码文档](https://github.com/apache/dolphinscheduler/blob/dev/docs/docs/en/guide/task/appendix.md) | ① 可视化工作流与任务依赖，Dependent 节点可检查所依赖流程/任务；② 失败重试、失败策略、任务超时与告警需分开配置；③ 工作流实例的重跑、恢复和暂停/停止应按安装版本核对真实 API；④ 补数、业务日期和参数上下文是重放正确性的关键。 | 本地 DAG/运行/操作可映射工作流定义与实例；只读同步可保存远端 ID、版本和状态；`retry-downstream` 可复用“预览影响范围—确认—记录操作”的交互；不支持的远端动作必须保持 `UNSUPPORTED_REMOTE_OPERATION`。 | 没有 DolphinScheduler Worker/Master/API 全量适配、任务插件生态、跨项目 Dependent 全语义、补数、容错的本地实现。未配置或 dry-run 的本地重试计划不能声称远端实例已恢复；远端版本差异须单独测试。 |

> 上表 DolphinScheduler 的 GitHub 链接是 Apache 项目官方源码文档入口；实际部署应以所安装版本随附文档和 API 为准，不能用 dev 文档推断旧版本均支持同一行为。

### 5.2 必须区分的三张图

1. **任务依赖图**：A 成功后 B 才运行，表达控制流。
2. **数据血缘图**：任务读取哪些表/字段、写入哪些表/字段，表达数据流。
3. **消费影响图**：哪些语义视图、报告、看板或外部系统消费这些资产，表达业务影响。

三张图可以互相关联但不能互相替代。仅有 `A >> B` 不能证明 A 的输入是 B 的输入；仅解析一条 SQL 也不能证明生产运行确实采用了该 SQL。

### 5.3 下游重试和血缘的落地要求

- **重试预览**：列出直接/间接下游、当前状态、逻辑日期、参数、幂等键和可能重复写入风险；用户确认后才调用真实执行器。
- **历史不可变**：旧 run、task try、日志引用和操作记录保留；重试创建新 run/try，不把旧失败改写成成功。
- **失败边界**：若某远端版本不支持“含下游重试”，应返回不支持或拆成明确步骤，不能在本地遍历 DAG 后宣称远端完成。
- **血缘来源**：`MANUAL`、`STATIC_SQL`、`OPENLINEAGE`、`REMOTE_SYNC` 等必须分开；保存解析器版本、任务/运行 ID、观测时间和无法解析的片段。
- **静态解析安全**：只处理 QueryGuard 接受的 SQL 元数据，不在解析阶段执行任务 SQL；存储过程、动态 SQL、临时表和 UDF 的未知影响必须显示为未知。

---

## 6. 智能分析产品与 v5 场景映射

v5 场景包括根因、趋势、对比、TopN、预测、合规/RAG 和报告生成，复用 Agent、Chat、Forecast、RAG 服务，并保留用户/Domain、run、trace、引用和限制。评测执行明确金标问题，记录真实成功/错误/延迟；**不会把本地结果转换成远端模型准确率声明**。

### 6.1 国际产品

| 对象与官方依据 | 实际可借鉴功能 | v5 映射 | 明确差距 |
|---|---|---|---|
| **ThoughtSpot Spotter / Search / Liveboards**：[Spotter](https://docs.thoughtspot.com/cloud/latest/spotter)、[Make your data model AI-ready](https://docs.thoughtspot.com/cloud/latest/spotter-make-ai-ready)、[Spotter answer explanations](https://docs.thoughtspot.com/cloud/latest/spotter-answer)、[Monitor and refine Spotter](https://docs.thoughtspot.com/cloud/latest/spotter-monitor) | ① 在开放问数前准备数据模型、业务术语、指令和参考问题；② 回答解释和底层数据/搜索过程支持复核；③ 从回答进入 Liveboard、追问和深度分析；④ 监控真实对话并维护 benchmark，把失败问题反哺语义和示例。 | 语义视图与指标提供业务上下文；`ai_scenario_run` 保存问题、答案、trace、引用和限制；`ai_evaluation` 可维护金标回归；报告/看板可成为后续交付物；根因、趋势和对比场景对应分析工作流。 | 没有 ThoughtSpot 关系搜索、Model/Worksheet/Liveboard 连接器、Spotter Agent、SpotIQ 或其 benchmark 平台。语义准备和金标机制可借鉴，但不能据此宣称问答准确率、自然语言覆盖或 Liveboard 互操作等价。 |
| **Power BI Copilot**：[Copilot overview](https://learn.microsoft.com/en-us/power-bi/create-reports/copilot-introduction)、[Prepare your data for AI](https://learn.microsoft.com/en-us/power-bi/create-reports/copilot-prepare-data-ai) | ① AI data schema、AI instructions、verified answers 降低语义歧义；② 用报告窗格测试准备结果，HCAAT 和诊断文件解释答案来源；③ 报告问答/摘要与报告创建、DAX 查询、度量描述等作者场景分开；④ 把模型准备、测试、批准和发布作为持续流程。 | `semantic_view` 可扩展 AI 指令、允许字段子集和同义词；已验证查询示例可对应 verified answer 思路；`ai_evaluation` 记录金标结果；答案可返回 SQL/trace/解释；报告场景可复用 deliverable。 | 没有 Power BI/Fabric 连接器、语义模型/DAX/报告对象操作、Copilot 容量与租户配置，也没有 HCAAT 互认。官方文档明确区分 GA、preview 和退役体验；v5 不能把某一项公开功能外推为所有 Power BI 环境均可用。 |
| **Snowflake Cortex（重点 Cortex Analyst）**：[Cortex Analyst](https://docs.snowflake.com/en/user-guide/snowflake-cortex/cortex-analyst)、[Semantic Views](https://docs.snowflake.com/en/user-guide/views-semantic/overview)、[Evaluations](https://docs.snowflake.com/en/user-guide/snowflake-cortex/cortex-analyst-evaluations) | ① 语义视图定义逻辑表、事实、维度、指标和关系，减少物理 Schema 歧义；② verified queries 和评估用于持续改进与回归；③ 多轮请求显式携带历史，生成 SQL 后在治理边界内执行；④ RBAC、对象权限和区域/跨区推理是上线前提。 | v4/v5 语义视图可补充事实/指标/关系、同义词和已验证示例；QueryGuard/RLS 负责本地只读执行；AI run 返回 SQL/trace/citation；`ai_evaluation` 可保存按语义版本的评测结果。 | 没有 Snowflake Cortex REST、Semantic View/YAML 双向导入、Snowflake Warehouse 执行或 Cortex Search/Agents 接入。v5 合同要求记录成功/错误/延迟，不等同 Cortex 的 SQL correctness、regression 和 judge 评分。不能把 Cortex Analyst、Cortex Search、Cortex Agents 混写为一个已集成功能，也不能用本地金标成功率声称 Cortex 准确率。 |
| **Databricks Genie**：[Genie](https://docs.databricks.com/aws/en/genie/)、[Create and manage a Genie Agent](https://docs.databricks.com/aws/en/genie-agents/set-up)、[Tune quality](https://docs.databricks.com/aws/en/genie-agents/tune-quality)、[Test and monitor](https://docs.databricks.com/aws/en/genie-agents/monitor) | ① 每个分析空间/Agent 只绑定明确数据集、示例 SQL、指令和可信资产；② 建议查询需人工接受或拒绝；③ 用 benchmark 检查准备程度，上线后继续监控并补充问题；④ 数据访问按最终用户 Unity Catalog 权限判断，分享 Agent 不绕过数据权限。 | AI 场景可按 Domain 绑定允许语义视图、知识文档和示例；`ai_evaluation` 对应金标/benchmark 思路；owner/domain 与 RLS 限制数据和运行；运行历史可用于挑选失败案例进入后续评测。 | 没有 Databricks Genie API、Unity Catalog、SQL Warehouse、trusted assets 或其 readiness/benchmark 实现。v5 金标运行不自动等价于 Genie 的 LLM judge、Good/Bad 评分和 readiness 门槛。官方当前文档已将 Genie Spaces 演进为 Genie Agents，映射时须固定版本，不能用新名称反推 v5 已支持旧/新 API。 |
| **Tableau Agent / Tableau Pulse**：[Tableau Agent 官方页](https://www.tableau.com/products/tableau-agent)、[Tableau Pulse 官方页](https://www.tableau.com/products/tableau-pulse)、[Tableau Help](https://www.tableau.com/support/help) | ① 将自然语言辅助区分为数据准备、探索和可视化创作，不把所有步骤混成一段回答；② Pulse 围绕指标定义、洞察摘要、趋势/驱动因素和后续追问组织消费体验；③ 从洞察跳回可视化与数据证据；④ 生成图表后仍允许用户检查和修改。 | 根因/趋势/对比/TopN 场景可生成受证据约束的指标洞察；语义视图提供指标和维度；deliverable 可保存图表、表格、假设和引用；未来可增加“洞察卡片—追问—原始查询”的交互。 | 没有 Tableau Cloud/Server、Workbook/Data Source、Pulse Metric 或 Tableau Agent 连接器，没有完整 Tableau 可视化语法和编辑器。v5 的统计预测和贡献分析不能标成 Tableau Pulse 洞察，也不证明因果。 |

### 6.2 国内产品：FineBI / Quick BI

| 对象与官方依据 | 实际可借鉴功能 | v5 映射 | 明确差距 |
|---|---|---|---|
| **帆软 FineBI 与帆软 Dora（能力边界需分开）**：[FineBI 官方帮助](https://help.fanruan.com/finebi/)、[FineBI 官方站点](https://www.finebi.com/)、[帆软 Dora 官方页](https://www.fanruan.com/dora) | ① FineBI 的自助数据、指标、分析主题/仪表板和权限是分析资产基础；② Dora 官方资料强调复用 FineBI/FineReport 的指标口径、权限和报表资产，并提供查数、归因、报告、定时摘要和预警；③ 本地化部署、权限、SQL 防护和结论推导路径是企业验收重点；④ 把问数、专题分析、报告和主动预警做成可复用场景。 | v5 的 `ai_scenarios` 与 Domain/Owner/RLS 对应可复用业务场景；RAG、根因、报告和 ForecastService 可组合；v4 技能调度/真实通知可支撑定时摘要和预警；所有结论保留 SQL、trace、文档引用和限制。 | 没有 FineBI/FineReport/Dora 连接器，不会自动继承其数据集、指标、仪表板或权限。**Dora 不能写成所有 FineBI 版本的内置功能**，其官网性能、效率或客户数字也不能外推为 v5 指标；本地报告/预警不等于 Dora 已验收。 |
| **阿里云 Quick BI**：[Quick BI 官方产品页](https://www.aliyun.com/product/quick-bi)、[Quick BI 官方文档](https://help.aliyun.com/zh/quick-bi/) | ① AI-ready 语义层沉淀数据、企业知识和指标口径；② 对话分析支持规划、逐层下钻、多轮分析和多种交付形式；③ 结论提供出处、取数过程和溯源；④ 主动预警、技能资产、嵌入/API/MCP 等开放方式让分析进入业务流程。 | 语义视图、Domain 知识和已验证示例提供上下文；Agent 多步骤、趋势/对比/根因/报告场景对应规划与下钻；run/trace/citations 对应可追溯；技能调度和通知可支撑主动分析，权限继续服务端执行。 | 没有 Quick BI 数据集、仪表板、智能小Q/分析 Agent、开放 API 或 MCP 的实际接入。官网所列数据源数量、并发、可用性、性能和认证均属于对应厂商产品口径，**不是 v5 的能力或认证**。 |

### 6.3 智能分析统一设计与评测建议

| 能力层 | v5 应保存的证据 | 不应采用的替代说法 |
|---|---|---|
| 语义准备 | 语义视图版本、指标表达式、允许维度、同义词、Owner、AI 指令、已验证问题/SQL | “接上模型即可理解所有业务口径” |
| 查询安全 | QueryGuard 结果、实际 SQL、RLS 上下文、行数上限、超时、数据源和 trace ID | “页面隐藏字段等于数据权限” |
| 答案可解释 | 步骤 ID、SQL/查询 trace、文档 chunk、统计方法、假设、截断和空结果说明 | “文字流畅所以答案可信” |
| 根因/预测 | 贡献分解方法、基线、置信/误差信息、输入时间窗；因果限制 | “贡献最高就是业务根因”“简单外推就是 AI 预测” |
| 金标回归 | 问题集版本、语义版本、模型/模式、成功/错误、延迟、结果校验规则和失败原因 | “本地运行成功即远端模型准确率” |
| 权限与隔离 | 当前用户、Domain、资产 ACL/RLS、会话属主、报告分享范围 | “共享会话后仍天然继承每个人原权限” |
| 外部集成 | 厂商/API 版本、真实请求 ID、HTTP 状态、远端对象 ID、超时及脱敏错误 | “dry-run 或 DEMO 表示远端已创建/已发布” |

建议评测至少分为四层：

1. **路由正确性**：问题是否进入趋势、对比、TopN、根因、预测、RAG 或报告场景。
2. **查询正确性**：语义、SQL、过滤、时间粒度、区域权限和结果总量是否满足金标。
3. **叙事忠实性**：数字是否能由结果计算，引用是否存在，限制是否明确，是否把相关关系误写成因果。
4. **运行质量**：真实错误、延迟、超时、回退和成本分别统计；远端模型只有在实际联网请求并保存证据后才能评价该次运行。

---

## 7. 综合差距与建议优先级

### P0：继续守住真实性和安全边界

- 外部采集、同步、重试、发布、通知和模型调用均以真实响应为准；DEMO/dry-run 不得返回“远端成功”。
- 所有诊断、血缘、认证、模型生成和 AI 回答保存来源与版本；未知、未运行、无权限和不支持分别建模。
- 继续保持只读 SQL、服务端权限/RLS、密钥只写加密、HTTPS、禁用重定向、超时和安全错误。
- DDL、智能计划和下游重试先审查再执行；建议确认、报告生成和血缘解析都不能隐式触发生产变更。

### P1：最能提升业务闭环的增量

1. **运维**：告警分组/静默/维护窗口、诊断证据时间轴、巡检调查笔记和真实通知回执。
2. **治理**：质量运行与资产问题自动关联、认证有效期/复审、血缘来源与影响消费者、同步批次和覆盖率。
3. **建模**：总线矩阵和一致性维度复用、模型版本差异、SCD/Hash/来源规则、可审查的 dbt 风格生成包（但不冒称已运行 dbt）。
4. **编排**：下游重试影响预览、幂等/补数参数、任务 try 历史、OpenLineage 接收与静态血缘互补。
5. **智能分析**：AI 指令、已验证答案、语义版本化金标集、答案解释、失败问题回流和多轮上下文显式化。

### P2：需要专项产品与企业基础设施投入

- 商业目录、BI、CM、Datadog、Grafana、Snowflake、Databricks 等真实连接器及版本兼容矩阵。
- 完整审批/访问申请/隐私策略、使用热度、跨平台列级运行血缘和自动质量调度。
- 企业模型库、Git CI/CD、数据库迁移执行与回滚、调度器分布式高可用。
- SSO/SCIM、审计防篡改、多实例共享状态、容灾、成本治理及生产规模性能验证。

这些项目在完成实现、测试和部署验收前，都应保留为“差距”，不能用商业产品 Logo、类似页面或单次连接测试替代。

---

## 8. 官方资料使用说明

1. 本文优先引用厂商官方文档、Apache 项目官方文档、厂商官方产品页和官方产品资源中心；产品页面中的营销数字、奖项和客户案例未作为 v5 能力证据。
2. `latest`、当前云文档和开发分支会变化，落地连接器时应固定产品版本、API 版本、许可/预览状态和部署形态，并保存验收日期与响应证据。
3. Cloudera 6.3 归档文档用于解释健康检查、Host Inspector、时间序列和诊断机制，不能外推为所有 CDP/CDH 版本支持。
4. DolphinScheduler 官方 dev 源码文档用于说明功能入口，实际行为以目标安装版本文档和真实 API 验收为准。
5. Power BI、ThoughtSpot、Databricks、Snowflake 等云产品功能可能处于 GA、Preview、退役或区域限制状态；本文只借鉴其公开机制，不承诺本环境可用。
6. DataHub Core 与 DataHub Cloud、FineBI 与 Dora、Cortex Analyst 与 Cortex Search/Agents 等产品的功能边界不能混淆；需要具体功能时应回到对应版本的官方说明。
