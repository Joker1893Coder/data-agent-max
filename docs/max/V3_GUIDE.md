# Data Agent Max v3 使用与运维指南

> v3 聚焦统一分页、商业化信息布局、大数据集群管理，以及字段级数据仓库/数据湖治理。运行入口仍为 `http://127.0.0.1:8066`。

## 1. 全列表统一分页

### 页面操作

- 数据表格和卡片列表统一显示总数、当前页、上一页/下一页、页码与页大小。
- 页大小支持 10、20、50；修改筛选条件后回到第 1 页。
- 分页器支持 Tab/Enter，以及左右方向键、Home、End。
- 已覆盖经营动态、问数会话、SQL 片段、指标、知识与血缘边、看板、报告、告警、数据源、模型、用户、审计、系统统计、数据治理、Hive 和集群视图。
- 权限策略是 17×14 的编辑矩阵，不按普通记录列表切片。

### API 兼容规则

关键列表接口接受可选 `page`（从 1 开始）和 `size`（1–200），返回：

```json
{
  "items": [],
  "page": 1,
  "size": 20,
  "total": 0,
  "totalPages": 0
}
```

真实服务端分页已用于审计、质量结果、Hive 表和集群及其子列表；业务术语等其他列表可由统一前端组件对 legacy 数组本地切片。关键 API 不传 `page/size` 时保留原数组与旧 `limit` 行为，避免破坏已有调用方。越界页返回空 `items`，但保留准确 `total/totalPages`；非法页码或页大小返回 400。

## 2. 大数据集群管理

进入 **数据资产 → 集群管理**。

### 2.1 集群 CRUD

1. 点击“新增集群”，填写名称、类型、版本、环境、Owner、描述和标签。
2. 如需连接 Cloudera Manager，再填写管理 URL、账号和密码。
3. 密码使用 AES-GCM 加密保存，响应不回显；编辑时留空保留原密码。
4. 非 loopback 地址必须 HTTPS；管理 URL 不允许内嵌凭据、查询参数或片段。
5. 环境、状态和关键字筛选均在服务端执行，分页总数与筛选条件一致。

内置静态 DEMO 包含 1 个 CDH 形态集群、5 个节点、8 个服务和 20 条操作记录。`.invalid` 地址、`DEMO` 标签和说明明确表示未连接真实集群。

### 2.2 连接测试

点击集群卡片的“测试”：

- `OK`：真实 CM API v19 GET 成功。
- `CONFIG_REQUIRED`：地址/账号/密码不完整，未发起网络请求。
- `UNAVAILABLE`：网络、认证、协议或远端服务不可用；错误信息已脱敏。

测试只验证管理面只读连接，不证明 Hive JDBC、Kerberos、Ranger 或每个节点健康。

### 2.3 同步节点和服务

点击“同步”后，系统读取 CM API v19 的 hosts 与 services，再在事务中幂等替换本地快照：

- 已存在的主机名/服务名保留本地 ID；
- 重复同步不会增加重复行；
- 远端读取或解析失败时旧快照保持不变；
- 不保存可能含秘密的原始 CM 配置。

### 2.4 start / stop / restart 的安全边界

**当前版本没有真实集群变更执行器。** 三个操作永远只生成 `dryRun=true`、`status=DRY_RUN` 的审计记录，不调用 CM 状态变更 API，不改变真实服务状态；请求 `dryRun=false` 会被拒绝。即使配置了可用 CM 只读连接，行为也不会改变。

后续实现真实变更时，需要独立高风险授权、命令步骤跟踪、滚动策略、失败恢复和完整审计，不能只把当前 dry-run 改成成功状态。

## 3. 字段级数据仓库与数据湖治理

进入 **数据资产 → Hive 表与血缘 → 表详情 → 字段治理**。

### 3.1 字段治理策略

每个物理列可维护：

- 业务描述；
- `PUBLIC / INTERNAL / SENSITIVE / RESTRICTED` 敏感级别；
- 关联业务术语 `termCode`；
- Owner；
- `DRAFT / IN_REVIEW / APPROVED / REJECTED` 审核状态；
- 0–100 的质量分；
- 标签。

服务端先验证数据源、库表和物理列，再合并物理元数据与人工策略。`hasPolicy=false` 表示只是默认展示值，尚未写入人工策略。重复保存同一字段执行 upsert，不产生重复策略。

内置 50 条 DEMO 字段策略覆盖四种敏感级别。敏感标签只是治理元数据，**不会自动脱敏，也不会替代 Ranger/ABAC**。

### 3.2 列级血缘与影响分析

字段详情中可新建或删除手工列血缘，记录源列、目标列、转换类型和表达式。服务端校验：

- 两端必须是真实物理列；
- 禁止自映射、重复边和直接/多级回环；
- 更新边同样重新校验；
- 影响分析使用有界遍历，节点保留 `datasource:database.table.column` 身份。

内置 30 条 `DEMO_MANUAL` 列血缘，重跑种子不会覆盖人工编辑。当前没有 Hive Hook、Spark Listener、OpenLineage 或 SQL 自动解析采集，因此不能将 DEMO/手工血缘描述为生产自动血缘。

## 4. ADMIN 全量读写与动态权限

- 权限资源由 16 类增加为 **17 类**，动作仍为 14 种，共 **238** 个角色策略项。
- ADMIN 对全部资源和动作始终允许，不可通过权限矩阵锁死。
- 新增集群权限包括查看、创建、编辑、删除、测试、同步和管理。
- 列级写接口分别映射到 `hive.create/edit/delete`；GET 由 `hive.view` 控制。
- 前端菜单和按钮按 `/api/permissions/mine` 展示，直接 URL/API 仍由服务端 `PermissionInterceptor` fail-closed 鉴权。
- 其他角色默认最小授权：DATA_ENGINEER 可查看/同步集群，DATA_STEWARD 和 VIEWER 可查看；对象所有权与区域 RLS 继续生效。

## 5. 商业化布局与行业范式

v3 使用 sticky 页头、紧凑筛选区、统一数据密度、集群卡片、宽字段抽屉、状态 badge、响应式表格和加载/空态/错误反馈；保留暗色主题与键盘可访问性。静态资源版本升级为 `v3.0.1`，HTML/JS/CSS 继续使用 `Cache-Control: no-store`；入口及所有相对 ES Module 导入均带版本号，避免已有浏览器复用旧页面模块。

行业能力解读和差距见 [商业数据平台能力解读](COMMERCIAL_PRODUCT_REVIEW.md)。核心原则是：搜索—详情—治理—影响分析形成闭环，连接测试、快照同步和高风险变更严格分层，权限与血缘可见性一致。

## 6. 主要 API

| 功能 | 方法与路径 |
|---|---|
| 集群分页/创建 | `GET/POST /api/clusters` |
| 集群编辑/删除 | `PUT/DELETE /api/clusters/{id}` |
| 节点/服务/操作 | `GET /api/clusters/{id}/nodes|services|operations` |
| 测试/同步 | `POST /api/clusters/{id}/test|sync` |
| dry-run 操作 | `POST /api/clusters/{id}/start|stop|restart` |
| 字段列表/策略保存 | `GET /api/hive/tables/{id}/columns`、`PUT /api/hive/tables/{id}/columns/{columnName}` |
| 列血缘图/创建 | `GET/POST /api/hive/column-lineage` |
| 列血缘读改删 | `GET/PUT/DELETE /api/hive/column-lineage/{id}` |
| 列影响分析 | `GET /api/hive/column-lineage/impact` |

## 7. 尚未实现

真实 CM 变更执行、Kerberos/Ranger 策略同步、自动列血缘、动态脱敏、权限申请审批、质量调度与通知、治理工单、资产使用热度、容量预测和商业级容灾仍不在本版范围内。DEMO 数据和本地测试不等于真实 CDH/CM 集群认证。
