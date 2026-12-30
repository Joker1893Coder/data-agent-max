import { badge, bindRetry, confirmDialog, dataTable, emptyState, field, openModal, pageHeader, skeletonPage, toast } from '../core/components.js?v=4.0.0';
import { icon } from '../core/icons.js?v=4.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=4.0.0';
import { can } from '../core/permissions.js?v=4.0.0';
import { escapeHtml, formatDate, formatNumber, parseTags } from '../core/utils.js?v=4.0.0';

const TABS = Object.freeze([
  { id: 'nodes', label: '节点', icon: 'system' },
  { id: 'services', label: '服务', icon: 'database' },
  { id: 'operations', label: '操作记录', icon: 'history' },
]);

export function dryRunLabel(operation = {}) {
  return 'DRY-RUN · 模拟';
}

function statusTone(value) {
  const status = String(value || '').toUpperCase();
  if (['UP', 'ONLINE', 'HEALTHY', 'SUCCESS', 'RUNNING', 'COMPLETED', 'STARTED', 'ENABLED'].includes(status)) return 'success';
  if (['DOWN', 'OFFLINE', 'FAILED', 'ERROR', 'UNAVAILABLE', 'STOPPED', 'DISABLED'].includes(status)) return 'danger';
  if (['PENDING', 'WARNING', 'DEGRADED', 'CONFIG_REQUIRED', 'IN_PROGRESS', 'RESTARTING'].includes(status)) return 'warning';
  return 'neutral';
}

function clusterTags(tags) {
  return parseTags(tags).map((tag) => `<span class="tag">${escapeHtml(tag)}</span>`).join('');
}

export async function renderClusters(ctx) {
  const { root, api, state } = ctx;
  let clusters = [];
  let clusterPage = normalizePage([], { size: 10 });
  let selected = null;
  let activeTab = 'nodes';
  let detailRows = [];
  let detailPage = normalizePage([], { size: 10 });
  let filters = { q: '', environment: '', status: '' };
  let loadingDetails = false;
  const permissions = Object.fromEntries(['create', 'edit', 'delete', 'test', 'manage', 'sync'].map((action) => [action, can(state, `clusters.${action}`)]));
  root.innerHTML = skeletonPage(4);

  async function loadClusters() {
    try {
      const response = await api.get('/clusters', { ...filters, page: clusterPage.page, size: clusterPage.size });
      clusterPage = normalizePage(response, { ...clusterPage, keys: ['clusters'] });
      clusters = clusterPage.items;
      if (selected) selected = clusters.find((cluster) => String(cluster.id) === String(selected.id)) || selected;
      render();
    } catch (error) { bindRetry(root, error, loadClusters); }
  }

  async function loadDetails() {
    if (!selected || loadingDetails) return;
    loadingDetails = true;
    const container = root.querySelector('#cluster-detail-content');
    if (container) container.innerHTML = '<div class="drawer-loading" role="status"><span class="spinner"></span>正在加载集群明细…</div>';
    try {
      const response = await api.get(`/clusters/${encodeURIComponent(selected.id)}/${activeTab}`, { page: detailPage.page, size: detailPage.size });
      detailPage = normalizePage(response, { ...detailPage, keys: [activeTab] });
      detailRows = detailPage.items;
      render();
    } catch (error) {
      if (container?.isConnected) container.innerHTML = `<div class="error-state" role="alert"><p>${escapeHtml(error.message)}</p><button class="btn btn--secondary" id="retry-cluster-detail">重试</button></div>`;
      root.querySelector('#retry-cluster-detail')?.addEventListener('click', loadDetails);
    } finally { loadingDetails = false; }
  }

  function render() {
    root.innerHTML = `${pageHeader('集群管理', '集中维护 CDH 集群、节点与服务，并通过连接测试和同步核验管理面可用性。', permissions.create ? `<button class="btn btn--primary" id="create-cluster">${icon('plus', 16)}新增集群</button>` : '', 'CLUSTER OPERATIONS')}
      <div class="notice notice--warning dry-run-notice">${icon('alert', 17)}<strong>始终 DRY-RUN</strong><span>start / stop / restart 仅生成 dryRun=true 的模拟操作记录，不会启动、停止或重启任何真实服务。</span></div>
      <form class="filter-bar filter-panel" id="cluster-filter"><div class="search-box">${icon('search', 17)}<input type="search" name="q" value="${escapeHtml(filters.q)}" placeholder="搜索名称、负责人或地址" aria-label="搜索集群"></div><select name="environment" aria-label="按环境筛选"><option value="">全部环境</option>${['DEV', 'TEST', 'PROD'].map((value) => `<option value="${value}" ${filters.environment === value ? 'selected' : ''}>${value}</option>`).join('')}</select><select name="status" aria-label="按状态筛选"><option value="">全部状态</option>${['ONLINE', 'DEGRADED', 'OFFLINE', 'UNKNOWN'].map((value) => `<option value="${value}" ${filters.status === value ? 'selected' : ''}>${value}</option>`).join('')}</select><button class="btn btn--secondary" type="submit">应用筛选</button><button class="btn btn--ghost" type="button" id="clear-cluster-filter">重置</button></form>
      <section aria-label="集群列表"><div class="section-heading"><div><h2>集群卡片</h2><p>共 ${clusterPage.total} 个集群 · 当前第 ${clusterPage.page} 页</p></div><button class="icon-btn" id="refresh-clusters" aria-label="刷新集群">${icon('refresh', 16)}</button></div>${renderCards()}${pagination(clusterPage, { label: '集群列表分页', name: 'clusters' })}</section>
      <div id="cluster-test-result" aria-live="polite"></div>
      ${renderDetail()}`;
    bindPagination(root, clusterPage, async ({ page, size }) => {
      clusterPage = { ...clusterPage, page, size };
      await loadClusters();
    }, 'clusters');
    if (selected) bindPagination(root, detailPage, async ({ page, size }) => {
      detailPage = { ...detailPage, page, size };
      await loadDetails();
    }, 'cluster-detail');
    root.querySelector('#create-cluster')?.addEventListener('click', () => openEditor());
    root.querySelector('#refresh-clusters').addEventListener('click', loadClusters);
    root.querySelector('#cluster-filter').addEventListener('submit', async (event) => {
      event.preventDefault();
      filters = Object.fromEntries(new FormData(event.currentTarget).entries());
      clusterPage.page = 1;
      await loadClusters();
    });
    root.querySelector('#clear-cluster-filter').addEventListener('click', async () => {
      filters = { q: '', environment: '', status: '' };
      clusterPage.page = 1;
      await loadClusters();
    });
    root.querySelectorAll('[data-cluster-tab]').forEach((button) => button.addEventListener('click', async () => {
      if (activeTab === button.dataset.clusterTab) return;
      activeTab = button.dataset.clusterTab;
      detailPage = normalizePage([], { page: 1, size: detailPage.size });
      await loadDetails();
    }));
    root.querySelector('.cluster-tabs')?.addEventListener('keydown', (event) => {
      if (!['ArrowLeft', 'ArrowRight'].includes(event.key)) return;
      event.preventDefault();
      const index = TABS.findIndex((tab) => tab.id === activeTab);
      const next = TABS[(index + (event.key === 'ArrowRight' ? 1 : -1) + TABS.length) % TABS.length];
      root.querySelector(`[data-cluster-tab="${next.id}"]`)?.click();
      root.querySelector(`[data-cluster-tab="${next.id}"]`)?.focus();
    });
  }

  function renderCards() {
    if (!clusters.length) return emptyState(filters.q || filters.environment || filters.status ? '没有匹配的集群' : '尚未登记集群', permissions.create ? '新增集群后可测试管理连接并同步节点与服务' : '请联系管理员登记集群或分配创建权限');
    return `<div class="cluster-grid">${clusters.map((cluster) => `<article class="cluster-card ${selected?.id === cluster.id ? 'is-selected' : ''}">
      <div class="card-top"><div class="card-top__icon">${icon('hive', 21)}</div><div class="card-top__title"><h3>${escapeHtml(cluster.name || '未命名集群')}</h3><span>${escapeHtml(cluster.clusterType || 'CDH')} · ${escapeHtml(cluster.version || '版本未知')}</span></div>${badge(cluster.status || 'UNKNOWN', statusTone(cluster.status))}</div>
      <p class="card-description">${escapeHtml(cluster.description || '暂无集群描述')}</p>
      <dl class="definition-list"><div><dt>环境</dt><dd>${escapeHtml(cluster.environment || '—')}</dd></div><div><dt>负责人</dt><dd>${escapeHtml(cluster.owner || '—')}</dd></div><div class="span-2"><dt>管理地址</dt><dd title="${escapeHtml(cluster.managementUrl)}">${escapeHtml(cluster.managementUrl || '未配置')}</dd></div><div><dt>最近检查</dt><dd>${badge(cluster.lastCheckStatus || '未检查', statusTone(cluster.lastCheckStatus))}</dd></div><div><dt>检查时间</dt><dd>${escapeHtml(formatDate(cluster.lastCheckAt))}</dd></div></dl>
      <div class="tag-list">${clusterTags(cluster.tags)}</div>
      <div class="card-actions cluster-card-actions"><button class="btn btn--secondary btn--sm" data-select-cluster="${escapeHtml(cluster.id)}">${icon('table', 14)}明细</button>${permissions.test ? `<button class="btn btn--ghost btn--sm" data-cluster-action="test" data-cluster-id="${escapeHtml(cluster.id)}">${icon('play', 14)}测试</button>` : ''}${permissions.sync ? `<button class="btn btn--ghost btn--sm" data-cluster-action="sync" data-cluster-id="${escapeHtml(cluster.id)}">${icon('refresh', 14)}同步</button>` : ''}<span class="spacer"></span>${permissions.edit ? `<button class="icon-btn" data-edit-cluster="${escapeHtml(cluster.id)}" aria-label="编辑 ${escapeHtml(cluster.name)}">${icon('edit', 15)}</button>` : ''}${permissions.delete ? `<button class="icon-btn" data-delete-cluster="${escapeHtml(cluster.id)}" aria-label="删除 ${escapeHtml(cluster.name)}">${icon('trash', 15)}</button>` : ''}</div>
      ${permissions.manage ? `<div class="cluster-operations" aria-label="集群服务操作"><span>服务操作</span>${['start', 'stop', 'restart'].map((action) => `<button class="btn btn--warning-ghost btn--sm" data-cluster-action="${action}" data-cluster-id="${escapeHtml(cluster.id)}">${action.toUpperCase()} <small>DRY-RUN</small></button>`).join('')}</div>` : ''}
    </article>`).join('')}</div>`;
  }

  function renderDetail() {
    if (!selected) return `<section class="panel cluster-detail-empty">${emptyState('选择一个集群查看明细', '点击集群卡片上的“明细”，查看节点、服务和操作记录')}</section>`;
    return `<section class="panel cluster-detail" aria-labelledby="cluster-detail-title"><div class="panel__header"><div><span class="eyebrow">CLUSTER DETAIL</span><h2 id="cluster-detail-title">${escapeHtml(selected.name)}</h2><p>${escapeHtml(selected.managementUrl || '未配置管理地址')} · 更新于 ${escapeHtml(formatDate(selected.updatedAt))}</p></div><button class="icon-btn" id="close-cluster-detail" aria-label="关闭集群明细">${icon('close', 18)}</button></div><div class="panel__body"><div class="tabs cluster-tabs" role="tablist" aria-label="集群明细视图">${TABS.map((tab) => `<button class="tab ${activeTab === tab.id ? 'is-active' : ''}" role="tab" id="cluster-tab-${tab.id}" aria-controls="cluster-detail-content" aria-selected="${activeTab === tab.id}" tabindex="${activeTab === tab.id ? '0' : '-1'}" data-cluster-tab="${tab.id}">${icon(tab.icon, 15)}${tab.label}</button>`).join('')}</div><div id="cluster-detail-content" role="tabpanel" aria-labelledby="cluster-tab-${activeTab}">${renderDetailTable()}${pagination(detailPage, { label: `${TABS.find((tab) => tab.id === activeTab).label}分页`, name: 'cluster-detail' })}</div></div></section>`;
  }

  function renderDetailTable() {
    if (!detailRows.length) return emptyState(activeTab === 'nodes' ? '暂无节点' : activeTab === 'services' ? '暂无服务' : '暂无操作记录', activeTab === 'operations' ? '连接测试与服务操作记录会在这里显示' : '可通过集群同步从 Cloudera Manager 导入');
    if (activeTab === 'nodes') return dataTable({
      rows: detailRows, compact: true,
      columns: [
        { label: '主机', value: (node) => `<strong>${escapeHtml(node.hostname || '—')}</strong><small class="cell-subtitle">${escapeHtml(node.agentVersion || 'Agent 未知')}</small>`, html: true },
        { label: '角色 / 机架', value: (node) => `${escapeHtml(parseTags(node.roles).join(', ') || '—')}<small class="cell-subtitle">${escapeHtml(node.rack || '默认机架')}</small>`, html: true },
        { label: '资源', value: (node) => `${formatNumber(node.cpuCores)} C / ${formatNumber(node.memoryGb)} GB / ${formatNumber(node.diskGb)} GB` },
        { label: '状态', value: (node) => badge(node.status || (node.enabled === false ? 'DISABLED' : 'UNKNOWN'), statusTone(node.status)), html: true },
        { label: '最近心跳', value: (node) => formatDate(node.lastHeartbeatAt), nowrap: true },
      ],
    });
    if (activeTab === 'services') return dataTable({
      rows: detailRows, compact: true,
      columns: [
        { label: '服务', value: (service) => `<strong>${escapeHtml(service.serviceName || '—')}</strong><small class="cell-subtitle">${escapeHtml(service.serviceType || '—')}</small>`, html: true },
        { label: '版本', value: (service) => service.version || '—' },
        { label: '高可用', value: (service) => badge(service.haEnabled ? 'HA 已启用' : '单点', service.haEnabled ? 'brand' : 'neutral'), html: true },
        { label: '状态', value: (service) => badge(service.status || 'UNKNOWN', statusTone(service.status)), html: true },
        { label: '最近检查', value: (service) => formatDate(service.lastCheckAt), nowrap: true },
      ],
    });
    return dataTable({
      rows: detailRows, compact: true,
      columns: [
        { label: '操作', value: (operation) => `<strong>${escapeHtml(operation.operationType || '—')}</strong><small class="cell-subtitle">${escapeHtml(operation.target || '集群')}</small>`, html: true },
        { label: '执行模式', value: (operation) => badge(dryRunLabel(operation), 'warning'), html: true },
        { label: '状态', value: (operation) => badge(operation.status || 'UNKNOWN', statusTone(operation.status)), html: true },
        { label: '操作人', value: (operation) => operation.operatorId || '—' },
        { label: '开始 / 结束', value: (operation) => `${escapeHtml(formatDate(operation.startedAt))}<small class="cell-subtitle">${escapeHtml(formatDate(operation.finishedAt))}</small>`, html: true },
        { label: '详情', value: (operation) => operation.detail || '—' },
      ],
    });
  }

  function openEditor(cluster = null) {
    openModal({
      title: cluster ? `编辑 ${cluster.name}` : '新增集群', description: '管理密码仅写入服务端且不会回显；留空表示编辑时保留原密码。', size: 'lg', submitText: '保存集群',
      content: `<div class="form-grid">${field('name', '集群名称', { value: cluster?.name, required: true, placeholder: '例如：CDH 生产数仓' })}${field('clusterType', '集群类型', { value: cluster?.clusterType || 'CDH', options: ['CDH', 'CLOUDERA', 'OTHER'], required: true })}${field('version', '版本', { value: cluster?.version, placeholder: '例如：CDH 6.3.2' })}${field('environment', '环境', { value: cluster?.environment || 'DEV', options: ['DEV', 'TEST', 'PROD'], required: true })}${field('owner', '负责人', { value: cluster?.owner || state.user.username, required: true })}<div class="span-2">${field('managementUrl', 'Cloudera Manager URL', { type: 'url', value: cluster?.managementUrl, placeholder: 'https://manager.example.com:7183', help: '仅服务端用于连接测试与同步，不代表保存时已验证可用' })}</div>${field('managementUsername', '管理用户名', { value: cluster?.managementUsername, autocomplete: 'off' })}${field('managementPassword', cluster ? '更新管理密码（可选）' : '管理密码', { type: 'password', autocomplete: 'new-password', help: 'write-only，绝不在列表、详情或错误中回显' })}<div class="span-2">${field('description', '描述', { type: 'textarea', rows: 3, value: cluster?.description, placeholder: '说明集群用途、责任边界与注意事项' })}</div><div class="span-2">${field('tags', '标签', { value: parseTags(cluster?.tags).join(', '), placeholder: '生产, 核心数仓, CDH6' })}</div></div>`,
      onSubmit: async (data, _form, close) => {
        const values = Object.fromEntries(data.entries());
        values.tags = parseTags(values.tags).join(', ');
        if (!values.managementPassword) delete values.managementPassword;
        if (cluster) await api.put(`/clusters/${encodeURIComponent(cluster.id)}`, values);
        else await api.post('/clusters', values);
        close(); toast('集群配置已保存'); await loadClusters();
      },
    });
  }

  async function operate(cluster, action, button) {
    if (action === 'test') {
      button.disabled = true;
      const result = root.querySelector('#cluster-test-result');
      result.innerHTML = `<div class="notice notice--info"><span class="spinner"></span>正在测试 ${escapeHtml(cluster.name)} 的管理连接…</div>`;
      try {
        const response = await api.post(`/clusters/${encodeURIComponent(cluster.id)}/test`, {}, { timeout: 60000 });
        const success = response?.success !== false && !['FAILED', 'UNAVAILABLE', 'CONFIG_REQUIRED'].includes(String(response?.status || response?.lastCheckStatus).toUpperCase());
        result.innerHTML = `<div class="notice ${success ? 'notice--success' : 'notice--warning'}" role="status">${icon(success ? 'check' : 'alert', 17)}<strong>${escapeHtml(cluster.name)} · ${success ? '连接测试通过' : '连接未验证通过'}</strong><span>${escapeHtml(response?.message || response?.lastCheckMessage || '服务端已返回测试结果')}</span>${response?.durationMs !== undefined ? `<span>${escapeHtml(response.durationMs)} ms</span>` : ''}</div>`;
      } catch (error) { result.innerHTML = `<div class="notice notice--danger" role="alert">${icon('error', 17)}${escapeHtml(error.message)}</div>`; }
      finally { if (button.isConnected) button.disabled = false; }
      return;
    }
    if (action === 'sync') {
      button.disabled = true;
      try {
        const response = await api.post(`/clusters/${encodeURIComponent(cluster.id)}/sync`, {}, { timeout: 180000 });
        toast(response?.message || `同步完成${response?.nodes !== undefined ? `：${response.nodes} 个节点` : ''}${response?.services !== undefined ? `，${response.services} 个服务` : ''}`);
        await loadClusters();
        if (selected && String(selected.id) === String(cluster.id)) await loadDetails();
      } catch (error) { toast(error.message, 'danger', 7000); }
      finally { if (button.isConnected) button.disabled = false; }
      return;
    }
    if (!await confirmDialog({ title: `${action.toUpperCase()} · DRY-RUN 操作确认`, message: `将为“${cluster.name}”记录 ${action.toUpperCase()} DRY-RUN 模拟操作。平台始终只生成 dryRun=true 的记录，不会改变任何真实服务状态。`, confirmText: `确认模拟 ${action.toUpperCase()}` })) return;
    button.disabled = true;
    try {
      const operation = await api.post(`/clusters/${encodeURIComponent(cluster.id)}/${action}`, {}, { timeout: 120000 });
      toast('DRY-RUN 模拟操作已记录，未变更真实服务状态', 'warning', 6000);
      selected = cluster; activeTab = 'operations'; detailPage.page = 1;
      await loadDetails();
    } catch (error) { toast(error.message, 'danger', 7000); }
    finally { if (button.isConnected) button.disabled = false; }
  }

  root.addEventListener('click', async (event) => {
    const select = event.target.closest('[data-select-cluster]');
    if (select) {
      selected = clusters.find((cluster) => String(cluster.id) === select.dataset.selectCluster);
      detailPage = normalizePage([], { page: 1, size: 10 });
      render(); await loadDetails();
      root.querySelector('.cluster-detail')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
      return;
    }
    if (event.target.closest('#close-cluster-detail')) { selected = null; render(); return; }
    const edit = event.target.closest('[data-edit-cluster]');
    if (edit) { openEditor(clusters.find((cluster) => String(cluster.id) === edit.dataset.editCluster)); return; }
    const remove = event.target.closest('[data-delete-cluster]');
    if (remove) {
      const cluster = clusters.find((item) => String(item.id) === remove.dataset.deleteCluster);
      if (!await confirmDialog({ title: '删除集群', message: `确定删除“${cluster.name}”及其管理配置吗？节点、服务与操作元数据可能一并删除。`, confirmText: '删除', danger: true })) return;
      try {
        await api.delete(`/clusters/${encodeURIComponent(cluster.id)}`);
        if (String(selected?.id) === String(cluster.id)) selected = null;
        if (clusters.length === 1 && clusterPage.page > 1) clusterPage.page -= 1;
        toast('集群已删除'); await loadClusters();
      } catch (error) { toast(error.message, 'danger'); }
      return;
    }
    const action = event.target.closest('[data-cluster-action]');
    if (action) {
      const cluster = clusters.find((item) => String(item.id) === action.dataset.clusterId);
      if (cluster) await operate(cluster, action.dataset.clusterAction, action);
    }
  });
  await loadClusters();
}
