import { badge, bindRetry, dataTable, openModal, pageHeader, skeletonPage } from '../core/components.js?v=5.0.0';
import { icon } from '../core/icons.js?v=5.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=5.0.0';
import { escapeHtml, formatDate, formatNumber } from '../core/utils.js?v=5.0.0';
import { can } from '../core/permissions.js?v=5.0.0';

export async function renderAudit(ctx) {
  const { root, api, state } = ctx;
  let audits = [];
  let pageInfo = normalizePage([], { size: 20 });
  let filters = { status: '', q: '' };
  root.innerHTML = skeletonPage(3);

  async function load() {
    try {
      const response = await api.get('/audit', { ...filters, page: pageInfo.page, size: pageInfo.size });
      pageInfo = normalizePage(response, { ...pageInfo, keys: ['audits'] });
      audits = pageInfo.items;
      render();
    }
    catch (error) { bindRetry(root, error, load); }
  }

  function render() {
    root.innerHTML = `${pageHeader('审计追踪', '检索问数、SQL 与系统操作的端到端追踪记录，快速定位异常。', `<div class="cluster">${can(state, 'traces.view') ? `<a class="btn btn--secondary" href="#/traces">${icon('history', 16)}Agent 证据轨迹</a>` : ''}<button class="btn btn--ghost" id="refresh-audit">${icon('refresh', 16)}刷新</button></div>`, 'AUDIT TRAIL')}
      <form class="filter-bar filter-panel" id="audit-filter"><div class="search-box">${icon('search', 17)}<input name="q" type="search" value="${escapeHtml(filters.q)}" placeholder="搜索问题、用户或追踪 ID" aria-label="搜索审计"></div><select name="status" aria-label="筛选状态"><option value="">全部状态</option><option value="SUCCESS" ${filters.status === 'SUCCESS' ? 'selected' : ''}>成功</option><option value="FAILED" ${filters.status === 'FAILED' ? 'selected' : ''}>失败</option></select><button class="btn btn--secondary" type="submit">应用筛选</button><button class="btn btn--ghost" type="button" id="clear-audit-filter">重置</button></form>
      <section class="panel"><div class="panel__header"><div><h2>操作记录</h2><p>共 ${pageInfo.total} 条 · 当前 ${audits.length} 条，按时间倒序排列</p></div></div>${dataTable({
      rows: audits, empty: '没有匹配的审计记录',
      columns: [
        { label: '时间', value: (row) => formatDate(row.createdAt || row.timestamp), nowrap: true },
        { label: '用户', value: (row) => row.displayName || row.username || row.user || '—' },
        { label: '操作 / 问题', value: (row) => `<div class="primary-cell">${escapeHtml(row.question || row.action || row.operation || row.feature || '系统操作')}</div>${row.sql ? `<code title="${escapeHtml(row.sql)}">${escapeHtml(row.sql.slice(0, 80))}${row.sql.length > 80 ? '…' : ''}</code>` : ''}`, html: true },
        { label: '状态', value: (row) => badge(row.status || 'SUCCESS'), html: true },
        { label: '耗时', value: (row) => `${formatNumber(row.executionMs ?? row.durationMs)} ms` },
        { label: '追踪 ID', value: (row) => `<code>${escapeHtml(row.traceId || '—')}</code>`, html: true },
        { label: '操作', align: 'right', value: (row) => row.traceId ? `<button class="btn btn--ghost btn--sm" data-audit-trace="${escapeHtml(row.traceId)}">详情${icon('chevron', 13)}</button>` : '', html: true },
      ],
    })}${pagination(pageInfo, { label: '审计记录分页' })}</section>`;
    bindPagination(root, pageInfo, async ({ page, size }) => { pageInfo = { ...pageInfo, page, size }; await load(); });
    root.querySelector('#refresh-audit').addEventListener('click', async () => { root.innerHTML = skeletonPage(3); await load(); });
    root.querySelector('#audit-filter').addEventListener('submit', async (event) => {
      event.preventDefault(); filters = Object.fromEntries(new FormData(event.currentTarget).entries()); pageInfo.page = 1;
      root.innerHTML = skeletonPage(3); await load();
    });
    root.querySelector('#clear-audit-filter').addEventListener('click', async () => {
      filters = { status: '', q: '' }; pageInfo.page = 1;
      root.innerHTML = skeletonPage(3); await load();
    });
  }

  root.addEventListener('click', async (event) => {
    const button = event.target.closest('[data-audit-trace]');
    if (!button) return;
    const traceId = button.dataset.auditTrace;
    button.disabled = true;
    try {
      const audit = await api.get(`/audit/${encodeURIComponent(traceId)}`);
      openModal({
        title: '审计详情', description: `追踪 ID：${traceId}`, size: 'lg',
        content: `<dl class="definition-list">${Object.entries(audit || {}).filter(([key]) => !['sql', 'answer', 'resultJson', 'errorStack'].includes(key)).map(([key, value]) => `<div><dt>${escapeHtml(key)}</dt><dd>${escapeHtml(typeof value === 'object' ? JSON.stringify(value) : value ?? '—')}</dd></div>`).join('')}</dl>${audit.sql ? `<details class="sql-details" open><summary>SQL 语句</summary><pre>${escapeHtml(audit.sql)}</pre></details>` : ''}${audit.answer ? `<div class="panel mt-16"><div class="panel__header"><h3>回答内容</h3></div><div class="panel__body message__answer">${escapeHtml(audit.answer)}</div></div>` : ''}${audit.errorStack ? `<details class="sql-details"><summary>异常堆栈</summary><pre>${escapeHtml(audit.errorStack)}</pre></details>` : ''}`,
      });
    } catch (error) {
      openModal({ title: '审计详情加载失败', content: `<p class="text-danger">${escapeHtml(error.message)}</p>` });
    } finally { button.disabled = false; }
  });
  await load();
}
