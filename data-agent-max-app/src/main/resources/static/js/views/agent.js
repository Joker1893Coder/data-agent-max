import { badge, bindRetry, confirmDialog, emptyState, field, formValues, openModal, pageHeader, skeletonPage, toast } from '../core/components.js?v=4.0.0';
import { icon } from '../core/icons.js?v=4.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=4.0.0';
import { can } from '../core/permissions.js?v=4.0.0';
import { escapeHtml, formatDate, formatNumber } from '../core/utils.js?v=4.0.0';
import { citationsOf, jsonDetails, renderAnalysisLabels, statusBadge, stepProgress } from './v4-common.js?v=4.0.0';

export async function renderAgent(ctx) {
  const { root, api, state, navigate } = ctx;
  let pageInfo = normalizePage([], { size: 10 });
  let stepsPage = normalizePage([], { size: 10 });
  let selectedId = window.location.hash.split('/')[2] || '';
  let deepLink = selectedId;
  let detail = null;
  let detailError = null;
  let busy = false;
  root.innerHTML = skeletonPage(4);

  async function load() {
    try {
      const payload = await api.get('/agent/tasks', { page: pageInfo.page, size: pageInfo.size });
      pageInfo = normalizePage(payload, { ...pageInfo, keys: ['tasks'] });
      if (deepLink) { selectedId = deepLink; deepLink = ''; }
      else if (!pageInfo.items.some((item) => String(item.id) === String(selectedId))) selectedId = pageInfo.items[0]?.id || '';
      render();
      if (selectedId) await loadDetail();
      else { detail = null; render(); }
    } catch (error) { bindRetry(root, error, load); }
  }

  async function loadDetail() {
    detailError = null;
    try {
      detail = await api.get(`/agent/tasks/${encodeURIComponent(selectedId)}`);
      stepsPage = normalizePage(detail?.steps || [], { ...stepsPage, page: 1 });
    } catch (error) { detail = null; detailError = error; }
    render();
  }

  function render() {
    root.innerHTML = `${pageHeader('自主分析 Agent', '从开放业务问题到可验证结论：计划、查询、校验、纠错与证据全程留痕。', can(state, 'agent.create') ? `<button class="btn btn--primary" id="create-agent-task">${icon('plus', 16)}新建开放问题</button>` : '', 'AUTONOMOUS · EVIDENCE FIRST')}
      <div class="notice">${icon('info', 17)}<span>只执行受控只读分析，不接受自主 SQL 或隐式写入。确定性 / 本地分析、DEMO 与统计预测会明确标识；贡献排名不代表因果关系。</span></div>
      <div class="v4-split"><section class="panel v4-master"><div class="panel__header"><div><h2>分析任务</h2><p>共 ${pageInfo.total} 个可访问任务</p></div><button class="icon-btn" id="refresh-agent" aria-label="刷新任务">${icon('refresh', 17)}</button></div><div class="v4-list">${renderTasks()}</div>${pagination(pageInfo, { label: 'Agent 任务分页', name: 'agent-tasks' })}</section><section class="panel v4-detail" id="agent-detail">${renderDetail()}</section></div>`;
    bindPagination(root, pageInfo, async ({ page, size }) => { pageInfo = { ...pageInfo, page, size }; await load(); }, 'agent-tasks');
    bindPagination(root, stepsPage, ({ page, size }) => { stepsPage = normalizePage(detail?.steps || [], { page, size }); render(); }, 'agent-steps');
    root.querySelector('#create-agent-task')?.addEventListener('click', openTaskEditor);
    root.querySelector('#refresh-agent')?.addEventListener('click', load);
  }

  function renderTasks() {
    if (!pageInfo.items.length) return emptyState('暂无分析任务', can(state, 'agent.create') ? '从一个开放问题开始，例如“本月销售为何下降？”' : '当前没有可访问的任务');
    return pageInfo.items.map((task) => `<button class="v4-list-item ${String(task.id) === String(selectedId) ? 'is-active' : ''}" data-select-task="${escapeHtml(task.id)}"><span class="v4-list-item__top"><strong>${escapeHtml(task.question || '未命名问题')}</strong>${statusBadge(task.status)}</span><span class="v4-list-item__meta"><span>${escapeHtml(task.domainCode || 'GLOBAL')}</span><span>${escapeHtml(formatDate(task.createdAt))}</span></span></button>`).join('');
  }

  function renderDetail() {
    if (!selectedId) return emptyState('选择一个任务', '查看计划步骤、执行状态和可验证结论');
    if (detailError) return `<div class="error-state" role="alert"><h3>任务详情加载失败</h3><p>${escapeHtml(detailError.message)}</p><button class="btn btn--secondary" data-retry-detail="${escapeHtml(selectedId)}">重试</button></div>`;
    if (!detail) return '<div class="panel__body"><div class="skeleton skeleton-panel"></div></div>';
    const steps = detail.steps || [];
    const progress = stepProgress(steps, detail.status);
    const delivery = steps.find((step) => step.stepType === 'DELIVERY')?.output || {};
    const conclusion = detail.summary || delivery.conclusion || '';
    const evidence = citationsOf(delivery).length ? citationsOf(delivery) : citationsOf(detail);
    return `<div class="panel__header"><div><div class="cluster">${statusBadge(detail.status)}${renderAnalysisLabels({ plan: detail.plan, delivery })}</div><h2 class="mt-16">${escapeHtml(detail.question)}</h2><p>${escapeHtml(detail.domainCode || 'GLOBAL')} · 更新于 ${escapeHtml(formatDate(detail.updatedAt))}</p></div><button class="icon-btn" data-retry-detail="${escapeHtml(detail.id)}" aria-label="刷新任务详情">${icon('refresh', 17)}</button></div>
      <div class="panel__body"><div class="v4-action-row">${can(state, 'agent.execute') && !['RUNNING', 'SUCCEEDED'].includes(detail.status) ? `<button class="btn btn--primary" data-task-action="${detail.status === 'FAILED' ? 'retry' : 'execute'}" data-task-id="${escapeHtml(detail.id)}" ${busy ? 'disabled' : ''}>${icon('play', 16)}${detail.status === 'FAILED' ? '有限重试（最多一次）' : detail.status === 'WAITING_REVIEW' ? '确认复核并继续' : '执行分析'}</button>` : ''}${can(state, 'agent.execute') ? `<button class="btn btn--ghost" data-task-action="replay" data-task-id="${escapeHtml(detail.id)}">${icon('refresh', 15)}创建新回放</button>` : ''}${can(state, 'traces.view') ? `<button class="btn btn--ghost" data-open-trace="${escapeHtml(detail.id)}">${icon('audit', 15)}完整轨迹</button>` : ''}${can(state, 'deliverables.create') && detail.status === 'SUCCEEDED' ? `<button class="btn btn--secondary" data-create-deliverable="${escapeHtml(detail.id)}">${icon('report', 15)}生成交付物</button>` : ''}</div>
      <div class="v4-progress" aria-label="计划进度 ${progress.percent}%"><div><strong>计划步骤进度</strong><span>${progress.completed}/${progress.total || '—'} 步 · ${progress.percent}%</span></div><progress class="progress" max="100" value="${progress.percent}">${progress.percent}%</progress></div>
      ${detail.requiresReview || detail.status === 'WAITING_REVIEW' ? `<div class="notice notice--warning">${icon('alert', 16)}此任务启用了人工复核。等待复核时不会继续执行或对外投递。</div>` : ''}
      <section class="v4-conclusion"><div class="v4-section-title"><h3>分析结论</h3>${detail.confidence !== null && detail.confidence !== undefined ? badge(`置信度 ${formatNumber(detail.confidence)}`, 'neutral') : ''}</div>${conclusion ? `<p>${escapeHtml(conclusion)}</p>` : emptyState(detail.status === 'FAILED' ? '任务未形成结论' : '结论尚未生成', detail.status === 'FAILED' ? '请查看步骤错误；修复后可进行一次有界重试' : '执行并完成所有校验步骤后展示结论')}${evidence.length ? `<div class="v4-evidence-strip">${evidence.slice(0, 4).map((item) => `<span>${icon('audit', 12)}${escapeHtml(item.stepId || item.traceId || item.metric || item.chunkId || '已记录证据')}</span>`).join('')}</div>` : ''}</section>
      <section><div class="v4-section-title"><h3>计划与执行步骤</h3><span>${steps.length} 个持久化步骤</span></div>${renderSteps()}</section></div>`;
  }

  function renderSteps() {
    if (!stepsPage.items.length) return `${emptyState('暂无步骤', detail?.plan ? '计划已生成，执行后将记录每一步输入、输出、SQL 和轨迹' : '创建执行计划后显示步骤')}${jsonDetails(detail?.plan, '查看计划 JSON')}${pagination(stepsPage, { label: 'Agent 步骤分页', name: 'agent-steps' })}`;
    return `<div class="v4-timeline">${stepsPage.items.map((step) => `<article class="v4-timeline-item"><div class="v4-timeline-marker">${escapeHtml(step.sequenceNo ?? '·')}</div><div class="v4-timeline-content"><div class="v4-section-title"><div><h4>${escapeHtml(step.title || step.stepType)}</h4><span>${escapeHtml(step.stepType || 'STEP')} · 尝试 ${escapeHtml(step.attempts ?? 0)} 次 · ${escapeHtml(step.durationMs ?? 0)} ms</span></div>${statusBadge(step.status)}</div>${step.traceId ? `<code class="v4-trace-id">TRACE ${escapeHtml(step.traceId)}</code>` : ''}${step.errorMessage ? `<p class="v4-safe-error">${escapeHtml(step.errorMessage)}</p>` : ''}${step.sql ? `<details class="sql-details"><summary>只读 SQL 与执行证据</summary><pre>${escapeHtml(step.sql)}</pre></details>` : ''}${jsonDetails(step.input, '输入')}${jsonDetails(step.output, '输出 / 证据')}</div></article>`).join('')}</div>${pagination(stepsPage, { label: 'Agent 步骤分页', name: 'agent-steps' })}`;
  }

  function openTaskEditor() {
    openModal({
      title: '提出开放分析问题', description: '适合销售下降、经营对比、维度拆解等可验证问题。', submitText: '创建分析计划', size: 'lg',
      content: `<div class="form-stack">${field('question', '业务问题', { type: 'textarea', rows: 6, required: true, placeholder: '例如：本月销售额为什么下降？请对比上月和去年同期，并按区域、渠道、品类拆解。' })}${field('domainCode', '业务域编码', { value: 'GLOBAL', required: true, placeholder: 'GLOBAL', help: '服务端会校验当前用户的域成员资格与数据权限' })}${field('humanReview', '人工复核', { options: [{ value: 'true', label: '执行前暂停，等待我确认计划' }, { value: 'false', label: '直接执行受控只读计划' }], value: 'true', required: true })}</div>`,
      onSubmit: async (data, form, close) => {
        const values = formValues(data, form); values.humanReview = values.humanReview === 'true' || values.humanReview === true;
        const task = await api.post('/agent/tasks', values); close(); selectedId = task.id; toast('任务与分析计划已创建'); await load();
      },
    });
  }

  async function taskAction(id, action) {
    if (busy) return;
    if (action === 'retry' && !await confirmDialog({ title: '有限重试', message: '将保留原始失败证据，并追加一次有界安全重试。每个任务最多人工重试一次，是否继续？', confirmText: '追加一次重试' })) return;
    busy = true; render();
    try {
      const path = action === 'replay' ? `/agent/tasks/${encodeURIComponent(id)}/replay`
        : action === 'retry' ? `/agent/tasks/${encodeURIComponent(id)}/retry` : `/agent/tasks/${encodeURIComponent(id)}/execute`;
      const result = await api.post(path, {}, { timeout: 240000 });
      if (action === 'replay') { selectedId = result.id; toast('已创建独立回放任务，尚未自动执行'); await load(); }
      else { detail = result; stepsPage = normalizePage(detail.steps || [], { ...stepsPage, page: 1 }); toast(detail.status === 'WAITING_REVIEW' ? '计划等待人工复核，尚未继续执行' : detail.status === 'FAILED' ? '执行失败，请查看安全错误与证据' : '任务状态已更新', detail.status === 'FAILED' ? 'danger' : 'success'); render(); await load(); }
    } catch (error) { toast(error.message, 'danger', 7000); }
    finally { busy = false; if (root.isConnected) render(); }
  }

  root.addEventListener('click', (event) => {
    const select = event.target.closest('[data-select-task]');
    if (select) { selectedId = select.dataset.selectTask; detail = null; detailError = null; render(); loadDetail(); return; }
    const retry = event.target.closest('[data-retry-detail]');
    if (retry) { selectedId = retry.dataset.retryDetail; detail = null; render(); loadDetail(); return; }
    const action = event.target.closest('[data-task-action]');
    if (action) { taskAction(action.dataset.taskId, action.dataset.taskAction); return; }
    const trace = event.target.closest('[data-open-trace]');
    if (trace) { navigate(`traces/${trace.dataset.openTrace}`); return; }
    const deliverable = event.target.closest('[data-create-deliverable]');
    if (deliverable) navigate(`deliverables/${deliverable.dataset.createDeliverable}`);
  });
  await load();
}
