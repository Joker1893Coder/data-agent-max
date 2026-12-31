# Data Agent Max 逐页面演示与验收指南

> 验收基准：真实应用 **`http://localhost:8066`**，默认演示种子为 120000 订单。本文只使用正常登录、正式页面和正式 `/api` 接口，不依赖任何隐藏测试入口。
>
> 文档中的“预期输出”分为可确定断言（状态、行数、SQL、表记录、模式）和随数据/时间变化的值。后者用 `<...>` 表示，不能把占位符当成固定业务答案。远端模型未提供真实 Key 时，不执行也不伪造联网成功步骤。
>
> 当前真实浏览器截图和 28 项验收结果见 [最终验证报告](VALIDATION_REPORT.md)。v2 新功能的操作步骤与边界另见 [v2 功能与运维指南](V2_GUIDE.md) 及 [v2 最终验证报告](V2_VALIDATION.md)。
>
> v3 的分页、集群 CRUD/同步/DRY-RUN 和字段治理步骤见 [v3 使用与运维指南](V3_GUIDE.md)；真实浏览器证据见 [v3 最终验证报告](V3_VALIDATION.md)。
>
> v4 七模块的操作步骤、输入示例、真实结果和边界见 [v4 七模块使用与运维指南](V4_GUIDE.md) 及 [v4 最终验证报告](V4_VALIDATION.md)。
>
> v5 五个新工作台的完整操作、表单契约、巡检/DDL 下载和边界见 [v5 使用与运维指南](V5_GUIDE.md)；33 项真实浏览器验收与截图见 [v5 最终验证报告](V5_VALIDATION.md)。演示 DEMO 或 dry-run 时不得将其描述为远端集群/调度器变更成功。

## 1. 演示前准备

### 1.1 数据与浏览器

1. 确认服务已启动，访问 `http://localhost:8066/api/system/health`，应返回 `success:true`、`data.status:"UP"`。
2. 使用支持原生 ES Modules 和 `<dialog>` 的现代浏览器；准备管理员、分析师、查看者三个独立浏览器 Profile 或无痕窗口，避免 Cookie 串号。
3. 若是全新演示库，系统状态页订单数应为 120000；若已有人执行过本指南，新增记录数会叠加，验证时使用唯一后缀并检查“相对变化”，不要强行要求初始列表为空。
4. 建议按本文顺序操作。报告生成和真实模型测试会执行查询/请求；不要输入生产敏感数据或未授权密钥。

默认账号：

| 角色 | 用户名 | 密码 | 数据范围 |
|---|---|---|---|
| 管理员 | `admin` | `Admin@123` | 全区域、全管理页 |
| 分析师 | `analyst` | `Analyst@123` | 全区域、分析与编辑 |
| 查看者 | `viewer` | `Viewer@123` | 仅华东、华南，只读为主 |

### 1.2 API 核验方法

以下示例使用 curl；Windows PowerShell 可将 `curl` 写成 `curl.exe`。先登录并保存 Cookie 与响应：

```bash
curl -c max-demo.cookies \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"Admin@123"}' \
  http://localhost:8066/api/auth/login > max-demo-login.json
```

响应应包含：

```json
{
  "success": true,
  "data": {
    "user": {"username":"admin","role":"ADMIN","regionScope":"*"},
    "csrfToken": "<登录生成的CSRF>",
    "expiresAt": "<过期时间>"
  }
}
```

Cookie 文件中的 `max_session` 是原始会话凭据，响应 JSON 不会返回它。后续 GET：

```bash
curl -b max-demo.cookies http://localhost:8066/api/system/demo-stats
```

后续写请求从 `max-demo-login.json` 读取 CSRF 并替换占位符：

```bash
curl -b max-demo.cookies \
  -H 'Content-Type: application/json' \
  -H 'X-CSRF-Token: <登录生成的CSRF>' \
  -d '{"title":"API核验看板","layoutJson":"{}","shared":false}' \
  http://localhost:8066/api/dashboards
```

也可把 Cookie 文件里的 `max_session` 值放进 `Authorization: Bearer <值>`；Bearer 写请求不要求 CSRF。演示后妥善删除 `max-demo.cookies`、`max-demo-login.json`，不要提交或分享。

错误统一检查：

```json
{"success":false,"error":{"code":"<错误码>","message":"<可读原因>","traceId":"<Web请求追踪>"}}
```

### 1.3 数据库核验方法

业务白名单查询可直接在 SQL 工作台复核；`app_user`、`model_config` 等平台表故意不在白名单内，不能通过 SQL 工作台查询。需要直接核验 H2 时：

1. 正常停止应用；
2. 确认 H2 JAR 版本与项目依赖一致；
3. 在启动工作目录执行 Shell，以下以 Maven 默认缓存版本为例：

```powershell
$h2 = "$env:USERPROFILE\.m2\repository\com\h2database\h2\2.3.232\h2-2.3.232.jar"
java -cp $h2 org.h2.tools.Shell `
  -url "jdbc:h2:file:./data/data-agent-max;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE" `
  -user sa `
  -sql "SELECT COUNT(*) AS orders FROM sales_order;"
```

如改过 URL、用户或密码，使用实际值并追加 `-password`。不要在应用仍持有文件锁时强行连接；核验后正常退出 H2 Shell 再启动应用。

## 2. 登录、退出、会话与三角色

### 2.1 正常登录与快捷填入

**前置**：未登录，打开 `http://localhost:8066`。

1. 页面应显示“欢迎回来”“用户名”“密码”“登录平台”和“演示账户 · 点击快捷填入”。
2. 点击“管理员 admin”卡片，只会把 admin/Admin@123 填入表单，不会自动登录。
3. 点击“登录平台”，按钮短暂显示“正在验证身份”。
4. 预期进入“经营概览”，右上显示“系统管理员 / 管理员”，侧栏包含全部 13 个页面。
5. 点击右上用户菜单，再点“退出登录”，预期返回登录页并显示“已安全退出登录”。

**API 核验**：

- 登录响应 `Set-Cookie` 应包含 `max_session`、`HttpOnly`、`SameSite=Strict`、`Path=/`；本地开发默认不带 Secure，prod 必须带。
- `GET /api/auth/me` 带 Cookie 返回当前用户和 CSRF；退出后同一 Cookie 再请求应为 401 `UNAUTHORIZED`。

**数据库核验**：登录会在 `auth_session` 新增一行，`token_hash` 是 64 位 SHA-256，不是原始 token；退出会删除该行。

### 2.2 三角色导航与越权

| 操作 | ADMIN | ANALYST | VIEWER |
|---|---|---|---|
| 侧栏 SQL 工作台 | 显示 | 显示 | 不显示 |
| 数据源/模型/用户/审计 | 显示 | 不显示 | 不显示 |
| 新建指标/知识/看板/报告/告警 | 可用 | 可用 | 表单或按钮不开放 |
| 指标/知识删除 | 可用 | 不显示 | 不显示 |
| 立即评估告警 | 可用 | 不显示 | 不显示 |

分别在三个账号下核对菜单。手动输入 `#/users`、`#/sql` 等 hash 时，无权限角色应看到“当前角色无权访问该页面”并回到概览。真正的边界还要用 API 验证：

- viewer `GET /api/users` → 403；
- viewer `POST /api/sql/execute` → 403；
- analyst `GET /api/audit` → 403；
- viewer `POST /api/reports` → 403，不能只依据“页面没有生成表单”判断。

### 2.3 登录异常

1. 输入错误密码，点击“登录平台”。
2. 预期仍在登录页，错误区显示统一凭据错误，不暴露“用户不存在”还是“密码错误”。
3. 连续失败达到限流后，预期 429/次数受限提示；默认键为“规范化用户名 + 客户端 IP”，15 分钟窗口最多 5 次失败。
4. 空用户名/密码由浏览器 `required` 阻止提交，不应产生登录请求。

限流验证不要在共享演示环境反复锁 admin；可用自己创建的临时账号，或在独立实例验证。

## 3. 经营概览

**前置**：任一角色登录，进入“工作台 → 经营概览”。

### 3.1 指标、图表与刷新

1. 查看四张卡片：“营业收入”“订单总量”“客户数量”“平均客单价”。
2. 全新库预期订单总量为 **120,000**；营业收入、客户数、客单价为数据库实时聚合值，不写死金额。
3. 查看“营收趋势”“渠道贡献”“地区表现”“平台运行”“最近业务动态”。
4. 点击“刷新数据”，骨架屏后重新加载相同结构的实时数据。
5. ADMIN 可点击“查看完整审计”；其他角色无此链接，只看自己的最近查询摘要。

**API 核验**：`GET /api/dashboard/summary` 检查：

- `orders` 等于 `SELECT COUNT(*) FROM sales_order`（viewer 则只华东/华南）；
- `revenue` 等于同范围 `SUM(net_amount)`；
- `averageOrderValue` 是同范围订单净额平均，不是“总收入 ÷ 商品件数”；
- `trendRows` 最多 12 个月，`regionRows`、`channelRows` 与分组 SQL 一致；
- `queryCount`：ADMIN 为全审计数，其他角色只自己的；`activeUsers`：ADMIN 为启用用户数，其他角色显示 1。

**数据库核验**：

```sql
SELECT COUNT(*) AS orders, SUM(net_amount) AS revenue,
       COUNT(DISTINCT customer_id) AS customers, AVG(net_amount) AS aov
FROM sales_order;

SELECT region, SUM(net_amount) AS revenue, COUNT(*) AS orders
FROM sales_order WHERE region IN ('华东','华南') GROUP BY region;
```

**异常/边界**：viewer 的数字必须显著区别于 ADMIN 全区域数字；若一致，说明 RLS 未生效。趋势和对比以数据集中最大订单日期为基准，不是简单以浏览器今天为基准。

## 4. 智能问数：会话、多轮、人工预览、反馈与 CSV

**前置**：任一角色；先用默认“本地规则分析模型”以获得可重复结果。

### 4.1 建议问题与真实查询

1. 进入“智能问数”，点击“新建对话”，预期出现欢迎区“今天想探索什么数据？”。
2. 输入 `各地区销售和订单量`，点击输入框右侧发送按钮，或按 Enter。
3. 预期出现用户消息、加载状态“正在分析你的问题”，随后返回助手消息、行结果、图表和 Trace。
4. 展开“查看分析步骤轨迹”“查看生成的 SQL”。本地规划应生成等价于：

```sql
SELECT region, SUM(net_amount) AS revenue, COUNT(*) AS orders
FROM sales_order GROUP BY region ORDER BY revenue DESC LIMIT 1000
```

5. 应返回 6 个区域分组；ADMIN/ANALYST 可看到华东、华南、华北、华中、西南、西北，viewer 只华东/华南。金额按实时数据断言，不预写。
6. 点击复制 SQL 图标，预期提示“已复制到剪贴板”；浏览器拒绝剪贴板权限时提示手动选择。

**API 核验**：`POST /api/chat/ask` body：

```json
{"question":"各地区销售和订单量","execute":true,"humanReview":false}
```

响应必须有 `sessionId,messageId,traceId,answer,sql,columns,rows,rowCount,totalRows,steps,model,executionMs`；本地模型 `provider=local`、`mode=local`。`GET /api/chat/sessions/{sessionId}/messages` 应有一条 USER 和一条 ASSISTANT。

**数据库核验**：

```sql
SELECT trace_id,status,row_count,model_provider,sql_text
FROM query_audit WHERE trace_id='<上一步traceId>';
```

应为一条 SUCCESS；`chat_message.result_json` 保存列和行，供刷新与 CSV 使用。

### 4.2 多轮对话

为避开“上一个问题意图覆盖当前问题”的本地规则限制，使用下面这组确定输入：

1. 在同一 session 先问 `销售总额`，预期一个聚合值。
2. 再输入 `再按渠道对比`，长度短且含“再”，服务端会把上一轮问题加入当前上下文。
3. 预期第二条 SQL 按 `channel` 分组，返回 5 个渠道，而不是再次只给总销售额。
4. 刷新页面并重新点击该会话，两条用户问题和两条助手回答仍可读取。

**边界**：多轮是最近用户消息的启发式拼接，不是上游完整图状态记忆。本地规划按固定优先级匹配关键词，长追问、代词或跨多个意图可能仍不准确；必须展开 SQL 复核。“最近十二个月的营收趋势”与“不同销售渠道的营收占比”等推荐问法已加入意图识别和金标测试；需要严格复现时也可明确输入 `按月分析销售额和订单量`。

### 4.3 人工审核预览

1. 勾选工具栏“人工审核”。
2. 输入 `各地区销售和订单量` 并发送。
3. 预期显示“计划已生成但尚未执行。请核对 SQL、指标和过滤条件后再次提交执行。”和“需要人工审核”，`rowCount=0`，没有结果表格。
4. 取消“人工审核”，再次提交同一问题，才出现真实行与执行 Trace。

**API/数据库核验**：预览响应 `requiresReview=true`、`messageId=null`、`rows=[]`。预览返回的 trace 只是本次预览标识，`query_audit` 不应有对应成功执行记录，也不能据此导出 CSV。第二次执行才有审计和 ASSISTANT 结果。

**异常/边界**：这不是可恢复的审批任务；再次提交会重新规划，不是对第一次 SQL 签名后原样批准。直接 API 传 `execute:false` 同样只预览。手机宽度 ≤560px 时人工审核复选框被 CSS 隐藏，桌面端完成此验收。

### 4.4 会话、反馈与服务端 CSV

1. 再点“新建对话”，预期标题为“新对话”，输入问题后自动保存；左侧会话按更新时间倒序。
2. 点击历史会话，预期重新加载消息；消息加载失败时显示“会话加载失败”，不会伪造历史。
3. 对刚执行成功的回答点击“有用”或“需改进”，预期提示“感谢你的反馈”，按钮进入激活状态。
4. 点击“下载 CSV”，预期下载 `query-<traceId>.csv`，UTF-8 BOM、首行列名、后续结果行。

**API/数据库核验**：

- `POST /api/chat/messages/{messageId}/feedback` body `{"feedback":1}` 返回 `updated:true`；只允许 -1/0/1。
- `chat_message.feedback` 更新，并新增 `feature_feedback(feature='CHAT_ANSWER',rating=5或1)`。
- `GET /api/export/query/{traceId}.csv` 普通用户只能导自己，ADMIN 可导他人；没有持久化结果的预览 Trace、部分种子 Trace 或 SQL 工作台 Trace 会 404。

**CSV 安全异常**：若单元格文本以 `= + - @ Tab CR` 开头且不是数字，服务端会加前导单引号，降低表格公式注入风险；双引号按 CSV 规则转义。

## 5. SQL 工作台与片段

**前置**：ANALYST 或 ADMIN。VIEWER 无页面且 API 403。

### 5.1 解释、执行、快捷键与导出

1. 输入：

```sql
SELECT region, SUM(net_amount) AS revenue
FROM sales_order
GROUP BY region
ORDER BY revenue DESC
```

2. 行数上限填 `6`，点击“解释”。预期“安全检查通过”、涉及 `sales_order`；提示原 SQL 未限制行数。`estimatedRows=-1` 表示未估算，**这里不是数据库 EXPLAIN 执行计划**。
3. 点击“执行查询”或按 Ctrl+Enter。预期 6 行、执行成功、耗时和 Trace；首列区域、第二列收入，并可出现图表。
4. 点击“导出 CSV”，这是浏览器根据当前结果即时生成 `query-result.csv`，与问数的服务端 Trace 导出是两条路径。
5. 编辑器按 Tab 会插入两个空格；Ctrl+Enter 可重复执行。

**API 核验**：

```json
POST /api/sql/explain
{"sql":"SELECT region, SUM(net_amount) AS revenue FROM sales_order GROUP BY region ORDER BY revenue DESC"}
```

返回 `safe:true,normalizedSql,tables,risks,estimatedRows:-1,plan`。`POST /api/sql/execute` body 加 `limit:6`，返回真实 rows 和新 Trace；相同 SQL 短时间再次执行可能 `cached=true`，但每次都有新 Trace 且审计表各有一行。

**数据库核验**：按 Trace 查 `query_audit`；缓存命中行 `error_message='CACHE_HIT'`，失败行 `status='FAILED'`。

### 5.2 保存、加载、共享与删除片段

1. 保持上述 SQL，点击“保存片段”。
2. 输入名称 `演示_区域收入_001`、用途描述 `按区域汇总净收入`，SQL 已自动带入。
3. 勾选“共享给团队成员”，点击“保存片段”。预期提示成功并出现在“已保存片段”。
4. 点击片段 SQL 文本，预期回填编辑器；点击右侧刷新图标重新拉取。
5. 用另一 ANALYST 登录，应能看到共享片段，但删除他人片段会返回“SQL 片段不存在或无权删除”。
6. 回到创建者，点击垃圾桶，确认“删除 SQL 片段”，预期删除成功。

**API/数据库核验**：`GET /api/sql/snippets` 返回“本人 + 所有人共享”；`saved_query` 检查 `user_id,is_shared`。ANALYST DELETE 带 `user_id` 条件，ADMIN 可删除任意片段。

### 5.3 必须演示的拒绝路径

逐条点击执行，均应失败且不改变业务数据：

```sql
SELECT * FROM sales_order; DROP TABLE sales_order;
SELECT * FROM app_user;
SELECT FILE_READ('C:/Windows/win.ini','UTF-8') FROM customer LIMIT 1;
SELECT * FROM customer c, sales_order s LIMIT 10;
DELETE FROM sales_order;
```

预期错误码 `SQL_POLICY_VIOLATION` 或验证错误，分别涉及多语句/危险关键字、非白名单表、非白名单函数、逗号隐式 JOIN、非只读。`SELECT * FROM sales_order` 合法，但最终由执行器包外层 LIMIT；行数输入和 API 均只接受 1–1000。

## 6. 语义指标

**前置**：查看用任意角色；新增/编辑用 ANALYST；删除用 ADMIN。

### 6.1 搜索、新增、编辑

1. 初始应显示 72 个种子指标。搜索框输入 `revenue`，预期只显示名称/编码/描述匹配的卡片；这是浏览器本地筛选。
2. 点击“新建指标”，输入：

```text
指标名称：演示净收入
指标编码：demo_net_revenue_001
计算表达式：SUM(net_amount)
计量单位：元
可用维度：region,channel
业务定义：演示用订单净金额汇总，按订单业务日期归属。
启用此指标：勾选
```

3. 点击“创建指标”，预期新卡片出现，负责人显示 `—`（当前表单没有 owner 字段）。
4. 点击“编辑”，把业务定义末尾加 `已复核`，点击“保存修改”，预期卡片更新。
5. 新建问数时，启用指标会进入远端模型 Prompt 的语义上下文；表达式本身不会自动变成可执行指标查询。

**API/数据库核验**：`GET /api/metrics` 找 `demo_net_revenue_001`；`semantic_metric` 对应行的 expression/dimensions/enabled 与输入一致。禁用后 `PromptBuilder` 不再加载它，但记录仍保留。

### 6.2 删除与异常

- ANALYST 页面没有“删除”，直接 DELETE 应 403。
- ADMIN 点击“删除”，确认后记录物理删除；先确保该编码是本次演示数据。
- 重复创建相同 code 会失败，不应产生第二条；改用唯一编码。
- VIEWER 可搜索查看，但没有新建/编辑/删除控件，API 写操作同样被拒绝。

## 7. 知识库与数据血缘

### 7.1 知识搜索、新增与删除

**前置**：查看任意角色，新增 ANALYST，删除 ADMIN。

1. 进入“知识库 / 血缘 → 业务知识”。种子有 288 篇，但 API 默认最多返回 100，所以初始页通常显示“100 篇文档”，不是数据丢失。
2. 搜索 `销售收入`，点击“搜索”，预期命中标题/正文/标签包含该词的文档；点击“清除”恢复。
3. 点击“新增知识”，输入：

```text
知识标题：演示_净收入口径_001
知识分类：指标口径
标签：演示,营收,已审核
知识正文：净收入使用 sales_order.net_amount，按 order_date 归属；取消和退款口径需另行评审。
```

4. 点击“发布知识”，预期卡片出现，正文按纯文本显示，不执行 Markdown/HTML。
5. 用标题关键词再次搜索，应命中新增文档；ADMIN 点击“删除”并确认，记录删除。

**API/数据库核验**：`GET /api/knowledge?q=演示_净收入口径_001` 返回内容；`knowledge_document` 有对应行。检索是 `LOWER(title/content/tags) LIKE`，不是向量 RAG，也不按 category 字段做后端过滤。

**异常**：q 超过 100 字符返回 400；ANALYST 无删除权限，VIEWER 无新增权限。

### 7.2 数据血缘

1. 点击“数据血缘”标签。
2. 预期显示 **7 个节点、6 条关联**：customer、sales_order、order_item、product、marketing_campaign、daily_metric、semantic_metric。
3. 查看节点字段及 JDBC 类型，关联明细应含 customer→sales_order、sales_order→order_item、product→order_item，以及指标/营销关系。
4. 点击“刷新”重新读取元数据。

**API 核验**：`GET /api/lineage` 的 `nodes.length=7`、`edges.length=6`。这是内置演示模型的策展关系图，不会自动发现刚添加的 MySQL/PostgreSQL 外部表血缘。

## 8. 可视化看板

**前置**：ANALYST/ADMIN 保存；VIEWER 查看自己或团队共享。

1. 页面上半部“经营实时看板”来自实时 summary，与经营概览一致。
2. 点击“保存当前看板”，名称输入 `演示_经营快照_001`，勾选“共享给团队成员”，点击“保存看板”。
3. 预期“我的看板”出现新卡片，标记“团队共享”，包含 KPI 和营收趋势。
4. 点击“查看”，预期弹窗显示保存时 KPI、趋势和“查看布局 JSON”。
5. 另一账号可看到共享卡片；未共享卡片只对本人和 ADMIN 可见。
6. 创建者点击“删除”并确认；VIEWER 无保存和删除按钮。

**API/数据库核验**：

- `POST /api/dashboards` 的 `layoutJson` 是有效 JSON，含 `source:/api/dashboard/summary`、`savedAt`、`kpis`、`trendRows/regionRows/channelRows`；
- `dashboard_config.layout_json` 保存的是**当时快照**，后续业务数据变化不会自动刷新该卡片；顶部“经营实时看板”才是最新值；
- ANALYST 只能 DELETE 自己的 id，ADMIN 可删全部。

种子看板可能只有自定义 widgets，没有 kpis/trendRows，此时显示“此看板使用自定义布局”，不要据此认定渲染失败。

## 9. 报告中心

**前置**：ANALYST/ADMIN 生成；VIEWER 只能看自己报告，ADMIN 看全部。

### 9.1 HTML 报告

1. 左侧“生成新报告”输入：

```text
报告标题：演示_区域经营分析_001
文件格式：HTML · 可视化网页报告
分析问题：各地区销售和订单量
```

2. 点击“生成报告”，按钮显示“正在生成，请稍候”。该操作会新建一次问数 session、执行真实 SQL 并持久化报告。
3. 预期提示“报告已生成并保存”，右侧列表出现新项，并触发一次下载；文件名由服务端返回，形如 `report-<id>.html`。
4. 点击“下载”可重复下载；点击右侧刷新图标重新拉取列表。
5. 打开 HTML 检查标题、Trace、回答、查询 SQL、最多前 100 行数据明细，不应包含可执行的模型生成脚本。

**API/数据库核验**：

- `POST /api/reports` 返回 id/title/format/status=`READY`；
- `report_config.content` 含转义后的标题、回答和 SQL，`user_id` 为当前用户；
- `GET /api/reports/{id}/download` 非本人非 ADMIN 应 403；
- 同一过程也会在 `chat_session/chat_message/query_audit` 留下真实查询记录。

### 9.2 Markdown 报告与角色异常

将格式改为 `Markdown · 纯文本报告`，标题用唯一值，问题用 `按月分析销售额和订单量`，预期下载 `.md`，包含 Markdown 表格、SQL 代码块和生成时间。

VIEWER 页面显示“当前角色仅可查看报告”，没有生成表单；直接 `POST /api/reports` 必须 403。种子的部分报告有 `scheduleCron`，但当前不会按它自动执行，不要等待“定时报告”出现。

## 10. 告警中心

**前置**：ANALYST 新建规则，ADMIN 立即评估；查看任意角色。

### 10.1 新建规则与评估

1. 点击“新建规则”，输入：

```text
规则名称：演示_收入低于零_001
监控指标：销售收入（revenue）
比较运算符：<
阈值：0
通知渠道：系统内通知（IN_APP）
立即启用：勾选
```

2. 点击“创建规则”，预期规则表出现该项。因为最新 daily_metric 的收入为正，此规则用于得到 NORMAL，而不是强行制造告警。
3. ADMIN 点击“立即评估”，预期提示“所有启用规则已完成评估”。系统会评估所有启用规则，不只是刚建的规则，历史事件数因此可能增加多条。
4. 在触发事件中找到该规则，最新状态应为 `NORMAL`，actual_value 是最新日期 revenue。
5. 如需演示 TRIGGERED，可复制相同步骤新建 `演示_收入高阈值_002`，阈值设为明显大于实际值的 `999999999999`，再次评估。当前 UI 没有规则删除功能；测试数据如需清理由数据库运维在备份后处理，不要编造页面删除步骤。

**API/数据库核验**：

- `POST /api/alerts/evaluate` 返回 `{evaluated:<有最新指标数据的启用规则数>,triggered:<本次触发数>}`；没有 daily_metric 的规则跳过；
- `alert_rule` 保存 operator/threshold/channel/enabled；
- `alert_event` 每次评估追加 NORMAL 或 TRIGGERED，不覆盖历史。

### 10.2 渠道与权限边界

- EMAIL、Webhook 在 UI 明确标为“预留元数据”；选择后只保存渠道，**不会发邮件或 HTTP 通知**。当前无外发 Worker，不能填写真实 Webhook 秘密期待投递。
- operator 只有 `> >= < <= =`；没有 `!=`。
- ANALYST 可建规则但无“立即评估”，直接 POST evaluate 为 403；VIEWER 只有规则/事件查看。
- 当前没有规则编辑、删除或定时调度按钮，不要在演示中假设存在。

## 11. 数据源

**前置**：仅 ADMIN。

### 11.1 内置连接测试

1. 内置卡片应显示“内置 H2 分析库”和“内置”徽标，不显示删除按钮。
2. 点击“测试连接”，按钮变为“测试中”，随后预期绿色结果：`H2 · <版本> · 只读连接正常 · <耗时>ms`。
3. `GET /api/datasources` 应返回 `builtIn:true`，没有 `password_secret` 或 password 字段。

### 11.2 无外部凭据也可完成的 H2 新增/删除

1. 点击“添加数据源”，输入：

```text
数据源名称：演示_H2连接_001
数据库类型：H2
JDBC 连接地址：jdbc:h2:mem:demo_verify_001;DB_CLOSE_DELAY=-1
用户名：sa
密码：demo-only
```

2. 点击“保存数据源”，预期新卡片出现；点击“测试连接”，预期成功。
3. 点击“删除”，确认“删除数据源”，预期卡片消失。

此测试验证配置、加密保存、JDBC 连接和删除，不验证 MySQL/PostgreSQL，也不把内存 H2 接入问数。

**数据库核验**：保存后 `datasource_config.password_secret` 以 `v1:` 开头且不是 `demo-only`；列表 SELECT 不返回该字段。删除后配置行不存在。

### 11.3 MySQL/PostgreSQL 与异常

有授权实例时分别选 MYSQL/POSTGRESQL，使用 [PROJECT_GUIDE](PROJECT_GUIDE.md) 的 JDBC 示例和自己的凭据；成功只应断言数据库产品/版本与 `isValid`，不断言问数已切换。

异常输入：

```text
jdbc:h2:mem:attack;INIT=RUNSCRIPT FROM 'http://127.0.0.1/x.sql'
```

点击保存应提示 JDBC URL 含禁止初始化/脚本参数，数据库不应新增配置。类型下拉当前只有 H2/MYSQL/POSTGRESQL；直接 API 使用 ORACLE 会 400。

## 12. 模型中心：六模型与自定义兼容模型

**前置**：仅 ADMIN；先确认没有真实 Key 时按“未配置”路径验收。

### 12.1 六张种子卡片

| 卡片 | 未提供 Key 的预期 | 配置入口 |
|---|---|---|
| 本地规则分析模型 | 默认启用、默认模型；测试成功且明确“未调用外部模型” | 不需要 Key |
| DeepSeek 对话模型 | disabled、configured=false；测试返回未配置密钥 | `DEEPSEEK_API_KEY` 或 UI |
| Kimi 长文本模型 | 同上，不发生 Moonshot 请求 | `MOONSHOT_API_KEY` 或 `KIMI_API_KEY` 或 UI |
| MiniMax 分析模型 | 同上 | `MINIMAX_API_KEY` 或 UI |
| 通义千问模型 | 同上 | `DASHSCOPE_API_KEY` 或 `QWEN_API_KEY` 或 UI |
| OpenAI 通用模型 | 同上 | `OPENAI_API_KEY` 或 UI |

逐张检查 `GET /api/models`：ADMIN 看到全部 6 个，JSON 不得含 `apiKey/apiKeySecret`，只有 `configured`。普通用户只看到 enabled 模型。

点击本地卡片“测试”，预期成功：“本地确定性规划器可用（未调用外部模型）”。点击未配置远端卡片“测试”，预期 `success=false` 和“未配置 API 密钥”，不是网络错误，也不是伪造成功。

### 12.2 配置、默认切换与回退

1. 点击 DeepSeek 卡片的“配置”，不填 Key，勾选“启用模型”，超时填 45，点击“保存配置”。
2. 点击“设为默认”，预期徽标移动到 DeepSeek。
3. 在智能问数选择该模型并提问，因没有 Key，应返回“所选模型未配置密钥，已回退本地规划。”，`mode=local`。
4. 返回模型中心，把本地规则重新“设为默认”，并在 DeepSeek 配置中取消启用，避免影响后续演示。

真实 Key 场景：按 [PROJECT_GUIDE](PROJECT_GUIDE.md) 的变量或 UI 填入，点击“测试”。只有实际 2xx 且含 choices/message.content 才显示“连接成功，本次调用已收到真实模型响应”；问数成功时 `mode=remote`。该断言只对当时那家供应商/模型有效。

### 12.3 添加自定义模型与失败路径

为了验证表单和错误处理而不访问外网，可添加一个明确不可用的本机端点：

```text
显示名称：演示_离线兼容端点_001
供应商：custom
模型标识：offline-demo
超时时间：1
API Base URL：http://127.0.0.1:1/v1
API Key：demo-not-a-real-key
生成温度：0.1
启用模型：勾选
设为默认：不勾选
```

点击“添加模型”后卡片 `configured=true`，点击“测试”应返回连接失败；这证明错误路径，不是模型可用。随后点击垃圾桶并确认删除。

其他异常：非 loopback 的 `http://` 会被“为保护 API Key，非本机模型地址必须使用 HTTPS”拒绝；超时的合法范围为 1–300 秒，温度 0–2。编辑已有模型时 API Key 留空会保留旧值，不会清空。

## 13. 用户权限与软删除

**前置**：仅 ADMIN；使用唯一用户名避免与既有演示冲突。

### 13.1 新建、编辑与区域验证

1. 点击“新建用户”，输入：

```text
登录用户名：demo_viewer_001
显示名称：演示查看者001
初始密码：DemoPass@123
角色：查看者（VIEWER）
区域数据范围：华东
允许登录：勾选
```

2. 点击“创建用户”，预期表格新增账号，角色/区域/状态正确；列表和 API 不返回 password/password_hash。
3. 在独立浏览器登录该账号，概览只包含华东；侧栏无 SQL/系统管理页。
4. 回 ADMIN 点击“编辑”，把显示名改为 `演示查看者001_已修改`，保存；用户名输入禁用不可改。
5. 编辑“重置密码”为 `NewDemoPass@123`，保存会撤销该用户全部会话；独立浏览器下一请求应回登录页，新密码可登录，旧密码不可。

**数据库核验**：`app_user.password_hash` 以 BCrypt 格式保存；改密码/禁用会删除 `auth_session` 对应 user_id 行。角色/区域修改会在下一次认证查询时生效。

### 13.2 软删除、恢复与保护

1. 对该用户点击“删除”，实际弹窗标题为“禁用用户”，文案明确“会话将立即失效，历史资产与审计记录会保留”，点击“禁用”。
2. 预期 toast“用户已禁用，历史资产已保留”，表格仍保留该用户且状态为“禁用”；其会话立即失效。
3. 点击“编辑”，重新勾选“允许登录”，可用原密码恢复登录；历史 chat/report/audit 的 user_id 未丢失。
4. 当前登录 ADMIN 的删除按钮 disabled；默认 admin 即使用其他 ADMIN 调用 DELETE 也会被拒绝。

**API/数据库核验**：DELETE 返回 `{deleted:true}` 是接口兼容语义，实际执行 `UPDATE app_user SET enabled=FALSE`，不是物理 DELETE。检查 `enabled=false` 和相关资产仍存在。

异常：用户名必须为 3–64 位字母/数字/点/下划线/连字符，密码 8–100 位；重复用户名返回 409，非法角色/区域在后续查询会被拒绝。

## 14. 审计追踪

**前置**：ADMIN；先制造一条成功和一条失败查询。

1. 进入“审计追踪”，返回条数选“最近 50 条”，状态选“成功”，点击“应用筛选”，预期只显示 SUCCESS。
2. 状态改“失败”，预期只看到 FAILED；种子的 ERROR/TIMEOUT 不属于这个过滤器，选择“全部状态”才能看到。
3. 搜索框输入之前真实 Trace ID，点击“应用筛选”，预期定位一条。
4. 点击“详情”，弹窗显示追踪 ID、用户、问题、状态、行数、耗时、模型提供方及 SQL；失败记录还显示安全的 errorMessage。
5. 点击“刷新”重新获取最新记录。

**API/数据库核验**：

- `GET /api/audit?limit=50&status=SUCCESS&q=<trace>` 只 ADMIN 可用，limit 服务端限制 1–500；
- `GET /api/audit/{traceId}` 普通用户只能查自己的，ADMIN 可查全部；
- `query_audit` 每次执行/缓存命中/失败均有独立 trace；预览不执行不算成功查询。

搜索后端匹配 question、sql_text 或精确 traceId，不要把 UI 占位“用户”理解成 displayName 搜索。ANALYST/VIEWER 直接访问审计列表为 403。

## 15. 系统状态与批量数据核验

**前置**：任意角色进入“系统状态”。

1. 查看服务状态、版本、Java、持续运行时间、默认模型和数据库。
2. 全新库“订单数据”应为 120000，“语义指标”应为 72；Java 应为 21.x。
3. “主要表数据量”展示 21 张核心表统计，另有“原始统计数据”表；点击“刷新状态”重新计数。
4. 种子规模对照：app_user=36、model_config=6、datasource_config=1、semantic_metric=72、knowledge_document=288、chat_session=72、chat_message=360、query_audit=720、saved_query=96、dashboard_config=60、report_config=144、alert_rule=72、alert_event=216、customer=3600、product=720、marketing_campaign=216。
5. order_item 为每单 2–5 条，不硬编码总数；daily_metric 为“前两年总天数 × 6 区域 × 4 指标”。执行过演示后相关计数会增加。

**API 核验**：`GET /api/system/demo-stats` 返回各表实时 COUNT；`GET /api/system/health` 只给摘要，不能代替全表统计。

**数据库一致性核验**：

```sql
SELECT COUNT(*) AS mismatches
FROM sales_order o
WHERE o.net_amount <> (SELECT SUM(oi.net_amount) FROM order_item oi WHERE oi.order_id=o.id)
   OR o.quantity <> (SELECT SUM(oi.quantity) FROM order_item oi WHERE oi.order_id=o.id);

SELECT COUNT(*) AS orphan_items
FROM order_item oi
LEFT JOIN sales_order o ON o.id=oi.order_id
LEFT JOIN product p ON p.id=oi.product_id
WHERE o.id IS NULL OR p.id IS NULL;
```

两者都应为 0。种子数据是确定性的演示数据，不表示生产业务事实；历史会话/审计/报告同样是种子，不应当成当前在线行为证据。

## 16. 暗色主题、命令面板与移动端

### 16.1 暗色主题

1. 登录页点击右上“切换明暗主题”，登录后点击顶栏月亮/太阳图标，或用户菜单中的主题项。
2. 预期 `:root[data-theme]` 在 light/dark 间切换，卡片、表格、图表仍可读。
3. 刷新页面，主题保持；`localStorage['max-theme']` 为 dark/light。未保存时首次主题跟随 `prefers-color-scheme`。
4. 打开命令面板（顶栏搜索框或 Ctrl/Cmd+K），输入 `主题`，选择“切换明暗主题”，同样生效。

### 16.2 命令面板

1. Ctrl/Cmd+K，输入 `模型`，ADMIN 应看到“模型中心”；ANALYST/VIEWER 不应看到无权限页面。
2. 用 ↑/↓ 选择、Enter 打开、Esc 关闭。
3. 输入 `新建智能问数` 或 `退出登录` 可执行对应命令；空结果显示“没有匹配的页面或命令”。

### 16.3 响应式与移动导航

用浏览器设备模拟分别验证：

| 宽度 | 预期 |
|---|---|
| ≤1280px | 统计卡片两列，资产卡片两列 |
| ≤1024px | 顶栏页面标题隐藏，内容区收窄，SQL/报告布局单列 |
| ≤800px | 侧栏默认移出，出现“打开导航”；会话列表横向排列，登录页只显示表单 |
| ≤560px | 统计卡片/表单/建议问题单列，人工审核复选框隐藏 |

在 800px 以下点击“打开导航”，侧栏与遮罩出现；点击“关闭导航”、遮罩、导航项或 Esc 可关闭，背景禁止滚动。表格区域应允许横向滚动，不能强制压缩数据库字段到不可读。主题与移动导航只是前端状态，不改变 API 权限。

## 17. 汇总异常清单与验收完成标准

| 异常 | 真实预期 |
|---|---|
| 未登录访问 `/api/dashboard/summary` | 401 `UNAUTHORIZED` |
| Cookie 写请求无 CSRF | 403 `CSRF_TOKEN_INVALID`；Bearer 不需要 CSRF |
| viewer 写 SQL/报告/用户/模型 | 403，不能仅靠隐藏按钮 |
| 多语句/DDL/DML/非白名单表或函数 | 400，审计 FAILED，业务表不变 |
| 预览后立刻下载 CSV | 404/无可导出结果，因为尚未执行 |
| 无 Key 点击远端模型测试 | success=false，明确未配置，不访问外网 |
| 远端调用失败 | 步骤显示失败并回退 local，不伪装 remote |
| 外部数据源测试成功 | 只证明连接，不改变问数主 H2 |
| EMAIL/WEBHOOK 告警 | 只保存预留元数据，无外发 |
| 删除用户 | 软禁用、撤会话、保留历史资产 |
| 访问他人会话/报告/Trace | 403 或 404，ADMIN 例外 |

完整演示通过的标准不是“每个按钮都出现成功 toast”，而是：页面结果与正式 API 一致、API 与数据库一致、越权与异常路径按预期失败、刷新/重启后持久化数据仍在，并且没有把种子记录、预览结果、外部连接测试或本地回退误述为真实在线智能分析。
