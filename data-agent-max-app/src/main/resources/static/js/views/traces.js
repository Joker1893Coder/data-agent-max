import { badge, bindRetry, emptyState, pageHeader, skeletonPage, toast } from '../core/components.js?v=5.0.0';
import { icon } from '../core/icons.js?v=5.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=5.0.0';
import { can } from '../core/permissions.js?v=5.0.0';
import { escapeHtml, formatDate } from '../core/utils.js?v=5.0.0';
import { downloadJson, jsonDetails, statusBadge } from './v4-common.js?v=5.0.0';

export async function renderTraces(ctx) {
  const { root, api, state, navigate } = ctx;
  let pageInfo = normalizePage([], { size: 10 });
  let selectedId = window.location.hash.split('/')[2] || '';
  let trace = null;
  let traceError = null;
  let tab = 'timeline';
  let detailPages = { timeline: normalizePage([], { size: 10 }), evidence: normalizePage([], { size: 10 }), explanations: normalizePage([], { size: 10 }) };
  root.innerHTML = skeletonPage(3);

  async function load() {
    try {
      const payload = await api.get('/traces', { page: pageInfo.page, size: pageInfo.size });
      pageInfo = normalizePage(payload, { ...pageInfo, keys: ['traces'] });
      if (!selectedId) selectedId = pageInfo.items[0]?.taskId || '';
      render();
      if (selectedId) await loadTrace();
    } catch (error) { bindRetry(root, error, load); }
  }

  async function loadTrace() {
    traceError = null;
    try {
      trace = await api.get(`/traces/${encodeURIComponent(selectedId)}`);
      detailPages = {
        timeline: normalizePage(trace?.timeline || [], { size: detailPages.timeline.size }),
        evidence: normalizePage(trace?.evidence || [], { size: detailPages.evidence.size }),
        explanations: normalizePage(trace?.metricExplanations || [], { size: detailPages.explanations.size }),
      };
    } catch (error) { trace = null; traceError = error; }
    render();
  }

  function render() {
    root.innerHTML = `${pageHeader('执行轨迹与证据', '按时间线还原每个计划步骤、只读 SQL、指标解释与文档证据；回放永远创建新任务。', can(state, 'traces.export') && trace ? `<button class="btn btn--secondary" id="export-trace">${icon('download', 16)}导出当前轨迹 JSON</button>` : '', 'IMMUTABLE EVIDENCE TIMELINE')}
      <div class="v4-split"><section class="panel v4-master"><div class="panel__header"><div><h2>任务轨迹</h2><p>${pageInfo.total} 条可访问记录</p></div><button class="icon-btn" id="refresh-traces" aria-label="刷新轨迹">${icon('refresh', 17)}</button></div><div class="v4-list">${renderTraceList()}</div>${pagination(pageInfo, { label: '任务轨迹分页', name: 'trace-tasks' })}</section><section class="panel v4-detail">${renderTraceDetail()}</section></div>`;
    bindPagination(root, pageInfo, async ({ page, size }) => { pageInfo = { ...pageInfo, page, size }; selectedId = ''; trace = null; await load(); }, 'trace-tasks');
    for (const name of Object.keys(detailPages)) bindPagination(root, detailPages[name], ({ page, size }) => { detailPages[name] = normalizePage(sourceFor(name), { page, size }); render(); }, `trace-${name}`);
    root.querySelector('#refresh-traces')?.addEventListener('click', load);
    root.querySelector('#export-trace')?.addEventListener('click', () => { downloadJson(trace, `trace-${selectedId}.json`); toast('当前轨迹 JSON 已导出'); });
  }

  function renderTraceList() {
    if (!pageInfo.items.length) return emptyState('暂无执行轨迹', 'Agent 任务执行后，步骤与证据会持久化在这里');
    return pageInfo.items.map((item) => `<button class="v4-list-item ${String(item.taskId) === String(selectedId) ? 'is-active' : ''}" data-select-trace="${escapeHtml(item.taskId)}"><span class="v4-list-item__top"><strong>${escapeHtml(item.question || item.taskId)}</strong>${statusBadge(item.status)}</span><span class="v4-list-item__meta"><span>${item.stepCount ?? 0} 步 · ${item.queryCount ?? 0} 查询</span><span>${escapeHtml(formatDate(item.updatedAt || item.createdAt))}</span></span>${item.lastTraceId ? `<code>TRACE ${escapeHtml(item.lastTraceId)}</code>` : ''}</button>`).join('');
  }

  function renderTraceDetail() {
    if (!selectedId) return emptyState('选择一条轨迹', '查看不可覆盖的执行时间线和证据');
    if (traceError) return `<div class="error-state" role="alert"><h3>轨迹加载失败</h3><p>${escapeHtml(traceError.message)}</p><button class="btn btn--secondary" data-reload-trace>重试</button></div>`;
    if (!trace) return '<div class="panel__body"><div class="skeleton skeleton-panel"></div></div>';
    const task = trace.task || {};
    return `<div class="panel__header"><div><div class="cluster">${statusBadge(task.status)}${badge(task.domainCode || 'GLOBAL', 'neutral')}</div><h2 class="mt-16">${escapeHtml(task.question || selectedId)}</h2><p>任务 ${escapeHtml(selectedId)} · 原证据不会因回放被覆盖</p></div>${can(state, 'agent.execute') ? `<button class="btn btn--ghost btn--sm" data-replay-trace="${escapeHtml(selectedId)}">${icon('refresh', 14)}独立回放</button>` : ''}</div>
      <div class="panel__body">${(trace.warnings || []).length ? `<div class="notice notice--warning">${icon('alert', 16)}${escapeHtml((trace.warnings || []).join('；'))}</div>` : ''}<div class="tabs governance-tabs" role="tablist" aria-label="轨迹详情"><button class="tab ${tab === 'timeline' ? 'is-active' : ''}" data-trace-tab="timeline">时间线 · ${trace.timeline?.length || 0}</button><button class="tab ${tab === 'evidence' ? 'is-active' : ''}" data-trace-tab="evidence">SQL / 证据 · ${trace.evidence?.length || 0}</button><button class="tab ${tab === 'explanations' ? 'is-active' : ''}" data-trace-tab="explanations">指标解释 · ${trace.metricExplanations?.length || 0}</button></div>${renderTab()}</div>`;
  }

  function sourceFor(name) { return name === 'timeline' ? trace?.timeline || [] : name === 'evidence' ? trace?.evidence || [] : trace?.metricExplanations || []; }

  function renderTab() {
    const info = detailPages[tab];
    let content;
    if (!info.items.length) content = emptyState(tab === 'timeline' ? '暂无时间线' : tab === 'evidence' ? '暂无证据' : '暂无指标解释', '空结果会保持为空，不会补造执行证据');
    else if (tab === 'timeline') content = `<div class="v4-timeline">${info.items.map((step) => `<article class="v4-timeline-item"><div class="v4-timeline-marker">${escapeHtml(step.sequenceNo ?? '·')}</div><div class="v4-timeline-content"><div class="v4-section-title"><div><h4>${escapeHtml(step.title || step.stepType)}</h4><span>${escapeHtml(formatDate(step.createdAt))} · ${escapeHtml(step.durationMs ?? 0)} ms · attempt ${escapeHtml(step.attempts ?? 0)}</span></div>${statusBadge(step.status)}</div>${step.traceId ? `<code class="v4-trace-id">${escapeHtml(step.traceId)}</code>` : ''}${step.errorMessage ? `<p class="v4-safe-error">${escapeHtml(step.errorMessage)}</p>` : ''}${step.sql ? `<details class="sql-details"><summary>SQL</summary><pre>${escapeHtml(step.sql)}</pre></details>` : ''}${jsonDetails(step.output, '输出与校验')}</div></article>`).join('')}</div>`;
    else if (tab === 'evidence') content = `<div class="v4-evidence-list">${info.items.map((item, index) => `<article class="v4-evidence-card"><div>${icon('audit', 18)}<strong>${escapeHtml(item.metric || item.title || item.documentTitle || `证据 ${index + 1}`)}</strong>${item.stepId ? badge(`STEP ${item.stepId}`, 'brand') : ''}</div><p>${escapeHtml(item.explanation || item.content || item.text || item.snippet || '已持久化证据')}</p>${item.traceId || item.chunkId ? `<code>${escapeHtml(item.traceId || item.chunkId)}</code>` : ''}${item.sql ? `<details class="sql-details"><summary>证据 SQL</summary><pre>${escapeHtml(item.sql)}</pre></details>` : ''}${jsonDetails(item, '完整证据')}</article>`).join('')}</div>`;
    else content = `<div class="v4-explanation-list">${info.items.map((item) => `<article><h3>${escapeHtml(item.metric || item.metricCode || item.title || '指标解释')}</h3><p>${escapeHtml(item.explanation || item.definition || item.text || JSON.stringify(item))}</p>${item.assumptions ? `<small>${escapeHtml(Array.isArray(item.assumptions) ? item.assumptions.join('；') : item.assumptions)}</small>` : ''}</article>`).join('')}</div>`;
    return `${content}${pagination(info, { label: `轨迹${tab}分页`, name: `trace-${tab}` })}`;
  }

  root.addEventListener('click', async (event) => {
    const select = event.target.closest('[data-select-trace]');
    if (select) { selectedId = select.dataset.selectTrace; trace = null; traceError = null; render(); await loadTrace(); return; }
    if (event.target.closest('[data-reload-trace]')) { await loadTrace(); return; }
    const tabButton = event.target.closest('[data-trace-tab]');
    if (tabButton) { tab = tabButton.dataset.traceTab; render(); return; }
    const replay = event.target.closest('[data-replay-trace]');
    if (replay) {
      replay.disabled = true;
      try { const task = await api.post(`/agent/tasks/${encodeURIComponent(replay.dataset.replayTrace)}/replay`, {}); toast('已创建新回放任务，历史证据保持不变'); navigate(`agent/${task.id}`); }
      catch (error) { toast(error.message, 'danger'); replay.disabled = false; }
    }
  });
  await load();
}
