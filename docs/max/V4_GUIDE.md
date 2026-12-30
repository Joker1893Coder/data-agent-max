# Data Agent Max v4 七模块使用与运维指南

> v4 将开放问题、语义层、跨源执行、文档 RAG、深度交付、自动化技能、执行轨迹和领域知识串成同一条可审计链路。当前实例：`http://127.0.0.1:8066`。

## 1. 自主分析 Agent

进入 **智能体 → 自主分析 Agent**。

1. 新建开放问题，例如“2025年7月销售为什么下降？请按地区、渠道和品类拆解”。
2. 选择 GLOBAL 或当前用户可访问的业务域；默认先暂停等待人工复核，也可选择直接执行受控只读计划。
3. Agent 持久化意图与计划，随后执行当前期/基期/去年同期汇总、同环比、region/channel/category 下钻、空结果/截断/汇总一致性校验和结论交付。
4. 页面展示九个持久化步骤、实际 SQL、Query Trace、输入输出、耗时与错误。
5. SQL 失败只允许一次预定义安全替代，原失败与 CORRECTION 都保留；FAILED 可人工重试一次，回放则创建带 parentTaskId 的新任务，不覆盖旧证据。

结论包含贡献排名和业务建议，但只表示相关结构变化，不证明因果。无当前/基期数据、证据截断或维度汇总不一致时不会生成“看似完整”的答案。

## 2. 语义层精准问数

进入 **智能体 → 语义视图**。

- 每个语义视图包含业务名称、domainCode、metricCode、经审核的指标表达式、允许维度、Owner、版本和启停状态。
- `compile` 返回原始 SQL、经过 RLS 的 guardedSql、版本、自然语言口径、解释和假设。
- `query` 使用现有 QueryExecutionService 真正执行，继续经过 AST 白名单、只读连接、超时、行数上限和区域权限。
- 只有登记的指标和允许维度可编译，不能把任意 SQL 或技术字段注入业务问数。
- 视图编辑递增版本，便于审计同一指标在不同时期的口径。

## 3. 跨源融合与 RAG

进入 **智能体 → 融合分析**。

### 3.1 有界跨源 Join

1. 先注册左右两个只读 dataset；支持已配置的 H2、MySQL、PostgreSQL、Hive JDBC。
2. 选择 INNER 或 LEFT、共同 Join Key、输出上限和最大扇出。
3. 服务端分别建立只读连接，独立 AST 校验、5 秒超时、每侧最多 200 行，再在内存中 Join。
4. 输出包含 columns/rows、左右输入数、匹配数、未匹配数、空键/重复键、最大扇出、截断、告警和两份 SQL Trace。
5. 超限直接失败，不展示部分成功结果。不会执行跨库拼接 SQL 或远程写入。

当前 DEMO 数据集来自本地 H2，不代表已连接外部 MySQL/PostgreSQL/Hive。外部数据库仍需真实地址、凭据和网络验收。

### 3.2 领域 RAG 问答

1. 输入业务域和问题；文档来自“业务域”工作台。
2. 默认使用 128 维 SHA-256 特征哈希向量、cosine 与中文 bigram/英文词法评分，返回本地摘录和 doc/chunk 引用。
3. 勾选“使用已配置模型生成回答”后，Agent 先检索，再把当前证据交给 ModelChatService。模型必须返回合法引用标记，伪造/缺失引用会降级。
4. `MODEL_GROUNDED_RESPONSE + SUCCESS` 才表示真实模型成功；`FALLBACK` 表示本地摘录降级，不把模型不可用隐藏为成功。
5. 无证据时不调用模型，直接说明证据不足。HR 等私有域不会进入其他域的 prompt 或引用。

本地向量不是外部 embedding 模型；音视频需先转写为文本后导入，当前不直接处理媒体文件。

## 4. 深度分析与交付中心

进入 **智能体 → 交付中心**。

- 只有 SUCCEEDED 且含真实步骤证据的 Agent 任务可生成交付物。
- 支持 HTML、MARKDOWN、JSON 和 PPTX，内容包括执行摘要、已验证发现、贡献维度、实际结果、建议、局限、SQL/Trace 和文档引用。
- PPTX 使用 Apache POI 生成真实 Office Open XML，固定 5 页：标题、摘要、贡献表、证据、建议与局限；服务端会重新读取验证，下载 MIME 为 `application/vnd.openxmlformats-officedocument.presentationml.presentation`。
- 统计预测需选择已完成任务和 1–6 个月，读取当前用户 RLS 内最新自然月及之前 23 个月营收，至少 6 个非零点，使用普通最小二乘回归。
- 预测返回 actualPoints、forecastPoints、taskId、traceId 和假设，统一标识 `STATISTICAL_FORECAST`。缺失月不补零、负预测不强行截断；它不是 AI 预测、因果判断或未来承诺。

## 5. 技能中心、调度、审批和通知

进入 **自动化 → 技能中心**。

### 5.1 技能与调度

- 技能支持 QUERY、ANALYSIS、REPORT，definition 必须包含自然语言 `question`，不接受 SQL。
- 可配置业务域、10–604800 秒调度间隔和是否启用。
- 新建/内容编辑后为 DRAFT；发布生成 PENDING 审批，审批通过后才允许调度。审批仅 ADMIN，且禁止审批自己的请求。
- Worker 每 10 秒有界轮询，原子推进 nextRunAt 后执行，防止同一到期任务被重复认领。
- 手动 run、FAILED rerun、SCHEDULED 都生成独立 skill_run，保存 Owner、触发人、问题、SQL、Trace、结果摘要和证据。

### 5.2 通知渠道

支持 DINGTALK、FEISHU、WECOM 和 EMAIL_GATEWAY：

- 使用 HTTPS webhook，只有 loopback 测试地址允许 HTTP；密钥 AES-GCM 加密，列表仅显示脱敏 endpoint。
- 未配置返回 `CONFIG_REQUIRED` 且零网络请求；dryRun 返回 `DRY_RUN`，两者都不代表已投递。
- 真实测试记录响应码和脱敏错误；未配置密钥不影响状态判断。
- definition 可添加 `notificationChannelIds`（最多 20 个），技能成功后按 Owner 可访问渠道真实推送并关联 skillRunId。通知失败不会把已成功的查询改成失败。
- EMAIL 仅通过 HTTP 网关，**没有直接 SMTP 实现**。外部通知未配置时不存在真实推送成功。

## 6. 全链路可追溯与解释

进入 **自动化 → 执行轨迹**。

- 列表按当前用户/ADMIN 展示任务，详情包含时间线、证据、指标自然语言解释和告警。
- 每一步关联 stepId、SQL、traceId、输入输出、attempt 和状态，失败步骤不会从历史中删除。
- 交付物、技能运行和统计预测也保留对应 Trace，可回到原始数据和计算方式复核。
- 回放创建新任务；原任务、旧 SQL 和旧证据不可变。

## 7. 领域知识定制与隔离

进入 **知识治理 → 业务域**。

- 内置 GLOBAL、SALES、FINANCE、HR。ADMIN 管理全域；演示 analyst 仅 SALES WRITE，viewer 仅 FINANCE READ，其他用户无 HR 权限。
- 域成员支持 READ、WRITE、MANAGE；服务端同时校验成员等级和动态资源权限。
- 文档支持 TEXT/MARKDOWN/TRANSCRIPT 等文本来源，导入后事务化替换该文档的分块和向量索引，不影响其他文档。
- 删除文档先删除 chunks 再删除文档；会话按 id+userId 隔离，ADMIN 也不能读取其他用户 RAG 会话。
- GLOBAL 公共知识仅在域 `inheritGlobal=true` 时继承；私有域知识不会跨域泄露。

## 权限矩阵

v4 新增 `agent`、`semantic`、`fusion`、`deliverables`、`skills`、`traces`、`domains` 七类资源，权限矩阵为 **24 资源 × 14 动作 = 336 项**。

- ADMIN 对全部 336 项允许，且不可锁死。
- ANALYST 可执行分析、维护语义/技能并提交发布审批；发布审批本身仍由 ADMIN 处理。
- VIEWER 可进行只读分析、RAG 和统计预测，不能修改技能或域成员。
- DATA_ENGINEER 可处理融合数据集和技能执行，DATA_STEWARD 侧重语义、领域和治理。
- 所有直接 URL/API 仍由服务端 PermissionInterceptor fail-closed 鉴权，隐藏按钮不是安全边界。

## 主要 API

| 模块 | API |
|---|---|
| Agent | `/api/agent/tasks`、`/{id}/execute|retry|replay|trace` |
| 语义 | `/api/semantic/views`、`/compile`、`/query` |
| 融合 | `/api/fusion/datasets`、`/query`、`/rag` |
| 交付 | `/api/deliverables`、`/forecast`、`/{id}/download` |
| 技能 | `/api/skills`、`/{id}/run|publish`、`/runs/{runId}/rerun`、`/approvals`、`/notifications` |
| 轨迹 | `/api/traces`、`/api/traces/{taskId}` |
| 领域 | `/api/domains`、`/{code}/documents`、`/{code}/members` |

## 明确边界

- 自主执行是受控只读任务，不允许隐式写入、删除或生产发布。
- 跨源 Join 是受注册数据集约束的有界内存 Join，不是任意联邦 SQL 引擎。
- 默认 RAG 是本地向量+摘录，可选模型需真实配置；没有外部 embedding 成功声明。
- 预测是有界统计外推，不是 AI 因果预测。
- 外部数据库、模型、通知 webhook 都需要真实配置和独立实网验收，DEMO/loopback 不等于生产认证。
- 当前没有直接 SMTP、音视频原生转写、自动 Hive Hook 列血缘或真实 CM 状态变更能力。
