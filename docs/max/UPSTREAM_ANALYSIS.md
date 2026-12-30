# Data Agent Max 上游架构、风险与改造边界分析

> 分析基线：上游 Spring AI Alibaba DataAgent 提交 **`27e7baa`**（`docs: fix DateAgent typo in contributing guide (#629)`）。Max 分析对象是当前工作区的 `data-agent-max-app`。
>
> 本文中的“上游”专指该提交里的 `data-agent-management`、`data-agent-frontend-nuxt`、`docs` 与 `docker-file`；“Max”专指当前独立发行模块，不把上游能力自动算作 Max 能力。路径和行号用于定位证据；Max 仍在开发时，以类和方法名为准。

## 1. 结论先行

上游不是简单的 Text-to-SQL 控制器，而是由 **Nuxt 管理/运行界面 + WebFlux REST/SSE + Spring AI Alibaba StateGraph + 管理数据库 + 业务数据库 + 向量库 + Python 任务沙盒 + MCP Server** 组成的分析平台。其核心是 16 个节点组成的可回退工作流：先理解问题和召回知识，再规划 SQL/Python/报告步骤，执行中可重试、可人工暂停。

Max 当前选择了另一条更小的交付路径：

- 单个 Spring Boot 3.4.8 / JDK 21 应用，静态 JavaScript UI 与后端同端口；
- 默认文件型 H2，schema 自动创建、确定性批量种子数据；
- 同步 JSON 问数，而非上游 SSE StateGraph；
- 本地确定性规划器为无密钥默认，OpenAI-compatible 远端模型为可选增强；
- 固定六张业务表及两张语义辅助表的查询白名单、JSqlParser AST 检查、区域范围改写、三角色认证与资源属主校验；
- 持久化会话、SQL 片段、指标、知识、看板、报告、告警、模型、用户与审计。

因此，**Max 不是上游 16 节点的重新包装，也没有在当前版本内继承上游的 RAG 向量检索、Python 沙盒、MCP、Langfuse 或任意业务库执行能力**。Max 的改造重点是“默认即可演示、权限边界明确、输出可复核、敏感配置不明文返回”；它同时仍有字符串形式 RLS 改写、进程内缓存/限流、非持久化人工审批、H2 专用方言等边界，不能描述成已经完成生产安全加固的所有工作。

## 2. 上游总体架构

### 2.1 分层与数据流

上游架构文档 `docs/ARCHITECTURE.md` 给出了 Clients、Access、Management、Observability、Data、LLMs、Sandbox 七组组件。结合源码，实际运行链路如下：

```text
Nuxt SPA / MCP Client
        │
        ▼
REST 管理与会话 API + GET /api/stream/search (SSE)
        │
        ▼
GraphController → GraphServiceImpl → Compiled StateGraph
        │             │                   │
        │             │                   ├─ LLM：规划、改写、SQL、Python、报告
        │             │                   ├─ 业务库：Schema 初始化、SQL 执行
        │             │                   ├─ 向量库：业务知识/Agent 知识/表/列召回
        │             │                   └─ SAA Sandbox：生成 Python 的隔离执行
        │             ├─ MultiTurnContextManager / ChatMemory
        │             ├─ StreamContext / 输出收集 / 取消与清理
        │             └─ Langfuse / OpenTelemetry
        ▼
MySQL 管理库：Agent、数据源、模型、知识、会话、Prompt、Checkpoint 等
```

关键对应关系：

| 层 | 主要源码 | 职责 |
|---|---|---|
| 接入 | `controller/GraphController.java`、`controller/ChatController.java`、其余管理 Controller | SSE 图运行、停止、会话、Agent、模型、数据源、知识与 Prompt 管理 |
| 图运行时 | `service/graph/GraphServiceImpl.java`、`config/DataAgentConfiguration.java` | 新运行/反馈恢复、流上下文、Checkpoint、多轮上下文、取消与追踪 |
| 工作流 | `workflow/node/*Node.java`、`workflow/dispatcher/*Dispatcher.java` | 16 节点及条件路由、重试、人工中断 |
| 模型 | `service/aimodelconfig/AiModelRegistry.java`、`DynamicModelFactory.java`、`service/llm/*` | Chat/Embedding 动态创建与热切换，流式/阻塞调用 |
| 数据连接 | `util/DatabaseUtil.java`、`connector/**`、`service/datasource/**` | 方言适配、连接池、Schema、SQL 执行、Agent 与数据源绑定 |
| 检索 | `service/vectorstore/**`、`service/hybrid/**`、`service/schema/**` | 向量/关键词检索、动态元数据过滤、Schema 文档 |
| Python | `service/code/sandbox/**`、`workflow/node/Python*.java` | PEP 723 解析、有限队列、任务容器、bootstrap、结果解析与清理 |
| 报告 | `workflow/node/ReportGeneratorNode.java`、`util/ReportTemplateUtil.java` | Markdown 流式汇总、HTML 模板、ECharts 配置 |
| 可观测性 | `service/langfuse/**` | 根/节点 Span、Token 汇总、异常与断开清理 |

### 2.2 管理数据与业务数据是两套连接

上游 `data-agent-management/src/main/resources/application.yml` 中的 `spring.datasource` 是**管理库**，默认指向 MySQL `saa_data_agent`；Agent 要分析的数据则由 `datasource`、`agent_datasource`、`agent_datasource_tables` 等配置决定。`DatabaseUtil.getAgentDbConfig` 先取当前 Agent 的激活数据源，再由 `AccessorFactory` 创建对应方言访问器。

这个区分很重要：上游文档中的 MySQL 初始化命令不是“给所有智能体导入统一业务数据”，而是在准备管理平台自身元数据；业务样例另有 `product_schema.sql`、`product_data.sql` 等文件。

## 3. 16 节点工作流逐节点解读

注册与边的权威证据在 `config/DataAgentConfiguration.java` 的 `nl2sqlGraph`：第 216–232 行注册 16 个节点，第 234–287 行配置条件边。**节点注册顺序不等于一次请求的完整执行顺序**；`PlanExecutorNode` 会多次进入，SQL 与 Python 都可能形成回环。

| # | 节点 | 实际职责与输入 | 输出及主要分支 |
|---|---|---|---|
| 1 | `IntentRecognitionNode` | 将原始问题与多轮上下文交给 LLM，区分数据分析和闲聊/无关指令 | 分析请求进入证据召回；闲聊可写 `FINAL_ANSWER` 并结束 |
| 2 | `EvidenceRecallNode` | 先让 LLM 将问题改写为独立检索问题，再分别召回业务知识与 Agent 知识；读取关联知识标题/来源 | 形成 `EVIDENCE`；单路检索失败可降级为空，解析失败则不阻塞后续 |
| 3 | `QueryEnhanceNode` | 结合多轮上下文和证据，将口语、代词、业务术语规范化为 canonical query | 输出 `QueryEnhanceOutputDTO`；无法形成有效结果时路由可结束 |
| 4 | `SchemaRecallNode` | 查 Agent 激活数据源 ID，按数据源召回表文档，再按表名取列文档 | 输出表/列文档；无激活数据源或召回为空时提示并终止 |
| 5 | `TableRelationNode` | 构建初始 Schema，补充当前数据源的物理/逻辑外键，让 LLM 精选用表和字段；加载当前 Agent 语义模型 | 输出 `SchemaDTO`、方言、语义模型 Prompt；缺 Schema 时可回退重试 |
| 6 | `FeasibilityAssessmentNode` | 根据 canonical query、Schema、证据和多轮上下文判断可分析、需澄清或闲聊 | 可分析进入 Planner；其他类型可给最终答复并结束 |
| 7 | `PlannerNode` | 将问题、Schema、证据、语义模型和上次校验错误组成计划 Prompt；只 NL2SQL 时构造固定计划 | 生成含 SQL/Python/报告步骤的 JSON Plan；流式内容进入多轮记忆 |
| 8 | `PlanExecutorNode` | 校验 Plan JSON、步骤和工具参数；只接受 SQL 生成、Python 生成、报告生成工具；跟踪当前步骤 | 非法计划回 Planner 修复；人工模式进入反馈；否则选择下一执行节点；步骤完成后回到本节点 |
| 9 | `HumanFeedbackNode` | 读取反馈 map；空反馈等待，批准则继续，拒绝则带反馈回 Planner；最多三次修复 | `PLAN_EXECUTOR_NODE`、`PLANNER_NODE`、等待或结束；图在该节点前中断 |
| 10 | `SqlGenerateNode` | 针对当前步骤而非整个问题生成 SQL；执行失败/语义失败会携带旧 SQL、错误和先前步骤结果重试 | SQL 进入语义一致性；达到重试上限或重试 SQL 未变化可结束，避免无限循环 |
| 11 | `SemanticConsistencyNode` | 先做确定性结构检查，再让 LLM 对 SQL、Schema、证据、用户意图做语义一致性判断 | 通过进入 SQL 执行；失败写重试原因并回 SQL 生成 |
| 12 | `SqlExecuteNode` | 通过当前 Agent 数据源访问器执行 SQL，保存各步骤结果；可选让 LLM 根据最多 20 行样本生成图表展示配置 | 成功回 PlanExecutor；失败回 SqlGenerate；结果写入状态和流式 `RESULT_SET` |
| 13 | `PythonGenerateNode` | 根据当前步骤、Schema、每组最多 5 行 SQL 样本生成 Python；失败时携带旧代码和错误重新生成 | Python 源码进入执行，累计尝试次数 |
| 14 | `PythonExecuteNode` | 解析 PEP 723，传入 SQL 结果 JSON，调用统一 `PythonCodeExecutorService`；输出按 JSON 规范化 | 成功进入 PythonAnalyze；失败回生成；超过次数走降级而不是宿主机执行 |
| 15 | `PythonAnalyzeNode` | 让 LLM 解释 Python 输出，将 `step_n_analysis` 合并回执行结果并推进步骤；降级时写固定错误说明 | 回 PlanExecutor 选择下一步 |
| 16 | `ReportGeneratorNode` | 汇总原始需求、完整 Plan、SQL/Python 结果、总结建议和启用的报告 Prompt 优化配置 | 流式输出 Markdown，清理计划/结果状态并到 END；HTML 下载由会话接口另行拼装 |

### 3.1 条件路由的本质

```text
START → Intent → Evidence → QueryEnhance → SchemaRecall → TableRelation
      → Feasibility → Planner → PlanExecutor
                                  ├─ invalid → Planner
                                  ├─ review → HumanFeedback → approve/reject
                                  ├─ SQLGenerate → SemanticCheck → SQLExecute ─┐
                                  │                └──── retry ────┘           │
                                  ├─ PythonGenerate → PythonExecute → Analyze ─┤
                                  │                    └──── retry ────┘        │
                                  └──────────────────────────────────────────────┘
                                                     │
                                  steps done → ReportGenerator → END
```

`interruptBefore(HUMAN_FEEDBACK_NODE)` 是图编译配置，而不是普通 if 弹窗。`GraphServiceImpl.handleHumanFeedback` 用同一图运行 `threadId` 更新状态，再从中断处恢复。普通新运行会生成新的图运行 ID，同时保留会话 `conversationId`，避免把多次图运行混为一个 Checkpoint。

### 3.2 多轮与 Checkpoint

- `MultiTurnContextManager` 保存“用户问题 + Planner 输出”，不是简单保存所有模型 token；计划长度受 `maxplanlength` 限制。
- `ChatMemory` 用消息窗口限制历史；`ChatMemoryRepository` 可 JDBC 持久化。
- 默认 `checkpoint.type=mysql`，也可配置 `memory`。正常结束和主动停止会释放 Checkpoint；等待人工反馈时保留。
- `streamContextMap` 是当前进程内的流状态索引；默认 MySQL Checkpoint 不等于整个 SSE 上下文都可跨实例恢复。

## 4. 模型、RAG、SQL、Python、报告与 MCP

### 4.1 多模型调度

`DynamicModelFactory` 将 Chat 与 Embedding 都统一构造成 OpenAI API 模型，通过 `baseUrl`、模型名、可选 completions/embeddings path 和代理配置适配不同厂商。`AiModelRegistry` 分别缓存一个当前 `ChatClient` 与一个当前 `EmbeddingModel`，激活配置后清空缓存，下次懒加载新实例。

这意味着：

- 上游支持的是 **OpenAI-compatible 协议适配**，不能据此声称所有厂商、所有模型版本均已实测；
- Chat 与 Embedding 是两类独立激活配置；换 Embedding 后需要处理向量维度和已有向量兼容性；
- `EmbeddingModelCompatibilityValidator` 用来防止静默混用不同向量语义/维度，必要时应新建集合并重建，而不是只改一个名称。

### 4.2 RAG 与 Schema 检索

RAG 不只是“查询向量库”：

1. 数据源初始化时把表/列说明变成文档，元数据至少包含 `datasourceId`、`vectorType`、表名等；
2. 业务知识、Agent 知识按 Agent 和启用/召回状态写入向量库；
3. 查询时先重写独立问题；
4. `DynamicFilterService` 为知识增加 `agentId + vectorType + 有效知识 ID` 条件；
5. 默认 `SimpleVectorStore`，也可通过 Spring AI Starter 切换 PGVector、Milvus、Elasticsearch 等；
6. Elasticsearch 可启用向量与关键词混合检索，再按融合策略合并；
7. SchemaRecall 取表/列，TableRelation 再做精选并补语义模型与逻辑外键。

上游文档列出了 token、recursive、semantic、paragraph 等文本切分策略和向量批次限制。这些是上游可选配置，不存在于 Max 当前模块。

### 4.3 SQL 生成、校验与执行

SQL 生成采用“当前步骤指令 + Schema + 证据 + 方言 + 前序结果 + 失败原因”的输入结构。语义节点在 LLM 校验之前调用 `SqlUtil.findGeneratedSqlValidationError`：Druid AST 解析后只强制“一条语句”和“无未绑定 `?`”。执行器设置 `maxRows=1000`、超时 30 秒，但不同辅助执行路径并非都具有同样限制。

因此，上游正确性来自多层机制的组合：Schema 召回、Prompt 约束、LLM 语义检查、数据库执行错误重试；不能把“LLM 说语义通过”当成数据库权限控制。

### 4.4 Python 深度分析

当前提交已统一使用 SAA Sandbox，无宿主机 Python、旧 Docker 容器池或 AI Simulation 回退：

- `PythonGenerateNode` 只把少量 SQL 样本用于代码生成；
- `PythonExecuteNode` 把实际结果 JSON 作为 stdin，解析 PEP 723 依赖；
- `SaaSandboxPythonCodeExecutorService` 限制代码/stdin 大小，用固定线程数 + `ArrayBlockingQueue` 限制并发和排队；
- `SaaSandboxRuntime` 设置 CPU、内存、nofile、非 privileged 和 high security level；
- 每次任务创建独立 `BaseSandbox`，固定 bootstrap 安装依赖并执行，成功/失败后清理；
- stdout/stderr 有上限，任务总等待时间为依赖安装超时 + 代码超时 + 30 秒；
- 失败后把错误反馈给代码生成，超过次数由 `PythonAnalyzeNode` 降级。

仍需注意上游文档自己声明的边界：SAA 1.1.2.2 没有“安装后立即断网”的公开 API，生产必须用外部网络策略限制沙盒，不应向容器注入业务凭据。

### 4.5 报告

`ReportGeneratorNode` 读取 Plan 和每一步 SQL/Python 结果，加载 `report-generator` 类型的启用 Prompt 优化项，流式生成 Markdown。`ChatMarkdownReport.vue` 在页面内使用 DOMPurify 渲染 Markdown，HTML 预览放在 `sandbox="allow-scripts"` 的 iframe 中。

下载路径不同：`ChatController.convertAndDownloadHtml` 将内容放进 `ReportTemplateUtil` 的 HTML 头尾；模板用 Marked 解析 Markdown，并对 `echarts/json` 代码块执行 `new Function('return ' + code)()`。所以“页面 Markdown 经过 DOMPurify”不能推导出“下载 HTML 没有脚本风险”。

### 4.6 MCP

`McpServerConfig` 将 `McpServerService` 注册为工具提供者，当前有两个主要工具：

- `nl2SqlToolCallback(agentId, naturalQuery)`：以只 NL2SQL 模式调用图并返回 SQL；
- `listAgentsToolCallback(status, keyword)`：按状态和关键词查 Agent。

MCP 与 SSE 是不同接入面。不能因为 SSE 加了 API Key，就默认 MCP、管理 API、会话事件流都具有同样的认证和属主授权。

## 5. 上游前端与部署

### 5.1 前端

`data-agent-frontend-nuxt` 是 Nuxt 4 SPA（`ssr:false`），主要技术为 Vue 3、Vuetify、Pinia、Vue Router、ECharts、markdown-it、DOMPurify。布局提供 Agent 切换、数据问答、提示词配置、业务知识、Agent 知识、语义模型、智能体管理、数据连接和模型配置。

`stores/chat.ts` 负责：会话保存、SSE 连接、节点时间线、图表结果、人工反馈恢复、停止流、报告收集和 HTML 下载。报告同步有 80ms 节流，时间线用 `requestAnimationFrame` 合并视图更新，但这些前端优化不能消除后端无界缓冲和完整结果收集的内存占用。

### 5.2 部署形态与漂移证据

上游开发文档预期：JDK 17+、MySQL、Node 22+、pnpm 11+；后端 8065，Nuxt 3000，`/api` 与 `/nl2sql` 代理到 8065；Python 步骤另需 Docker daemon 和包索引。

当前提交内的部署文件存在可复现的不一致：

| 证据 | 漂移 |
|---|---|
| `docs/QUICK_START.md` vs `docker-file/Dockerfile-frontend` | 文档 Node 22+，镜像构建为 `node:20-alpine` |
| 实际目录 `data-agent-frontend-nuxt` vs 前端 Dockerfile 第 21 行 | Dockerfile `COPY data-agent-frontend .`，路径不匹配 |
| 前端 `package.json` vs Dockerfile | 项目声明 pnpm 11，Dockerfile 使用 `npm install` |
| 管理应用默认 URL vs `docker-compose.yml` | 应用默认库 `saa_data_agent`，Compose 创建并连接 `nl2sql_db`；只有按 Compose 环境启动时才一致 |
| Compose 数据卷 | MySQL 管理库的 volume 挂载被注释，声明了卷但默认不持久化该容器数据 |
| `docker-file/Dockerfile-backend` | 构建和运行均 JDK 17，复制 management JAR；不包含 Max 的 JDK 21 单模块产物 |

这些文件是上游参考部署，不应直接拿来当作 Max 已验证的容器方案。

## 6. 重点风险、Max 修复与仍未覆盖边界

以下“风险”均指源码可支持的设计弱点或误用可能性，不在未做渗透测试时宣称已形成某个确定 CVE。

### 6.1 共享数据源的 Agent 选表与语义跨域

**上游证据**

1. `AgentDatasourceServiceImpl.initializeSchemaForAgentWithDatasource` 第 70–72 行优先调用 `tablesMapper.getSelectedTablesByDatasourceId(datasourceId)`，只要共享列表非空就覆盖本次请求 `tables`。
2. `AgentDatasourceTablesMapper` 第 33–43 行明确求“共享同一数据源的所有 Agent 所选表的并集”。
3. `SchemaRecallNode` 第 100–105 行只按 `datasourceId` 召回，不按当前 `agent_datasource_id` 的选表子集过滤。
4. `TableRelationNode.getLogicalForeignKeys` 第 231–242 行读取该数据源的全部逻辑外键，再按召回表过滤；没有按 Agent 授权表集合做第二道约束。

**影响**：同一物理数据源被多个 Agent 复用时，一个 Agent 选表可能扩大共享 Schema 初始化范围；另一个 Agent 运行时可能召回不属于自己业务域的表、列或关系。即使用户没有看到最终行数据，也可能发生元数据跨域、错误 JOIN 和越权查询尝试。

**Max 修复**

- 当前没有多 Agent 选表和共享向量 Schema；`PromptBuilder.WHITELIST_SCHEMA` 固定可见模型。
- `QueryGuard.TABLES` 是独立执行白名单，Prompt 白名单和执行白名单共同限制范围。
- 当前问数与 SQL 工作台固定使用主 `JdbcTemplate`，不会根据外部数据源记录切换业务连接。

**未覆盖边界**

- Max 的外部 MySQL/PostgreSQL 配置目前只支持保存和连接测试，不等于已经实现“每 Agent 独立选表 + 独立 Schema + 独立执行”。
- 固定白名单适合演示模型，接入真实多数据源前必须把 Agent/用户/数据源/表/列权限放进执行期校验，不能只靠 Prompt。

### 6.2 管理面认证与对象级授权

**上游证据**

`WebFluxSecurityConfiguration` 第 49–68 行只让 `GET /api/stream/search` 经过 API Key 认证，随后 `anyExchange().permitAll()`。所以旧文档“后端完全没有 X-API-Key 校验”已过时，但“数据源、模型、用户会话、知识、停止流和 MCP 等管理面默认 permitAll”仍是当前提交的实质风险。`ApiKeyCredentialService` 还保留对旧明文 credential 的兼容比较，说明有迁移兼容路径。

**Max 修复**

- `AuthFilter` 对除登录、两类健康检查外的所有 `/api/**` 要求会话；支持 HttpOnly Cookie 和 Bearer。
- Cookie 写操作要求 `X-CSRF-Token`，Cookie 为 `SameSite=Strict`；原始 session token 只以 SHA-256 哈希存库。
- BCrypt 密码、登录失败限流、过期会话清理、用户禁用/改密后撤销会话。
- Controller/Service 使用 `AuthContext.requireAdmin/requireAnalyst/requireOwnerOrAdmin` 或等价的 SQL 属主条件；三角色不是仅靠前端隐藏按钮。

**未覆盖边界**

- 默认账号密码用于演示，生产必须替换；没有 SSO/OIDC、MFA、企业组织/租户模型。
- 登录限流、模型熔断和查询缓存都是单进程状态，多实例不共享。
- `/actuator/metrics` 暴露但没有经过 `/api/**` 的 AuthFilter；生产应通过网络隔离或单独安全链限制 Actuator。

### 6.3 SQL 没有完整的只读 AST 与行级权限安全边界

**上游证据**

`SqlUtil.findGeneratedSqlValidationError` 使用 Druid AST，但只检查语句数量和未绑定占位符；第 93–97 行解析异常时继续旧流程。没有在这里强制 AST 根节点必须是 SELECT、禁止函数/系统表、遍历所有子查询并套表列授权。`SqlExecutor` 最终把 SQL 字符串交给 JDBC `Statement`。

**Max 修复**

- `SqlGuard` 对模型输出做注释清理、单语句、危险关键字、`SELECT INTO`、锁和 LIMIT 检查。
- `QueryGuard` 使用 JSqlParser 4.9 做 fail-closed AST 解析，遍历表和函数白名单，禁止 `SELECT INTO` 与逗号隐式 JOIN；同时保留系统元数据、长度、注释和分号检查，并在最外层强制 LIMIT。
- 执行时设置只读 Connection、Statement 超时、最大行/列、单值长度和错误审计。
- 区域用户查询会改写 `sales_order`、`customer`，通过订单子查询约束 `order_item`，并按 `dimension` 约束 `daily_metric`。

**未覆盖边界**

- AST 白名单大幅降低了任意 SQL 面，但 RLS 的 `scopeTable` 仍采用字符串匹配/子查询改写，不是把区域条件直接注入 AST；复杂嵌套、别名和方言组合仍应持续做绕过回归。
- 函数白名单表示“允许调用的函数名”，不保证列级权限、业务语义或所有方言下执行等价；接入其他数据库前必须重新验证解析与执行。
- RLS 针对 `sales_order` / `customer` 的物理 `region`、经订单约束的 `order_item`，以及 `daily_metric` 的文本维度；`product`、`marketing_campaign` 等没有统一租户维度，`daily_metric` 也不是通过物理外键约束。区域范围不是通用行级安全引擎。
- 生产必须同时使用数据库侧只读低权限账号、网络隔离、资源配额和 AST 遍历；应用层 `setReadOnly(true)` 不是对所有 JDBC 驱动都等效的安全沙箱。

### 6.4 明文密钥与凭据生命周期

**上游证据**

- `ModelConfigConverter.toEntity` 第 79–80 行明确写“Key 直接存”；`schema.sql` 的 `model_config.api_key`、`proxy_password` 是普通 varchar。
- `DatasourceServiceImpl.createDatasource/updateDatasource` 将密码原样交给 Mapper；schema 注释虽写“加密存储”，实际调用链未见应用层加密。
- 列表 DTO 的掩码只减少浏览器暴露，不能保护数据库文件、备份或拥有查询权限的人。

**Max 修复**

- 模型和数据源密码分别经 AES-GCM 加密后写入 `api_key_secret` / `password_secret`，每次随机 96-bit IV、128-bit tag。
- `ModelView` 只返回 `configured` 布尔值，不返回 key；数据源列表不含 `password_secret`。
- JDBC URL 禁止携带 `password=` / `pwd=`；连接错误中的这类参数会掩码。

**未覆盖边界**

- 未设置 `MAX_SECRET_KEY` 时使用固定开发密钥并输出警告，不能视为生产加密。
- 主密钥与数据库备份放在一起会失去意义；应使用独立 Secret/KMS、限制备份权限并规划轮换。
- 模型与数据源当前共用 `SecretCipher` / `AesGcmSecretCipher`，但密文版本、AAD、轮换和批量重新加密策略仍不完整；改 `MAX_SECRET_KEY` 前必须迁移旧密文，否则无法解密。

### 6.5 报告 `new Function` 与不可信活动内容

**上游证据**

`ReportTemplateUtil` 第 208–229 行把 LLM 生成的 ECharts 代码块交给 `new Function`，目的正是支持函数 formatter；第 217 行还将 Marked 结果写入 `innerHTML`。模型输出、知识文本和查询结果都可能进入这条内容链，因此它不是纯 JSON 图表渲染。

**Max 修复**

- Max 报告由服务端字符串模板生成，标题、回答、SQL、列名、单元格均 HTML escape；没有 ECharts `new Function`，没有模型生成脚本执行。
- 页面安全响应头包含 CSP `script-src 'self'`、`frame-ancestors 'none'`、`nosniff` 等。
- 当前前端组件使用 `escapeHtml` 处理动态表格和文本，报告以数据明细为主，而非执行 LLM 提供的 HTML。

**未覆盖边界**

- 下载 HTML 若被恶意篡改仍属于不可信文件，应作为附件、不授予同源脚本能力；CSP 响应头不会自动净化用户已下载并修改的文件。
- Max 的当前报告不是上游动态 ECharts 报告；未来增加模型图表代码时必须采用严格 JSON schema 和受控渲染，不能恢复 `new Function`。

### 6.6 默认自动执行与自动报告越界

**上游证据**

`GraphServiceImpl.handleNewProcess` 只在 `humanFeedback=true` 且非只 NL2SQL 时开启审核；`PlanExecutorNode` 默认按 Plan 选择 SQL/Python/报告。`docs/QUICK_START.md` 也说明默认直接自动规划、执行并生成报告。Plan 的工具边界有校验，但默认没有逐步人工确认，且管理面授权不足时，自动执行的业务范围更难约束。

**Max 修复**

- 问数和报告都由显式 POST 触发，报告同步执行一次真实查询后持久化，没有后台 Cron 自动运行。
- `humanReview=true` 时先返回 SQL 和计划，`requiresReview=true`，本次不执行 SQL。
- 回答以实际 `QueryResult` 为依据，附 SQL、行数、图表、执行步骤和 Trace；结果截断时明确提示不能把样本当总体。

**未覆盖边界**

- Max 人工预览不是上游可恢复的 Human-in-the-loop：预览没有独立审批任务 ID、签名计划或持久化中断状态；再次提交会重新规划执行。
- `humanReview=true` 或 `execute=false` 都会进入只预览分支；但这不是带审批 ID 的持久化工作流，再次提交会重新规划。
- 没有 Python/多工具，因此降低了自动工具面，但也意味着上游深度分析不是 Max 当前能力。

### 6.7 内存流、缓冲与结果收集

**上游证据**

- `GraphController` 使用 `Sinks.many().unicast().onBackpressureBuffer()`，未指定容量；
- `EvidenceRecallNode` 使用 multicast backpressure buffer；
- `StreamContext.outputCollector`、`FluxUtil` 的 `StringBuilder`、ReportGenerator 全量执行结果、SQL 结果状态和多节点流都会保留内容；
- `MultiTurnContextManager.pendingTurns` 和流上下文依赖完成/异常/断开清理，异常部署或长期等待仍需关注生命周期。

**Max 修复**

- 当前问数为一次性同步 JSON，不维持上游 SSE 节点流和无界 backpressure buffer。
- JDBC 最大 1000 行、100 列，单字符串截断，查询超时；报告最多写前 100 行明细。
- 移除 Python 全量结果流和 LLM 多阶段报告聚合，减少单请求内容放大。

**未覆盖边界**

- 查询结果仍以 Java List、JSON 响应、`chat_message.result_json` 多份形态存在；大数据单元格和高并发仍可产生内存压力。
- `QueryExecutionService.cache` 是进程内 `ConcurrentHashMap`，过期项在后续执行时清理，达到 512 项会整体清空；这是有界容量兜底而非精确 LRU，也没有定时淘汰。`LoginRateLimiter` 也是进程内 map。
- 生产需要限制并发、请求速率、响应大小、缓存条目/内存，并做负载测试，不能把行数上限等同于完整容量治理。

### 6.8 部署漂移

**上游证据**：见第 5.2 节，涉及 JDK/Node、目录、包管理器、数据库名、持久化与构建产物多处差异。

**Max 修复**

- 当前模块独立 `pom.xml` 明确 Java 21，根聚合只构建 `-pl data-agent-max-app` 时无需构建上游 management。
- 一个可执行 JAR 同时提供 API 和静态 UI，默认 8065；无需 Node、pnpm、Nuxt、MySQL、向量库或 Python 沙盒即可演示本地规划。
- 文件型 H2 默认 `./data/data-agent-max`，启动执行幂等建表和受保护的种子初始化。

**未覆盖边界**

- 当前没有 Max 专用、经过验证的 Dockerfile/Compose/Kubernetes 清单，不应复用上游部署文件后声称已验证。
- `schema.sql`、Dashboard 的 `DATEADD/FORMATDATETIME`、Prompt 的 H2 方言都说明主分析库围绕 H2 PostgreSQL mode；只改 `MAX_DB_URL` 不会让整套应用自动兼容 MySQL/PostgreSQL 主库。
- 外部数据源测试通过只证明一次 JDBC 连接有效，不证明 Max 已能在该库执行自然语言分析。
- `prod` Profile 会禁用种子并检查主密钥、管理员密码、Secure Cookie 和遗留演示账号；全新空库不会自动创建可登录的生产管理员，必须先以受控方式初始化生产账号。

## 7. 能力对照：当前、上游可选与未来路线

| 能力 | Max 当前版本 | 上游 `27e7baa` | Max 后续若要引入的必要条件 |
|---|---|---|---|
| 单 JAR + 静态 UI + H2 演示 | 已实现 | 不是默认形态 | 保持可重复构建与备份文档 |
| 三角色、会话、CSRF、属主权限 | 已实现，单体边界；`prod` 有启动失败式基线检查 | 仅特定流接口 API Key，管理面 permitAll | SSO/MFA/多租户、统一 Actuator 保护、生产账号带外初始化 |
| 本地无密钥问数 | 已实现确定性规则覆盖有限意图 | 依赖配置模型 | 明确未识别意图，避免默认汇总误导 |
| OpenAI-compatible 模型 | 已实现真实 HTTP 调用、JSON 提取、一次纠错和本地回退 | Spring AI 动态 Chat/Embedding | 按目标厂商/模型做独立联网验收 |
| 16 节点 StateGraph | 未实现，当前为单步规划执行 | 已实现 | 持久化状态、幂等、恢复、节点授权与回归测试 |
| 向量 RAG | 未实现；指标/示例注入与 LIKE 知识搜索不是向量 RAG | 已实现并可扩展向量库/混合检索 | Embedding、向量隔离、知识权限、维度迁移 |
| Python 沙盒 | 未实现 | 已实现 SAA 任务容器 | Docker/沙盒、网络策略、依赖供应链和资源治理 |
| 多业务数据源实际分析 | 未实现；当前仅连接配置/测试 | 已实现多方言访问器 | 数据源路由、Agent 选表隔离、方言 AST、DB 权限 |
| SQL 工作台 | 已实现固定 H2 表白名单、AST 函数白名单查询 | 图内 SQL 执行 | AST 化 RLS、列权限、完整方言测试、真实执行计划 |
| 报告 | 已实现同步 HTML/Markdown 与属主下载 | LLM 流式报告、动态 ECharts HTML | 受控图表 JSON、脱敏、调度与审批 |
| 告警 | 已实现手动求值和事件持久化 | 不作为同一 Max 页面能力 | 真正的调度、去重、通知渠道与投递审计 |
| MCP | 未实现 | NL2SQL 与 Agent 列表工具 | MCP 独立认证、对象授权、限流与审计 |
| 流式体验 | 未实现；当前同步 JSON | SSE 节点时间线 | 有界缓冲、取消、背压和跨实例策略 |
| 可观测性 | Trace、审计、MDC、Actuator 基础端点 | Langfuse/OpenTelemetry | 指标/日志/Trace 聚合和隐私留存策略 |

## 8. 建议的改造优先级

1. **先巩固当前单体边界**：把 RLS 也迁移为 AST 改写、补列级授权与绕过回归、保护 Actuator、完善生产账号初始化、人工预览语义和缓存淘汰策略。
2. **再做真实外部数据源**：不要只增加连接测试；需要数据源路由、独立 Schema、表列授权、数据库低权限账号和方言测试矩阵。
3. **然后恢复上游可选高级能力**：按需引入 RAG、StateGraph、Python、MCP，每项都带独立认证、资源配额、取消与审计，不把上游代码直接复制后视为安全继承。
4. **最后完善生产交付**：Max 专用容器镜像、Secret 管理、备份恢复演练、负载/故障测试、真实厂商逐项验收与版本兼容清单。

## 9. 证据索引

复核时建议按以下顺序阅读，避免只看文档：

1. `data-agent-management/.../config/DataAgentConfiguration.java`：16 节点、条件边、Checkpoint、人工中断。
2. `.../service/graph/GraphServiceImpl.java` 与 `GraphController.java`：SSE、恢复、清理与多轮。
3. `.../service/datasource/impl/AgentDatasourceServiceImpl.java`、`mapper/AgentDatasourceTablesMapper.java`、`workflow/node/SchemaRecallNode.java`：共享选表和跨域证据。
4. `.../config/WebFluxSecurityConfiguration.java`：管理面 permitAll 与单路径 API Key。
5. `.../util/SqlUtil.java`、`connector/SqlExecutor.java`：AST 检查范围和 JDBC 执行边界。
6. `.../converter/ModelConfigConverter.java`、`service/datasource/impl/DatasourceServiceImpl.java`：凭据存储。
7. `.../util/ReportTemplateUtil.java`、`workflow/node/ReportGeneratorNode.java`：报告生成和 `new Function`。
8. `data-agent-max-app/.../security/AuthFilter.java`、`query/QueryGuard.java`、`query/QueryExecutionService.java`、`ai/ModelService.java`、`workspace/DatasourceController.java`、`workspace/ReportController.java`：Max 对应实现及剩余边界。
