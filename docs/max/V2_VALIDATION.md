# Data Agent Max v2 最终验证报告

> 验收日期：2026-12-29（Asia/Shanghai）。本报告只记录实际执行结果，不把演示元数据、模拟协议或厂商端点状态当作实网认证。

## 1. 自动化结果

| 范围 | 实际结果 | 证据 |
|---|---:|---|
| Java 后端 | **159/159 通过，0 失败、0 错误、0 跳过** | `data-agent-max-app/target/surefire-reports/` |
| Text-to-SQL 金标 | **35/35 通过** | H2 实际执行并比较数值、粒度、列与行数 |
| 动态权限定向 | **30/30 通过** | 五角色、grant/revoke/reset、ADMIN 防锁死、owner/RLS、全 endpoint 映射 |
| Hive 定向 | **15/15 通过** | URL 攻击、JDBC 假 Driver、元数据、AI 回退、血缘/环检测/影响路径 |
| 数据治理 | **4/4 通过** | 五类模板、CRUD、恶意表达式、空表 ERROR 与通过率分母 |
| 前端函数 | **21/21 通过** | 权限、Hive 布局、质量模板、协议、图表、CSV |
| 前端模块语法 | **24/24 通过** | 全部静态 JavaScript 模块 |
| v2 无头浏览器 | **12/12 检查通过** | 权限矩阵、Hive 解读/血缘、质量历史、模型中心 |
| 浏览器错误 | **0 脚本异常、0 控制台错误、0 失败业务响应** | `pageerror`、console error、HTTP >=400（初始 `/auth/me` 与 favicon 除外） |

完整 Maven `verify` 同时生成可执行 `data-agent-max-app/target/data-agent-max.jar`。当前服务在 `http://127.0.0.1:8066` 运行，健康状态为 UP，Java 为 21.0.13.1。

## 2. 实际运行数据

- 原有：120000 订单、419692 明细、3600 客户、720 商品、17544 日指标。
- 权限：五角色、16 资源、14 动作，共 224 项角色策略；默认角色数据可重置。
- Hive：36 张明确标记 DEMO 的表、76 条表级无环血缘。
- 治理：8 个数据域、80 个业务术语、50 条质量规则、150+ 历史结果。
- 模型：本地 + DeepSeek + Kimi/Moonshot + Kimi Coding + MiniMax + Qwen + OpenAI 配置卡片，密钥不回显。

## 3. 可写 API 验收

实际创建并清理了 `qa_domain`、`qa_term` 和 `FRESHNESS` 规则：

- `criticality=NORMAL`、`severity=WARN`、`column=order_date&maxHours=720` 均被接受。
- 单规则评估返回 `evaluated=1`、`errors=0`。
- 将 `VIEWER/hive/view` 改为 false 后，Hive API 返回 403；恢复 true 后重新可访问。
- 测试对象已删除，权限已恢复，没有留下伪造通过结果。

## 4. 浏览器验收

通过的检查包括：

1. ADMIN 正常登录。
2. 权限矩阵五角色、16×14=224 个动作项。
3. Hive 页面真实显示 36 张表。
4. 表解读包含摘要与质量建议。
5. 血缘图包含真实节点。
6. 治理页面显示 50 条质量规则。
7. 清除单规则筛选后，历史结果超过 150 条（最终实测 155 条）。
8. 模型中心包含 k3-pro 与 MiniMax-M4。
9. 本地模型保持默认，故障模型没有冒充成功。
10. 无浏览器脚本异常。
11. 无控制台错误。
12. 无失败业务响应。

截图：

- [权限矩阵](assets/v2-01-permission-matrix.png)
- [Hive 表解读](assets/v2-02-hive-table-interpretation.png)
- [治理质量历史](assets/v2-03-governance-quality.png)
- [双协议模型中心](assets/v2-04-model-protocols.png)

机器可读结果：[browser-v2-results.json](assets/browser-v2-results.json)。

## 5. 真实模型端点结果

- **Kimi Coding k3-pro**：配置已加密保存，实际请求返回 **429（限流/额度状态）**，未获得有效答案。
- **MiniMax M4**：配置已加密保存，实际请求返回 **402（额度/付费状态）**，未获得有效答案。
- 两项均未通过在线测试，默认已恢复为本地确定性分析。处理额度后可重新在模型中心测试并手动设为默认。
- 协议、URL、鉴权头和加密配置链路已验证，但**不能写成厂商认证成功或远端 Text-to-SQL 准确率达标**。

## 6. 明确边界

- 当前没有真实 CDH 主机与凭据，未做 CDH 实网认证；`.invalid` 数据源只是 DEMO 元数据。
- 当前是表级手工/DEMO 血缘，不是 Hive Hook/OpenLineage 自动完整列级血缘。
- 五固定角色资源动作矩阵不等于自定义角色、用户组或 ABAC。
- 术语 certified 是审核标记，不是审批工作流；敏感标签不等于强制脱敏。
- 质量 ERROR 和 NOT_RUN 不计入通过率；本地金标不等于远端模型或 Hive 方言准确率。
- EMAIL/WEBHOOK 外发、质量定时调度、完整 StateGraph/RAG/Python/MCP 不在本版新增范围内。
