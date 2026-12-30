# Data Agent Max v2 功能与运维指南

> 本版新增动态权限、CDH6/Hive 元数据与表级血缘、数据域/术语/质量治理、OpenAI 与 Anthropic 双模型协议，以及更强的语义 Text-to-SQL。运行地址仍为当前实例 `http://127.0.0.1:8066`。

## 1. 五类角色与动态权限

| 角色 | 默认工作台 | 默认关键权限 |
|---|---|---|
| ADMIN | 全部 | 用户、模型、数据源、权限矩阵、审计；不可被改坏或锁死 |
| ANALYST | 分析 | SQL、指标、知识、看板、报告、部分 Hive/治理编辑 |
| VIEWER | 只读 | 概览、只读问数、共享内容、自己的会话与导出；区域 RLS 继续生效 |
| DATA_ENGINEER | 数据工程 | SQL、Hive 表/血缘、元数据同步、影响分析 |
| DATA_STEWARD | 数据治理 | 数据域、术语、质量规则、质量评估与必要的 Hive 查看 |

开发演示账号：`admin/Admin@123`、`analyst/Analyst@123`、`viewer/Viewer@123`、`engineer/Engineer@123`、`steward/Steward@123`。生产配置会拒绝默认密码，不能将这些账号用于生产。

### 配置步骤

1. ADMIN 进入“系统管理 → 权限策略”。
2. 切换角色，在 16 类资源 × 14 种动作的矩阵中勾选。
3. 点击“保存策略”。后端逐项执行 `PUT /api/permissions/{role}/{resource}/{action}`，下一次请求即生效并写入审计。
4. “恢复默认”重置该角色，不能修改 ADMIN。
5. 当前用户导航和按钮来自 `GET /api/permissions/mine`；直接 URL、直接 API 仍由 `PermissionInterceptor` 服务端鉴权。对象所有权和区域 RLS 不因授权而消失。

## 2. CDH6 Hive 数据源

### 添加真实连接

1. 进入“数据源 → 添加数据源”，类型选择 `HIVE`。
2. JDBC 示例：`jdbc:hive2://cdh-host.example.com:10000/default`。
3. 用户名和密码分别填写，密码使用 AES-GCM 保存，不能拼入 URL。
4. 可选参数仅允许 `ssl`、`transportMode`、`httpPath`、`principal`、`auth`、`sasl.qop` 的白名单组合；Kerberos 还需集群侧 keytab/票据环境。
5. 点击“测试连接”。测试使用真实 `java.sql.Driver`、调用方超时和异常脱敏，不会把错误地址显示为成功。
6. 进入“Hive 表与血缘”选择该数据源，点击“同步元数据”。系统通过 DatabaseMetaData 与受限 `DESCRIBE FORMATTED` 导入表、字段、分区与存储信息，事务替换快照，人工描述保留。

**当前未提供真实 CDH 主机与凭据，因此没有实集群认证。** 内置 `.invalid` 数据源仅含 36 张演示表与 76 条演示边，页面明确标记 DEMO，不发起网络请求。

### 表解读与血缘

- 表详情：字段、类型、分区、存储、行数/大小（如集群提供）、人工描述、质量建议。
- “AI 解读”：使用当前模型生成摘要、粒度、关联与质量建议；模型不可用则明确显示 `LOCAL_FALLBACK` 的确定性结果，不伪装成远端生成。
- 血缘：支持创建/编辑/删除表级有向边，记录 `sourceDatabase.sourceTable → targetDatabase.targetTable`、转换类型、SQL 和置信度。
- 影响分析：UPSTREAM/DOWNSTREAM 双向有界遍历，防自环/回环；历史脏数据存在环也会终止。
- 边界：当前是手工/DEMO/同步元数据表级血缘，不是 Hive Hook、OpenLineage 或完整列级自动血缘。

## 3. 数据治理

### 数据域与术语

- 数据域包含 code、名称、负责人、描述、关键级别（LOW/NORMAL/HIGH/CRITICAL）。
- 术语包含 termCode、名称、定义、同义词、物理映射、owner 与 certified。认证只表示定义审核标记，不是完整审批流，也不保证数据正确。
- 删除数据域前必须迁移或删除关联术语。

### 五类质量模板

| 类型 | expression 示例 | thresholdValue | 结果语义 |
|---|---|---|---|
| NULL_RATIO | `column=customer_id` | 最大空值率百分比（0–100） | `100 × NULL行 / 总行数`；空表为 ERROR |
| DUPLICATE_KEY | `column=order_no` | 允许的重复组数 | 按业务键分组计数，不执行任意 SQL |
| NEGATIVE_AMOUNT | `column=net_amount` | 允许负数记录数 | 统计负数金额记录 |
| FRESHNESS | `column=order_date&maxHours=720` | 最大延迟小时数 | 以业务时间最大值计算水位线；无时间值为 ERROR |
| ROW_COUNT | `minRows=1` | 最小记录行数 | 检查表记录数是否达到阈值 |

`maxDays` 旧参数仍兼容，但新页面与文档统一使用 `maxHours`。规则只映射已登记资产与字段，阈值由 JDBC 参数绑定，不能注入 SQL。每次评估保存 PASS/FAIL/ERROR、实际值、阈值、消息和耗时；通过率仅以 PASS+FAIL 为分母，ERROR 与 NOT_RUN 单独显示，不冒充通过。

## 4. 模型配置与真实测试

### Kimi Coding

- provider：`kimi`
- model：`k3-pro`
- baseUrl：`https://api.kimi.com/coding/`
- protocol：`ANTHROPIC`

### MiniMax

- provider：`minimax`
- model：`MiniMax-M4`
- baseUrl：`https://api.minimaxi.com/anthropic`
- protocol：`ANTHROPIC`

客户端请求 `<baseUrl>/v1/messages`，同时兼容 `x-api-key` 与 Bearer 认证，携带 `anthropic-version: 2023-06-01`，解析文本块。OpenAI-compatible 继续走 `/chat/completions`。`maxTokens` 只限制输出，系统 Prompt 另有 24000 字符预算。密钥只通过管理员 API/模型中心加密保存，不写入 `.env`、源码、文档或截图。

也可使用 [configure-model.ps1](../../scripts/configure-model.ps1)，先设置对应环境变量再执行；脚本不打印密钥。

### 本次真实结果

- Kimi Coding k3-pro：配置保存成功，在线测试返回 **429（限流/额度状态）**，未获得有效模型答案。
- MiniMax M4：配置保存成功，在线测试返回 **402（额度/付费状态）**，未获得有效模型答案。
- 因两项均未通过在线测试，默认模型已恢复为本地确定性分析。处理额度后可重新在模型中心测试并手动设为默认，不能把本次结果写成厂商认证成功。

## 5. Text-to-SQL 改进

- 语义同义词、指标/维度/时间/排序/TopN 规划，月趋势、同比、环比、折扣、复购、毛利率、目标与营销效率。
- 明细粒度与 `COUNT DISTINCT` 避免 JOIN 扇出重复计数；显式日期左闭右开；缺基期返回 NULL，不伪造同比/环比。
- Prompt 按词法相关选择指标与已验证示例，限制候选与字符预算；只有一次有界远程纠错。
- 未知、超域或写操作返回安全空结果说明，不再无条件给不相关销售汇总。
- 35 个本地金标用例实际执行 H2 并比较数值、粒度、列与行数；本地结果不等于远端模型或 Hive 方言认证。

## 6. 当前不支持项

- 无真实 CDH 实网认证、无 Hive Hook/OpenLineage 自动列级血缘、无术语审批工作流、无敏感标签自动脱敏。
- 无自定义角色/用户组/ABAC（当前是五固定角色的资源动作矩阵），无 SSO/SCIM。
- 质量规则没有调度与通知 Worker；没有外部 Schema/任意方言 Text-to-SQL 认证。
- 参考成熟产品只借鉴其治理与语义范式，不表示与 DataHub、OpenMetadata、Atlas、FineBI 全量能力等同。
