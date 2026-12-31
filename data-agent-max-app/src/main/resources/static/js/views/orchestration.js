import { badge, bindRetry, confirmDialog, dataTable, emptyState, field, openModal, pageHeader, skeletonPage, toast } from '../core/components.js?v=5.0.0';
import { icon } from '../core/icons.js?v=5.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=5.0.0';
import { can } from '../core/permissions.js?v=5.0.0';
import { escapeHtml, formatDate, formatNumber } from '../core/utils.js?v=5.0.0';
import { jsonDetails } from './v4-common.js?v=5.0.0';
import { dagLayout, downstreamTaskIds, listFrom, normalizeDag, notifyOperation, parseJsonField, renderV5Labels, v5StatusBadge } from './v5-common.js?v=5.0.0';

const LIFECYCLE = Object.freeze([
  { id: 'publish', label: '发布', permission: 'manage' }, { id: 'enable', label: '启用', permission: 'activate' },
  { id: 'disable', label: '停用', permission: 'activate' }, { id: 'retry', label: '重试工作流', permission: 'execute' },
  { id: 'offline', label: '下线', permission: 'manage' },
]);
const DETAIL_TABS = Object.freeze([{ id: 'dag', label: 'DAG 与任务' }, { id: 'runs', label: '运行历史' }, { id: 'operations', label: '操作审计' }, { id: 'lineage', label: '任务血缘' }]);

export async function renderOrchestration(ctx) {
  const { root, api, state } = ctx;
  let mainTab = 'workflows';
  let detailTab = 'dag';
  let selectedId = window.location.hash.split('/')[2] || '';
  let workflow = null;
  let lineage = {};
  let retryResult = null;
  let planResult = null;
  const pages = Object.fromEntries(['workflows', 'connections', 'tasks', 'dependencies', 'runs', 'operations', 'lineage'].map((name) => [name, normalizePage([], { size: name === 'workflows' || name === 'connections' ? 10 : 5 })]));
  const permissions = Object.fromEntries(['create', 'edit', 'delete', 'execute', 'manage', 'activate', 'sync', 'test'].map((action) => [action, can(state, `orchestration.${action}`)]));
  root.innerHTML = skeletonPage(4);

  async function loadConnections() {
    const payload = await api.get('/orchestration/connections', { page: pages.connections.page, size: pages.connections.size });
    pages.connections = normalizePage(payload, { ...pages.connections, keys: ['connections'] });
  }

  async function loadWorkflows() {
    const payload = await api.get('/orchestration/workflows', { page: pages.workflows.page, size: pages.workflows.size });
    pages.workflows = normalizePage(payload, { ...pages.workflows, keys: ['workflows'] });
    if (!pages.workflows.items.some((item) => String(item.id) === String(selectedId))) selectedId = pages.workflows.items[0]?.id || '';
    if (selectedId) await loadWorkflowDetail(false); else workflow = null;
  }

  async function loadWorkflowDetail(redraw = true) {
    const payload = await api.get(`/orchestration/workflows/${encodeURIComponent(selectedId)}`);
    workflow = normalizeDag(payload);
    for (const name of ['tasks', 'dependencies']) pages[name] = normalizePage(workflow[name], { ...pages[name], page: 1 });
    pages.operations = normalizePage(listFrom(payload, ['operations', 'workflowOperations']), { ...pages.operations, page: 1 });
    if (detailTab === 'runs') await loadRuns(false);
    if (detailTab === 'lineage') await loadLineage(false);
    if (redraw) render();
  }

  async function loadRuns(redraw = true) {
    if (!selectedId) return;
    const payload = await api.get(`/orchestration/workflows/${encodeURIComponent(selectedId)}/runs`, { page: pages.runs.page, size: pages.runs.size });
    pages.runs = normalizePage(payload, { ...pages.runs, keys: ['runs'] });
    if (redraw) render();
  }

  async function loadLineage(redraw = true) {
    if (!selectedId) return;
    lineage = await api.get(`/orchestration/workflows/${encodeURIComponent(selectedId)}/lineage`) || {};
    pages.lineage = normalizePage(listFrom(lineage, ['edges', 'dependencies', 'links']), { ...pages.lineage, page: 1 });
    if (redraw) render();
  }

  async function load() {
    try { if (mainTab === 'connections') await loadConnections(); else await loadWorkflows(); render(); }
    catch (error) { bindRetry(root, error, load); }
  }

  function render() {
    const actions = mainTab === 'connections'
      ? (permissions.create ? `<button class="btn btn--primary" id="create-connection">${icon('plus', 16)}新增连接</button>` : '')
      : `${workflow && permissions.execute ? `<button class="btn btn--secondary" id="intelligent-plan">${icon('sparkles', 16)}智能 Plan</button>` : ''}${permissions.create ? `<button class="btn btn--primary" id="create-workflow">${icon('plus', 16)}新建工作流</button>` : ''}`;
    root.innerHTML = `${pageHeader('任务编排与血缘', '统一维护 Airflow / DolphinScheduler 连接、持久化 DAG、运行生命周期、拓扑下游重试和只读 SQL 元数据血缘。', actions, 'ORCHESTRATION · REMOTE STATE REQUIRES PROOF')}
      <div class="notice">${icon('info', 17)}<span>外部连接只允许真实只读测试/同步；DEMO、未配置和 UNSUPPORTED_REMOTE_OPERATION 不会显示远端成功。智能 Plan 仅生成待评审草稿。</span><a href="#/skills">技能调度</a><a href="#/agent">Agent 分析 →</a></div>
      <div class="tabs governance-tabs" role="tablist" aria-label="编排主视图"><button class="tab ${mainTab === 'workflows' ? 'is-active' : ''}" data-orchestration-main="workflows">${icon('lineage', 15)}工作流与 DAG</button><button class="tab ${mainTab === 'connections' ? 'is-active' : ''}" data-orchestration-main="connections">${icon('database', 15)}外部连接</button></div>
      <div id="orchestration-workspace">${mainTab === 'connections' ? renderConnections() : renderWorkflows()}</div>`;
    for (const name of Object.keys(pages)) bindPagination(root, pages[name], async ({ page, size }) => {
      pages[name] = { ...pages[name], page, size };
      if (name === 'connections') await loadConnections();
      else if (name === 'workflows') await loadWorkflows();
      else if (name === 'runs') await loadRuns(false);
      else if (name === 'lineage') await loadLineage(false);
      else {
        const source = name === 'operations' ? listFrom(workflow, ['operations', 'workflowOperations']) : workflow?.[name] || [];
        pages[name] = normalizePage(source, { page, size });
      }
      render();
    }, `orchestration-${name}`);
    root.querySelectorAll('[data-orchestration-main]').forEach((button) => button.addEventListener('click', async () => { mainTab = button.dataset.orchestrationMain; await load(); }));
    root.querySelectorAll('[data-orchestration-tab]').forEach((button) => button.addEventListener('click', async () => {
      detailTab = button.dataset.orchestrationTab; render();
      try { if (detailTab === 'runs') await loadRuns(); if (detailTab === 'lineage') await loadLineage(); } catch (error) { toast(error.message, 'danger'); }
    }));
    root.querySelector('#create-connection')?.addEventListener('click', () => openConnectionEditor());
    root.querySelector('#create-workflow')?.addEventListener('click', () => openWorkflowEditor());
    root.querySelector('#create-task')?.addEventListener('click', () => openTaskEditor());
    root.querySelector('#create-dependency')?.addEventListener('click', openDependencyEditor);
    root.querySelector('#intelligent-plan')?.addEventListener('click', openPlanEditor);
    root.querySelectorAll('[data-lifecycle]').forEach((button) => button.addEventListener('click', () => lifecycle(button.dataset.lifecycle)));
  }

  function renderConnections() {
    return `<section class="panel"><div class="panel__header"><div><h2>调度器连接</h2><p>令牌只写不读 · 禁止重定向 · 有界超时 · 非回环 HTTPS</p></div></div>${dataTable({ rows: pages.connections.items, empty: '暂无调度器连接', columns: [
      { label: '连接', value: (item) => `<strong>${escapeHtml(item.name)}</strong><small class="cell-subtitle">${escapeHtml(item.connectorType || item.tool || item.type || 'AIRFLOW')}</small>`, html: true },
      { label: '端点', value: (item) => item.baseUrl || item.endpointUrl || '未配置' },
      { label: '状态', value: (item) => `${v5StatusBadge(item.status || (item.enabled ? 'ENABLED' : 'DISABLED'))}${renderV5Labels(item)}`, html: true },
      { label: '凭据', value: () => '<span class="text-muted">•••••••• · write-only</span>', html: true },
      { label: '最近验证', value: (item) => `${escapeHtml(item.lastCheckStatus || '未验证')}<small class="cell-subtitle">${escapeHtml(formatDate(item.lastCheckAt))}</small>`, html: true },
      { label: '操作', align: 'right', value: (item) => `<div class="actions">${permissions.test ? `<button class="btn btn--ghost btn--sm" data-test-connection="${escapeHtml(item.id)}">只读测试</button>` : ''}${permissions.sync ? `<button class="btn btn--secondary btn--sm" data-sync-connection="${escapeHtml(item.id)}">只读同步</button>` : ''}${permissions.edit ? `<button class="btn btn--ghost btn--sm" data-edit-connection="${escapeHtml(item.id)}">${icon('edit', 12)}</button>` : ''}${permissions.delete ? `<button class="btn btn--danger-ghost btn--sm" data-delete-connection="${escapeHtml(item.id)}">${icon('trash', 12)}</button>` : ''}</div>`, html: true },
    ] })}${pagination(pages.connections, { label: '调度器连接分页', name: 'orchestration-connections' })}</section>`;
  }

  function renderWorkflows() {
    return `<div class="v4-split v4-split--wide"><section class="panel v4-master"><div class="panel__header"><div><h2>工作流</h2><p>持久化 DAG · 生命周期与运行相互独立</p></div></div>${dataTable({ rows: pages.workflows.items, empty: '暂无工作流', columns: [
      { label: '工作流', value: (item) => `<button class="table-name-link" data-select-workflow="${escapeHtml(item.id)}"><strong>${escapeHtml(item.name)}</strong><code>${escapeHtml(item.code || item.id)}</code></button>`, html: true },
      { label: '状态', value: (item) => `${v5StatusBadge(item.status || (item.enabled ? 'ENABLED' : 'DRAFT'))}${renderV5Labels(item)}`, html: true },
      { label: '调度', value: (item) => item.scheduleCron || item.cronExpression || '手动' },
      { label: '任务', value: (item) => formatNumber(item.taskCount) },
      { label: '操作', align: 'right', value: (item) => `<div class="actions">${permissions.edit ? `<button class="btn btn--ghost btn--sm" data-edit-workflow="${escapeHtml(item.id)}">${icon('edit', 12)}</button>` : ''}${permissions.delete ? `<button class="btn btn--danger-ghost btn--sm" data-delete-workflow="${escapeHtml(item.id)}">${icon('trash', 12)}</button>` : ''}</div>`, html: true },
    ] })}${pagination(pages.workflows, { label: '工作流分页', name: 'orchestration-workflows' })}</section><section class="panel v4-detail">${renderWorkflowDetail()}</section></div>`;
  }

  function renderWorkflowDetail() {
    if (!workflow) return emptyState('选择工作流', '查看 DAG、运行历史、操作审计与任务血缘');
    return `<div class="panel__header"><div><div class="cluster">${v5StatusBadge(workflow.status || 'DRAFT')}${renderV5Labels(workflow)}</div><h2 class="mt-16">${escapeHtml(workflow.name)}</h2><p>${escapeHtml(workflow.code || '')} · ${escapeHtml(workflow.connectorType || workflow.connectionName || '本地编排')}</p></div></div><div class="panel__body">
      <div class="v5-action-row">${LIFECYCLE.filter((action) => permissions[action.permission]).map((action) => `<button class="btn btn--ghost btn--sm" data-lifecycle="${action.id}">${action.label}</button>`).join('')}</div>
      <div class="tabs governance-tabs" role="tablist" aria-label="工作流详情">${DETAIL_TABS.map((tab) => `<button class="tab ${detailTab === tab.id ? 'is-active' : ''}" data-orchestration-tab="${tab.id}">${tab.label}</button>`).join('')}</div>
      ${detailTab === 'dag' ? renderDag() : detailTab === 'runs' ? renderRuns() : detailTab === 'operations' ? renderOperations() : renderLineage()}</div>`;
  }

  function renderDag() {
    const graph = dagLayout(workflow.tasks, workflow.dependencies);
    return `${graph.cycle ? `<div class="notice notice--danger">${icon('alert', 16)}当前 DAG 存在环：${escapeHtml(graph.cyclicTaskIds.join(', '))}。请删除循环依赖后再发布。</div>` : ''}
      <div class="v5-action-row">${permissions.create ? `<button class="btn btn--secondary btn--sm" id="create-task">${icon('plus', 12)}新增任务</button><button class="btn btn--secondary btn--sm" id="create-dependency" ${workflow.tasks.length < 2 ? 'disabled' : ''}>${icon('lineage', 12)}新增依赖</button>` : ''}</div>
      <div class="v5-dag" aria-label="工作流 DAG 图">${graph.layers.map((layer, index) => `<div class="v5-dag-layer"><span>STAGE ${index + 1}</span>${layer.map((task) => `<article class="v5-dag-node"><div><strong>${escapeHtml(task.name)}</strong>${v5StatusBadge(task.status)}</div><code>${escapeHtml(task.taskKey)}</code><small>${escapeHtml(task.taskType || 'SQL')} · ${task.config?.executed === true ? '已执行' : '定义 / 元数据'}</small>${permissions.execute ? `<button class="btn btn--ghost btn--sm" data-retry-downstream="${escapeHtml(task.id)}">${icon('refresh', 12)}重试下游</button>` : ''}</article>`).join('')}</div>`).join('') || emptyState('暂无 DAG 节点', '新增任务并连接依赖后生成拓扑分层')}</div>
      ${graph.cycle ? `<div class="v5-dag-cycle">环内节点：${graph.cyclicTaskIds.map((id) => `<code>${escapeHtml(id)}</code>`).join('')}</div>` : ''}
      ${retryResult ? `<section class="v5-result-card"><h3>实际下游重试结果</h3>${renderV5Labels(retryResult)}${jsonDetails(retryResult, '服务端返回的拓扑影响任务、新 run 与审计证据', true)}</section>` : ''}${planResult ? `<section class="v5-result-card"><h3>智能 Plan · 待评审，未发布</h3>${renderV5Labels(planResult)}${jsonDetails(planResult, '分阶段节点、依赖与假设', true)}</section>` : ''}
      <div class="v5-section-title"><h3>任务定义</h3><span>解析血缘不会执行任务 SQL</span></div>${dataTable({ rows: pages.tasks.items, empty: '暂无任务', compact: true, columns: [
        { label: '任务', value: (item) => `<strong>${escapeHtml(item.name)}</strong><code>${escapeHtml(item.taskKey)}</code>`, html: true },
        { label: '类型 / 状态', value: (item) => `${badge(item.taskType || 'SQL', 'brand')}${v5StatusBadge(item.status)}`, html: true },
        { label: '下游', value: (item) => downstreamTaskIds(item.id, workflow.tasks, workflow.dependencies).length },
        { label: '操作', align: 'right', value: (item) => `<div class="actions">${permissions.execute ? `<button class="btn btn--ghost btn--sm" data-retry-downstream="${escapeHtml(item.id)}">下游重试</button>` : ''}${permissions.edit ? `<button class="btn btn--ghost btn--sm" data-edit-task="${escapeHtml(item.id)}">${icon('edit', 12)}</button>` : ''}${permissions.delete ? `<button class="btn btn--danger-ghost btn--sm" data-delete-task="${escapeHtml(item.id)}">${icon('trash', 12)}</button>` : ''}</div>`, html: true },
      ] })}${pagination(pages.tasks, { label: '工作流任务分页', name: 'orchestration-tasks' })}
      <div class="v5-section-title"><h3>依赖连接</h3><span>重复边与环由服务端拒绝</span></div>${dataTable({ rows: pages.dependencies.items, empty: '暂无依赖', compact: true, columns: [
        { label: '上游', value: (item) => taskName(item.upstreamTaskId) }, { label: '下游', value: (item) => taskName(item.downstreamTaskId) },
        { label: '类型', value: (item) => item.dependencyType || item.type || 'SUCCESS' },
        { label: '操作', align: 'right', value: (item) => permissions.delete ? `<button class="btn btn--danger-ghost btn--sm" data-delete-dependency="${escapeHtml(item.id)}">${icon('trash', 12)}</button>` : '—', html: true },
      ] })}${pagination(pages.dependencies, { label: '工作流依赖分页', name: 'orchestration-dependencies' })}`;
  }

  function taskName(id) { return workflow?.tasks.find((task) => String(task.id) === String(id))?.name || `未知任务 ${id}`; }

  function renderRuns() {
    return `${dataTable({ rows: pages.runs.items, empty: '暂无运行历史', columns: [
      { label: 'Run', value: (item) => `<strong>#${escapeHtml(item.id)}</strong><small class="cell-subtitle">${escapeHtml(item.triggerType || 'MANUAL')}</small>`, html: true },
      { label: '状态', value: (item) => `${v5StatusBadge(item.status)}${renderV5Labels(item)}`, html: true },
      { label: '开始 / 结束', value: (item) => `${escapeHtml(formatDate(item.startedAt))}<small class="cell-subtitle">${escapeHtml(formatDate(item.finishedAt))}</small>`, html: true },
      { label: '触发人', value: (item) => item.triggerUser || item.createdBy || '—' },
      { label: '结果 / 错误', value: (item) => item.summary || item.errorMessage || '—' },
    ] })}${pagination(pages.runs, { label: '工作流运行分页', name: 'orchestration-runs' })}<p class="table-note">下游重试创建新 run，旧运行和失败证据始终保留。</p>`;
  }

  function renderOperations() {
    return `${dataTable({ rows: pages.operations.items, empty: '暂无操作审计', columns: [
      { label: '操作', value: (item) => item.operationType || item.action || '—' }, { label: '状态', value: (item) => `${v5StatusBadge(item.status)}${renderV5Labels(item)}`, html: true },
      { label: '操作人', value: (item) => item.operator || item.createdBy || '—' }, { label: '时间', value: (item) => formatDate(item.createdAt), nowrap: true },
      { label: '远端证据', value: (item) => item.httpStatus || item.responseCode || item.remoteStatus || '未确认远端' },
      { label: '详情', value: (item) => item.message || item.detail || '—' },
    ] })}${pagination(pages.operations, { label: '工作流操作分页', name: 'orchestration-operations' })}`;
  }

  function renderLineage() {
    return `<div class="notice">${icon('info', 16)}仅解析 QueryGuard 接受的 SQL 元数据，血缘解析阶段不执行任何任务 SQL。</div>${dataTable({ rows: pages.lineage.items, empty: '暂无任务血缘边', columns: [
      { label: '上游', value: (item) => item.sourceName || item.source || item.upstreamTaskId || '—' },
      { label: '下游', value: (item) => item.targetName || item.target || item.downstreamTaskId || '—' },
      { label: '类型', value: (item) => item.relationType || item.type || 'DATA_LINEAGE' },
    ] })}${pagination(pages.lineage, { label: '任务血缘分页', name: 'orchestration-lineage' })}${jsonDetails(lineage, '完整节点、SQL 元数据与血缘证据')}`;
  }

  function openConnectionEditor(existing = null) {
    openModal({
      title: existing ? '编辑调度器连接' : '新增调度器连接', description: '凭据只写不读；保存配置不代表真实远端连接已验证。', size: 'lg', submitText: '保存连接配置',
      content: `<div class="form-grid">${field('name', '连接名称', { value: existing?.name, required: true })}${field('tool', '连接器', { options: ['AIRFLOW', 'DOLPHINSCHEDULER'], value: existing?.connectorType || existing?.type || 'AIRFLOW', required: true })}<div class="span-2">${field('baseUrl', '调度器 Base URL', { type: 'url', value: existing?.baseUrl || existing?.endpointUrl, placeholder: 'https://airflow.example.com', help: '禁止重定向；非回环地址必须 HTTPS' })}</div>${field('authType', '认证方式', { options: ['BASIC', 'BEARER'], value: existing?.authType || 'BASIC', required: true })}${field('username', '用户名', { value: existing?.username, autocomplete: 'off' })}${field('secret', '密码 / Token（只写不读）', { type: 'password', autocomplete: 'new-password', help: '编辑时留空表示保留原凭据' })}<label class="checkbox-field"><input type="checkbox" name="enabled" ${existing?.enabled !== false ? 'checked' : ''}><span><strong>启用连接配置</strong><small>不代表已验证远端可用</small></span></label></div>`,
      onSubmit: async (data, form, close) => { const values = Object.fromEntries(data.entries()); values.enabled = form.querySelector('[name="enabled"]').checked; if (!values.secret) delete values.secret; const payload = existing ? await api.put(`/orchestration/connections/${encodeURIComponent(existing.id)}`, values) : await api.post('/orchestration/connections', values); close(); notifyOperation(payload, { successMessage: '连接配置已保存，尚未宣称远端连接成功' }); await loadConnections(); render(); },
    });
  }

  function openWorkflowEditor(existing = null) {
    openModal({
      title: existing ? '编辑工作流' : '新建工作流', description: '工作流保存后仍是草稿；发布和远端同步是独立、可审计操作。', submitText: '保存工作流',
      content: `<div class="form-grid">${field('name', '工作流名称', { value: existing?.name, required: true })}${field('code', '工作流编码', { value: existing?.code, required: true })}${field('connectionId', '连接 ID（可选）', { value: existing?.connectionId })}${field('domainCode', '业务域', { value: existing?.domainCode || 'GLOBAL', required: true })}${field('scheduleCron', '调度 Cron', { value: existing?.scheduleCron || existing?.cronExpression, placeholder: '0 0 2 * * ?' })}${field('description', '描述', { value: existing?.description })}</div>`,
      onSubmit: async (data, _form, close) => { const values = Object.fromEntries(data.entries()); const payload = existing ? await api.put(`/orchestration/workflows/${encodeURIComponent(existing.id)}`, values) : await api.post('/orchestration/workflows', values); close(); selectedId = payload.id || existing?.id; notifyOperation(payload, { successMessage: '工作流定义已保存，尚未自动发布' }); await loadWorkflows(); render(); },
    });
  }

  function openTaskEditor(existing = null) {
    openModal({
      title: existing ? '编辑任务' : '新增 DAG 任务', description: 'SQL 只用于受控任务定义和 QueryGuard 元数据解析；血缘解析不会执行 SQL。', size: 'lg', submitText: '保存任务',
      content: `<div class="form-grid">${field('name', '任务名称', { value: existing?.name, required: true })}${field('taskKey', '任务 Key', { value: existing?.taskKey, required: true })}${field('taskType', '任务类型', { options: ['SQL', 'AGENT', 'SKILL', 'HTTP'], value: existing?.taskType || 'SQL', required: true })}${field('configJson', '任务配置 JSON', { type: 'textarea', rows: 5, value: JSON.stringify(existing?.config || {}, null, 2) })}<div class="span-2">${field('sql', '受控 SQL（可选）', { type: 'textarea', rows: 7, value: existing?.sql, placeholder: 'SELECT ...', help: '仅 QueryGuard 接受的只读 SQL 可用于血缘解析；解析阶段绝不执行' })}</div></div>`,
      onSubmit: async (data, _form, close) => { const values = Object.fromEntries(data.entries()); values.config = parseJsonField(values.configJson || '{}', { label: '任务配置' }); values.definition = { ...values.config, ...(values.sql ? { sql: values.sql } : {}) }; delete values.config; delete values.configJson; delete values.sql; const payload = existing ? await api.put(`/orchestration/tasks/${encodeURIComponent(existing.id)}`, values) : await api.post(`/orchestration/workflows/${encodeURIComponent(workflow.id)}/tasks`, values); close(); notifyOperation(payload, { successMessage: 'DAG 任务定义已保存，未执行任务 SQL' }); await loadWorkflowDetail(); },
    });
  }

  function openDependencyEditor() {
    openModal({
      title: '新增 DAG 依赖', description: '服务端会校验重复边和环；保存前可在 DAG 图中确认方向。', submitText: '保存依赖',
      content: `<div class="form-grid">${field('upstreamTaskId', '上游任务', { options: workflow.tasks.map((task) => ({ value: task.id, label: task.name })), required: true })}${field('downstreamTaskId', '下游任务', { options: workflow.tasks.map((task) => ({ value: task.id, label: task.name })), required: true })}${field('dependencyType', '触发条件', { options: ['SUCCESS', 'ALL_DONE'], value: 'SUCCESS', required: true })}</div>`,
      onSubmit: async (data, _form, close) => { const values = Object.fromEntries(data.entries()); if (values.upstreamTaskId === values.downstreamTaskId) throw new Error('任务不能依赖自身'); const payload = await api.post(`/orchestration/workflows/${encodeURIComponent(workflow.id)}/dependencies`, values); close(); notifyOperation(payload, { successMessage: 'DAG 依赖已保存' }); await loadWorkflowDetail(); },
    });
  }

  async function connectionAction(id, action) {
    try { const payload = await api.post(`/orchestration/connections/${encodeURIComponent(id)}/${action}`, {}, { timeout: 90000 }); notifyOperation(payload, { remote: true, successMessage: action === 'test' ? '远端已返回真实只读测试响应' : '远端只读同步已确认并记录' }); await loadConnections(); render(); }
    catch (error) { toast(error.message, 'danger', 7000); }
  }

  async function lifecycle(action) {
    if (!await confirmDialog({ title: `${LIFECYCLE.find((item) => item.id === action)?.label}工作流`, message: '此操作可能调用已配置的外部调度器。只有真实远端响应才能确认成功；不支持或未配置时不会变更远端状态。', confirmText: '继续操作', danger: ['offline', 'disable'].includes(action) })) return;
    try { const payload = await api.post(`/orchestration/workflows/${encodeURIComponent(workflow.id)}/${action}`, {}, { timeout: 120000 }); notifyOperation(payload, { remote: true, successMessage: '生命周期操作已获真实远端确认并记录' }); await loadWorkflowDetail(); }
    catch (error) { toast(error.message, 'danger', 7000); }
  }

  async function retryDownstream(id) {
    const affected = downstreamTaskIds(id, workflow.tasks, workflow.dependencies);
    if (!affected.length) { toast('该任务没有拓扑下游，未发起重试', 'info'); return; }
    const names = affected.map((taskId) => taskName(taskId)).join('、');
    if (!await confirmDialog({ title: '按拓扑重试下游', message: `将保留所有旧 run，并请求服务端重试实际受影响的 ${affected.length} 个下游任务：${names}。最终结果以服务端返回为准。`, confirmText: '创建下游重试' })) return;
    try { retryResult = await api.post(`/orchestration/tasks/${encodeURIComponent(id)}/retry-downstream`, {}, { timeout: 180000 }); notifyOperation(retryResult, { remote: true, successMessage: '下游重试已获真实确认并创建新 run，旧记录已保留' }); detailTab = 'dag'; await loadWorkflowDetail(false); render(); }
    catch (error) { toast(error.message, 'danger', 7000); }
  }

  function openPlanEditor() {
    openModal({
      title: '智能编排 Plan', description: '生成 staged nodes、dependencies 与 assumptions 供人工评审，不自动保存依赖或发布。', size: 'lg', submitText: '生成待评审 Plan',
      content: `<div class="form-stack">${field('prompt', '编排目标', { type: 'textarea', rows: 6, required: true, placeholder: '例如：每天同步订单后构建维度与事实，再做质量检查，失败时保留证据。' })}${field('domainCode', '业务域', { value: workflow.domainCode || 'GLOBAL', required: true })}<div class="notice notice--warning">Plan 只是建议，不会自动发布、启用或变更远端 DAG。</div></div>`,
      onSubmit: async (data, _form, close) => { const values = Object.fromEntries(data.entries()); planResult = await api.post(`/orchestration/workflows/${encodeURIComponent(workflow.id)}/plan`, values, { timeout: 120000 }); close(); notifyOperation(planResult, { successMessage: '待评审 Plan 已生成，未自动发布' }); detailTab = 'dag'; render(); },
    });
  }

  root.addEventListener('click', async (event) => {
    const select = event.target.closest('[data-select-workflow]');
    if (select) { selectedId = select.dataset.selectWorkflow; workflow = null; retryResult = null; planResult = null; render(); try { await loadWorkflowDetail(); } catch (error) { toast(error.message, 'danger'); } return; }
    const editConnection = event.target.closest('[data-edit-connection]');
    if (editConnection) { openConnectionEditor(pages.connections.items.find((item) => String(item.id) === editConnection.dataset.editConnection)); return; }
    const test = event.target.closest('[data-test-connection]');
    if (test) { await connectionAction(test.dataset.testConnection, 'test'); return; }
    const sync = event.target.closest('[data-sync-connection]');
    if (sync) { await connectionAction(sync.dataset.syncConnection, 'sync'); return; }
    const deleteConnection = event.target.closest('[data-delete-connection]');
    if (deleteConnection && await confirmDialog({ title: '删除调度器连接', message: '只删除本地连接配置，不会变更外部调度器。关联工作流需先核验。', confirmText: '删除', danger: true })) {
      try { await api.delete(`/orchestration/connections/${encodeURIComponent(deleteConnection.dataset.deleteConnection)}`); toast('本地连接配置已删除，未操作远端'); await loadConnections(); render(); } catch (error) { toast(error.message, 'danger'); } return;
    }
    const editWorkflow = event.target.closest('[data-edit-workflow]');
    if (editWorkflow) { openWorkflowEditor(pages.workflows.items.find((item) => String(item.id) === editWorkflow.dataset.editWorkflow)); return; }
    const deleteWorkflow = event.target.closest('[data-delete-workflow]');
    if (deleteWorkflow && await confirmDialog({ title: '删除工作流', message: '删除本地 DAG 定义不会自动删除远端 DAG；远端下线需独立操作并获得真实确认。', confirmText: '删除本地定义', danger: true })) {
      try { await api.delete(`/orchestration/workflows/${encodeURIComponent(deleteWorkflow.dataset.deleteWorkflow)}`); toast('本地工作流定义已删除，未宣称远端已删除'); selectedId = ''; await loadWorkflows(); render(); } catch (error) { toast(error.message, 'danger'); } return;
    }
    const retry = event.target.closest('[data-retry-downstream]');
    if (retry) { await retryDownstream(retry.dataset.retryDownstream); return; }
    const editTask = event.target.closest('[data-edit-task]');
    if (editTask) { openTaskEditor(workflow.tasks.find((item) => String(item.id) === editTask.dataset.editTask)); return; }
    const deleteTask = event.target.closest('[data-delete-task]');
    if (deleteTask && await confirmDialog({ title: '删除 DAG 任务', message: '相关依赖可能一并删除；旧 run 和审计记录保留。', confirmText: '删除任务', danger: true })) {
      try { await api.delete(`/orchestration/tasks/${encodeURIComponent(deleteTask.dataset.deleteTask)}`); toast('DAG 任务已删除，旧运行记录保留'); await loadWorkflowDetail(); } catch (error) { toast(error.message, 'danger'); } return;
    }
    const deleteDependency = event.target.closest('[data-delete-dependency]');
    if (deleteDependency) {
      try { await api.delete(`/orchestration/dependencies/${encodeURIComponent(deleteDependency.dataset.deleteDependency)}`); toast('DAG 依赖已删除'); await loadWorkflowDetail(); } catch (error) { toast(error.message, 'danger'); }
    }
  });
  await load();
}
