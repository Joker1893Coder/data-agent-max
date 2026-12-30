# 业界商业数据平台能力解读与 v3 设计映射

> 本文用于说明 Data Agent Max v3 的产品设计依据，不表示本项目已经具备商业产品的全部能力，也不构成厂商功能或兼容性认证。

## 1. 成熟产品的共同范式

### Cloudera Manager / CDH：配置、拓扑、健康与变更必须分层

企业级大数据运维不是一张“集群状态卡片”，而是管理面连接、集群配置、主机/角色拓扑、服务健康、操作记录几个不同层次。连接测试只证明管理 API 可达，元数据同步只更新本地快照，启动/停止/重启则属于高风险变更，必须有独立授权、确认、审计和真实执行器。

v3 因此把集群、节点、服务、操作拆成四类持久化对象；Cloudera Manager v19 客户端只提供只读测试与同步。当前没有真实变更执行器，所以 start/stop/restart **始终为 DRY-RUN**，不会因填写了管理地址就变成真实控制。

### Databricks Unity Catalog：列级血缘用于影响、根因和敏感数据流分析

[Unity Catalog 血缘文档](https://docs.databricks.com/aws/en/data-governance/unity-catalog/data-lineage)将列级血缘用于下游影响分析、上游根因定位、敏感数据传播追踪和跨团队依赖分析；血缘可见性还受资产权限约束。其自动采集依赖受支持的工作负载和运行时，不能从一张静态表结构推导出来。

v3 对应实现：字段治理策略、敏感级别、术语/Owner/质量分、手工列级血缘、有界影响路径、物理列存在性校验和循环拒绝。当前列血缘来源为 DEMO 或人工维护，**没有 Hive Hook、Spark Listener 或 OpenLineage 自动采集**，也不把演示关系描述为生产血缘。

### DataWorks 数据地图：搜索、详情、血缘和责任归属形成闭环

[DataWorks 数据地图概述](https://help.aliyun.com/zh/dataworks/user-guide/data-map)公开展示了元数据采集、全局检索、表/列搜索、表详情、表血缘、字段血缘、影响分析、类目和负责人等能力。商业价值不只是“能画图”，而是让用户从搜索进入资产详情，再完成理解、定位影响和后续管理。

v3 对应实现：Hive 表分页与筛选、字段详情抽屉、列级治理编辑、表级和列级血缘入口、统一分页及响应式表格。后续商业化差距包括权限申请工作流、收藏、批量责任转移、资产生命周期、使用热度和自动采集覆盖率。

### Collibra / Informatica：治理是流程与责任体系，不只是标签

[Collibra Data Governance](https://www.collibra.com/products/data-governance)和 [Informatica Data & AI Governance](https://www.informatica.com/products/data-governance.html)都把业务语义、责任、策略、质量和隐私放在统一治理语境中。对本项目最重要的启示是：术语认证、敏感分级和质量结果必须能关联到具体资产与责任人，且状态含义要清晰。

v3 已有数据域、术语认证、Owner、reviewStatus、敏感级别、字段质量分和规则评估历史。当前 certified/reviewStatus 是状态字段，不是带审批人、意见、时限和通知的完整工作流；敏感标签也不是 Ranger/动态脱敏策略。

## 2. v3 产品化改造原则

| 原则 | 落地方式 | 验收重点 |
|---|---|---|
| 大列表不能一次渲染 | 统一分页组件；关键 API 真实 COUNT/LIMIT/OFFSET | 总数、页码、页大小、过滤后回第 1 页、越界空页 |
| 状态必须可解释 | 区分 UNKNOWN、CONFIG_REQUIRED、UNAVAILABLE、OK、DRY-RUN | 失败不写成成功；模拟不改变真实状态 |
| 治理落到字段 | 物理列与治理策略合并，列血缘校验真实端点 | 非物理列、自环、回环和重复边被拒绝 |
| 管理面最小权限 | CM 只读 GET、HTTPS、超时、凭据加密、错误脱敏 | 不保存原始 CM 配置，不回显密码 |
| 权限前后端一致 | 动态菜单/按钮与服务端 fail-closed 鉴权 | ADMIN 17×14 全量权限，其他角色不能直调越权 |
| 信息密度与可读性兼顾 | 紧凑工具栏、筛选区、详情抽屉、卡片与表格分层 | 桌面、移动、暗色和键盘操作均可用 |

## 3. 明确保留的商业化差距

1. 无真实 CM 变更执行、滚动重启、命令步骤跟踪和主机 Decommission。
2. 无 Kerberos/Ranger 策略同步、动态脱敏、行列级 ABAC 和权限申请审批。
3. 无 Hive Hook、Spark/OpenLineage 自动采集，也无跨任务/Notebook/BI 消费端血缘。
4. 无质量调度、告警通知、问题工单、治理审批 SLA 和质量趋势基线。
5. 无资产使用热度、成本/容量预测、智能异常检测和自动修复。
6. 无多集群高可用控制台、SSO/SCIM、审计不可篡改存储与商业级容灾。

这些差距应在后续按真实基础设施和安全需求逐项实现，不能通过增加演示按钮或修改状态文本来替代。
