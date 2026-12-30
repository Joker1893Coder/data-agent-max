import { lineChart } from '../core/charts.js?v=4.0.0';
import { badge, bindRetry, dataTable, emptyState, field, openModal, pageHeader, skeletonPage, statCard, toast } from '../core/components.js?v=4.0.0';
import { icon } from '../core/icons.js?v=4.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=4.0.0';
import { can } from '../core/permissions.js?v=4.0.0';
import { escapeHtml, formatDate, formatNumber } from '../core/utils.js?v=4.0.0';
import { deliverableExtension, jsonDetails, renderAnalysisLabels, statusBadge } from './v4-common.js?v=4.0.0';

const FORMATS = Object.freeze([
  { value: 'HTML', label: 'HTML · 可交互网页报告' }, { value: 'MARKDOWN', label: 'Markdown · 可审阅文本' },
  { value: 'PPTX', label: 'PPTX · 真实 Office Open XML 演示文稿' }, { value: 'JSON', label: 'JSON · 结构化结论与证据' },
]);

export function normalizeForecastPoints(points) {
  return (Array.isArray(points) ? points : []).map((point) => ({
    label: String(point?.month ?? '—'),
    value: point?.value === null || point?.value === undefined || point?.value === '' ? null : Number(point.value),
    raw: point,
  }));
}

export async function renderDeliverables(ctx) {
  const { root, api, state } = ctx;
  let pageInfo = normalizePage([], { size: 10 });
  let tasks = [];
  let taskError = '';
  let initialTaskId = window.location.hash.split('/')[2] || '';
  let forecastResult = null;
  let forecastActualPage = normalizePage([], { size: 10 });
  let forecastPointPage = normalizePage([], { size: 10 });
  root.innerHTML = skeletonPage(4);

  async function load() {
    try {
      const payload = await api.get('/deliverables', { page: pageInfo.page, size: pageInfo.size });
      pageInfo = normalizePage(payload, { ...pageInfo, keys: ['deliverables'] });
      taskError = '';
      if (can(state, 'agent.view')) {
        try {
          const taskPayload = await api.get('/agent/tasks', { page: 1, size: 50 });
          tasks = normalizePage(taskPayload, { size: 50, keys: ['tasks'] }).items.filter((task) => task.status === 'SUCCEEDED');
        } catch (error) { taskError = error.message; tasks = []; }
      }
      render();
      if (initialTaskId && can(state, 'deliverables.create')) openGenerator(initialTaskId);
    } catch (error) {
      bindRetry(root, error, load);
    }
  }

  function render() {
    const formats = new Set(pageInfo.items.map((item) => item.format));
    root.innerHTML = `${pageHeader('分析交付中心', '把已完成的 Agent 结论、贡献拆解、建议与证据打包为可审阅、可下载的正式交付物。', can(state, 'deliverables.create') ? `<button class="btn btn--primary" id="create-deliverable">${icon('plus', 16)}生成交付物</button>` : '', 'VERIFIED FINDINGS · FOUR FORMATS')}
      <div class="stat-grid">${statCard({ label: '可访问交付物', value: pageInfo.total, iconName: 'report', hint: '仅本人或明确共享的内容' })}${statCard({ label: '本页就绪', value: pageInfo.items.filter((item) => item.status === 'READY').length, iconName: 'check', tone: 'teal', hint: '以服务端 READY 状态为准' })}${statCard({ label: '本页格式', value: formats.size, iconName: 'dashboard', tone: 'purple', hint: 'HTML / Markdown / PPTX / JSON' })}${statCard({ label: '可用源任务', value: tasks.length || '—', iconName: 'audit', tone: 'orange', hint: '仅 SUCCEEDED Agent 任务' })}</div>
      <div class="notice">${icon('info', 17)}<span>PPTX 是 Apache POI 生成的真实 Office 文件，不是改扩展名的 HTML。统计预测只使用有界趋势外推，明确标记 STATISTICAL_FORECAST，不代表 AI 预测或因果关系。</span></div>
      ${taskError ? `<div class="notice notice--warning">${icon('alert', 16)}任务选项暂不可用：${escapeHtml(taskError)}。仍可查看和下载已有交付物。</div>` : ''}
      ${renderForecast()}
      <section class="panel"><div class="panel__header"><div><h2>交付物文件</h2><p>生成与下载均记录当前用户身份</p></div><button class="icon-btn" id="refresh-deliverables" aria-label="刷新交付物">${icon('refresh', 17)}</button></div><div class="panel__body">${renderFiles()}</div></section>`;
    root.querySelector('#create-deliverable')?.addEventListener('click', () => openGenerator());
    root.querySelector('#refresh-deliverables')?.addEventListener('click', load);
    root.querySelector('#forecast-form')?.addEventListener('submit', executeForecast);
    bindPagination(root, pageInfo, async ({ page, size }) => { pageInfo = { ...pageInfo, page, size }; await load(); }, 'deliverable-files');
    bindPagination(root, forecastActualPage, ({ page, size }) => { forecastActualPage = normalizePage(normalizeForecastPoints(forecastResult?.actualPoints), { page, size }); render(); }, 'forecast-actual');
    bindPagination(root, forecastPointPage, ({ page, size }) => { forecastPointPage = normalizePage(normalizeForecastPoints(forecastResult?.forecastPoints), { page, size }); render(); }, 'forecast-points');
  }

  function renderForecast() {
    const options = tasks.map((task) => ({ value: task.id, label: `${task.question} · ${task.domainCode}` }));
    return `<section class="panel v4-forecast-panel"><div class="panel__header"><div><h2>统计预测</h2><p>基于已完成任务的真实历史实际点，外推 1–6 个月；实际值与预测值分开标识</p></div>${badge('STATISTICAL_FORECAST', 'warning')}</div><div class="panel__body"><div class="v4-forecast-controls">${can(state, 'deliverables.execute') ? `<form class="form-stack" id="forecast-form">${options.length ? field('taskId', '已完成 Agent 任务', { options, value: forecastResult?.taskId || options[0]?.value, required: true }) : field('taskId', '已完成 Agent 任务 ID', { value: forecastResult?.taskId || initialTaskId, required: true, placeholder: '输入本人可访问的 SUCCEEDED 任务 ID', help: '服务端强制校验任务完成状态与所有权' })}${field('months', '预测月数', { type: 'number', value: forecastResult?.months || 3, min: 1, max: 6, step: 1, required: true, help: '仅允许 1–6 个月；不会自动生成交付文件' })}<button class="btn btn--secondary" type="submit">${icon('metric', 16)}生成统计外推</button></form>` : emptyState('当前仅可查看', '需要 deliverables.execute 权限才能生成统计预测')}<div class="notice notice--warning">${icon('alert', 16)}<span>仅作简单趋势参考。假设、实际点和预测点全部展示；不得解释为因果判断、AI 预测或确定性经营承诺。</span></div></div>${forecastResult ? renderForecastResult() : '<div class="v4-result-placeholder">选择已完成任务后，这里将展示 actualPoints、forecastPoints 与 STATISTICAL_FORECAST 假设。</div>'}</div></section>`;
  }

  function renderForecastResult() {
    const actual = normalizeForecastPoints(forecastResult.actualPoints);
    const forecast = normalizeForecastPoints(forecastResult.forecastPoints);
    const assumptions = Array.isArray(forecastResult.assumptions) ? forecastResult.assumptions : [];
    return `<div class="v4-forecast-result"><div class="v4-section-title"><div><h3>actualPoints ${actual.length} · forecastPoints ${forecast.length}</h3><span>任务 ${escapeHtml(forecastResult.taskId || '—')} · 业务域 ${escapeHtml(forecastResult.domainCode || 'GLOBAL')} · ${escapeHtml(forecastResult.months || forecast.length)} 个月 · TRACE ${escapeHtml(forecastResult.traceId || '—')}</span></div>${badge(forecastResult.method || 'STATISTICAL_FORECAST', 'neutral')}</div><div class="notice notice--warning"><strong>STATISTICAL_FORECAST 假设：</strong><span>${escapeHtml(assumptions.length ? assumptions.join('；') : '服务端未返回假设，请核对方法说明')}</span></div><div class="v4-forecast-grid">${renderForecastSeries('actual', actual, forecastActualPage)}${renderForecastSeries('forecast', forecast, forecastPointPage)}</div></div>`;
  }

  function renderForecastSeries(kind, rows, info) {
    const actual = kind === 'actual';
    const title = actual ? 'actualPoints · 实际值' : 'forecastPoints · 统计外推';
    return `<article class="v4-forecast-chart ${actual ? '' : 'is-forecast'}"><div class="v4-section-title"><h3>${title}</h3>${badge(actual ? 'ACTUAL' : 'STATISTICAL_FORECAST', actual ? 'brand' : 'warning')}</div>${lineChart(rows.filter((row) => Number.isFinite(row.value)), { labelKey: 'label', valueKey: 'value', title })}${dataTable({ rows: info.items, empty: actual ? '暂无实际点' : '暂无预测点', compact: true, columns: [{ label: '期间', key: 'label' }, { label: actual ? '实际值' : '预测值', value: (row) => formatNumber(row.value), align: 'right' }] })}${pagination(info, { label: `${title}分页`, name: actual ? 'forecast-actual' : 'forecast-points' })}</article>`;
  }

  async function executeForecast(event) {
    event.preventDefault();
    const button = event.currentTarget.querySelector('[type="submit"]'); button.disabled = true;
    const values = Object.fromEntries(new FormData(event.currentTarget).entries()); values.months = Number(values.months);
    try {
      forecastResult = await api.post('/deliverables/forecast', values, { timeout: 120000 });
      forecastActualPage = normalizePage(normalizeForecastPoints(forecastResult.actualPoints), { size: 10 });
      forecastPointPage = normalizePage(normalizeForecastPoints(forecastResult.forecastPoints), { size: 10 });
      toast(normalizeForecastPoints(forecastResult.forecastPoints).length ? '统计外推已生成，请核对假设；这不是 AI 预测' : '服务未返回预测点，未形成统计预测', normalizeForecastPoints(forecastResult.forecastPoints).length ? 'success' : 'warning');
      render();
    } catch (error) { forecastResult = null; toast(error.message, 'danger', 7000); render(); }
    finally { if (button.isConnected) button.disabled = false; }
  }

  function renderFiles() {
    if (!pageInfo.items.length) return `${emptyState('暂无交付物', can(state, 'deliverables.create') ? '从已完成且有证据的 Agent 任务生成第一份文件' : '当前没有可访问的交付物')}${pagination(pageInfo, { label: '交付物分页', name: 'deliverable-files' })}`;
    return `<div class="v4-file-grid">${pageInfo.items.map((item) => `<article class="v4-file-card"><div class="v4-file-type v4-file-type--${escapeHtml(String(item.format || '').toLowerCase())}">${escapeHtml(item.format || 'FILE')}</div><div class="v4-file-card__body"><div class="cluster">${statusBadge(item.status)}${renderAnalysisLabels(item)}</div><h3>${escapeHtml(item.title)}</h3><p>任务 ${escapeHtml(item.taskId || '—')}</p><span>${escapeHtml(formatDate(item.createdAt))} · ${escapeHtml(item.mimeType || 'application/octet-stream')}</span>${jsonDetails(item.evidence, '交付证据')}</div><div class="v4-file-card__actions">${can(state, 'deliverables.download') && item.status === 'READY' ? `<button class="btn btn--primary btn--sm" data-download-deliverable="${escapeHtml(item.id)}">${icon('download', 15)}下载 .${deliverableExtension(item.format)}</button>` : badge('尚未就绪', 'warning')}</div></article>`).join('')}</div>${pagination(pageInfo, { label: '交付物分页', name: 'deliverable-files' })}`;
  }

  function openGenerator(taskId = '') {
    initialTaskId = '';
    const options = tasks.map((task) => ({ value: task.id, label: `${task.question} · ${task.domainCode}` }));
    if (taskId && !options.some((option) => String(option.value) === String(taskId))) options.unshift({ value: taskId, label: `指定任务 ${taskId}` });
    openModal({
      title: '生成分析交付物', description: '仅允许已完成任务；文件内容保留结论、假设、SQL / Trace 与文档证据。', submitText: '生成文件',
      content: `<div class="form-stack">${options.length ? field('taskId', '已完成 Agent 任务', { options, value: taskId || options[0]?.value, required: true }) : field('taskId', '已完成 Agent 任务 ID', { value: taskId, required: true, placeholder: '输入 SUCCEEDED 任务 ID', help: '非本人任务或尚未完成的任务会被服务端拒绝' })}${field('title', '交付物标题', { required: true, placeholder: '例如：2026 年 12 月销售下降分析' })}${field('format', '文件格式', { options: FORMATS, value: 'PPTX', required: true })}</div>`,
      onSubmit: async (data, _form, close) => {
        const values = Object.fromEntries(data.entries());
        const created = await api.post('/deliverables', values, { timeout: 240000 });
        close();
        if (created.status === 'READY') toast(`${created.format} 交付物已生成`); else toast(`交付物当前状态：${created.status || '未知'}，尚未提供下载`, 'warning');
        await load();
      },
    });
  }

  root.addEventListener('click', async (event) => {
    const button = event.target.closest('[data-download-deliverable]');
    if (!button) return;
    const item = pageInfo.items.find((entry) => String(entry.id) === button.dataset.downloadDeliverable);
    if (!item) return;
    button.disabled = true;
    try {
      const filename = await api.download(`/deliverables/${encodeURIComponent(item.id)}/download`, `${item.title || 'analysis'}.${deliverableExtension(item.format)}`);
      toast(`下载已开始：${filename}`);
    } catch (error) { toast(error.message, 'danger', 7000); }
    finally { if (button.isConnected) button.disabled = false; }
  });
  await load();
}
