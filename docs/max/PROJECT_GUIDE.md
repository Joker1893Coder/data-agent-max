# Data Agent Max 项目指南

> 适用模块：`data-agent-max-app`。本文不把上游 `data-agent-management` 的 MySQL/Nuxt/StateGraph/Python 部署方式混用到 Max。
>
> 配套阅读：[上游与风险分析](UPSTREAM_ANALYSIS.md)、[逐页演示指南](DEMO_GUIDE.md)、[源码教学指南](CODE_TEACHING_GUIDE.md)、[API 合同](API_CONTRACT.md)。
>
> v2 新增动态权限、CDH6/Hive 与数据治理，见 [v2 功能与运维指南](V2_GUIDE.md) 和 [v2 最终验证报告](V2_VALIDATION.md)。
>
> v3 新增统一分页、集群管理和字段级治理，见 [v3 使用与运维指南](V3_GUIDE.md)、[商业数据平台能力解读](COMMERCIAL_PRODUCT_REVIEW.md) 和 [v3 最终验证报告](V3_VALIDATION.md)。
>
> v4 新增自主 Agent、语义视图、融合 RAG、深度交付、技能调度、执行轨迹和领域隔离，见 [v4 七模块使用与运维指南](V4_GUIDE.md) 和 [v4 最终验证报告](V4_VALIDATION.md)。
>
> v5 新增集群专业运维、统一资产 360、KIMBALL/SNOWFLAKE/DATA_VAULT 建模、Airflow/DolphinScheduler 编排和 AI 场景中心，见 [v5 使用与运维指南](V5_GUIDE.md)、[v5 接口契约](V5_CONTRACT.md)、[商业软件功能调研](V5_COMMERCIAL_RESEARCH.md) 和 [v5 最终验证报告](V5_VALIDATION.md)。
>
> **端口口径**：应用默认值仍是 `8065`；本次交付的当前真实运行地址为 **http://127.0.0.1:8066**。8066 只是当前实例端口，不表示修改了代码默认值，也不需要额外测试端口或测试专用会话入口。

## 1. 项目定位与诚实边界

Data Agent Max 是一个可离线启动的中文数据分析工作台：默认以文件型 H2 持久化业务样例和平台配置，提供本地确定性问数、SQL 工作台、语义指标、知识/血缘、看板、报告、告警、六类模型配置、用户权限和审计。配置真实 OpenAI-compatible API Key 后，可让远端模型生成单步只读 SQL；远端不可用时会明确回退本地规划。

当前版本应理解为**可独立运行、带安全基线的单体验证版**，而不是对上游所有能力的替代：

- 已实现的是单步“问题 → SQL → H2 查询 → 表格/图表/审计”，不是上游 16 节点 StateGraph；
- 指标与已验证示例注入 Prompt、知识库 LIKE 搜索，不等于 Embedding/向量 RAG；
- 不包含 Python 执行、MCP Server、Langfuse、SSE 流式工作流；
- MySQL/PostgreSQL 外部数据源当前用于**保存配置和 JDBC 连通性测试**，问数与 SQL 执行仍固定使用主 H2 模型；
- 告警“立即评估”是管理员手动触发并写事件，EMAIL/WEBHOOK 只是渠道字段，没有真实外发；
- 种子报告里的 `scheduleCron` 是展示数据，当前没有报告定时调度器；
- 六模型是“本地 + 五个远端供应商预设”的配置入口，不表示五家厂商均已在当前环境联网验收。

## 2. 功能矩阵与角色

| 功能 | VIEWER | ANALYST | ADMIN | 说明 |
|---|---:|---:|---:|---|
| 登录、经营概览、系统状态 | ✓ | ✓ | ✓ | 概览按区域范围汇总；健康检查公开，系统统计需登录 |
| 智能问数、多轮会话、人工预览 | ✓ | ✓ | ✓ | 自己的会话；ADMIN 可访问其他会话；预览不执行 SQL |
| 问数反馈、本人 Trace CSV | ✓ | ✓ | ✓ | 必须已有持久化查询结果 |
| SQL 解释/执行、片段保存 | — | ✓ | ✓ | AST 表/函数白名单，最多 1000 行 |
| 指标查看 | ✓ | ✓ | ✓ | 前端本地筛选 |
| 指标新建/编辑 | — | ✓ | ✓ | 删除仅 ADMIN |
| 知识查看/搜索、血缘 | ✓ | ✓ | ✓ | 血缘为内置模型关系视图 |
| 知识新增 | — | ✓ | ✓ | 删除仅 ADMIN |
| 看板查看 | 自己 + 共享 | 自己 + 共享 | 全部 | 保存内容为查询时快照，不自动刷新 |
| 看板保存/删除 | — | 自己 | 全部 | 布局 JSON 由前端生成 |
| 报告列表/下载 | 自己 | 自己 | 全部 | 新建会同步执行一次真实问数 |
| 报告生成 | — | ✓ | ✓ | UI 与后端均强制 ANALYST/ADMIN |
| 告警规则/事件查看 | ✓ | ✓ | ✓ | 当前全局列表，不是按区域过滤的告警视图 |
| 告警规则新建 | — | ✓ | ✓ | 绑定已启用指标；评估仅 ADMIN |
| 立即评估告警 | — | — | ✓ | 最新 `daily_metric`，写 NORMAL/TRIGGERED 事件 |
| 数据源、模型、用户、全量审计 | — | — | ✓ | 普通用户仅看到启用的模型 |
| 暗色主题、移动导航、命令面板 | ✓ | ✓ | ✓ | 纯前端能力，主题存 localStorage |

区域范围：`*` 为全部区域；否则使用逗号分隔，例如 `华东,华南`。默认 viewer 仅华东、华南。区域限制由服务端概览 SQL 和查询改写执行，不是仅靠 UI 隐藏。

## 3. 架构与目录

### 3.1 当前单体架构

```text
浏览器原生 ES Modules + CSS/SVG
             │ 同源 /api，Cookie + CSRF 或 Bearer
             ▼
AuthFilter / WebObservationFilter / Controllers
             │
             ├─ auth/security：登录、三角色、属主与生产启动检查
             ├─ ai：本地规划、远端 Chat Completions、Prompt、密钥、熔断
             ├─ query：JSqlParser AST、RLS、受控 JDBC 执行、缓存与审计
             ├─ workspace：问数、指标、知识、看板、报告、告警、数据源、审计
             └─ bootstrap：幂等种子与 H2 identity 修复
                         │
                         ▼
              文件型 H2（默认）       可选外部模型 HTTPS API
              23 张平台/业务表         可选 MySQL/PostgreSQL 连接测试
```

### 3.2 关键目录

```text
data-agent-max/
├─ .env.example                         # 可复制为本地 .env；真实密钥不得提交
├─ pom.xml                              # 聚合入口；Max 用 -pl 指定
├─ mvnw.cmd / mvnw                      # Maven Wrapper
├─ scripts/                             # start/stop/test/verify 四个 PowerShell 脚本
├─ data-agent-management/               # 上游参考实现，不是 Max 启动模块
├─ data-agent-frontend-nuxt/            # 上游 Nuxt，不是 Max 静态 UI
├─ docs/max/                            # 本文及 API 合同
├─ data/                                # 首次运行生成的文件型 H2；应纳入离线备份
├─ logs/                                # 脚本生成的 PID、标准输出和错误日志
└─ data-agent-max-app/
   ├─ pom.xml                           # 独立 Spring Boot 3.4.8、JDK 21 模块
   ├─ src/main/java/.../max/
   │  ├─ DataAgentMaxApplication.java
   │  ├─ auth/ security/ ai/ query/ workspace/ common/ bootstrap/
   ├─ src/main/resources/
   │  ├─ application.yml                # 默认开发/演示配置
   │  ├─ application-prod.yml            # 显式生产基线
   │  ├─ application-test.yml            # 内存 H2、较少种子、关闭查询缓存
   │  ├─ schema.sql                     # 23 张表及索引
   │  └─ static/                        # 同源 UI，无前端构建步骤
   ├─ src/test/java/                    # JUnit / MockMvc / 单元与 E2E
   ├─ src/test/ui/                      # 零依赖 Node 原生测试
   └─ target/data-agent-max.jar         # 构建后的可执行 JAR
```

## 4. 环境准备（已验证事实）

### 4.1 JDK 21

当前工作区已实际执行 `java -version`，结果为：

```text
java version "21.0.13.1" 2026-11-17 LTS
Java(TM) SE Runtime Environment (build 21.0.13.1+4-LTS-22)
Java HotSpot(TM) 64-Bit Server VM
```

需要 JDK 21，而不是沿用上游文档的 JDK 17。Windows 可安装 Temurin/Oracle/OpenJDK 21，并将 `java.exe` 放入 PATH；新机器安装后重开终端再验证：

```powershell
java -version
```

### 4.2 Maven、Node 与其他依赖

- 当前环境的 `mvn` **不在 PATH**，因此推荐始终使用仓库根目录 `mvnw.cmd` / `./mvnw`。首次使用 Wrapper 需要下载 Maven 和依赖。
- 运行 Max 不需要 Node、pnpm、Nuxt、MySQL、Docker、Python 或向量数据库。
- Node 只用于运行可选静态 UI 测试，要求 22+。本次用工作区 Node **24.22.3** 独立运行，14 项全部通过。
- 外部真实模型、MySQL/PostgreSQL 连通性测试需要相应网络和凭据；未提供这些凭据时不应尝试伪装在线验收。

## 5. 构建、启动与停止

以下命令默认在仓库根 `data-agent-max` 执行。不要把上游 Nuxt 的 3000 端口或上游后端部署命令混用到 Max。

### 5.1 推荐：一键启动、验证与停止

首次使用可复制环境模板并填写本地值；没有远端模型 Key 也能使用本地规划器：

```powershell
Copy-Item .\.env.example .\.env
notepad .\.env

# 默认 8065；检查 JDK 21、按需构建、后台启动并等待健康检查
powershell -ExecutionPolicy Bypass -File .\scripts\start.ps1

# 默认地址的真实 API 验证：健康、登录、CSRF、概览、问数、审计与种子统计
powershell -ExecutionPolicy Bypass -File .\scripts\verify.ps1
```

**当前交付实例使用 8066**，对应命令必须同时调整启动参数和验证地址：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\start.ps1 -Port 8066
powershell -ExecutionPolicy Bypass -File .\scripts\verify.ps1 -BaseUrl http://127.0.0.1:8066
```

启动脚本读取 `.env`，检查 Java 主版本必须为 21，按需构建 JAR，并最多用约 240 秒等待 `data.status=UP`。输出写入 `logs/application.log` 和 `logs/application-error.log`，PID 写入 `logs/application.pid`。已有可执行 JAR 时可加 `-SkipBuild`；JAR 不存在时即使指定该参数仍会构建。

停止由脚本管理的实例：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\stop.ps1
```

停止脚本只读取项目内 PID 文件，确认目标是 Java 进程后停止并移除 PID 文件；它不按端口或进程名批量杀 Java。直接 `java -jar` 前台启动的实例没有该 PID 文件，应在启动终端按 `Ctrl+C`。

完整后端与静态 UI 测试：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\test.ps1
```

`verify.ps1` 内固定使用 `admin/Admin@123`。修改管理员密码后，它会按预期登录失败，应改用 UI 或按 [API 合同](API_CONTRACT.md) 编写使用新凭据的验证请求，而不是把新密码写回脚本。

### 5.2 手动构建与启动

Windows PowerShell：

```powershell
.\mvnw.cmd -f .\data-agent-max-app\pom.xml test
.\mvnw.cmd -f .\data-agent-max-app\pom.xml -DskipTests package
java -jar .\data-agent-max-app\target\data-agent-max.jar
```

Linux/macOS 可使用 `./mvnw` 执行同样的 `-f data-agent-max-app/pom.xml` 参数。运行 Max 的 JAR 不需要 Node 或前端构建；Node 22+ 只用于静态 UI 测试。

打开默认地址 `http://127.0.0.1:8065`，或当前交付地址 `http://127.0.0.1:8066`。UI 与 API 同源。公开健康接口可这样检查：

```powershell
Invoke-RestMethod http://127.0.0.1:8065/api/system/health
Invoke-RestMethod http://127.0.0.1:8066/api/system/health
```

成功 envelope 中应有 `success:true`、`data.status:"UP"`、Java 版本、订单数和默认模型。Actuator 健康检查另为 `GET /actuator/health`。上面的两条命令是不同部署情形的示例，不要求同时启动两个共享 H2 文件的实例。

### 5.3 端口参数、`.env` 优先级与数据文件位置

默认端口 8065，可用 `MAX_PORT` 修改。需要特别注意：`start.ps1` 会把参数 `-Port`（默认 8065）和 `-SeedOrders`（默认 120000）明确写回当前进程环境，因此**仅修改 `.env` 的 `MAX_PORT` 或 `MAX_SEED_ORDERS`，不能覆盖同名脚本参数**。脚本启动 8066 必须使用 `-Port 8066`；直接 `java -jar` 才按下例读取进程环境：

```powershell
$env:MAX_PORT='8066'
java -jar .\data-agent-max-app\target\data-agent-max.jar
```

`.env` 只由 `start.ps1` 读取，直接运行 JAR 不会自动加载它。脚本只接受简单的 `KEY=VALUE`，已有进程环境变量优先于 `.env`。8065 被其他 HTTP 服务占用时，启动脚本会明确建议改用 8066；不要为释放端口而结束未确认的其他服务。

默认 H2 URL：

```text
jdbc:h2:file:./data/data-agent-max;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE
```

相对路径以**启动 Java 进程的工作目录**为基准。按本文从仓库根启动时，主要文件为 `./data/data-agent-max.mv.db`。换目录启动会形成另一套数据库，这是“重启后数据消失”的常见误解。

### 5.4 正常停止的其他方式

- 前台运行：在启动终端按 `Ctrl+C`，等待 Spring Boot graceful shutdown 完成。
- 后台运行：先发送普通 TERM，不要一开始就 `kill -9`。
- Windows 需要找 PID 时，先确认监听进程再停止：

```powershell
Get-NetTCPConnection -LocalPort 8065 -State Listen | Select-Object OwningProcess
Get-Process -Id <上一步确认的PID>
Stop-Process -Id <上一步确认的PID>
```

不要按 `java` 名称批量结束进程，以免误停其他 Java 服务。强制终止可能导致最后写入未落盘或 H2 恢复；停止后再备份最可靠。

## 6. H2 持久化与批量种子

### 6.1 初始化机制

`spring.sql.init.mode=always` 执行 `schema.sql`，所有表使用 `CREATE TABLE IF NOT EXISTS`。`SeedService` 在启动时运行：

- 只有六张业务表**全部为空**才生成业务数据；任一已有数据即跳过整套业务种子；
- 各元数据表分别判空，避免重启重复插入；
- 不会因为重启重置管理员密码；
- `IdentityInitializer` 首次将显式种子 ID 后的 H2 identity 调到 `MAX(id)+1`，并在 `app_metadata` 记录完成标记，避免后续新增主键冲突和每次重启重复 DDL。

当前完整演示库的实际业务数据量如下；它不是“每单固定明细数”的估算值：

| 业务表 | 实际行数 | 说明 |
|---|---:|---|
| `sales_order` | **120000** | 默认 `MAX_SEED_ORDERS=120000` |
| `order_item` | **419692** | 每单 2–5 条明细，由确定性种子生成 |
| `customer` | **3600** | 六大区域与五类客群 |
| `product` | **720** | 六个品类、八个品牌 |
| `marketing_campaign` | **216** | 营销活动演示数据 |
| `daily_metric` | **17544** | 当前库 2024—2025 共 731 天 × 6 区域 × 4 指标 |

代码按启动年的前两个完整自然年生成日期；在其他年份重建空库时，自然日总数可能变化，应以实时统计为准。初始非零元数据合计 **2239 行**，首次 identity 校准后 `app_metadata` 再增加 1 行，分布如下：

| 元数据表 | 初始行数 | 元数据表 | 初始行数 |
|---|---:|---|---:|
| `app_user` | 36 | `auth_session` | 0，登录后动态增加/清理 |
| `model_config` | 6 | `datasource_config` | 1 |
| `semantic_metric` | 72 | `knowledge_document` | 288 |
| `chat_session` | 72 | `chat_message` | 360 |
| `query_audit` | 720 | `saved_query` | 96 |
| `dashboard_config` | 60 | `report_config` | 144 |
| `alert_rule` | 72 | `alert_event` | 216 |
| `query_example` | 96 | `feature_feedback` | 0，提交反馈后增加 |

会话、审计、模型、反馈和登录状态会随真实使用变化。登录后调用 `GET /api/system/demo-stats` 可查看主要 21 张业务/功能表的当前数量（另含 `auth_session` 与 `app_metadata`，合计 23 张）；`GET /api/system/health` 另返回订单与语义指标数量。种子会话、消息、审计和报告是演示内容，不等于当前在线调用记录。

将 `MAX_SEED_ORDERS` 调小只影响**全新空库**；已有数据后修改不会重生成。`MAX_SEED_ENABLED=false` 禁用所有种子，适合已有生产数据的库，但空库也会因此没有默认账号。

## 7. 环境变量与默认账号

### 7.1 直接支持的环境变量

| 变量 | 默认值 | 作用与注意 |
|---|---|---|
| `MAX_PORT` | `8065` | HTTP 端口 |
| `MAX_DB_URL` | 文件型 H2 URL | 可改 H2 文件位置；驱动固定 `org.h2.Driver`，不能据此直接切 MySQL/PostgreSQL 主库 |
| `MAX_DB_USERNAME` | `sa` | 主 H2 用户 |
| `MAX_DB_PASSWORD` | 空 | 主 H2 密码 |
| `MAX_SEED_ENABLED` | `true` | 是否启用演示种子；prod 默认 false |
| `MAX_SEED_ORDERS` | `120000` | 空业务库生成订单数；测试为 600 |
| `MAX_SESSION_HOURS` | `12` | 会话与 Cookie 有效期，必须为正 |
| `MAX_COOKIE_SECURE` | `false` | 生产/HTTPS 必须 true；prod 默认 true |
| `MAX_ADMIN_PASSWORD` | `Admin@123` | **仅 app_user 为空时**初始化 admin；不重置已有密码 |
| `MAX_SECRET_KEY` | 固定开发值 | AES-GCM 主密钥；生产至少 32 字符独立随机值并单独保管 |
| `SPRING_PROFILES_ACTIVE` | 无 | `test` 用内存 H2；`prod` 启用生产检查 |

`.env.example` 还列出 `DEEPSEEK_API_KEY`、`KIMI_API_KEY`、`MOONSHOT_API_KEY`、`MINIMAX_API_KEY`、`QWEN_API_KEY`、`DASHSCOPE_API_KEY`、`OPENAI_API_KEY` 和 `MAX_AI_API_KEY`，具体映射见下一节。`.env` 应保存为 **UTF-8 无 BOM、非 UTF-16**；BOM 可能使第一条配置无法匹配，行内注释也可能被当作值的一部分。不要把真实 `.env` 提交到 Git。

Windows 当前进程示例：

```powershell
$env:MAX_PORT='8065'
$env:MAX_SECRET_KEY='<至少32字符的独立随机主密钥>'
$env:MAX_ADMIN_PASSWORD='<至少12字符的非默认密码>'
java -jar .\data-agent-max-app\target\data-agent-max.jar
```

Bash 示例：

```bash
export MAX_SECRET_KEY='<至少32字符的独立随机主密钥>'
export MAX_ADMIN_PASSWORD='<至少12字符的非默认密码>'
java -jar data-agent-max-app/target/data-agent-max.jar
```

不要把真实值写进 Markdown、Git、截图或 shell 历史。服务进程环境仅能在启动前设置；修改后重启。

### 7.2 默认演示账号

| 账号 | 密码 | 角色 | 区域 |
|---|---|---|---|
| `admin` | `Admin@123` | ADMIN | 全部 |
| `analyst` | `Analyst@123` | ANALYST | 全部 |
| `viewer` | `Viewer@123` | VIEWER | 华东、华南 |

另有 `demo01`–`demo33`，统一演示密码 `MaxDemo@123`，角色/区域轮换且部分禁用。它们用于批量展示，不是生产账号。生产启动检查会拒绝默认三账号密码及启用的 demo 用户。管理员页面的“删除/禁用”操作当前执行**软删除**：撤销该用户会话并设 `enabled=false`，保留其历史会话、报告和审计资产；可在编辑对话框中重新启用。当前用户和默认 `admin` 不能被删除。

## 8. 模型 API Key：具体替换位置

### 8.1 五种远端预设与环境变量

| 供应商 | 可用环境变量（按代码顺序） | 默认模型/地址 |
|---|---|---|
| DeepSeek | `DEEPSEEK_API_KEY` | `deepseek-chat`；`https://api.deepseek.com/v1` |
| Kimi / Moonshot | `MOONSHOT_API_KEY`，其次 `KIMI_API_KEY` | 种子 `moonshot-v1-8k`；`https://api.moonshot.cn/v1` |
| MiniMax | `MINIMAX_API_KEY` | 种子 `MiniMax-M2`；`https://api.minimaxi.com/v1` |
| Qwen / DashScope | `DASHSCOPE_API_KEY`，其次 `QWEN_API_KEY` | `qwen-plus`；DashScope compatible-mode `/v1` |
| OpenAI | `OPENAI_API_KEY` | `gpt-4o-mini`；`https://api.openai.com/v1` |
| 自定义 OpenAI-compatible | `MAX_AI_API_KEY` | 必须另配 provider=`custom`、model、baseUrl |

在 `.env` 中的具体替换位置如下；只填写实际使用的厂商，别名变量选择其中一个即可：

```dotenv
DEEPSEEK_API_KEY=<你的DeepSeek密钥>
KIMI_API_KEY=<你的Kimi密钥>
MOONSHOT_API_KEY=<你的Moonshot密钥；与上一行二选一>
MINIMAX_API_KEY=<你的MiniMax密钥>
QWEN_API_KEY=<你的通义密钥>
DASHSCOPE_API_KEY=<你的DashScope密钥；与上一行二选一>
OPENAI_API_KEY=<你的OpenAI密钥>
MAX_AI_API_KEY=<你的自定义OpenAI-compatible服务密钥>
```

**替换方式：不要修改源码或把 Key 写入 `application.yml`。** 在启动 JAR 的同一进程环境中设置真实值：

```powershell
$env:DEEPSEEK_API_KEY='<你的真实DeepSeek密钥>'
# 如使用 Kimi：$env:MOONSHOT_API_KEY='<你的真实Moonshot密钥>'
# 如使用 Qwen：$env:DASHSCOPE_API_KEY='<你的真实DashScope密钥>'
java -jar .\data-agent-max-app\target\data-agent-max.jar
```

环境变量只提供凭据，种子中的远端模型初始仍为 disabled。管理员还需在 **系统管理 → 模型中心** 对目标卡片点击“配置”，核对模型标识/Base URL并勾选“启用模型”，保存后点击“设为默认”。在“智能问数”右上角也可对单次请求选择已启用模型。

### 8.2 UI 模型中心替换

1. 用 admin 登录，进入“模型中心”。
2. 点击 DeepSeek/Kimi/MiniMax/Qwen/OpenAI 预设，或已有卡片的“配置”。
3. 在“API Key”或“更新 API Key（可选）”中粘贴真实 Key；编辑时留空表示保留原密钥。
4. 核对“模型标识”“API Base URL”“生成温度”“超时时间（秒）”。后端温度范围 0–2，超时 1–300 秒。
5. 勾选“启用模型”，需要默认路由时勾选“设为默认模型”，点击“保存配置”。
6. 点击“测试”。成功只表示**本次收到真实响应**，不是厂商全能力认证。
7. 非默认卡片点击“设为默认”，然后在问数页核对返回的 `model.provider/name/mode`。

密钥优先级：**数据库中已保存的加密 Key > 对应环境变量**。API 永远不返回明文 Key，只返回 `configured`。修改 `MAX_SECRET_KEY` 后旧密文无法解密，必须先做迁移或重新保存所有模型/数据源密码。

凭据存储实现为 **AES-256-GCM**：主密钥经 SHA-256 派生为 AES 密钥，每个秘密使用新的 96 位随机 IV、128 位认证标签，密文以 `v1:` 前缀编码。未设置 `MAX_SECRET_KEY` 时仅本地开发会回退到代码内固定开发密钥并记录警告；这不是生产安全密钥。数据源密码与模型中心保存的 Key 共用此加密边界。

### 8.3 地址与协议限制

- 客户端请求 `POST <baseUrl>/chat/completions`，`stream:false`，Bearer 认证；baseUrl 已以 `/chat/completions` 结尾时不会重复拼接。
- 非本机地址强制 HTTPS；HTTP 只允许 `localhost`、`127.0.0.1`、`::1`。禁止自动跟随重定向。
- 当前所有远端调用要求非空 API Key；无认证本地网关也需填写占位凭据或由后续版本显式支持匿名模式。
- 模型连接测试会真实发送一个紧凑 JSON 请求并产生供应商费用/日志，不要在无授权时调用。

### 8.4 未提供密钥时的真实行为

当前种子不含任何远端 Key，五个远端模型禁用，本地模型默认启用。未提供密钥时，系统不会进行真实厂商认证，也不会假装远端成功：

- 默认走 `LocalPlanner`，支持常见销售、地区、渠道、商品、客群、营销 ROI、目标完成等有限意图；
- 显式选择未配置密钥的已启用模型时，回答标明“已回退本地规划”；
- 远端网络/协议/安全 SQL 校验失败时，步骤中记录失败，并标明“远端模型暂不可用，已安全回退本地规划”；
- 本地未识别问题会退回销售汇总，必须查看 SQL，不应把默认值当成对用户问题的精确理解。

## 9. MySQL / PostgreSQL 外部连接

### 9.1 支持的真实边界

`pom.xml` 已包含 MySQL 和 PostgreSQL JDBC 驱动。ADMIN 可在“数据源”添加 `H2`、`MYSQL`、`POSTGRESQL` 配置，密码使用 AES-GCM 保存，点击“测试连接”时后端通过 `DriverManager` 建立一次连接、设置只读并调用 `isValid(5)`，返回数据库产品、版本和耗时。

该功能目前**不是**：

- 把主 `spring.datasource` 换成 MySQL/PostgreSQL；
- 把外部库表加入问数白名单；
- 自动读取外部 Schema/生成方言 SQL；
- 在 SQL 工作台选择连接执行。

### 9.2 示例连接

本地 MySQL 示例（只在明确允许非 TLS 的本机演示使用）：

```text
类型：MYSQL
JDBC：jdbc:mysql://127.0.0.1:3306/analytics?useSSL=false&serverTimezone=Asia/Shanghai
用户名：单独填写
密码：单独填写
```

本地 PostgreSQL 示例：

```text
类型：POSTGRESQL
JDBC：jdbc:postgresql://127.0.0.1:5432/analytics?sslmode=disable
用户名：单独填写
密码：单独填写
```

生产应启用并验证 TLS，例如 MySQL `useSSL=true&verifyServerCertificate=true`，PostgreSQL `sslmode=verify-full` 并配置 CA；具体参数按数据库驱动和证书基础设施核对。不要把密码拼进 JDBC URL。`INIT=`、`RUNSCRIPT`、`CREATE ALIAS`、`allowMultiQueries=true` 会被拒绝。

当前没有外部数据源更新接口，变更时需删除后重建；最小 ID 的内置数据源受后端保护。测试成功只说明这一次连接有效，不代表账号拥有业务 SELECT 权限，也不代表问数已接入。

## 10. 安全与生产部署

### 10.1 启用 prod Profile

```powershell
$env:SPRING_PROFILES_ACTIVE='prod'
$env:MAX_SECRET_KEY='<至少32字符，不含development/replace-with>'
$env:MAX_ADMIN_PASSWORD='<至少12字符且非Admin@123>'
java -jar .\data-agent-max-app\target\data-agent-max.jar
```

`application-prod.yml` 会关闭种子、启用 Secure Cookie、调整连接池和缓存；`ProductionSecurityGuard` 在启动时失败关闭地检查：

- 主密钥长度与占位值；
- 管理员初始密码；
- `max.security.cookie-secure=true`；
- 禁止启用种子；
- 默认 admin/analyst/viewer 密码不得仍存在；
- 不得存在启用的 demo 账号。

**空库注意**：prod 不运行 SeedService，因此不会在全新空库创建管理员。应先通过受控初始化流程准备 schema 和一个使用强密码的非演示 ADMIN，再启用 prod；不要为让 prod 启动而临时打开演示种子并保留 demo 账号。当前没有独立 CLI 初始化向导，这一步骤需要部署方用数据库迁移/初始化脚本或一次性受控初始化环境完成并复核。

### 10.2 生产 checklist

- 在 HTTPS 反向代理后运行，Secure Cookie 保持 true；同源托管 UI/API，限制管理网络。
- 独立保存 `MAX_SECRET_KEY`，使用 Secret/KMS 和轮换流程；备份与主密钥不要放在同一权限域。
- 更改默认 admin 密码，禁用或清理 analyst/viewer/demo 演示身份，使用个人账号和最小角色；定期审查区域范围和启用状态。
- 限制 Actuator 暴露。`/actuator/metrics` 不经过 `/api/**` 的 AuthFilter，应通过独立安全链、绑定管理地址或网关访问控制保护。
- 模型出站使用 HTTPS，并在网关限制允许的主机；管理员可配置 URL，HTTPS  alone 不等于完整的 SSRF 防护。
- 外部数据库使用只读低权限账号、IP 白名单和 TLS；应用 `setReadOnly` 只是纵深防御。
- 单实例管理文件型 H2，不要让多个进程/副本同时写同一文件；多实例前需改造主存储、会话限流、缓存和熔断共享状态。
- 设置 JVM 内存、请求并发、日志保留和磁盘告警。结果缓存最多约 512 项且达到阈值会整体清空，不是分布式 LRU。
- 模型 Prompt 会发送用户问题、白名单 Schema、启用指标和已验证示例；按数据分类评估出境/第三方留存。当前查询结果由本地叙事拼接，不再发送给远端生成报告。
- 不要把上游 Dockerfile/Compose 直接当成 Max 的已验证部署文件；Max 当前需要专用镜像和启动检查。

## 11. 备份、恢复与重置演示

### 11.1 推荐备份步骤

1. 记录应用版本、启动工作目录、`MAX_DB_URL` 和配置文件；不要在文档中记录密码。
2. 正常停止应用，确认实际端口（默认 8065，当前交付实例为 8066）不再监听。
3. 复制 `data-agent-max.mv.db` 到带时间戳的备份目录；如存在 H2 临时/trace 文件，只作诊断，不代替主备份。
4. 通过安全渠道单独备份 `MAX_SECRET_KEY` 和外部模型/数据源配置的恢复流程。
5. 外部真实数据库由各自数据库系统备份，不包含在 H2 文件中。

### 11.2 恢复

1. 停止目标服务并备份当前文件，确认恢复目标绝对路径没有写错。
2. 用备份替换对应 `data-agent-max.mv.db`，保持原 H2 URL、用户和兼容版本。
3. 使用备份时的 `MAX_SECRET_KEY` 启动；否则模型/数据源密文无法解密。
4. 验证健康、登录、订单数、模型 `configured`、历史会话和报告下载。

忘记主密钥不会阻止 BCrypt 用户登录，但旧加密凭据不能恢复；需要管理员重新输入模型 Key 和数据源密码。

### 11.3 重新生成演示库

停止应用，将当前 `data` 目录**重命名备份**而不是直接删除，再从原工作目录启动。新空库会按当前 `MAX_SEED_ORDERS` 和 `MAX_ADMIN_PASSWORD` 初始化。确认新库正常前不要删除旧备份。

## 12. 故障排查

| 现象 | 核查与处理 |
|---|---|
| `mvn` 不是命令 / Maven 路径错误 | 使用根目录 `mvnw.cmd`。脚本优先取 `$env:MAVEN_HOME\bin\mvn.cmd`，所以 `MAVEN_HOME` 必须是安装根目录，不是 `bin` 或 `mvn.cmd` 本身；未设置时才回退 Wrapper。首次 Wrapper 下载 Maven 3.9.12 和依赖需要网络 |
| Java 版本错误 / `javapath` 指向旧版本 | 执行 `Get-Command java`、`where.exe java`、`java -version`；必须 JDK 21。脚本会解析 `java.home`，将 javapath 包装器解析到真实 JVM 以便 PID 管理，但 `JAVA_HOME` 本身不能替代 PATH 中错误的 `java`。修正 PATH 后重开终端 |
| 8065 被占用 | 先用 `Get-NetTCPConnection -LocalPort 8065 -State Listen` 确认监听者，不要杀未知进程。当前交付可执行 `scripts/start.ps1 -Port 8066`，并用 `verify.ps1 -BaseUrl http://127.0.0.1:8066` 验证 |
| 修改 `.env` 端口仍启动在 8065 | `start.ps1 -Port` 默认 8065 并覆盖进程 `MAX_PORT`；必须传 `-Port 8066`。直接 `java -jar` 不读取 `.env`，应显式设置 `$env:MAX_PORT` |
| `.env` 第一项未生效或中文乱码 | 保存为 UTF-8 无 BOM，不要 UTF-16；使用独立 `KEY=VALUE` 行，不使用 `export`，不在值后加行内注释。已有进程环境变量优先 |
| 启动健康检查超时 | 查看 `logs/application.log` 与 `logs/application-error.log`；首次 12 万订单种子需要时间，也要检查 H2 文件锁、JDK、端口和生产守卫错误 |
| 重启出现另一套空数据 | 检查启动工作目录和 `MAX_DB_URL`；相对 H2 路径会随目录改变 |
| 改种子数量无效 | 业务种子只在六张业务表全空时运行；先备份再初始化新库 |
| 登录成功又回登录页 | 检查 Cookie 是否被 HTTPS/Secure 设置影响、会话是否过期、系统时间、反向代理同源 |
| 写操作 403 `CSRF_TOKEN_INVALID` | 浏览器需重新获取 `/api/auth/me` 的 CSRF；Cookie POST/PUT/PATCH/DELETE 必须带 `X-CSRF-Token` |
| 登录连续失败 | 默认同一用户名+IP 15 分钟 5 次；等待窗口或重启单实例限流状态，生产应查日志而非共享账号 |
| viewer 看不到 SQL/管理页 | 预期角色控制；viewer 仍有概览、问数、指标、知识、看板、报告和告警只读视图 |
| SQL 400 | 查看 `SQL_POLICY_VIOLATION` 具体原因；只允许白名单 SELECT/WITH、函数和显式 JOIN，LIMIT 1–1000 |
| 问数变成销售汇总 | 本地规划未识别更具体意图；改用明确关键词，核对 SQL，必要时配置远端模型 |
| 人工预览无表格/CSV | 预期未执行；取消“人工审核”后再次提交才会生成新计划并执行 |
| 模型仍走 local | 检查 enabled/default、环境变量是否在进程启动前设置、是否选择其他模型，以及返回步骤是否记录远端失败回退 |
| 模型 401/403/404/429 | 分别核查 Key/权限、baseUrl 和模型名、额度与限流；测试会产生真实请求 |
| 非本机 HTTP 模型失败 | 改 HTTPS；仅 loopback 允许 HTTP |
| `MAX_SECRET_KEY` 变化后无法解密 | 恢复原主密钥或重新保存所有模型/数据源凭据；做好轮换迁移 |
| 数据源不支持 | UI 与后端当前只收 H2/MYSQL/POSTGRESQL；其他数据库需先扩展驱动、方言和授权模型 |
| 数据源连接失败 | 核查 JDBC、网络、TLS、账号和驱动；成功测试也不等于已接入问数 |
| 告警新建 400 | operator 仅 `> >= < <= =`，channel 仅 `IN_APP/EMAIL/WEBHOOK`；指标必须是已启用 semantic_metric |
| 告警没有邮件/Webhook | 当前只持久化规则与事件，不外发；不要配置真实机密期待投递 |
| 审计筛选看不到种子 ERROR/TIMEOUT | 实时 API 只允许 SUCCESS/FAILED 筛选；种子 ERROR/TIMEOUT 仅在“全部状态”展示 |
| CSV 404 | 只有真实执行并持久化 chat_message 的 Trace 可导出；SQL 工作台使用浏览器即时导出，种子/预览 Trace 不一定可下载 |

排障时记录响应的 `traceId` 和 `X-Request-ID`；二者用途不同：查询审计 Trace 关联 SQL/CSV，Web 请求 ID 关联单次 HTTP 日志。日志不得打印 API Key 或数据库密码。

## 13. 验收标准与当前证据

### 13.1 已执行的自动测试证据

截至 **2026-12-29（Asia/Shanghai）**，当前工作区测试报告为：

- 后端以 `data-agent-max-app/target/surefire-reports/*.txt` 最终汇总核实：**82/82 通过，0 失败、0 错误、0 跳过**，共 15 个测试类报告，其中 `MaxEndToEndTest` 11 项、`QueryGuardTest` 23 项、`DefaultAiPlannerTest` 4 项；
- 覆盖公开/私有 API、Cookie/CSRF/Bearer、区域 RLS、其他会话隔离、SQL 攻击拒绝、缓存命中新 Trace、失败审计、daily_metric 区域过滤、种子模板执行、预览不执行、数据源 INIT 拒绝、报告转义、指标/知识/用户和本地模型；
- 静态 UI 使用 Node 24.22.3 实际执行 `src/test/ui/scripts/run-tests.mjs`，**14/14 通过**（`utils` 5 项、`permissions` 4 项、`charts` 5 项），覆盖图表、权限导航、HTML 转义、CSV 防公式注入与工具函数；
- `src/test/ui/scripts/check.mjs` 对 `src/main/resources/static` 下 **21 个 JavaScript 模块**执行 `node --check`，语法检查通过。`scripts/test.ps1` 会依次执行后端测试、14 项 UI 测试和 21 模块语法检查。
- 独立无头 Chrome 对当前 8066 实例完成 **28/28 验收检查**：13 个路由、真实会话、问数/SQL、模型中心、暗色与移动端均通过，且 0 脚本异常、0 控制台错误、0 失败业务响应。截图和机器可读结果见 [最终验证报告](VALIDATION_REPORT.md)。

独立无头浏览器 QA 使用正常页面与账号验证真实交互，不依赖测试专用会话入口；它与上述 14 项纯函数测试不是同一层证据。自动测试不等于所有分辨率和浏览器验收。

**真实模型未做厂商联网认证。** `ModelClientJsonTest` 使用本机临时 HTTP 服务验证 Chat Completions 请求/响应、鉴权错误、超时和熔断，不能据此宣称 DeepSeek、Kimi、MiniMax、Qwen 或 OpenAI 已实网通过。外部 MySQL/PostgreSQL 也只可在授权环境中验收连接测试，不得外推为外部多方言问数已验证。

### 13.2 发布前最小人工验收

1. 全新空目录启动，健康为 UP、订单数符合种子配置，页面可登录。
2. 三角色导航和服务端权限一致；viewer 只能看到华东/华南汇总，不能读取他人会话/Trace。
3. 问数返回真实行、SQL、步骤和 Trace；取消人工审核后再次提交才执行；CSV 内容与结果一致。
4. SQL 工作台拒绝多语句、DDL/DML、非白名单表/函数、逗号 JOIN、INIT 和超过 1000 的 limit。
5. 按各资源实际支持的接口分别新建、编辑或删除指标、知识、看板、报告、告警和用户，刷新和重启后检查持久化结果；不要把“新建”外推为所有资源都有更新接口。
6. 未配置 Key 时仅本地模式；配置某一家真实 Key 后，仅对这家执行“测试”和问数验收，返回 `mode=remote`，不得外推其他厂商。
7. 外部 MySQL/PostgreSQL 分别测试连接，并确认文档所述“未接入实际问数”的边界。
8. 暗色刷新后保持，移动菜单可打开/关闭，表格可横向滚动，命令面板只显示当前角色可用页面。
9. 停止后备份并恢复 H2 与主密钥，数据、报告、模型配置可恢复。
10. prod 在默认密码/弱主密钥/启用种子时启动失败；合法既有生产库通过检查，Actuator 经网关受控。

详细点击输入与预期输出见 [DEMO_GUIDE.md](DEMO_GUIDE.md)，扩展和测试命令见 [CODE_TEACHING_GUIDE.md](CODE_TEACHING_GUIDE.md)。

## 14. 明确不支持项与发布口径

- 不支持把 MySQL/PostgreSQL 直接作为当前 Max 主管理库或问数执行库；仅支持外部连接配置的加密保存和只读连接测试。
- 不支持 EMAIL/WEBHOOK 实际投递、定时报告调度、外部 Schema 自动同步和外部库方言 NL2SQL。
- 不在 Max 独立模块中提供任意 Python/远程 JavaScript 执行、MCP Server、向量 RAG 或上游完整 StateGraph；保留上游源码不代表这些链路已接入。
- 不提供生产空库的一键身份初始化 CLI；prod 需要预先受控初始化非演示 ADMIN 和独立 H2 数据库。
- 不承诺真实模型实网可用、通用 Text-to-SQL 准确率、外部多方言兼容性或“业界第一”。上线必须用本单位独立金标集、权限攻击集、性能与恢复演练验收。
- 文件型 H2、进程内会话限流/缓存/熔断不适合作为多副本共享状态；未经改造与验证，不支持多实例同时写入同一 H2 文件。
