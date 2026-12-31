import { badge, bindRetry, emptyState, field, openModal, pageHeader, skeletonPage, toast } from '../core/components.js?v=5.0.0';
import { icon } from '../core/icons.js?v=5.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=5.0.0';
import { can } from '../core/permissions.js?v=5.0.0';
import { escapeHtml, formatDate } from '../core/utils.js?v=5.0.0';

export async function renderReports(ctx) {
  const { root, api, state } = ctx;
  let reports = [];
  let allReports = [];
  let pageInfo = normalizePage([], { size: 10 });
  const creatable = can(state, 'reports.create');
  const downloadable = can(state, 'reports.download');
  root.innerHTML = skeletonPage(3);

  async function load() {
    try {
      allReports = await api.get('/reports');
      pageInfo = normalizePage(allReports, pageInfo);
      reports = pageInfo.items;
      render();
    } catch (error) { bindRetry(root, error, load); }
  }

  function render() {
    root.innerHTML = `${pageHeader('报告中心', '基于真实问数结果同步生成持久化分析报告，支持 HTML 与 Markdown 下载。', can(state, 'deliverables.view') ? `<a class="btn btn--secondary" href="#/deliverables">${icon('report', 16)}分析交付中心</a>` : '', 'REPORT CENTER')}
      <div class="report-layout"><section class="panel"><div class="panel__header"><div class="panel-title">${icon('report', 18)}<h2>生成新报告</h2></div></div><div class="panel__body">${creatable ? `<form class="form-stack" id="report-form">${field('title', '报告标题', { required: true, placeholder: '例如：区域经营表现分析' })}${field('format', '文件格式', { options: [{ value: 'HTML', label: 'HTML · 可视化网页报告' }, { value: 'MARKDOWN', label: 'Markdown · 纯文本报告' }], value: 'HTML', required: true })}${field('question', '分析问题', { type: 'textarea', rows: 7, required: true, placeholder: '清晰描述希望分析的业务问题、维度与时间范围' })}<button class="btn btn--primary btn--lg" id="generate-report" type="submit">${icon('report', 17)}生成报告</button><p class="text-muted mb-0">生成过程会执行真实数据查询，耗时取决于模型响应。</p></form>` : emptyState('当前角色仅可查看报告', '分析师或管理员可以生成新报告')}</div></section>
      <section class="panel"><div class="panel__header"><div><h2>报告文件</h2><p>共 ${pageInfo.total} 份可访问报告</p></div><button class="icon-btn" id="refresh-reports" aria-label="刷新报告">${icon('refresh', 17)}</button></div><div class="panel__body">${renderReportList()}</div></section></div>`;
    bindPagination(root, pageInfo, ({ page, size }) => {
      pageInfo = normalizePage(allReports, { page, size }); reports = pageInfo.items; render();
    });
    root.querySelector('#refresh-reports').addEventListener('click', async () => { root.innerHTML = skeletonPage(3); await load(); });
    root.querySelector('#report-form')?.addEventListener('submit', async (event) => {
      event.preventDefault();
      const form = event.currentTarget;
      const button = root.querySelector('#generate-report');
      button.disabled = true; button.innerHTML = '<span class="spinner"></span>正在生成，请稍候';
      try {
        const payload = Object.fromEntries(new FormData(form).entries());
        const report = await api.post('/reports', payload, { timeout: 240000 });
        toast('报告已生成并保存');
        await load();
        if (report?.id) downloadReport(report.id, report.title || payload.title, report.format || payload.format);
      } catch (error) { toast(error.message, 'danger', 7000); }
      finally { if (button.isConnected) { button.disabled = false; button.innerHTML = `${icon('report', 17)}生成报告`; } }
    });
  }

  function renderReportList() {
    if (!reports.length) return emptyState('暂无分析报告', creatable ? '填写左侧表单生成第一份真实数据报告' : '你创建的报告将在这里显示');
    return `<div class="report-list">${reports.map((report) => `<article class="report-item"><div class="report-item__icon">${icon('report', 20)}</div><div class="report-item__body"><h3 title="${escapeHtml(report.title)}">${escapeHtml(report.title)}</h3><p>${escapeHtml(formatDate(report.createdAt || report.updatedAt))} · ${escapeHtml(report.owner || report.username || '')}</p><div class="cluster mt-16">${badge(report.format || 'HTML', 'brand')}${report.question ? `<span class="text-muted" title="${escapeHtml(report.question)}">${escapeHtml(report.question.slice(0, 36))}${report.question.length > 36 ? '…' : ''}</span>` : ''}</div></div>${downloadable ? `<button class="btn btn--ghost btn--sm" data-download-report="${escapeHtml(report.id)}">${icon('download', 15)}下载</button>` : ''}</article>`).join('')}</div>${pagination(pageInfo, { label: '报告文件分页' })}`;
  }

  async function downloadReport(id, title, format) {
    try { await api.download(`/reports/${encodeURIComponent(id)}/download`, `${title || 'analysis-report'}.${String(format).toUpperCase() === 'MARKDOWN' ? 'md' : 'html'}`); toast('报告下载已开始'); }
    catch (error) { toast(error.message, 'danger'); }
  }

  root.addEventListener('click', (event) => {
    const button = event.target.closest('[data-download-report]');
    if (!button) return;
    const report = reports.find((item) => String(item.id) === button.dataset.downloadReport);
    button.disabled = true;
    downloadReport(report.id, report.title, report.format).finally(() => { button.disabled = false; });
  });
  await load();
}
