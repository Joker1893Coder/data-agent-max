# Data Agent Max 最终验证报告

> 验收时间：2026-12-29（Asia/Shanghai）。本报告只记录实际执行结果，不把协议模拟、代码审查或供应商宣传当作实网认证。

## 1. 交付运行状态

- 当前地址：**http://127.0.0.1:8066**（默认配置端口为 8065，因该端口已有其他服务，当前实例使用 8066）。
- 健康接口：`GET /api/system/health` 返回 `success=true`、`status=UP`。
- Java：**21.0.13.1 LTS**，可执行 JAR：`data-agent-max-app/target/data-agent-max.jar`。
- 数据库：文件型 H2，当前文件 `data/data-agent-max.mv.db`，第二次启动跳过业务种子，未重复导入。
- 当前实测业务数据：120000 订单、419692 明细、3600 客户、720 商品、216 营销活动、17544 日指标。
- 主要演示元数据：36 用户、72 语义指标、288 知识文档、96 已验证查询示例、72 会话、360 消息、720 审计、96 SQL 片段、60 看板、144 报告、72 告警规则、216 告警事件、6 模型配置。

## 2. 自动化测试证据

| 范围 | 实际结果 | 主要覆盖 |
|---|---:|---|
| Java 后端 | **82/82 通过，0 失败、0 错误、0 跳过** | 认证、CSRF、三角色、RLS、AST 攻击集、模型协议/超时/熔断、AES-GCM、种子、缓存审计、报告、CSV、生产守卫、本地模型直连 |
| 前端纯函数 | **14/14 通过** | 图表、格式化、权限导航、HTML 转义、CSV 防公式注入、JSON 工具 |
| 前端模块语法 | **21/21 通过** | 全部浏览器 JavaScript 模块 `node --check` |
| 无头浏览器 | **28/28 检查通过** | 登录、真实会话、KPI、问数、SQL、13 路由、模型中心、暗色、移动端、无原始 Markdown 标记 |
| 浏览器错误 | **0 脚本异常、0 控制台错误、0 失败业务响应** | 同时收集 `pageerror`、console error、HTTP >=400（启动前公开 `/auth/me` 的 401 除外） |
| 真实 API 工作流 | 通过 | 健康、登录、CSRF、概览、24 个月问数、审计 Trace、批量数据统计 |

后端证据位于 `data-agent-max-app/target/surefire-reports/`；覆盖率输出位于 `data-agent-max-app/target/site/jacoco/`。统一入口 `scripts/test.ps1` 已再次完整执行并输出 `All discovered backend and UI tests passed.`。浏览器机器可读结果位于 [browser-qa-results.json](assets/browser-qa-results.json)。

### 浏览器实际断言摘要

1. 登录页三个演示账户和表单可用；真实登录 API 返回 HttpOnly、SameSite=Strict Cookie。
2. 经营概览四个真实 KPI、营收趋势和渠道图存在，桌面无横向溢出。
3. 问数返回真实表格、SQL、执行轨迹；默认本地模型不出现“远端回退”，回答不出现 `**` 原始标记。
4. SQL 工作台实际返回六个产品品类。
5. metrics、knowledge、dashboards、reports、alerts、datasources、models、users、audit、system 页面均无加载错误。
6. 模型中心六个配置卡片；暗色主题生效；移动端无横向溢出且导航可展开。

## 3. 浏览器截图

- [登录页](assets/01-login.png)
- [经营概览](assets/02-overview.png)
- [智能问数与真实结果](assets/03-chat-analysis.png)
- [SQL 工作台](assets/04-sql-studio.png)
- [模型中心](assets/05-model-center.png)
- [完整暗色经营概览](assets/06-dark-overview.png)
- [移动导航与响应式内容](assets/07-mobile-navigation.png)

![Data Agent Max 经营概览](assets/02-overview.png)

## 4. 专项安全验收

- 拒绝多语句、DDL/DML、未授权 `app_user`、逗号隐式 JOIN 绕过、引用标识符绕过、括号物理表绕过、CTE 写操作、`SELECT INTO`、`FOR UPDATE`。
- 拒绝 H2 `FILE_READ`、`CSVWRITE` 等非白名单函数；JSqlParser 解析失败默认拒绝。
- viewer 的销售汇总只包含华东/华南；`daily_metric` 不包含其他 region 维度；跨用户会话/Trace 返回 403。
- 缓存命中的新 Trace 仍写入审计；失败 SQL 的 FAILED 审计不随外层事务回滚。
- 报告标题中的真实 `<script>` 被转义；CSV 对公式字符和前导控制空白做防护。
- 数据源 JDBC 的 `INIT/RUNSCRIPT/CREATE ALIAS/allowMultiQueries=true` 被拒绝；模型非本机地址强制 HTTPS。
- 生产守卫拒绝弱主密钥、默认账号密码、启用的 demo 账号、非 Secure Cookie 和启用种子的生产配置。

## 5. 当前 Windows 沙箱环境说明

沙箱内 Java 对已有 H2 文件出现 `File.canWrite=true` 但 `Files.isWritable=false` 的权限判定差异，导致重开数据库被 H2 当成只读。已使用 H2 Recover 导出并恢复完整数据，且验证恢复后的计数和读写。当前服务 JVM 经用户批准以非受限模式运行，`READONLY=FALSE`；普通本机部署不需要这个特殊处理。原始数据库和恢复中间文件保留在项目 `data/recovery/`，不属于运行数据库。

H2 2.3.232 的 `Connection.setReadOnly` 是空实现，因此查询安全主要依赖 AST、表/函数白名单、区域策略、超时和行数限制；生产外部数据库仍应使用最小权限只读账号。

## 6. 未宣称已验证的能力

- 未提供 DeepSeek/Kimi/MiniMax/Qwen/OpenAI 的真实厂商 Key，因此没有声称这些供应商已实网认证；已实现协议、错误、超时、熔断、密钥和模拟 HTTP 测试，真实连通性需由用户在模型中心测试。
- MySQL/PostgreSQL 当前仅支持加密配置保存和 JDBC 连接测试，未宣称外部 Schema 同步、方言 NL2SQL 或外部库执行已认证。
- 不包含上游完整 StateGraph、向量 RAG、Python 沙箱、MCP、Langfuse、SSE 多步工作流；上游源码保留供后续集成。
- EMAIL/WEBHOOK 只是告警事件元数据，未实现外发 Worker；报告 `scheduleCron` 是展示字段，未实现定时调度。
- 不以“SQL 可执行”代替“答案正确”，不宣称通用 Text-to-SQL 准确率或“业界第一”。生产仍需按业务独立金标集、零越权、性能和恢复演练验收。
