# Data Agent Max 源码教学指南

> 目标读者：需要阅读、调试或扩展 `data-agent-max-app` 的开发者。本文以当前源码为准，逐包解释核心类、调用链和安全边界；上游 16 节点不在本模块内，请配合 [UPSTREAM_ANALYSIS](UPSTREAM_ANALYSIS.md) 阅读。
>
> v2 新增的 `permission`、`hive`、`governance` 包、双协议模型与质量模板，请继续阅读 [v2 功能与运维指南](V2_GUIDE.md)；其真实测试证据见 [v2 最终验证报告](V2_VALIDATION.md)。
>
> v3 新增 `common/pagination`、`cluster`、`ColumnGovernanceService/Controller` 与对应前端组件，设计边界见 [v3 使用与运维指南](V3_GUIDE.md)。
>
> v4 新增 `agent`、`semantic`、`fusion`、`delivery`、`automation`、`domain`、`trace` 包及七工作台前端，统一契约见 [v4 接口与安全契约](V4_CONTRACT.md)，调用链和限制见 [v4 七模块使用与运维指南](V4_GUIDE.md)。
>
> v5 新增 `clusterops`、`assets`、`modeling`、`orchestration`、`aiscenario` 包及五工作台前端。建议按 Controller → Service → Repository/Client → schema.sql → `views/*.js` → 集成测试的顺序阅读；统一契约见 [v5 接口契约](V5_CONTRACT.md)，外部连接和证据边界见 [v5 使用与运维指南](V5_GUIDE.md)，最终调用链实测见 [v5 最终验证报告](V5_VALIDATION.md)。

## 1. 先建立正确的代码地图

### 1.1 路径约定

下文 Java 路径若未写全，均相对：

```text
data-agent-max-app/src/main/java/com/alibaba/cloud/ai/dataagent/max/
```

前端路径相对：

```text
data-agent-max-app/src/main/resources/static/
```

测试路径相对：

```text
data-agent-max-app/src/test/
```

### 1.2 技术栈与依赖方向

`data-agent-max-app/pom.xml` 是独立 Spring Boot 3.4.8 模块，Java 21。主要依赖：Spring MVC、JdbcTemplate、Bean Validation、Actuator、Spring Security Crypto、H2、MySQL/PostgreSQL JDBC、JSqlParser 4.9、JUnit/MockMvc、JaCoCo。

```text
static ES modules
      │ 调用
      ▼
@RestController（auth / workspace / ai）
      │ 使用
      ▼
Service / QueryExecutionService / ModelService
      │ 使用
      ▼
JdbcTemplate + AuthContext + QueryGuard + ModelClient
      │                         │
      ▼                         ▼
H2 / 可选外部JDBC连接测试     OpenAI-compatible HTTP
```

模块没有 Spring Security 全家桶过滤链，也没有 MyBatis/JPA。认证由自定义 Servlet Filter + ThreadLocal 完成，数据库访问主要是显式 SQL。理解这一点比先寻找 `UserDetailsService`、`Repository<T,ID>` 或上游 StateGraph 更重要。

## 2. 启动与初始化调用链

入口：`DataAgentMaxApplication.java`

```java
@EnableScheduling
@SpringBootApplication
public class DataAgentMaxApplication {
    public static void main(String[] args) {
        SpringApplication.run(DataAgentMaxApplication.class, args);
    }
}
```

启动顺序可概括为：

```text
Spring Boot 读取 application[-profile].yml
  → Hikari DataSource / JdbcTemplate / ObjectMapper / Clock 等 Bean
  → schema.sql 创建缺失表和索引
  → ApplicationRunner：SeedService 按需写种子；prod 由 ProductionSecurityGuard 检查
  → IdentityInitializer（LOWEST_PRECEDENCE）修正 H2 identity
  → MVC Controllers / Filters 接收请求
  → AuthService 定时清理过期 session
```

注意：除 `IdentityInitializer` 用 `@Order(LOWEST_PRECEDENCE)` 明确放在后面外，不要凭感觉推断其他 Runner 的先后。prod 关闭种子，因此生产账号必须带外准备，不能指望启动器自动创建一个可登录账号。

### 2.1 `bootstrap/SeedService.java`

职责：生成确定性的业务与元数据演示集，不是数据库迁移框架。

关键常量与方法：

- `BUSINESS_SEED` / `METADATA_SEED`：两个 `SplittableRandom` 种子；
- `startDate/endDate`：当前年的前两完整自然年；
- `businessTablesEmpty()`：六张业务表全空才生成；
- `seedBusinessData()`：客户、商品、订单/明细、营销、每日指标；
- `seedMetadata()`：按表判空写用户、模型、数据源、指标、知识、示例、会话、审计、片段、看板、报告、告警；
- `batch()`：每 1000 条分批，订单每 500 条 flush；
- `tableCounts()`：系统统计的真实表计数。

种子数据有明确关联：`sales_order.customer_id → customer.id`，`order_item.order_id → sales_order.id`，`order_item.product_id → product.id`。订单头净额、折扣和数量应与明细汇总一致。

### 2.2 `bootstrap/IdentityInitializer.java`

H2 对显式插入 identity 值不总是推进序列。初始化器对含 id 的表执行：

```java
long next = maximum == null ? 1 : maximum + 1;
jdbc.execute("ALTER TABLE " + table + " ALTER COLUMN id RESTART WITH " + next);
```

表名来自代码常量而非用户输入，因此这里没有表名注入入口。新增带显式种子 ID 的表时，要同步加入该列表，否则后续新增可能主键冲突。首次校准完成后会写入 `app_metadata(identity_calibration_v1=completed)`；后续启动先检查该标记，避免每次重启都无条件执行 DDL。标记不存在而校准中途失败时会在下次重试。

### 2.3 `resources/schema.sql`

23 张表分为：

- 认证：`app_user`、`auth_session`；
- 配置：`model_config`、`datasource_config`；
- 语义：`semantic_metric`、`knowledge_document`、`query_example`；
- 会话/审计：`chat_session`、`chat_message`、`query_audit`、`feature_feedback`；
- 协作：`saved_query`、`dashboard_config`、`report_config`、`alert_rule`、`alert_event`；
- 业务：`customer`、`product`、`sales_order`、`order_item`、`marketing_campaign`、`daily_metric`。
- 启动元数据：`app_metadata`，保存幂等初始化标记，不属于业务查询白名单。

`CREATE TABLE IF NOT EXISTS` 只补缺失表，**不会给已有表自动加列或改约束**。生产 schema 变更需要版本化迁移，不要只改这个文件便认为旧库会升级。

## 3. 请求、认证与授权

### 3.1 一次 HTTP 请求的完整链路

```text
WebObservationFilter（最高优先级）
  → 生成/透传 X-Request-ID，写 MDC、安全响应头
  → AuthFilter
      → 判断是否 /api/** 及公开路径
      → Bearer 优先，否则 max_session Cookie
      → AuthService.authenticate(SHA-256(token))
      → Cookie 写请求校验 X-CSRF-Token
      → AuthContext.set(session)
  → CurrentUserArgumentResolver（需要 CurrentUser 参数时）
  → Controller 调 AuthContext.requireAdmin/requireAnalyst/current
  → Service 再做资源属主/区域条件
  → ApiResponse / GlobalExceptionHandler
  → finally：AuthContext.clear() + MDC.remove()
```

`AuthFilter.requiresAuthentication` 的公开 API 只有：

- `POST /api/auth/login`；
- `GET /api/system/health`；
- `/actuator/health` 及其子路径。

其他 `/api/**` 都要认证。静态资源不要求登录，应用数据仍受 API 保护。

### 3.2 `auth` 包核心类

| 类 | 教学重点 |
|---|---|
| `CurrentUser.java` | 可安全暴露的用户 record：id、用户名、显示名、角色、区域；`isAdmin()` 仅便捷判断 |
| `AuthenticatedSession.java` | 已验证 session，不含原始 token |
| `AuthContext.java` | ThreadLocal 用户上下文；角色与 owner/admin 检查；finally 必须 clear |
| `AuthProperties.java` | session 小时、Secure Cookie、登录次数/窗口；默认 12h、5 次/15min |
| `AuthService.java` | 登录、BCrypt 比对、dummy hash 防用户枚举计时差、随机 token/CSRF、SHA-256 存储、过期清理 |
| `AuthRepository.java` | 用户和 session 的 JdbcClient SQL；有效 session 联查 enabled 用户和 expires_at |
| `AuthController.java` | 登录发 HttpOnly/SameSite=Strict Cookie，退出撤 session 并清 Cookie，me 返回 CSRF |
| `UserService.java` | 用户输入验证、创建/更新、改密或禁用撤会话、软删除保护资产 |
| `UserController.java` | 全部 ADMIN；用户 DTO 不含密码哈希 |
| `LoginRateLimiter.java` | 单进程 ConcurrentHashMap 限流；成功清除，窗口过期重置 |
| `AuthException.java` / `AuthExceptionHandler.java` | 401/403/409/429 等认证异常及 envelope |
| `auth/ApiResponse.java` | 与 common 包同名但实现不同；从 MDC 取 trace，缺失时生成 UUID |

软删除的真实代码在 `UserService.deleteUser`：

```java
repository.deleteSessionsForUser(id);
repository.update(id, existing.displayName(), existing.passwordHash(),
        existing.role(), existing.regionScope(), false);
```

所以 DELETE API 的 `{deleted:true}` 是兼容响应，实际是 `enabled=false`。默认 admin 和当前用户不能删除；历史资产不会因外键被误删。

### 3.3 `security` 包核心类

| 类 | 教学重点 |
|---|---|
| `AuthFilter.java` | API 认证边界、Cookie/Bearer、CSRF、ThreadLocal 清理 |
| `CurrentUserArgumentResolver.java` | 把 `CurrentUser` 方法参数解析为当前上下文用户 |
| `SecurityConfiguration.java` | BCryptPasswordEncoder、UTC Clock、注册参数解析器；不是 Spring Security 默认登录配置 |
| `ProductionSecurityGuard.java` | `@Profile("prod")` 启动检查主密钥、管理员密码、Secure Cookie、种子和演示账号 |

Cookie 写操作校验 POST/PUT/PATCH/DELETE；Bearer 不需要 CSRF，因为它不是浏览器自动附带的 Cookie 凭据。Bearer 一旦泄露同样可写，必须按 secret 保护。

### 3.4 `common` 包核心类

| 类 | 教学重点 |
|---|---|
| `ApiResponse.java` | 通用 `{success,data,error}` envelope |
| `ApiException.java` | 400/403/404 业务异常 |
| `GlobalExceptionHandler.java` | SQL 策略、验证、数据库、404 和未知异常的一致响应，避免把数据库明细直接返回 |
| `DataScope.java` | 概览 SQL 的区域谓词；区域字符白名单与单引号转义 |
| `WebObservationFilter.java` | X-Request-ID、MDC、CSP、nosniff、frame deny、no-store、耗时头 |

**常见坑**：项目同时有 `auth.ApiResponse` 和 `common.ApiResponse`。新 Controller 要导入与所在异常处理链一致的类型，不要靠 IDE 自动选第一个同名类。

## 4. 智能问数与模型规划

### 4.1 问数调用链

```text
POST /api/chat/ask
ChatController
  → previewOnly = humanReview || execute == false
ChatService.ask
  → 创建或检查 session 属主
  → contextualQuestion（有限多轮拼接）
  → 先保存 USER 消息
  → DefaultAiPlanner.plan
      → ModelService.resolveForPlanning
      → 无已配置模型：LocalPlanner
      → 有模型：PromptBuilder + OpenAiCompatibleClient
      → SqlExtractor + SqlGuard；非法输出纠错一次
      → 失败：记录 remote-model FAILED 并回退 LocalPlanner
  → 预览：直接返回 requiresReview，不执行
  → QueryExecutionService.execute
  → narrative（本地拼接真实行数/首组结果/截断说明）
  → 保存 ASSISTANT + result_json + traceId
  → 返回 SQL、rows、chart、steps、model、Trace
```

USER 消息在规划前写入，因此模型/SQL 失败时仍可能保留用户问题；这里没有用一个数据库事务包住远端模型、查询和所有写入。若改成事务，不要不经意地把长时间远端 HTTP 调用也放进数据库事务。

### 4.2 `ai` 包：规划接口与本地实现

| 类 | 作用 |
|---|---|
| `AiPlanner.java` | 统一 `plan(question,modelId)` 接口 |
| `LocalPlanner.java` | 无密钥确定性中文规则；覆盖销售、区域、渠道、品类、商品、客户、ROI、目标等有限意图 |
| `DefaultAiPlanner.java` | `@Primary`，选择远端/本地、一次 JSON 纠错、失败显式回退 |
| `PlanResult.java` / `PlanStep.java` | SQL、自然语言说明、置信度、provider/model/mode 和步骤轨迹 |
| `PromptBuilder.java` | 白名单 Schema、启用指标、已验证 query_example；构造系统/用户/纠错 Prompt |
| `SqlExtractor.java` | 解析 choices.message.content 与 SQL JSON，不去执行任意模型文本 |
| `SqlGuard.java` | 模型输出第一道 SQL 检查：单语句、危险字、锁、SELECT INTO、LIMIT |

`LocalPlanner` 的 if/else 顺序就是意图优先级。未识别时不是拒绝，而是生成销售订单总数/净额/平均值的默认汇总，置信度较低。教学时必须强调：默认兜底是产品选择，不代表真正理解。

多轮逻辑在 `ChatService.contextualQuestion`：短问题且含“那/呢/环比/同比/再/按/换成/其中”才拼接上一轮用户问题。种子消息 role 使用小写 user/assistant，新消息使用大写 USER/ASSISTANT，UI 会归一化；SQL 上下文只查大写 USER。

### 4.3 `ai` 包：模型配置与传输

| 类 | 作用 |
|---|---|
| `ModelProvider.java` | LOCAL、DEEPSEEK、KIMI、MINIMAX、QWEN、OPENAI、CUSTOM；别名、默认地址/模型、环境变量 |
| `ModelService.java` | CRUD、默认模型切换、配置合并、密钥优先级、连接测试、模型选择 |
| `ModelController.java` | ADMIN 写操作；普通用户只看 enabled，ADMIN 看全部 |
| `ModelClient.java` | 可替换传输接口，方便 fake/mock |
| `OpenAiCompatibleClient.java` | Java HttpClient 真实 Chat Completions，非流式、HTTPS 限制、错误映射 |
| `ModelCircuitBreaker.java` | 同 provider/model/baseUrl 连续三次失败，熔断 30 秒 |
| `ModelConnection.java` | 内部连接 record；`@JsonIgnore` key，定制 toString 不泄露 |
| `ModelView.java` | 安全 DTO，同时输出 `isDefault` 与 `default`，无 secret |
| `ModelRequest.java` | 管理端请求；`default` 可别名到 isDefault |
| `ModelOutput.java` | 模型应返回的 `{sql,answer}` |
| `ModelTestResult.java` | success/message/latencyMs |
| `ModelClientException.java` | 可触发本地回退的传输/协议异常 |

密钥选择：

```java
String apiKey = stored.apiKeySecret == null || stored.apiKeySecret.isBlank()
        ? provider.environmentApiKey() : secretCipher.decrypt(stored.apiKeySecret);
```

环境变量不会自动启用种子中的远端模型。`activate` 会启用并设为默认；删除默认模型会选择第一个 enabled 模型补位。

`OpenAiCompatibleClient.endpoint` 会补 `/chat/completions`，只允许 HTTP/HTTPS；非本机强制 HTTPS，不跟随重定向。真实测试只证明一次响应，不是供应商认证。

### 4.4 `AesGcmSecretCipher.java` 与 `SecretCipher.java`

模型和数据源共用同一抽象：AES-GCM、随机 12 字节 IV、128-bit tag、密文 `v1:` 前缀、SHA-256 派生 AES key。未设置 `MAX_SECRET_KEY` 使用固定开发值并告警。

生产必须独立保管主密钥；更换后旧密文无法解密。`ModelConnection.toString` 可以安全打印，但不要打印 `ModelRequest.apiKey`、原始数据源请求或 Authorization header。

## 5. SQL 安全、RLS 与执行

### 5.1 两道 SQL 门不是重复劳动

`ai/SqlGuard` 靠近不可信模型输出，负责初步清理和 LIMIT；`query/QueryGuard` 是最终执行策略，模型和人工 SQL 都必须通过。即使绕过规划器直接调用 SQL 工作台，也仍过 QueryGuard。

```text
模型 SQL → SqlGuard → QueryGuard AST/表/函数 → RLS改写 → 外层LIMIT → JDBC执行
人工 SQL ────────────→ QueryGuard AST/表/函数 → RLS改写 → 外层LIMIT → JDBC执行
```

### 5.2 `query/QueryGuard.java`

第一层文本约束：

- 最长 20000 字符；禁 NUL、注释和多语句；
- 只接受 SELECT/WITH 开头；
- 危险关键字、锁行、系统元数据拒绝；
- CTE 名称用于后续表判断。

第二层 JSqlParser AST：

```java
Statement statement = CCJSqlParserUtil.parse(normalized);
if (!(statement instanceof Select select)) {
    throw new SqlPolicyException("AST 校验只允许 SELECT 查询");
}
PolicyFinder finder = new PolicyFinder();
Set<String> tables = finder.getTables((Statement) select);
for (String function : finder.functions) {
    if (!FUNCTIONS.contains(function)) {
        throw new SqlPolicyException("函数不在只读分析白名单中: " + function);
    }
}
```

解析失败 fail-closed；`PolicyFinder` 还禁止 SELECT INTO 和逗号隐式 JOIN。表白名单为 customer、product、sales_order、order_item、marketing_campaign、daily_metric、semantic_metric、query_example；app_user/auth_session/model_config/datasource_config/knowledge_document 等故意不可查。

### 5.3 RLS 改写

`applyPolicy` 对非 `*` 区域：

| 表 | 约束方式 |
|---|---|
| `sales_order` | 替换成 `(SELECT * FROM sales_order WHERE region IN (...))` |
| `customer` | 同样按 region |
| `order_item` | 用 `order_id IN (SELECT id FROM sales_order WHERE region IN (...))` |
| `daily_metric` | 允许非 region 维度，或 dimension 属于授权 region |

最后：

```java
return "SELECT * FROM (" + safe + ") __max_limited LIMIT " + limit;
```

教学边界：AST 用于表/函数策略，但 `scopeTable` 仍是正则字符串改写，不是完整 AST 级 RLS。产品/营销没有统一区域字段，daily_metric 非 region 维度对区域用户可见；这不是任意数据库、任意租户通用的行级权限引擎。

概览没有走 QueryExecutionService，而是在 `DashboardService` 使用 `DataScope.regionPredicate` 对 sales_order 加区域条件，所以两条路径都要测试。

### 5.4 `query/QueryExecutionService.java`

执行步骤：

1. 按 `user.id + regionScope + effectiveRows + 原SQL` 查缓存；
2. 缓存命中也生成新 UUID Trace，并持久化 SUCCESS/CACHE_HIT 审计；
3. 未命中则 `guard.applyPolicy`；
4. JDBC connection 设置 readOnly，Statement 设置超时、maxRows、fetchSize；
5. 最多 100 列、1000 行，单字符串最多 100000 字符；
6. 写审计，结果缓存默认 60 秒；达到 512 项时整体 clear；
7. 异常写 FAILED 审计并向外抛。

```java
statement.setQueryTimeout(timeoutSeconds);
statement.setMaxRows(effectiveRows + 1);
try (ResultSet rs = statement.executeQuery(safeSql)) {
    // 映射列、行和图表建议
}
```

`totalRows` 不是执行 `COUNT(*) OVER()` 得到的真实总数：如果能读到第 `limit+1` 行，就只记 `limit+1` 作为截断标志。UI 的“总计”在截断时不应被解读成完整总体。

图表只是启发式：第二列 numeric 才绘图；首列含 month/date/day 用 LINE；首列含 channel/region/segment 且不超过 8 行用 DONUT；否则 BAR/TABLE。

`explain` 只做静态策略，`estimatedRows=-1`，没有向数据库发送 EXPLAIN。

**H2 特別注意**：H2 2.3.232 的 `JdbcConnection.setReadOnly` 是空实现，不能把该调用单独当成数据库安全边界；当前主要依靠 AST、表/函数白名单、超时和行数限制。生产接入其他数据库时还应使用真正的最小权限只读账号。当前 Windows 沙箱对已有文件的 `Files.isWritable` 检测可能把 H2 重开误判为只读，因此交付运行 JVM 使用了经过批准的非受限模式；普通本机部署不需要这个特殊处理。

## 6. `workspace` 包逐类讲解

| 类 | 主要端点/调用链 | 关键边界 |
|---|---|---|
| `ChatController.java` | `/api/chat/sessions`、`/ask`、feedback | preview 同时支持 humanReview/execute=false |
| `ChatService.java` | 会话属主、有限多轮、规划、执行、消息持久化 | ADMIN 可看他人会话；普通用户仅自己；预览无结果/审计 |
| `SqlController.java` | `/api/sql/execute|explain|snippets` | ANALYST；limit 1–1000；片段本人+共享，删除 owner/admin |
| `OverviewController.java` | dashboard summary、health、demo-stats | health 公开；demo-stats 登录；health 的 database 文案是固定描述 |
| `DashboardService.java` | 经营汇总、趋势、渠道、区域、最近审计 | DataScope RLS；增长以数据最大日期分 30 天窗口 |
| `SemanticController.java` | metrics、knowledge、lineage | 指标 ANALYST 编辑/ADMIN 删除；知识 LIKE；血缘为内置 7 节点 6 边 |
| `CollaborationController.java` | dashboards、alerts | 看板 ANALYST；告警评估 ADMIN；EMAIL/WEBHOOK 只元数据 |
| `ReportController.java` | 报告生成、列表、下载 | 创建 ANALYST；复用 ChatService 真查询；HTML 转义；下载 owner/admin |
| `DatasourceController.java` | 数据源保存、测试、删除 | ADMIN；H2/MYSQL/POSTGRESQL；禁危险 JDBC 参数；仅连接测试 |
| `AuditController.java` | 审计、Trace CSV、feature feedback | 列表 ADMIN；Trace/CSV owner/admin；CSV 防公式注入 |

### 6.1 报告为什么不是上游动态报告

`ReportController.create` 先 `AuthContext.requireAnalyst()`，再 `chat.ask(..., false)` 执行一次真实查询。HTML 对标题、回答、SQL、列、值逐项 escape；Markdown 只转义表格 pipe，没有执行脚本。

因此：

- 没有上游 `new Function` 和 ECharts option 执行；
- 报告最多 100 行，完整问数结果通过授权 CSV 获取；
- `schedule_cron` 只是 seed/列表字段，没有调度器；
- Markdown 下载文件仍应视为不可信文本，不能在其他系统未消毒就当成安全 HTML 渲染。

### 6.2 告警求值

`evaluateAlerts` 遍历 enabled 规则，对每个 metricCode 取 `daily_metric` 最新一行，比较 operator/threshold，追加 NORMAL/TRIGGERED。没有 daily_metric 的指标跳过。没有 SMTP、Webhook client、定时任务、去重或通知回执。

### 6.3 外部数据源的真实作用域

`DatasourceController.test` 直接 `DriverManager.getConnection`，设置只读、`isValid(5)`，读取产品/版本。它不把连接存进 `QueryExecutionService`，也不改变主 `JdbcTemplate`。所以新增数据源不会自动扩大白名单或切换问数。

## 7. 前端模块教学

### 7.1 无构建步骤的 ES Modules

`index.html` 只加载：

```html
<link rel="stylesheet" href="/assets/styles.css">
<script src="/js/core/theme.js"></script>
<script type="module" src="/js/app.js"></script>
```

`theme.js` 在 app 前读取 localStorage/系统主题，减少闪烁。`app.js` 创建 `ApiClient`，维护 user/route/navigationId，渲染登录和 shell，按 hash 分发页面。

### 7.2 `app.js`

13 个路由：

- 工作台：overview、chat、sql（ANALYST）；
- 数据资产：metrics、knowledge、dashboards；
- 分析输出：reports、alerts；
- 系统管理：datasources/models/users/audit（ADMIN）、system。

其他职责：登录/退出、CSRF 保存、角色导航过滤、页面加载骨架与错误重试、暗色、移动菜单、Ctrl/Cmd+K 命令面板。`navigationId` 防止慢请求覆盖用户后来打开的页面。

### 7.3 `core` 包

| 文件 | 职责 |
|---|---|
| `api.js` | fetch 同源 Cookie、CSRF、JSON envelope、401 回调、超时/Abort、Blob 下载 |
| `components.js` | pageHeader/statCard/badge/table/resultTable/toast/dialog/form/CSV/copy |
| `utils.js` | escapeHtml、格式化、CSV 防公式、parseTags、safeJson、debounce |
| `permissions.js` | VIEWER/ANALYST/ADMIN 层级、action 到最低角色、导航过滤 |
| `charts.js` | 原生 SVG line/bar/donut/result chart，文本 escape |
| `icons.js` | 内联 SVG 图标库 |
| `theme.js` | 首屏主题初始化 |

### 7.4 `views` 包

| 文件 | 数据 API 与页面职责 |
|---|---|
| `overview.js` | summary + health，经营卡片、SVG 图、最近审计 |
| `chat.js` | sessions/models/messages/ask/feedback/export；新建会话、多轮、人工审核 |
| `sql.js` | explain/execute/snippets；编辑器、快捷键、浏览器 CSV |
| `metrics.js` | metrics CRUD 与本地筛选 |
| `knowledge.js` | knowledge 搜索/新增/删除、lineage 标签页 |
| `dashboards.js` | 实时 summary、保存快照、共享、查看 JSON、删除 |
| `reports.js` | 报告生成、刷新、自动/手动下载 |
| `alerts.js` | 规则列表、创建、ADMIN 评估、事件 |
| `datasources.js` | 数据源保存、连接测试、内置保护、删除 |
| `models.js` | 五家远端预设 + 本地卡片、自定义模型、测试、默认、删除 |
| `users.js` | 用户 CRUD 表面、改密撤会话、软禁用/恢复 |
| `audit.js` | 审计筛选、详情弹窗 |
| `system.js` | health + demo-stats，表数据量 |

`styles.css` 的断点为 1280/1024/800/560px，并支持 reduced-motion 和 print。≤800px 使用移动侧栏/遮罩，≤560px 隐藏人工审核复选框。

## 8. 如何扩展

### 8.1 扩展一个 OpenAI-compatible provider

**只做一次接入，不必改 Java**：在模型中心添加 provider=`custom`，填写模型、baseUrl 和 Key；环境变量方式用 `MAX_AI_API_KEY`。协议必须兼容 `/chat/completions` 和 `choices[0].message.content`。

若希望成为有默认地址和环境变量的内置预设：

1. 在 `ModelProvider.java` 增加枚举值：

```java
ACME("acme", "https://api.example.com/v1", "acme-analyst");
```

2. 在 `environmentApiKey()` 的 switch 中增加 `case ACME -> List.of("ACME_API_KEY");`；`from()` 增加别名。
3. 在 `static/js/views/models.js` 的 `MODEL_PRESETS` 增加显示预设。
4. 可选：`SeedService.seedModels` 增加默认 disabled 卡片。只有 model_config 为空时才生效，不要让新预设默认启用。
5. 增加默认值、环境变量、DTO 不泄露、无 Key 不调用、真实 loopback fake server 测试。

如果协议不是 OpenAI-compatible，不要只改 `SqlExtractor` 硬凑。更稳妥的是实现 provider-aware `ModelClient` 路由，保留原实现作为 delegate；直接再加一个无条件的 `ModelClient` @Component 会导致注入不唯一。新传输仍要复用 SQL/JSON 安全校验、超时、HTTPS、错误映射和不泄露原则。

### 8.2 扩展一个语义指标

**仅新增业务口径**：优先通过 UI/API 写 `semantic_metric`，无需改代码。远端规划器下次 Prompt 自动读取 enabled 指标；本地规则不会动态执行 expression。

若要让它支持问数/告警：

1. 确认 expression 使用的表在 `PromptBuilder.WHITELIST_SCHEMA` 和 `QueryGuard.TABLES`；
2. 函数若不在 `QueryGuard.FUNCTIONS`，先证明只读与方言语义，再加入白名单，不能为了通过而放开全部函数；
3. 本地确定性意图需要新增 `LocalPlanner` 分支和测试；
4. 告警要求存在同 code 的 `daily_metric`，否则 evaluate 会跳过；
5. 若需要默认种子，改 `METRICS/SCOPES` 或专门 seed 方法，并考虑旧库不会重 seed；
6. 测试 Prompt 内容、生成 SQL、AST、执行、RLS 和告警实际值。

本地新意图示例：

```java
else if (containsAny(text, "毛利率", "经营毛利")) {
    sql = "SELECT metric_code, AVG(metric_value) AS gross_margin "
            + "FROM daily_metric WHERE metric_code = 'gross_margin' "
            + "GROUP BY metric_code LIMIT 1000";
    answer = "按每日毛利率指标计算平均值。";
    confidence = 0.90;
}
```

示例只用于教学，正式实现还要决定区域、日期、目标和空值口径。

### 8.3 扩展一个页面

1. 新建 `static/js/views/example.js`：

```javascript
import { pageHeader } from '../core/components.js';
import { escapeHtml } from '../core/utils.js';

export async function renderExample({ root, api }) {
  const rows = await api.get('/example');
  root.innerHTML = `${pageHeader('示例页面', '演示扩展', '', 'EXAMPLE')}
    <pre>${escapeHtml(JSON.stringify(rows, null, 2))}</pre>`;
}
```

2. 在 `app.js` import，并向 `routes` 增加 `{path:'example',label:'示例页面',section:'工作台',minRole:'ANALYST',icon:'metric',render:renderExample}`。
3. 若新增写操作，在 `core/permissions.js` 注册 action；UI 只用于体验，后端 Controller 仍必须 `requireAnalyst/requireAdmin`。
4. API 用 `ApiClient.get/post/put/delete`，统一处理 envelope 和错误；动态文本/属性必须 escape，禁止把模型/数据库内容直接拼成可执行 HTML。
5. 在 `styles.css` 添加响应式样式，复用组件、图标和断点。
6. 在 `src/test/ui/tests` 添加 node:test；语法检查会扫描全部静态 JS。
7. 若需要新 API/表，完成 Controller → Service → schema → 权限 → 审计 → 测试整条链，不要只做前端空壳。

不要直接编辑 `target/classes/static`；它会被下次构建覆盖，应改 `src/main/resources/static` 后重新 package。

### 8.4 扩展真实外部数据源（路线，不是当前能力）

至少需要同时实现：

- DataSource 路由连接池与凭据生命周期；
- 每 Agent/用户的表列授权、独立 Schema 和方言；
- AST 级 RLS、数据库只读账号与资源限制；
- PromptBuilder 动态 Schema 和 LocalPlanner/远端 SQL 方言；
- 数据源选择 API/UI、审计中的 datasourceId；
- MySQL/PostgreSQL 各自集成测试。

只在 `DatasourceController` 增加一个 `SELECT 1` 然后宣称问数支持外部库，会绕过现有固定 H2 安全模型。

## 9. 常见坑与调试清单

### 9.1 数据库与种子

1. **相对 H2 路径**：换工作目录就换数据库；先核对 `spring.datasource.url`。
2. **修改 seed 数量不重跑**：六张业务表必须全空；元数据各表判空。
3. **schema 不是迁移器**：旧库新增列需版本化 ALTER/迁移。
4. **显式 ID 后冲突**：检查 IdentityInitializer 列表和 H2 identity。
5. **H2 多列 generated key**：插入需要 `new String[]{"id"}`，不要盲目使用会返回 id+created_at 的形式后 `getKey()`。
6. **H2 方言**：FORMATDATETIME/DATEADD/identity/PostgreSQL mode 不能无修改套到 MySQL。

### 9.2 认证与授权

7. **前端隐藏不等于授权**：每个写 API 都要服务端角色和属主检查。
8. **ThreadLocal 泄露**：跨 async 线程不会自动带 AuthContext；当前同步链路 finally clear，新增异步需显式传播/清理。
9. **Bearer 与 Cookie 不同**：Bearer 无 CSRF 是设计，不是漏洞；保护好 token。
10. **改密/禁用撤会话**：角色和区域修改通过下一次联查生效；删除用户是软禁用，不要调用 repository 的物理 delete 绕开资产策略。
11. **prod 空库无管理员**：关闭种子后必须带外初始化，不要为了登录重新保留演示账号。
12. **Actuator 单独保护**：`/actuator/metrics` 不走 `/api/**` AuthFilter。

### 9.3 SQL 与查询

13. **正则 RLS 不是 AST RLS**：新增复杂 SQL 形式必须加嵌套/别名/CTE/UNION/相关子查询绕过测试。
14. **保守文本检查可能误伤**：字符串字面量中危险词也可能触发，宁可拒绝后改进解析，不要简单删掉规则。
15. **readOnly 不是数据库账号权限**：生产仍需数据库侧只读用户。
16. **缓存有短暂陈旧**：默认 60 秒；数据更新后可能继续看到缓存。清理策略是过期懒清理 + 512 整体清空，不是 LRU。
17. **totalRows 不是全量总数**：截断仅表示还有下一行。
18. **explain 不是执行计划**：estimatedRows=-1 是明确未实现标记。
19. **区域并非通用租户**：product/marketing 无非区域维度；daily 非 region 维度共享。

### 9.4 模型与密钥

20. **环境变量不启用模型**：仍需 enabled/activate；显式 disabled modelId 会报错。
21. **UI Key 优先环境变量**：编辑留空保留已有 secret，不会自动改用环境变量。
22. **实际超时在 model_config**：`MAX_AI_TIMEOUT_SECONDS` 不会改种子行；`ModelCircuitBreaker` 当前阈值/时长也是类内常量 3 次/30 秒。
23. **无认证自定义网关**：当前仍要求非空 Key；loopback 才可 HTTP。
24. **熔断按单进程**：多实例不共享，states 也没有分布式治理。
25. **回退不是远端成功**：检查 mode 和 remote-model FAILED 步骤，不能只看 HTTP 200。
26. **换主密钥要先迁移**：否则旧模型/数据源密文全部不可解密。

### 9.5 页面与输出

27. **预览没有可导出结果**：预览只有用户消息和计划，第二次执行才持久化 ASSISTANT/审计。
28. **SQL CSV 与问数 CSV 不同**：SQL 是浏览器即时导出，问数走授权 Trace API。
29. **看板是快照**：顶部实时，保存卡片不自动更新。
30. **知识不是 RAG**：LIKE 最多 100；血缘是固定演示关系。
31. **告警不外发**：渠道是预留元数据；无 daily_metric 的规则跳过。
32. **种子状态不完全等于实时状态**：ERROR/TIMEOUT 只出现在全部审计筛选；种子 role 为小写。
33. **Markdown 也需消毒**：HTML 报告已转义，不代表下载的 Markdown 在其他渲染器中天然安全。
34. **不要改 target**：前端和配置都改 src，重新构建。

## 10. 测试与调试命令

### 10.1 后端全量与单类

在仓库根目录：

```powershell
# 全量测试
.\mvnw.cmd -pl data-agent-max-app test

# 只跑 SQL 策略
.\mvnw.cmd -pl data-agent-max-app -Dtest=QueryGuardTest test

# 只跑端到端
.\mvnw.cmd -pl data-agent-max-app -Dtest=MaxEndToEndTest test

# 只跑生产启动检查
.\mvnw.cmd -pl data-agent-max-app -Dtest=ProductionSecurityGuardTest test

# 测试后打包
.\mvnw.cmd -pl data-agent-max-app package
```

Bash 将 `.\mvnw.cmd` 换成 `./mvnw`。Surefire 已显式配置 Mockito Java agent，适应禁止 self-attach 的 JDK 21 runner；不要重复手工塞入不兼容的 argLine。

重点测试文件：

- `java/.../query/QueryGuardTest.java`：合法 CTE、危险 SQL、函数/表、RLS、limit；
- `java/.../MaxEndToEndTest.java`：独立 `max-e2e` 内存库，600 订单，覆盖完整 API；
- `java/.../auth/*Test.java`：登录、Cookie/CSRF/Bearer、上下文、用户；
- `java/.../ai/*Test.java`：本地意图、一次纠错、回退、密钥、真实 loopback HTTP JSON；
- `java/.../bootstrap/SeedServiceTest.java`：种子数量、外键、金额、日期、重启幂等；
- `java/.../security/ProductionSecurityGuardTest.java`：生产配置接受/拒绝。

当前工作区 surefire 报告共有 **15 个测试类、81 项测试全部通过**，其中 E2E 11、QueryGuard 23、ProductionSecurityGuard 3。发布前仍必须基于最终代码重新执行，不要把历史报告当持续保证。

### 10.2 静态 UI

```bash
cd data-agent-max-app/src/test/ui
node scripts/run-tests.mjs
npm test
npm run test:coverage
npm run check
```

- 要求 Node 22+，无第三方安装依赖；
- `run-tests.mjs` 在单进程加载 node:test，适合受限 Windows sandbox；
- `check.mjs` 对静态全部 JS 做 `node --check`；
- 本次使用 Node 24.22.3 实测 14/14 通过。

这些测试覆盖工具、权限和 SVG，不等于真实浏览器完整 E2E。页面验收按 [DEMO_GUIDE](DEMO_GUIDE.md) 在真实应用执行。

### 10.3 真实模型与外部数据库

单元测试使用 loopback fake server，不访问真实厂商。联网验收必须单独提供授权 Key/数据库并记录：

- 供应商、模型、baseUrl、日期、请求结果、延迟和费用；
- 返回 mode=remote、SQL 安全校验和实际行；
- 失败时是否显式回退；
- MySQL/PostgreSQL 各自产品/版本和只读连接结果。

不能用 `models.invalid`、loopback fake 或本地 deterministic 结果声称所有厂商已实测。

## 11. 推荐阅读顺序

1. `application.yml`、`schema.sql`、`DataAgentMaxApplication`：弄清运行边界；
2. `AuthFilter → AuthService → AuthContext → UserController`：弄清认证和角色；
3. `ChatController → ChatService → DefaultAiPlanner → LocalPlanner`：弄清无密钥问数；
4. `ModelService → OpenAiCompatibleClient → SqlExtractor/SqlGuard`：弄清真实模型；
5. `QueryExecutionService → QueryGuard → DataScope`：弄清执行与 RLS；
6. `SqlController / ReportController / CollaborationController`：弄清各输出与属主权限；
7. `SeedService / IdentityInitializer`：弄清批量数据和重启；
8. `app.js → core/api.js → views/*.js`：弄清同源 UI；
9. 最后再读上游 `DataAgentConfiguration` 和 16 节点，比较为什么 Max 当前更轻量、哪些高级能力仍未覆盖。
