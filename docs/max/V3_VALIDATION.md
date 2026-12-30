# Data Agent Max v3 最终验证报告

> 验收日期：2026-12-30（Asia/Shanghai）。当前实例：`http://127.0.0.1:8066`。本报告区分本地 DEMO、loopback 协议测试和真实外部集群认证。

## 1. 自动化测试

| 范围 | 实际结果 | 证据 |
|---|---:|---|
| Java 后端 | **179/179 通过，0 失败、0 错误、0 跳过** | `data-agent-max-app/target/surefire-reports/` |
| 前端函数与契约 | **28/28 通过** | `src/test/ui/scripts/run-tests.mjs` |
| JavaScript 模块语法 | **26/26 通过** | `src/test/ui/scripts/check.mjs` |
| 统一测试脚本 | **All discovered backend and UI tests passed.** | `scripts/test.ps1` |
| v3 无头浏览器 | **39/39 检查通过** | `docs/max/assets/browser-v3-results.json` |
| 浏览器错误 | **0 脚本异常、0 控制台错误、0 失败业务响应** | Playwright pageerror/console/response 监听 |

最终源码已生成可执行文件 `data-agent-max-app/target/data-agent-max.jar`，启动后健康状态为 UP，JDK 为 21.0.13.1，保留 120000 订单和既有模型/权限配置。

## 2. v3 定向覆盖

- 分页参数：默认页、大小上下限、非法参数、溢出安全、多页/末页、准确过滤总数、越界空页和 legacy 数组兼容。
- 集群：CRUD、q/environment/status 筛选、集群及节点/服务/操作真实分页、密码密文与不回显、三种 dry-run、`dryRun=false` 拒绝、同步幂等和失败保留旧快照。
- CM 客户端：loopback HTTP API v19 真实 GET、Basic Auth、hosts/services 解析、HTTPS 约束、错误脱敏；没有调用任何状态变更 API。
- 列治理：物理列校验、敏感级别、质量分、重复 upsert、列血缘 CRUD、重复/自环/多级回环拒绝、双向有界影响分析和 DEMO 幂等。
- 权限：17 资源 × 14 动作、ADMIN 全允许且不可锁死、集群 endpoint、列级写 endpoint 和其他角色最小授权。
- 前端：legacy 数组与 PageResponse、页码窗口、16 视图分页、17×14 fallback、dry-run 文案和模块语法。

## 3. 实时 API 验收

使用 ADMIN 正式登录、会话和 CSRF 调用当前 8066 实例：

- `/api/permissions/mine` 返回 **238** 项，ADMIN 全部 `allowed=true`。
- 集群：1 个静态 DEMO；节点分页 `2/5`、服务 `3/8`、操作 `4/20`。
- Hive：第 2 页返回 10 条，总数 36；审计每页 5 条；质量历史第 3 页返回 20 条，总数 155。
- 列血缘图：56 个节点、30 条边，未截断。
- 创建 QA 集群后，未配置管理连接返回 `CONFIG_REQUIRED`；restart 返回 `dryRun=true`；`dryRun=false` 返回 400；QA 集群及其操作已删除清理。
- UI 另行创建并删除 `qa-browser-cluster`，没有遗留测试集群。

## 4. 浏览器验收摘要

39 项检查包括：

1. overview、chat、sql、metrics、knowledge、dashboards、reports、alerts、datasources、models、users、audit、system、governance、hive、clusters **16 个列表视图**均实际渲染统一分页。
2. 五角色和 238 个权限复选框可见。
3. DEMO 标识、始终 DRY-RUN 提示、5 节点、8 服务、20 操作及操作历史第二页均正确。
4. ADMIN 通过 UI 创建/删除集群，表单标签字符串契约正确。
5. 空集群列表显示 0 条，点击第 1 页不会请求第 0 页。
6. Hive 第一/第二页、既有字段策略编辑保存、敏感级别和质量分均可用。
7. 质量历史总数大于 150，第二页返回 20 条。
8. 390px 移动布局无页面级横向溢出。

截图：

- [权限矩阵](assets/v3-01-permission-matrix.png)
- [集群操作与分页](assets/v3-02-cluster-operations.png)
- [字段级治理](assets/v3-03-column-governance.png)
- [移动端集群布局](assets/v3-04-mobile-clusters.png)

## 5. 数据与 DEMO 边界

- 静态 DEMO：1 集群、5 节点、8 服务、20 条全 dry-run 操作；`.invalid` 地址不会作为真实连接成功证据。
- Hive：36 张 DEMO 表、76 条表级血缘；字段治理包含 50 条初始 DEMO 策略和 30 条 DEMO_MANUAL 列血缘。
- 验收只保存了既有字段策略，没有增加额外 QA 策略；重复种子保留人工编辑。
- 未提供真实 Cloudera Manager 主机与凭据，因此**没有真实外部 CM/CDH 集群认证**。loopback 协议测试和 DEMO 页面不能替代实网验收。
- start/stop/restart 永远只记录操作意图，不表示真实服务状态变化。

## 6. 文档与安全检查

- 使用指南：[V3_GUIDE.md](V3_GUIDE.md)。
- 行业解读：[COMMERCIAL_PRODUCT_REVIEW.md](COMMERCIAL_PRODUCT_REVIEW.md)。
- 契约：[V3_CONTRACT.md](V3_CONTRACT.md)。
- README、项目指南、演示指南和源码教学指南均已加入 v3 导航。
- 项目源码与文档扫描未发现用户提供的 Kimi/MiniMax 明文 Key。
- 静态资源版本为 `v3.0.1`，HTML/JS/CSS 使用 `Cache-Control: no-store`，所有相对 ES Module 导入均带版本号；已在已有 Chrome 会话中实测审计列表从旧版 100 条升级为分页，并切换到第 11–20 条、2/74 页。

## 7. 未覆盖能力

真实 CM 变更执行、外部 CDH/CM 实网、Kerberos/Ranger、自动列血缘、动态脱敏、审批工作流、质量调度通知、资产生命周期与使用热度不在本版验证范围内。详细差距和后续商业化原则见行业解读文档。
