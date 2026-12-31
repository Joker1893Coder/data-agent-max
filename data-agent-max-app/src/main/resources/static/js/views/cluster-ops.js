import { badge, bindRetry, checkbox, confirmDialog, dataTable, emptyState, field, formValues, openModal, pageHeader, skeletonPage, statCard, toast } from '../core/components.js?v=5.0.0';
import { icon } from '../core/icons.js?v=5.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=5.0.0';
import { can } from '../core/permissions.js?v=5.0.0';
import { escapeHtml, formatDate, formatNumber } from '../core/utils.js?v=5.0.0';
import { jsonDetails } from './v4-common.js?v=5.0.0';
import { listFrom, metricGroups, metricTrendChart, normalizeMetricSamples, notifyOperation, renderV5Labels, v5StatusBadge } from './v5-common.js?v=5.0.0';

const TABS = Object.freeze([
  { id: 'metrics', label: '指标趋势', icon: 'metric' }, { id: 'alerts', label: '告警与诊断', icon: 'alert' },
  { id: 'inspections', label: '巡检报告', icon: 'report' }, { id: 'recommendations', label: '调优建议', icon: 'sparkles' },
  { id: 'sources', label: '监控源', icon: 'database' },
]);

export async function renderClusterOps(ctx) {
  const { root, api, state } = ctx;
  let overview = {};
  let clusters = [];
  let selectedId = window.location.hash.split('/')[2] || '';
  let activeTab = 'metrics';
  let metricPayload = {};
  let diagnosis = null;
  const pages = Object.fromEntries(TABS.map((tab) => [tab.id, normalizePage([], { size: tab.id === 'metrics' ? 20 : 10 })]));
  const permissions = Object.fromEntries(['create', 'edit', 'delete', 'manage', 'sync', 'evaluate', 'download'].map((action) => [action, can(state, `cluster_ops.${action}`)]));
  root.innerHTML = skeletonPage(4);

  const selectedCluster = () => clusters.find((cluster) => String(cluster.id) === String(selectedId)) || null;

  async function loadOverview() {
    overview = await api.get('/cluster-ops/overview') || {};
    clusters = listFrom(overview, ['clusters', 'clusterOptions']);
    if (!clusters.some((cluster) => String(cluster.id) === String(selectedId))) selectedId = clusters[0]?.id || '';
  }

  async function loadActive() {
    const info = pages[activeTab];
    if (activeTab === 'metrics' || activeTab === 'alerts') {
      if (!selectedId) { pages[activeTab] = normalizePage([], info); return; }
      const payload = await api.get(`/cluster-ops/clusters/${encodeURIComponent(selectedId)}/${activeTab}`, { page: info.page, size: info.size });
      if (activeTab === 'metrics') metricPayload = payload || {};
      pages[activeTab] = normalizePage(payload, { ...info, keys: [activeTab, 'samples'] });
    } else {
      const path = activeTab === 'inspections' ? '/cluster-ops/inspections' : `/cluster-ops/${activeTab}`;
      const payload = await api.get(path, { page: info.page, size: info.size, clusterId: selectedId || undefined });
      pages[activeTab] = normalizePage(payload, { ...info, keys: [activeTab, 'reports'] });
    }
  }

  async function load() {
    try { await loadOverview(); await loadActive(); render(); }
    catch (error) { bindRetry(root, error, load); }
  }

  function headerActions() {
    const disabled = selectedId ? '' : 'disabled';
    return `${permissions.sync ? `<button class="btn btn--secondary" id="collect-metrics" ${disabled}>${icon('refresh', 16)}采集真实指标</button>` : ''}${permissions.evaluate ? `<button class="btn btn--secondary" id="diagnose-cluster" ${disabled}>${icon('sparkles', 16)}运行诊断</button>` : ''}${permissions.create ? `<button class="btn btn--primary" id="create-inspection" ${disabled}>${icon('report', 16)}生成巡检</button>` : ''}`;
  }

  function render() {
    root.innerHTML = `${pageHeader('集群专业运维', '基于真实监控采样进行趋势观察、阈值诊断、调优跟踪与可下载巡检；未配置监控端点时绝不生成伪指标。', headerActions(), 'CLUSTER OPERATIONS · EVIDENCE FIRST')}
      <div class="notice">${icon('info', 17)}<span>采集与诊断只读；建议确认不会应用配置变更。巡检调度由服务端原子认领，同一到期时间不会重复执行。</span><a href="#/clusters">打开旧版集群注册与管理 →</a></div>
      ${renderOverview()}
      <section class="filter-panel v5-cluster-selector"><label><span>当前集群</span><select id="ops-cluster" aria-label="选择运维集群"><option value="">请选择集群</option>${clusters.map((cluster) => `<option value="${escapeHtml(cluster.id)}" ${String(cluster.id) === String(selectedId) ? 'selected' : ''}>${escapeHtml(cluster.name || cluster.clusterName || cluster.id)} · ${escapeHtml(cluster.clusterType || 'GENERIC')}</option>`).join('')}</select></label><div>${renderV5Labels(selectedCluster() || overview)}${selectedCluster()?.metricStatus ? v5StatusBadge(selectedCluster().metricStatus) : ''}</div>${permissions.manage ? `<button class="btn btn--ghost btn--sm" id="edit-schedule" ${selectedId ? '' : 'disabled'}>${icon('history', 14)}巡检计划</button>` : ''}${permissions.create && activeTab === 'metrics' ? `<button class="btn btn--ghost btn--sm" id="ingest-metric" ${selectedId ? '' : 'disabled'}>${icon('plus', 14)}显式指标入库</button>` : ''}${permissions.create && activeTab === 'sources' ? `<button class="btn btn--primary btn--sm" id="create-source">${icon('plus', 14)}新增监控源</button>` : ''}</section>
      <div class="tabs governance-tabs" role="tablist" aria-label="集群运维视图">${TABS.map((tab) => `<button class="tab ${activeTab === tab.id ? 'is-active' : ''}" role="tab" aria-selected="${activeTab === tab.id}" data-ops-tab="${tab.id}">${icon(tab.icon, 15)}${tab.label}</button>`).join('')}</div>
      <section id="ops-workspace" role="tabpanel">${renderActive()}</section>`;
    for (const tab of TABS) bindPagination(root, pages[tab.id], async ({ page, size }) => { pages[tab.id] = { ...pages[tab.id], page, size }; await loadActive(); render(); }, `ops-${tab.id}`);
    root.querySelector('#ops-cluster')?.addEventListener('change', async (event) => { selectedId = event.target.value; diagnosis = null; pages.metrics.page = 1; pages.alerts.page = 1; await loadActive(); render(); });
    root.querySelectorAll('[data-ops-tab]').forEach((button) => button.addEventListener('click', async () => {
      if (activeTab === button.dataset.opsTab) return;
      activeTab = button.dataset.opsTab;
      root.querySelector('#ops-workspace').innerHTML = '<div class="skeleton skeleton-panel"></div>';
      try { await loadActive(); render(); } catch (error) { bindRetry(root, error, load); }
    }));
    root.querySelector('#collect-metrics')?.addEventListener('click', (event) => runClusterAction('collect', event.currentTarget));
    root.querySelector('#diagnose-cluster')?.addEventListener('click', (event) => runClusterAction('diagnose', event.currentTarget));
    root.querySelector('#create-inspection')?.addEventListener('click', (event) => runClusterAction('inspections', event.currentTarget));
    root.querySelector('#edit-schedule')?.addEventListener('click', openSchedule);
    root.querySelector('#ingest-metric')?.addEventListener('click', openMetricEditor);
    root.querySelector('#create-source')?.addEventListener('click', openSourceEditor);
  }

  function renderOverview() {
    return `<div class="stat-grid">${statCard({ label: '纳管集群', value: formatNumber(overview.clusterCount ?? clusters.length), iconName: 'hive', hint: `${formatNumber(overview.healthyClusters)} 个健康` })}${statCard({ label: '活动告警', value: formatNumber(overview.activeAlerts ?? overview.alertCount), iconName: 'alert', hint: `${formatNumber(overview.criticalAlerts)} 个严重`, tone: 'orange' })}${statCard({ label: '最近巡检', value: formatNumber(overview.inspectionCount), iconName: 'report', hint: overview.lastInspectionAt ? formatDate(overview.lastInspectionAt) : '暂无巡检时间', tone: 'teal' })}${statCard({ label: '监控源状态', value: overview.metricStatus || overview.collectionStatus || '按集群核验', iconName: 'metric', hint: 'CONFIG_REQUIRED 不代表已采集', tone: 'purple' })}</div>`;
  }

  function renderActive() {
    if (activeTab === 'metrics') return renderMetrics();
    if (activeTab === 'alerts') return renderAlerts();
    if (activeTab === 'inspections') return renderInspections();
    if (activeTab === 'recommendations') return renderRecommendations();
    return renderSources();
  }

  function renderMetrics() {
    const samples = normalizeMetricSamples({ items: pages.metrics.items, demo: metricPayload.demo || overview.demo, source: metricPayload.source });
    const groups = metricGroups(samples);
    const first = groups[0];
    return `<div class="v5-metrics-layout"><section class="panel"><div class="panel__header"><div><h2>${first ? escapeHtml(first.name) : '指标趋势'}</h2><p>${first ? `${first.values.length} 个真实采样 · ${escapeHtml(first.values[0]?.source || '')}` : '选择已配置监控源的集群后采集'}</p></div>${renderV5Labels(metricPayload)}</div><div class="panel__body">${first ? metricTrendChart(first.values, { title: `${first.name} 指标趋势` }) : emptyState('暂无指标采样', '没有监控端点时返回 CONFIG_REQUIRED，不会以 DEMO 数据冒充真实监控')}${groups.length > 1 ? `<form class="v5-metric-note">当前图表展示首组指标；下表保留本页全部 ${samples.length} 个采样及其他 ${groups.length - 1} 组指标。</form>` : ''}</div></section>
      <section class="panel"><div class="panel__header"><div><h2>指标采样明细</h2><p>节点 / 服务 / 名称 / 单位 / 时间 / 来源</p></div></div>${dataTable({ rows: samples, empty: '暂无采样', compact: true, columns: [
        { label: '指标', value: (item) => `<strong>${escapeHtml(item.name)}</strong><small class="cell-subtitle">${escapeHtml([item.node, item.service].filter(Boolean).join(' / ') || '集群级')}</small>`, html: true },
        { label: '值', value: (item) => `${escapeHtml(formatNumber(item.value))} ${escapeHtml(item.unit)}`, html: true },
        { label: '时间', value: (item) => formatDate(item.timestamp), nowrap: true },
        { label: '来源', value: (item) => `${item.demo ? badge('DEMO', 'warning') : ''}${escapeHtml(item.source)}`, html: true },
      ] })}${pagination(pages.metrics, { label: '集群指标分页', name: 'ops-metrics' })}</section></div>`;
  }

  function renderAlerts() {
    return `<div class="stack"><section class="panel"><div class="panel__header"><div><h2>活动告警</h2><p>告警与诊断证据来自当前集群，不跨集群混用</p></div></div>${dataTable({ rows: pages.alerts.items, empty: '暂无活动告警', columns: [
      { label: '告警', value: (item) => `<strong>${escapeHtml(item.name || item.alertName || item.title)}</strong><small class="cell-subtitle">${escapeHtml(item.node || item.service || '集群级')}</small>`, html: true },
      { label: '严重度', value: (item) => badge(item.severity || 'UNKNOWN', ['CRITICAL', 'HIGH'].includes(item.severity) ? 'danger' : 'warning'), html: true },
      { label: '指标 / 阈值', value: (item) => `${escapeHtml(item.metricName || item.metric || '—')}<small class="cell-subtitle">${escapeHtml(item.threshold ?? item.thresholdValue ?? '—')}</small>`, html: true },
      { label: '状态', value: (item) => v5StatusBadge(item.status || 'OPEN'), html: true },
      { label: '触发时间', value: (item) => formatDate(item.triggeredAt || item.createdAt), nowrap: true },
      { label: '证据', value: (item) => `<details><summary>查看</summary><pre class="v5-inline-json">${escapeHtml(JSON.stringify(item.evidence || item.detail || {}, null, 2))}</pre></details>`, html: true },
    ] })}${pagination(pages.alerts, { label: '集群告警分页', name: 'ops-alerts' })}</section>${diagnosis ? `<section class="panel"><div class="panel__header"><div><h2>最近诊断结果</h2><p>确定性阈值 / 相关性分析，不自动应用调优</p></div>${v5StatusBadge(diagnosis.status)}</div><div class="panel__body">${renderV5Labels(diagnosis)}${jsonDetails(diagnosis, '诊断发现、证据与调优建议', true)}</div></section>` : ''}</div>`;
  }

  function renderInspections() {
    return `<section class="panel"><div class="panel__header"><div><h2>巡检报告</h2><p>可用性、容量、健康、活动告警、发现、建议与证据</p></div></div>${dataTable({ rows: pages.inspections.items, empty: '暂无巡检报告', columns: [
      { label: '报告', value: (item) => `<strong>${escapeHtml(item.title || `巡检 #${item.id}`)}</strong><small class="cell-subtitle">${escapeHtml(item.clusterName || item.clusterId || '')}</small>`, html: true },
      { label: '状态', value: (item) => `${v5StatusBadge(item.status)}${renderV5Labels(item)}`, html: true },
      { label: '健康评分', value: (item) => formatNumber(item.healthScore ?? item.score) },
      { label: '发现 / 建议', value: (item) => `${formatNumber(item.findingCount)} / ${formatNumber(item.recommendationCount)}` },
      { label: '创建', value: (item) => `${escapeHtml(item.createdBy || item.operator || '—')}<small class="cell-subtitle">${escapeHtml(formatDate(item.createdAt))}</small>`, html: true },
      { label: '下载', align: 'right', value: (item) => permissions.download ? `<button class="btn btn--secondary btn--sm" data-download-inspection="${escapeHtml(item.id)}">${icon('download', 13)}HTML</button>` : '—', html: true },
    ] })}${pagination(pages.inspections, { label: '巡检报告分页', name: 'ops-inspections' })}</section>`;
  }

  function renderRecommendations() {
    return `<section class="panel"><div class="panel__header"><div><h2>调优建议</h2><p>确认仅表示已知悉，不执行配置变更</p></div></div>${dataTable({ rows: pages.recommendations.items, empty: '暂无调优建议', columns: [
      { label: '建议', value: (item) => `<strong>${escapeHtml(item.title || item.recommendation || '—')}</strong><small class="cell-subtitle">${escapeHtml(item.diagnosis || item.reason || '')}</small>`, html: true },
      { label: '级别', value: (item) => badge(item.severity || 'INFO', item.severity === 'HIGH' ? 'warning' : 'neutral'), html: true },
      { label: '状态', value: (item) => v5StatusBadge(item.acknowledged ? 'CLOSED' : item.status || 'OPEN'), html: true },
      { label: '证据', value: (item) => `<details><summary>查看</summary><pre class="v5-inline-json">${escapeHtml(JSON.stringify(item.evidence || {}, null, 2))}</pre></details>`, html: true },
      { label: '操作', align: 'right', value: (item) => permissions.edit && !item.acknowledged && !['ACKNOWLEDGED', 'CLOSED'].includes(item.status) ? `<button class="btn btn--ghost btn--sm" data-ack-recommendation="${escapeHtml(item.id)}">确认知悉</button>` : escapeHtml(item.acknowledgedBy || '—'), html: true },
    ] })}${pagination(pages.recommendations, { label: '调优建议分页', name: 'ops-recommendations' })}</section>`;
  }

  function renderSources() {
    return `<section class="panel"><div class="panel__header"><div><h2>监控源配置</h2><p>Prometheus 仅执行有界白名单查询；非回环地址必须 HTTPS，密钥只写不读</p></div></div>${dataTable({ rows: pages.sources.items, empty: '暂无监控源', columns: [
      { label: '名称 / 类型', value: (item) => `<strong>${escapeHtml(item.name)}</strong><small class="cell-subtitle">${escapeHtml(item.sourceType || item.type || 'PROMETHEUS')}</small>`, html: true },
      { label: '集群', value: (item) => item.clusterName || item.clusterId || '—' },
      { label: '端点', value: (item) => item.endpointUrl || item.url || '未配置' },
      { label: '状态', value: (item) => `${v5StatusBadge(item.status || (item.enabled === false ? 'DISABLED' : 'UNKNOWN'))}${renderV5Labels(item)}`, html: true },
      { label: '凭据', value: () => '<span class="text-muted">write-only · 永不回显</span>', html: true },
      { label: '操作', align: 'right', value: (item) => permissions.delete ? `<button class="btn btn--danger-ghost btn--sm" data-delete-source="${escapeHtml(item.id)}" aria-label="删除监控源 ${escapeHtml(item.name)}">${icon('trash', 13)}</button>` : '—', html: true },
    ] })}${pagination(pages.sources, { label: '监控源分页', name: 'ops-sources' })}</section>`;
  }

  async function runClusterAction(action, button) {
    if (!selectedId) return;
    if (action === 'inspections' && !await confirmDialog({ title: '生成巡检报告', message: '将读取当前真实指标、告警与诊断证据并生成 HTML 报告。缺少监控配置时会明确返回 CONFIG_REQUIRED。', confirmText: '生成巡检' })) return;
    button.disabled = true;
    try {
      const paths = {
        collect: `/cluster-ops/clusters/${encodeURIComponent(selectedId)}/collect`,
        diagnose: `/cluster-ops/clusters/${encodeURIComponent(selectedId)}/diagnose`,
        inspections: `/cluster-ops/clusters/${encodeURIComponent(selectedId)}/inspections`,
      };
      const payload = await api.post(paths[action], {}, { timeout: action === 'collect' ? 120000 : 180000 });
      if (action === 'diagnose') { diagnosis = payload; activeTab = 'alerts'; }
      if (action === 'inspections') activeTab = 'inspections';
      notifyOperation(payload, { remote: action === 'collect', successMessage: action === 'diagnose' ? '诊断已完成并持久化证据' : action === 'inspections' ? '巡检报告已生成，可下载 HTML' : '真实指标采集已完成' });
      await loadOverview(); await loadActive(); render();
    } catch (error) { toast(error.message, 'danger', 7000); }
    finally { if (button.isConnected) button.disabled = false; }
  }

  function openSchedule() {
    const schedule = selectedCluster()?.schedule || overview.schedule || {};
    openModal({
      title: '计划巡检', description: '保存持久化调度；服务端原子认领到期任务，避免同一 due timestamp 重复巡检。', submitText: '保存巡检计划',
      content: `<div class="form-stack">${field('intervalHours', '巡检间隔（小时）', { type: 'number', min: 1, max: 168, value: schedule.intervalHours || 24, required: true, help: '服务端按 1–168 小时间隔原子认领巡检' })}<label class="checkbox-field"><input type="checkbox" name="enabled" ${schedule.enabled !== false ? 'checked' : ''}><span><strong>启用计划巡检</strong><small>停用后不会认领新的到期巡检</small></span></label></div>`,
      onSubmit: async (data, form, close) => {
        const values = formValues(data, form); values.intervalHours = Number(values.intervalHours); values.enabled = values.enabled === true;
        const payload = await api.put(`/cluster-ops/clusters/${encodeURIComponent(selectedId)}/schedule`, values);
        close(); notifyOperation(payload, { successMessage: '巡检计划已保存，调度时间与状态已持久化' }); await loadOverview(); render();
      },
    });
  }

  function openMetricEditor() {
    openModal({
      title: '显式指标入库', description: '仅录入有界、明确的实际采样；不得将估算值或演示值作为真实监控。', size: 'lg', submitText: '保存实际采样',
      content: `<div class="form-grid">${field('nodeId', '节点 ID（可选）', { type: 'number', min: 1, placeholder: '留空表示服务/集群级指标' })}${field('serviceName', '服务名称（可选）', { placeholder: 'HDFS' })}${field('metricName', '指标名称', { required: true, placeholder: 'node_cpu_usage_percent' })}${field('value', '指标值', { type: 'number', step: 'any', required: true })}${field('unit', '单位', { placeholder: 'percent / ms / bytes' })}${field('recordedAt', '采样时间', { type: 'datetime-local', required: true })}<div class="span-2 notice">来源由服务端固定为 MANUAL；不能用估算值冒充真实监控。</div></div>`,
      onSubmit: async (data, _form, close) => {
        const values = Object.fromEntries(data.entries()); values.value = Number(values.value); values.recordedAt = new Date(values.recordedAt).toISOString();
        if (!values.nodeId) delete values.nodeId; else values.nodeId = Number(values.nodeId);
        if (!values.serviceName) delete values.serviceName;
        const payload = await api.post(`/cluster-ops/clusters/${encodeURIComponent(selectedId)}/metrics`, { metrics: [values] });
        close(); notifyOperation(payload, { successMessage: '实际指标采样已入库' }); await loadActive(); render();
      },
    });
  }

  function openSourceEditor() {
    openModal({
      title: '新增监控源', description: '保存配置不代表连通性已验证；采集时只执行服务端白名单查询。', size: 'lg', submitText: '保存监控源',
      content: `<div class="form-grid">${field('sourceType', '类型', { options: ['PROMETHEUS'], value: 'PROMETHEUS', required: true })}${field('clusterId', '集群 ID', { value: selectedId, required: true })}${field('endpointUrl', 'HTTPS 端点', { type: 'url', required: true, placeholder: 'https://prometheus.example.com', help: '回环地址可用于本地开发；其他地址必须 HTTPS' })}${field('username', '用户名（可选）', { autocomplete: 'off' })}${field('password', '密码 / Token（只写不读）', { type: 'password', autocomplete: 'new-password' })}${checkbox('enabled', '启用此监控源', true)}</div>`,
      onSubmit: async (data, form, close) => { const values = Object.fromEntries(data.entries()); values.clusterId = Number(values.clusterId); values.enabled = form.querySelector('[name="enabled"]').checked; const payload = await api.post('/cluster-ops/sources', values); close(); notifyOperation(payload, { successMessage: '监控源配置已保存，尚未宣称连接成功' }); await loadActive(); render(); },
    });
  }

  root.addEventListener('click', async (event) => {
    const download = event.target.closest('[data-download-inspection]');
    if (download) {
      download.disabled = true;
      try { const filename = await api.download(`/cluster-ops/inspections/${encodeURIComponent(download.dataset.downloadInspection)}/download`, `cluster-inspection-${download.dataset.downloadInspection}.html`); toast(`巡检报告已下载：${filename}`); }
      catch (error) { toast(error.message, 'danger'); }
      finally { if (download.isConnected) download.disabled = false; }
      return;
    }
    const acknowledge = event.target.closest('[data-ack-recommendation]');
    if (acknowledge) {
      try { const payload = await api.post(`/cluster-ops/recommendations/${encodeURIComponent(acknowledge.dataset.ackRecommendation)}/acknowledge`, {}); notifyOperation(payload, { successMessage: '建议已确认知悉；未应用任何配置变更' }); await loadActive(); render(); }
      catch (error) { toast(error.message, 'danger'); }
      return;
    }
    const remove = event.target.closest('[data-delete-source]');
    if (remove && await confirmDialog({ title: '删除监控源', message: '删除后将无法通过该配置采集真实指标，历史采样与审计记录按服务端策略保留。', confirmText: '删除', danger: true })) {
      try { await api.delete(`/cluster-ops/sources/${encodeURIComponent(remove.dataset.deleteSource)}`); toast('监控源配置已删除'); await loadActive(); render(); }
      catch (error) { toast(error.message, 'danger'); }
    }
  });
  await load();
}
