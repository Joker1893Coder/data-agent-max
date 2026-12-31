import { badge, bindRetry, confirmDialog, dataTable, emptyState, field, openModal, pageHeader, skeletonPage, statCard, toast } from '../core/components.js?v=5.0.0';
import { icon } from '../core/icons.js?v=5.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=5.0.0';
import { can } from '../core/permissions.js?v=5.0.0';
import { escapeHtml, formatDate, formatNumber, parseTags } from '../core/utils.js?v=5.0.0';
import { jsonDetails } from './v4-common.js?v=5.0.0';
import { listFrom, normalizeAssetDetail, notifyOperation, renderV5Labels, v5StatusBadge } from './v5-common.js?v=5.0.0';

const ISSUE_STATUSES = Object.freeze(['OPEN', 'IN_PROGRESS', 'RESOLVED', 'VERIFIED', 'CLOSED']);
const SEVERITIES = Object.freeze(['LOW', 'MEDIUM', 'HIGH', 'CRITICAL']);

export async function renderAssets(ctx) {
  const { root, api, state } = ctx;
  const hashParts = window.location.hash.split('/');
  let activeTab = 'assets';
  let overview = {};
  let detail = null;
  let selectedAsset = null;
  let selectedIssue = null;
  let filters = { q: '', assetType: '', certification: '' };
  const pages = Object.fromEntries(['assets', 'issues', 'columns', 'quality', 'lineage', 'reviews', 'events'].map((name) => [name, normalizePage([], { size: name === 'assets' || name === 'issues' ? 10 : 5 })]));
  const permissions = Object.fromEntries(['create', 'edit', 'delete', 'sync'].map((action) => [action, can(state, `assets.${action}`)]));
  if (hashParts[2] && hashParts[3]) selectedAsset = { assetType: decodeURIComponent(hashParts[2]), id: decodeURIComponent(hashParts[3]) };
  root.innerHTML = skeletonPage(4);

  async function loadAssets() {
    const [summary, payload] = await Promise.all([
      api.get('/assets/overview'),
      api.get('/assets', { ...filters, page: pages.assets.page, size: pages.assets.size }),
    ]);
    overview = summary || {};
    pages.assets = normalizePage(payload, { ...pages.assets, keys: ['assets', 'records'] });
    pages.assets.items = pages.assets.items.map((item) => ({ ...item, certificationStatus: item.certificationStatus || item.certification || 'UNCERTIFIED' }));
    if (!selectedAsset) selectedAsset = pages.assets.items[0] || null;
    if (selectedAsset) await loadDetail(false);
    else detail = null;
  }

  async function loadDetail(redraw = true) {
    if (!selectedAsset) return;
    const payload = await api.get(`/assets/${encodeURIComponent(selectedAsset.assetType || selectedAsset.type || 'TABLE')}/${encodeURIComponent(selectedAsset.id)}`);
    detail = normalizeAssetDetail(payload);
    selectedAsset = { ...selectedAsset, ...detail, id: detail.id ?? selectedAsset.id, assetType: detail.assetType || selectedAsset.assetType };
    for (const name of ['columns', 'reviews']) pages[name] = normalizePage(detail[name], { ...pages[name], page: 1 });
    pages.quality = normalizePage(qualityRows(), { ...pages.quality, page: 1 });
    pages.lineage = normalizePage(lineageRows(), { ...pages.lineage, page: 1 });
    if (redraw) render();
  }

  async function loadIssues() {
    const payload = await api.get('/assets/issues', { page: pages.issues.page, size: pages.issues.size, assetId: selectedAsset?.id || undefined });
    pages.issues = normalizePage(payload, { ...pages.issues, keys: ['issues'] });
    if (selectedIssue) selectedIssue = pages.issues.items.find((item) => String(item.id) === String(selectedIssue.id)) || selectedIssue;
    pages.events = normalizePage(selectedIssue?.events || selectedIssue?.history || [], { ...pages.events, page: 1 });
  }

  async function load() {
    try { if (activeTab === 'assets') await loadAssets(); else await loadIssues(); render(); }
    catch (error) { bindRetry(root, error, load); }
  }

  function qualityRows() {
    const components = detail?.health?.components || [];
    const errors = listFrom(detail?.quality, ['issues', 'errors', 'results']);
    return [...components.map((item) => ({ ...item, kind: '健康评分组件' })), ...errors.map((item) => ({ ...item, kind: '质量结果 / 错误', score: undefined }))];
  }

  function lineageRows() {
    const lineage = detail?.lineage || {};
    return listFrom(lineage, ['edges', 'relations', 'links']);
  }

  function render() {
    const actions = `${permissions.sync ? `<button class="btn btn--secondary" id="sync-assets">${icon('refresh', 16)}同步统一资产</button>` : ''}${permissions.create ? `<button class="btn btn--primary" id="create-issue">${icon('plus', 16)}登记资产问题</button>` : ''}`;
    root.innerHTML = `${pageHeader('统一资产 360', '统一搜索 Hive、本地业务表与语义视图，以负责人、认证、质量、血缘、问题事件和评审记录构成可信资产档案。', actions, 'UNIFIED ASSETS · GOVERNANCE WORKFLOW')}
      <div class="notice">${icon('governance', 17)}<span>资产同步幂等且保留人工元数据。健康评分只解释组成，不会隐藏质量错误；评审与认证均持久化。</span><a href="#/governance">旧版数据治理</a><a href="#/hive">Hive 表与血缘 →</a></div>
      <div class="stat-grid">${statCard({ label: '统一资产', value: formatNumber(overview.totalAssets ?? overview.total ?? pages.assets.total), iconName: 'database', hint: `${formatNumber(overview.certifiedAssets)} 项已认证` })}${statCard({ label: '待处理问题', value: formatNumber(overview.openIssues ?? overview.issueCount), iconName: 'alert', hint: `${formatNumber(overview.qualityErrorAssets)} 项质量错误资产`, tone: 'orange' })}${statCard({ label: '平均健康分', value: formatNumber(overview.averageHealthScore), iconName: 'quality', hint: '评分与质量错误并列展示', tone: 'teal' })}${statCard({ label: '质量错误资产', value: formatNumber(overview.qualityErrorAssets), iconName: 'permission', hint: '质量错误不会被认证隐藏', tone: 'purple' })}</div>
      <div class="tabs governance-tabs" role="tablist" aria-label="统一资产视图"><button class="tab ${activeTab === 'assets' ? 'is-active' : ''}" data-asset-tab="assets">${icon('database', 15)}资产 360</button><button class="tab ${activeTab === 'issues' ? 'is-active' : ''}" data-asset-tab="issues">${icon('alert', 15)}问题工作流</button></div>
      <div id="assets-workspace">${activeTab === 'assets' ? renderAssetsTab() : renderIssuesTab()}</div>`;
    for (const name of Object.keys(pages)) bindPagination(root, pages[name], ({ page, size }) => {
      pages[name] = { ...pages[name], page, size };
      if (name === 'assets' || name === 'issues') return load();
      const source = name === 'columns' || name === 'reviews' ? detail?.[name] : name === 'quality' ? qualityRows() : name === 'lineage' ? lineageRows() : selectedIssue?.events || selectedIssue?.history || [];
      pages[name] = normalizePage(source || [], { page, size }); render();
    }, `asset-${name}`);
    root.querySelectorAll('[data-asset-tab]').forEach((button) => button.addEventListener('click', async () => { activeTab = button.dataset.assetTab; await load(); }));
    root.querySelector('#sync-assets')?.addEventListener('click', syncAssets);
    root.querySelector('#create-issue')?.addEventListener('click', () => openIssueEditor());
    root.querySelector('#asset-filter')?.addEventListener('submit', async (event) => { event.preventDefault(); filters = Object.fromEntries(new FormData(event.currentTarget).entries()); pages.assets.page = 1; selectedAsset = null; await loadAssets(); render(); });
      root.querySelector('#clear-asset-filter')?.addEventListener('click', async () => { filters = { q: '', assetType: '', certification: '' }; pages.assets.page = 1; selectedAsset = null; await loadAssets(); render(); });
    root.querySelector('#edit-asset')?.addEventListener('click', openAssetEditor);
    root.querySelector('#create-review')?.addEventListener('click', openReviewEditor);
    root.querySelector('#toggle-subscription')?.addEventListener('click', toggleSubscription);
  }

  function renderAssetsTab() {
    return `<form class="filter-bar filter-panel" id="asset-filter"><div class="search-box">${icon('search', 17)}<input name="q" type="search" value="${escapeHtml(filters.q)}" placeholder="搜索资产名称、来源键、负责人或标签" aria-label="搜索统一资产"></div><select name="assetType" aria-label="资产类型"><option value="">全部类型</option>${['HIVE_TABLE', 'LOCAL_TABLE', 'SEMANTIC_VIEW'].map((type) => `<option value="${type}" ${filters.assetType === type ? 'selected' : ''}>${type}</option>`).join('')}</select><select name="certification" aria-label="认证状态"><option value="">全部认证</option>${['CERTIFIED', 'IN_REVIEW', 'UNCERTIFIED', 'REJECTED'].map((status) => `<option value="${status}" ${filters.certification === status ? 'selected' : ''}>${status}</option>`).join('')}</select><button class="btn btn--secondary" type="submit">搜索</button><button class="btn btn--ghost" type="button" id="clear-asset-filter">重置</button></form>
      <section class="panel"><div class="panel__header"><div><h2>资产目录</h2><p>稳定 source/key 身份 · 共 ${pages.assets.total} 项</p></div></div>${dataTable({ rows: pages.assets.items, empty: '未找到资产', columns: [
        { label: '资产', value: (item) => `<button class="table-name-link" data-select-asset="${escapeHtml(item.id)}" data-asset-type="${escapeHtml(item.assetType || item.type || 'TABLE')}"><strong>${escapeHtml(item.name || item.assetName || item.sourceKey)}</strong><code>${escapeHtml(item.sourceKey || item.qualifiedName || item.id)}</code></button>`, html: true },
        { label: '类型 / 域', value: (item) => `${badge(item.assetType || item.type, 'brand')}<small class="cell-subtitle">${escapeHtml(item.domainCode || item.domain || 'GLOBAL')}</small>`, html: true },
        { label: '负责人', value: (item) => item.owner || item.ownerName || '—' },
        { label: '认证', value: (item) => `${badge(item.certificationStatus || 'UNCERTIFIED', item.certificationStatus === 'CERTIFIED' ? 'success' : 'neutral')}${renderV5Labels(item)}`, html: true },
        { label: '健康 / 问题', value: (item) => `${escapeHtml(formatNumber(item.healthScore ?? item.score))}<small class="cell-subtitle">${formatNumber(item.openIssueCount ?? item.issueCount)} 项问题</small>`, html: true },
        { label: '更新时间', value: (item) => formatDate(item.updatedAt || item.syncedAt), nowrap: true },
      ] })}${pagination(pages.assets, { label: '统一资产分页', name: 'asset-assets' })}</section>${renderAssetDetail()}`;
  }

  function renderAssetDetail() {
    if (!detail) return `<section class="panel mt-16">${emptyState('选择一项资产', '查看 360 元数据、质量、血缘、问题与评审历史')}</section>`;
    const assetType = detail.assetType || selectedAsset?.assetType || 'TABLE';
    const qualityErrors = listFrom(detail.quality, ['errors', 'issues']);
    return `<section class="panel mt-16 v5-asset-360"><div class="panel__header"><div><div class="cluster">${badge(assetType, 'brand')}${badge(detail.certificationStatus || 'UNCERTIFIED', detail.certificationStatus === 'CERTIFIED' ? 'success' : 'neutral')}${renderV5Labels(detail)}</div><h2 class="mt-16">${escapeHtml(detail.name || detail.assetName || detail.sourceKey)}</h2><p>${escapeHtml(detail.sourceKey || detail.qualifiedName || '')} · ${escapeHtml(detail.domainCode || detail.domain || 'GLOBAL')}</p></div><div class="v5-asset-score"><strong>${escapeHtml(formatNumber(detail.health?.score))}</strong><span>可解释健康分</span></div></div><div class="panel__body">
      <div class="v5-action-row">${permissions.edit ? `<button class="btn btn--secondary" id="edit-asset">${icon('edit', 14)}编辑归属与认证</button>` : ''}${permissions.create ? `<button class="btn btn--secondary" id="create-review">${icon('permission', 14)}提交评审</button>` : ''}${!detail.subscribed && permissions.create ? `<button class="btn btn--ghost" id="toggle-subscription">${icon('alert', 14)}订阅变更</button>` : ''}${detail.subscribed && permissions.edit ? `<button class="btn btn--ghost" id="toggle-subscription">${icon('alert', 14)}取消订阅</button>` : ''}</div>
      <dl class="definition-list v5-metadata"><div><dt>负责人</dt><dd>${escapeHtml(detail.owner || detail.ownerName || '—')}</dd></div><div><dt>业务域</dt><dd>${escapeHtml(detail.domainCode || detail.domain || 'GLOBAL')}</dd></div><div><dt>来源</dt><dd>${escapeHtml(detail.sourceType || detail.source || '—')}</dd></div><div><dt>问题</dt><dd>${formatNumber(detail.openIssueCount ?? detail.issueCount)} 项</dd></div><div class="span-2"><dt>标签</dt><dd>${parseTags(detail.tags).map((tag) => `<span class="tag">${escapeHtml(tag)}</span>`).join('') || '—'}</dd></div><div class="span-2"><dt>描述</dt><dd>${escapeHtml(detail.description || '—')}</dd></div></dl>
      ${qualityErrors.length ? `<div class="notice notice--danger">${icon('alert', 17)}<strong>质量错误不会被健康分隐藏</strong><span>当前有 ${qualityErrors.length} 条质量错误或失败结果，请在下方逐条核验。</span></div>` : ''}
      <div class="v5-section-title"><h3>列与策略</h3><span>字段元数据、分类与访问策略</span></div>${dataTable({ rows: pages.columns.items, empty: '暂无列元数据', compact: true, columns: [
        { label: '列', value: (item) => `<strong>${escapeHtml(item.name || item.columnName)}</strong><small class="cell-subtitle">${escapeHtml(item.dataType || item.type || '')}</small>`, html: true },
        { label: '分类', value: (item) => item.classification || item.sensitivity || '—' },
        { label: '策略', value: (item) => item.policy || item.policyName || item.accessPolicy || '—' },
        { label: '描述', value: (item) => item.description || item.comment || '—' },
      ] })}${pagination(pages.columns, { label: '资产列分页', name: 'asset-columns' })}
      <div class="v5-section-title"><h3>质量与健康分组成</h3><span>分数、说明和质量失败同时展示</span></div>${dataTable({ rows: pages.quality.items, empty: '暂无质量或评分数据', compact: true, columns: [
        { label: '类别', value: (item) => item.kind }, { label: '项目', value: (item) => item.name || item.ruleName || item.code || item.title || '—' },
        { label: '分值 / 状态', value: (item) => item.score !== undefined ? formatNumber(item.score) : v5StatusBadge(item.status || (item.passed === false ? 'FAILED' : 'UNKNOWN')), html: true },
        { label: '解释 / 错误', value: (item) => item.explanation || item.description || item.errorMessage || item.message || '—' },
      ] })}${pagination(pages.quality, { label: '资产质量分页', name: 'asset-quality' })}
      <div class="v5-section-title"><h3>血缘关系</h3><span>来源与下游影响</span></div>${dataTable({ rows: pages.lineage.items, empty: '暂无血缘边', compact: true, columns: [
        { label: '上游', value: (item) => item.sourceName || item.source || item.upstream || item.sourceAsset || '—' },
        { label: '下游', value: (item) => item.targetName || item.target || item.downstream || item.targetAsset || '—' },
        { label: '转换', value: (item) => item.transformType || item.relationType || item.type || '—' },
      ] })}${pagination(pages.lineage, { label: '资产血缘分页', name: 'asset-lineage' })}${jsonDetails(detail.lineage, '完整血缘与节点信息')}
      <div class="v5-section-title"><h3>评审与认证历史</h3><span>评审人、结论、时间与意见</span></div>${dataTable({ rows: pages.reviews.items, empty: '暂无评审记录', compact: true, columns: [
        { label: '评审人', value: (item) => item.reviewerName || item.reviewer || item.createdBy || '—' },
        { label: '结论', value: (item) => v5StatusBadge(item.decision || item.status), html: true },
        { label: '认证', value: (item) => item.certificationStatus || '—' },
        { label: '意见', value: (item) => item.comment || item.reason || '—' },
        { label: '时间', value: (item) => formatDate(item.createdAt || item.reviewedAt), nowrap: true },
      ] })}${pagination(pages.reviews, { label: '资产评审分页', name: 'asset-reviews' })}</div></section>`;
  }

  function renderIssuesTab() {
    return `<div class="v4-split v4-split--wide"><section class="panel"><div class="panel__header"><div><h2>资产问题</h2><p>OPEN → IN_PROGRESS → RESOLVED → VERIFIED → CLOSED</p></div></div>${dataTable({ rows: pages.issues.items, empty: '暂无资产问题', columns: [
      { label: '问题', value: (item) => `<button class="table-name-link" data-select-issue="${escapeHtml(item.id)}"><strong>${escapeHtml(item.title || item.name)}</strong><code>${escapeHtml(item.assetName || item.assetId)}</code></button>${renderV5Labels(item)}`, html: true },
      { label: '严重度', value: (item) => badge(item.severity, ['HIGH', 'CRITICAL'].includes(item.severity) ? 'danger' : 'warning'), html: true },
      { label: '状态', value: (item) => v5StatusBadge(item.status), html: true },
      { label: '处理人 / 截止', value: (item) => `${escapeHtml(item.assignee || '未分配')}<small class="cell-subtitle">${escapeHtml(formatDate(item.dueDate))}</small>`, html: true },
      { label: '操作', align: 'right', value: (item) => permissions.edit ? `<button class="btn btn--ghost btn--sm" data-edit-issue="${escapeHtml(item.id)}">${icon('edit', 13)}更新</button>` : '—', html: true },
    ] })}${pagination(pages.issues, { label: '资产问题分页', name: 'asset-issues' })}</section><section class="panel"><div class="panel__header"><div><h2>追加式事件历史</h2><p>${selectedIssue ? escapeHtml(selectedIssue.title) : '选择问题查看不可变事件'}</p></div>${selectedIssue && permissions.create ? `<button class="btn btn--secondary btn--sm" id="add-issue-event">${icon('plus', 13)}追加事件</button>` : ''}</div><div class="panel__body">${selectedIssue ? `${v5StatusBadge(selectedIssue.status)}${renderV5Labels(selectedIssue)}<p>${escapeHtml(selectedIssue.description || '')}</p>` : ''}${dataTable({ rows: pages.events.items, empty: '暂无事件', compact: true, columns: [
      { label: '事件', value: (item) => item.eventType || item.type || 'COMMENT' }, { label: '内容', value: (item) => item.message || item.comment || item.detail || '—' },
      { label: '操作人', value: (item) => item.actor || item.createdBy || '—' }, { label: '时间', value: (item) => formatDate(item.createdAt), nowrap: true },
    ] })}${pagination(pages.events, { label: '问题事件分页', name: 'asset-events' })}</div></section></div>`;
  }

  async function syncAssets() {
    if (!await confirmDialog({ title: '同步统一资产', message: '将幂等同步 Hive、本地业务表和语义视图，并保留人工维护的负责人、标签和认证元数据。', confirmText: '开始同步' })) return;
    try { const payload = await api.post('/assets/sync', {}, { timeout: 180000 }); notifyOperation(payload, { successMessage: '统一资产同步已完成，人工元数据已保留' }); await loadAssets(); render(); }
    catch (error) { toast(error.message, 'danger', 7000); }
  }

  function openAssetEditor() {
    openModal({
      title: '编辑资产归属与认证', description: '人工元数据会在后续幂等同步中保留。', submitText: '保存资产元数据',
      content: `<div class="form-grid">${field('owner', '负责人', { value: detail.owner || detail.ownerName, required: true })}${field('domainCode', '业务域', { value: detail.domainCode || detail.domain || 'GLOBAL', required: true })}${field('certification', '认证状态', { options: ['UNCERTIFIED', 'IN_REVIEW', 'CERTIFIED', 'REJECTED'], value: detail.certificationStatus || 'UNCERTIFIED', required: true })}${field('tags', '标签', { value: parseTags(detail.tags).join(', ') })}<div class="span-2">${field('description', '资产描述', { type: 'textarea', value: detail.description, rows: 4 })}</div></div>`,
      onSubmit: async (data, _form, close) => { const values = Object.fromEntries(data.entries()); values.tags = parseTags(values.tags).join(', '); const payload = await api.put(`/assets/${encodeURIComponent(selectedAsset.assetType)}/${encodeURIComponent(selectedAsset.id)}`, values); close(); notifyOperation(payload, { successMessage: '资产归属、标签与认证元数据已保存' }); await loadDetail(); },
    });
  }

  function openIssueEditor(issue = null) {
    openModal({
      title: issue ? '更新资产问题' : '登记资产问题', description: '问题状态与处理过程会持久化；每次补充说明通过追加事件留痕。', size: 'lg', submitText: issue ? '保存问题状态' : '创建问题',
      content: `<div class="form-grid">${field('assetType', '资产类型', { value: issue?.assetType || selectedAsset?.assetType || 'LOCAL_TABLE', required: true })}${field('assetId', '资产 ID', { value: issue?.assetId || selectedAsset?.id, required: true })}<div class="span-2">${field('title', '问题标题', { value: issue?.title, required: true })}</div>${field('severity', '严重度', { options: SEVERITIES, value: issue?.severity || 'MEDIUM', required: true })}${field('status', '工作流状态', { options: ISSUE_STATUSES, value: issue?.status || 'OPEN', required: true })}${field('assigneeId', '处理人用户 ID', { type: 'number', min: 1, value: issue?.assigneeId || state.user.id, help: '使用平台用户 ID，不把显示名称当作权限身份' })}${field('dueAt', '截止时间', { type: 'datetime-local', value: String(issue?.dueAt || '').slice(0, 16) })}<div class="span-2">${field('description', '问题说明', { type: 'textarea', rows: 5, value: issue?.description, required: true })}</div></div>`,
      onSubmit: async (data, _form, close) => {
        const values = Object.fromEntries(data.entries());
        values.assetId = Number(values.assetId); if (values.assigneeId) values.assigneeId = Number(values.assigneeId); else delete values.assigneeId;
        if (!values.dueAt) delete values.dueAt;
        const payload = issue ? await api.put(`/assets/issues/${encodeURIComponent(issue.id)}`, values) : await api.post('/assets/issues', values);
        close(); notifyOperation(payload, { successMessage: issue ? '问题工作流状态已保存' : '资产问题已登记' }); activeTab = 'issues'; selectedIssue = issue || payload; await loadIssues(); render();
      },
    });
  }

  function openEventEditor() {
    openModal({
      title: '追加问题事件', description: '历史事件不可覆盖；状态变更请同时使用问题更新操作。', submitText: '追加事件',
      content: `<div class="form-stack">${field('eventType', '事件类型', { options: ['COMMENT', 'ASSIGNMENT', 'STATUS_CHANGE', 'EVIDENCE', 'VERIFICATION'], value: 'COMMENT', required: true })}${field('comment', '事件内容 / 证据', { type: 'textarea', rows: 6, required: true })}</div>`,
      onSubmit: async (data, _form, close) => { const values = Object.fromEntries(data.entries()); const payload = await api.post(`/assets/issues/${encodeURIComponent(selectedIssue.id)}/events`, values); close(); notifyOperation(payload, { successMessage: '问题事件已追加，历史记录未被覆盖' }); await loadIssues(); render(); },
    });
  }

  function openReviewEditor() {
    openModal({
      title: '提交资产评审', description: '评审记录和认证结果会持久化，不是仅更新页面徽章。', submitText: '保存评审',
      content: `<div class="form-stack">${field('status', '评审结论', { options: ['PENDING', 'IN_REVIEW', 'APPROVED', 'REJECTED'], value: 'APPROVED', required: true })}${field('comment', '评审意见', { type: 'textarea', rows: 5, required: true })}</div>`,
      onSubmit: async (data, _form, close) => { const values = Object.fromEntries(data.entries()); const payload = await api.post(`/assets/${encodeURIComponent(selectedAsset.assetType)}/${encodeURIComponent(selectedAsset.id)}/reviews`, values); close(); notifyOperation(payload, { successMessage: '资产评审与认证结果已持久化' }); await loadDetail(); },
    });
  }

  async function toggleSubscription() {
    const path = `/assets/${encodeURIComponent(selectedAsset.assetType)}/${encodeURIComponent(selectedAsset.id)}/subscribe`;
    try { if (detail.subscribed) await api.delete(path); else await api.post(path, {}); toast(detail.subscribed ? '已取消资产变更订阅' : '已订阅资产变更'); await loadDetail(); }
    catch (error) { toast(error.message, 'danger'); }
  }

  root.addEventListener('click', (event) => {
    const asset = event.target.closest('[data-select-asset]');
    if (asset) { selectedAsset = { id: asset.dataset.selectAsset, assetType: asset.dataset.assetType }; detail = null; render(); loadDetail().catch((error) => toast(error.message, 'danger')); return; }
    const issue = event.target.closest('[data-select-issue]');
    if (issue) { selectedIssue = pages.issues.items.find((item) => String(item.id) === issue.dataset.selectIssue); pages.events = normalizePage(selectedIssue?.events || selectedIssue?.history || [], { page: 1, size: pages.events.size }); render(); return; }
    const edit = event.target.closest('[data-edit-issue]');
    if (edit) { openIssueEditor(pages.issues.items.find((item) => String(item.id) === edit.dataset.editIssue)); return; }
    if (event.target.closest('#add-issue-event')) openEventEditor();
  });
  await load();
}
