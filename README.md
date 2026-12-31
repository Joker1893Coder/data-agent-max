# Data Agent Max

> 基于 [Spring AI Alibaba DataAgent](https://github.com/spring-ai-alibaba/DataAgent) 的安全治理型智能数据分析工作台。保留上游源码作为参考，新增可独立运行、无需 Docker/Node/MySQL 的 `data-agent-max-app`。

## 已实现能力

- **智能问数**：中文问题 → 意图/语义规划 → AST 安全检查 → 区域权限 → 只读执行 → 表格/图表 → SQL/Trace 复核；支持多轮上下文和人工预览。
- **多模型**：本地确定性引擎零密钥可用；DeepSeek、Kimi/Moonshot、MiniMax、通义千问、OpenAI 及自定义 OpenAI-compatible API 可插拔，含超时、一次纠错、熔断和本地降级。
- **安全与权限**：BCrypt、HttpOnly/SameSite 会话、CSRF、Bearer、登录限流、五类动态角色、对象所有权、区域行级权限、AES-GCM 凭据加密、安全响应头。
- **查询治理**：JSqlParser AST、表/函数白名单、禁写/禁多语句、显式 JOIN、区域下推、只读连接、8 秒超时、最多 1000 行、512 项缓存、全链路审计。
- **分析工作台**：经营概览、智能问数、SQL 工作台、语义指标、知识检索、数据血缘、看板、HTML/Markdown 报告、告警、CSV、用户/模型/数据源管理、系统状态。
- **开箱数据**：默认 12 万订单，另有订单明细、3600 客户、720 商品、营销活动、日指标，以及用户、知识、语义、会话、报告、看板、告警和审计等批量演示数据。
- **美观与易用**：离线原生 ES Modules、响应式布局、暗色主题、键盘跳转、加载/空态/错误反馈，无 CDN 和前端构建依赖。

## v5 商业级大数据智能体全家桶

- **集群专业运维**：CDH 与其他技术集群的指标、告警、阈值/相关性诊断、调优建议、Prometheus 只读采集、定期专业巡检和 HTML 报告。
- **统一资产 360**：Hive、本地业务表和语义视图统一编目，元数据、Owner/Domain、认证、质量、表/列血缘、健康分、问题状态机、评审与订阅形成治理闭环。
- **标准化数仓建模**：KIMBALL、SNOWFLAKE、DATA_VAULT 项目、实体、关系、服务端校验、真实元数据 auto-design，以及 H2/PostgreSQL/Hive DDL 生成和下载；DDL 不自动执行。
- **调度编排与血缘**：Airflow/DolphinScheduler 连接、DAG/任务/依赖、环检测、发布/启停/重试/下线、下游重试、任务 SQL 静态血缘和待评审智能 Plan。
- **AI 场景中心**：根因、趋势、对比、TopN、预测、合规 RAG、报告七类场景，复用现有 Agent/问数/RAG/预测/交付服务，并以 Golden Questions 记录真实成功、错误、延迟和得分。
- **统一安全与验收**：新增五个工作台，权限升级为 **29 资源 × 14 动作 = 406 项**；后端 312 项、UI 50 项、JS 模块 40 项和浏览器 33 项最终检查全部通过。

详细说明见 [v5 使用与运维指南](docs/max/V5_GUIDE.md)、[v5 接口契约](docs/max/V5_CONTRACT.md)、[商业软件功能调研](docs/max/V5_COMMERCIAL_RESEARCH.md) 和 [v5 最终验证报告](docs/max/V5_VALIDATION.md)。DEMO、dry-run、loopback 测试和商业调研均不等于外部厂商或生产环境认证。

## v4 新增能力

- **自主任务闭环**：意图/计划、当前与基期、同环比、三维下钻、验证、一次纠错、结论与回放，步骤和 SQL/Trace 全持久化。
- **语义层精准问数**：版本化语义视图、指标和维度白名单、自然语言口径解释，编译与执行继续经过 RLS。
- **跨源融合与 RAG**：有界双 JDBC 查询和内存 Join、空键/重复键/扇出防护；128 维本地向量检索、文档引用和可选大模型 grounded 回答。
- **深度交付**：HTML、Markdown、JSON、真实 PPTX，以及有界统计预测；所有结论关联实际任务证据。
- **技能自动化**：技能生命周期、持久化调度、独立管理员审批、失败重跑、钉钉/飞书/企微/EMAIL HTTP 网关通知。
- **全链路解释与领域隔离**：任务时间线、指标解释、域成员 ACL、文档分块索引和 RAG 会话隔离。
- **完整权限与体验**：新增七个工作台，24 资源 × 14 动作共 336 项；统一分页、缓存版本和移动/暗色布局。

详细说明见 [v4 七模块使用与运维指南](docs/max/V4_GUIDE.md) 和 [v4 最终验证报告](docs/max/V4_VALIDATION.md)。

## v3 能力

- **全列表分页**：16 个列表视图统一总数、页码、页大小和键盘操作；关键 API 提供真实 COUNT/LIMIT/OFFSET 与旧数组兼容。
- **大数据集群管理**：集群 CRUD、节点/服务/操作、Cloudera Manager v19 只读测试与幂等同步；启停操作始终为明确标识的 DRY-RUN。
- **字段级治理**：敏感级别、业务术语、Owner、审核状态、质量分、物理列校验、手工列级血缘与有界影响分析。
- **ADMIN 全量读写**：17 资源 × 14 动作共 238 项，集群和列级写接口全部纳入服务端 fail-closed 鉴权。
- **商业化布局**：sticky 工具栏、紧凑筛选区、集群卡片、宽字段抽屉、响应式表格、暗色主题及完整加载/空态/错误反馈。

详细说明见 [v3 使用与运维指南](docs/max/V3_GUIDE.md) 和 [商业数据平台能力解读](docs/max/COMMERCIAL_PRODUCT_REVIEW.md)。

## v2 能力

- **动态菜单与按钮权限**：五类角色（ADMIN、ANALYST、VIEWER、DATA_ENGINEER、DATA_STEWARD），资源 × 动作可视化矩阵，授权/撤销/重置即时生效并审计。
- **CDH6 / Hive**：安全 HiveServer2 JDBC、连接测试、元数据同步、36 张演示表、AI/本地表解读、76 条表级血缘与有界影响分析。
- **数据治理**：8 个数据域、80 个业务术语、50 条质量规则、150+ 历史结果；空值率、重复键、负金额、时效、行数五类安全模板。
- **双模型协议**：OpenAI-compatible 与 Anthropic Messages，支持 Kimi Coding k3.1-pro、MiniMax-M4，密钥加密且不回显。
- **更准确语义问数**：35 个金标用例验证同比/环比/TopN/复购/折扣/毛利率/目标等，拒绝超域回答并防止 JOIN 放大。

详细使用说明见 [v2 功能与运维指南](docs/max/V2_GUIDE.md)。

## 立即启动（Windows / JDK 21）

```powershell
# 已经构建过时，直接运行
java -jar .\data-agent-max-app\target\data-agent-max.jar

# 或使用一键脚本：检查 JDK、按需构建、启动并等待健康检查
powershell -ExecutionPolicy Bypass -File .\scripts\start.ps1

# 运行完整测试
powershell -ExecutionPolicy Bypass -File .\scripts\test.ps1

# 启动后做真实 API 验证
powershell -ExecutionPolicy Bypass -File .\scripts\verify.ps1
```

默认访问 **http://127.0.0.1:8065**；本次交付实例因 8065 被占用，当前使用 **http://127.0.0.1:8066**。

| 角色 | 用户名 | 密码 | 数据范围 |
|---|---|---|---|
| 管理员 | `admin` | `Admin@123` | 全部演示数据 |
| 分析师 | `analyst` | `Analyst@123` | 全部演示数据 + SQL/语义编辑 |
| 观察员 | `viewer` | `Viewer@123` | 仅华东、华南；不能进入 SQL 工作台 |

**这些账号和固定密钥仅供本地演示。** 生产使用独立数据库，设置 `SPRING_PROFILES_ACTIVE=prod`、至少 32 字符的 `MAX_SECRET_KEY`、非默认 `MAX_ADMIN_PASSWORD` 和 HTTPS；生产守卫会拒绝默认密码、启用中的 demo 账号和不安全配置。

## API Key 在哪里替换

最简单的方法是复制 `.env.example` 为 `.env`，填写所需项后运行 `scripts/start.ps1`：

```dotenv
MAX_SECRET_KEY=替换为至少32位随机字符串
DEEPSEEK_API_KEY=sk-...
KIMI_API_KEY=sk-...          # 也支持 MOONSHOT_API_KEY
MINIMAX_API_KEY=...
QWEN_API_KEY=...             # 也支持 DASHSCOPE_API_KEY
OPENAI_API_KEY=sk-...
MAX_AI_API_KEY=...           # 自定义 OpenAI-compatible 服务
```

也可以在登录后进入 **模型中心 → 编辑对应模型 → API Key**。密钥只在保存时提交，列表和编辑响应不回显明文；数据库中使用随机 IV 的 AES-GCM 密文。自定义模型同时填写 `baseUrl` 和 `model`。除本机回环地址外，模型 API 强制 HTTPS。

> 未提供厂商密钥时不会伪造联网成功。真实厂商连通性以“模型中心 → 测试”的实际响应为准；本地引擎及模拟 HTTP 协议测试不等于厂商实网认证。

## 文档导航

| 文档 | 内容 |
|---|---|
| [上游项目详细解读](docs/max/UPSTREAM_ANALYSIS.md) | StateGraph、RAG、Python、MCP、报告、前端与源码风险证据 |
| [项目说明与部署](docs/max/PROJECT_GUIDE.md) | 架构、环境、启动、模型、数据库、生产、安全、备份与排障 |
| [逐功能逐步演示](docs/max/DEMO_GUIDE.md) | 每个页面的操作步骤、示例输入、预期输出与异常验证 |
| [代码教学指南](docs/max/CODE_TEACHING_GUIDE.md) | 逐包逐类讲解、调用链、安全实现与二次开发 |
| [API 契约](docs/max/API_CONTRACT.md) | 请求响应、角色矩阵、对象权限与区域范围 |
| [最终验证报告](docs/max/VALIDATION_REPORT.md) | 82 项后端、14 项 UI、21 模块语法、28 项浏览器验收与截图 |
| [v2 功能与运维指南](docs/max/V2_GUIDE.md) | 动态权限、CDH6/Hive、治理、双协议模型与问数优化 |
| [v2 最终验证报告](docs/max/V2_VALIDATION.md) | 159 项后端、21 项 UI、24 模块语法、12 项 v2 浏览器验收 |
| [v3 使用与运维指南](docs/max/V3_GUIDE.md) | 统一分页、集群管理、字段治理、ADMIN 全量读写与布局 |
| [商业数据平台能力解读](docs/max/COMMERCIAL_PRODUCT_REVIEW.md) | Cloudera、Unity Catalog、DataWorks、Collibra、Informatica 的设计启示与差距 |
| [v3 最终验证报告](docs/max/V3_VALIDATION.md) | v3 后端、UI、模块、实时 API 与浏览器验收证据 |
| [v4 七模块使用与运维指南](docs/max/V4_GUIDE.md) | 自主 Agent、语义、融合 RAG、交付、技能、轨迹、领域隔离 |
| [v4 最终验证报告](docs/max/V4_VALIDATION.md) | 258 项后端、38 项 UI、七工作台浏览器与安全验收证据 |
| [v5 使用与运维指南](docs/max/V5_GUIDE.md) | 集群运维、统一资产、三种数仓建模、调度编排与 AI 场景 |
| [v5 接口契约](docs/max/V5_CONTRACT.md) | 五模块 API、安全边界、DEMO/dry-run 与真实外部确认要求 |
| [v5 商业软件功能调研](docs/max/V5_COMMERCIAL_RESEARCH.md) | 顶级集群、治理、建模、调度与 AI 分析产品的能力参考和差距 |
| [v5 最终验证报告](docs/max/V5_VALIDATION.md) | 312 项后端、50 项 UI、40 个模块、33 项真实浏览器验收与截图 |

## 目录

```text
data-agent-max/
├── data-agent-max-app/          # Max 独立可运行模块（本交付主入口）
│   ├── src/main/java/.../max/
│   │   ├── ai/                  # 多模型、Prompt、规划、熔断、AES-GCM
│   │   ├── auth/ + security/    # 登录、会话、CSRF、RBAC、生产守卫
│   │   ├── query/               # AST 门禁、区域下推、执行、缓存与审计
│   │   ├── workspace/           # 聊天、SQL、指标、报告、看板等业务 API
│   │   ├── clusterops/ + assets/ # 集群巡检与统一资产治理
│   │   ├── modeling/ + orchestration/ # 数仓建模与调度编排
│   │   ├── aiscenario/          # AI 场景复用、运行证据与实测评估
│   │   ├── bootstrap/           # 可复现批量数据与自增序列校准
│   │   └── common/              # 统一响应、异常、Trace、安全头
│   ├── src/main/resources/
│   │   ├── schema.sql           # 管理与业务表、索引、约束
│   │   ├── application*.yml     # 开发/测试/生产配置
│   │   └── static/              # 完整离线图文化与管理工作台
│   └── src/test/                # 单元、攻击回归、H2 集成与 UI 纯函数测试
├── data-agent-management/       # 上游后端源码，保留用于解读和二次集成
├── data-agent-frontend-nuxt/    # 上游 Nuxt 前端源码
├── docs/max/                    # 本项目四类中文文档与 API 契约
└── scripts/                     # 启动、停止、测试、运行验证
```

## 支持边界

- 内置 H2 使用 PostgreSQL 兼容模式，业务查询和演示功能均针对该认证域测试。外部 MySQL/PostgreSQL 当前支持加密配置保存与真实连接测试，**尚不等于**外部库的 Schema 同步、方言 NL2SQL 和权限链路均已认证。
- Max 默认不执行任意 Python 或远程 JavaScript；上游任务级 Python 沙箱、向量数据库和 MCP 源码仍保留。报告采用转义后的静态表格，避免上游动态 `new Function` 风险。
- 本项目不宣称未经验证的“业界第一”或通用 Text-to-SQL 准确率。生产上线应按文档中的独立金标集、pass@1、零越权、性能与恢复演练验收。

## 许可证

与上游一致：Apache License 2.0。上游版权和 [LICENSE](LICENSE) 已保留。
