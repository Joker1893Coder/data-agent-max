import { barChart, donutChart, lineChart } from '../core/charts.js?v=4.0.0';
import { badge, bindRetry, dataTable, pageHeader, skeletonPage, statCard } from '../core/components.js?v=4.0.0';
import { icon } from '../core/icons.js?v=4.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=4.0.0';
import { can } from '../core/permissions.js?v=4.0.0';
import { escapeHtml, formatCurrency, formatDate, formatDuration, formatNumber } from '../core/utils.js?v=4.0.0';

export async function renderOverview(ctx) {
  const { root, api } = ctx;
  let recentAudits = [];
  let recentPage = normalizePage([], { size: 10 });
  root.innerHTML = skeletonPage(4);
  const load = async () => {
    try {
      const [summary, health] = await Promise.all([
        api.get('/dashboard/summary'), api.get('/system/health'),
      ]);
      recentAudits = summary.recentAudits || [];
      recentPage = normalizePage(recentAudits, recentPage);
      root.innerHTML = `${pageHeader('经营概览', '聚合核心经营指标、业务趋势与平台运行状态，数据实时来自服务端。', `<button class="btn btn--ghost" id="overview-refresh">${icon('refresh', 16)}刷新数据</button>`, 'BUSINESS OVERVIEW')}
        <div class="stat-grid">
          ${statCard({ label: '营业收入', value: formatCurrency(summary.revenue), iconName: 'metric', trend: summary.revenueGrowth, hint: '较上一统计周期', tone: 'indigo' })}
          ${statCard({ label: '订单总量', value: formatNumber(summary.orders), iconName: 'report', trend: summary.orderGrowth, hint: `${formatNumber(summary.queryCount)} 次智能查询`, tone: 'teal' })}
          ${statCard({ label: '客户数量', value: formatNumber(summary.customers), iconName: 'users', hint: `${formatNumber(summary.activeUsers)} 位活跃用户`, tone: 'purple' })}
          ${statCard({ label: '平均客单价', value: formatCurrency(summary.averageOrderValue), iconName: 'dashboard', hint: '营业收入 / 订单总量', tone: 'orange' })}
        </div>
        <div class="content-grid">
          <section class="panel col-8"><div class="panel__header"><div><h2>营收趋势</h2><p>按月汇总营业收入变化</p></div>${badge('实时数据', 'brand')}</div><div class="panel__body chart-container">${lineChart(summary.trendRows || [], { title: '月度营业收入趋势' })}</div></section>
          <section class="panel col-4"><div class="panel__header"><div><h2>渠道贡献</h2><p>各销售渠道营收占比</p></div></div><div class="panel__body chart-container">${donutChart(summary.channelRows || [], { title: '渠道营业收入占比' })}</div></section>
          <section class="panel col-7"><div class="panel__header"><div><h2>地区表现</h2><p>按区域比较营业收入</p></div></div><div class="panel__body chart-container">${barChart(summary.regionRows || [], { title: '地区营业收入' })}</div></section>
          <section class="panel col-5"><div class="panel__header"><div><h2>平台运行</h2><p>核心服务与数据规模</p></div>${badge(health.status || '未知', health.status === 'UP' ? 'success' : 'warning')}</div><div class="panel__body"><dl class="definition-list">
            <div><dt>数据库</dt><dd>${escapeHtml(health.database || '—')}</dd></div><div><dt>持续运行</dt><dd>${escapeHtml(formatDuration(health.uptimeSeconds))}</dd></div>
            <div><dt>订单记录</dt><dd>${escapeHtml(formatNumber(health.orderCount))}</dd></div><div><dt>语义指标</dt><dd>${escapeHtml(formatNumber(health.metricCount))}</dd></div>
            <div><dt>默认模型</dt><dd title="${escapeHtml(health.defaultModel)}">${escapeHtml(health.defaultModel || '—')}</dd></div><div><dt>平台版本</dt><dd>${escapeHtml(health.version || '—')}</dd></div>
          </dl><div class="health-strip mt-16"><span class="status-dot"></span>Java ${escapeHtml(health.javaVersion || '—')} · 服务同源连接正常</div></div></section>
          <section class="panel col-12"><div class="panel__header"><div><h2>最近业务动态</h2><p>最近查询与操作审计摘要</p></div>${can(ctx.state, 'audit.view') ? '<a class="link-btn" href="#/audit">查看完整审计</a>' : ''}</div><div id="recent-audits-content">${renderRecentAudits(recentPage.items, recentPage)}</div></section>
        </div>`;
      bindRecentPagination();
      root.querySelector('#overview-refresh').addEventListener('click', async () => {
        root.innerHTML = skeletonPage(4); await load();
      });
    } catch (error) { bindRetry(root, error, load); }
  };
  await load();

  function bindRecentPagination() {
    bindPagination(root, recentPage, ({ page, size }) => {
      recentPage = normalizePage(recentAudits, { page, size });
      root.querySelector('#recent-audits-content').innerHTML = renderRecentAudits(recentPage.items, recentPage);
      bindRecentPagination();
    });
  }
}

function renderRecentAudits(audits, pageInfo) {
  return `${dataTable({
    rows: audits,
    empty: '暂无最近业务动态',
    columns: [
      { label: '操作 / 问题', value: (row) => `<div class="primary-cell">${escapeHtml(row.question || row.action || row.operation || row.feature || '系统操作')}</div><div class="text-muted">${escapeHtml(row.username || row.user || '')}</div>`, html: true },
      { label: '状态', value: (row) => badge(row.status || 'SUCCESS'), html: true },
      { label: '耗时', value: (row) => row.executionMs !== undefined ? `${formatNumber(row.executionMs)} ms` : (row.durationMs !== undefined ? `${formatNumber(row.durationMs)} ms` : '—') },
      { label: '时间', value: (row) => formatDate(row.createdAt || row.timestamp || row.time) },
      { label: '追踪 ID', value: (row) => `<code>${escapeHtml(row.traceId || '—')}</code>`, html: true },
    ],
  })}${pagination(pageInfo, { label: '最近业务动态分页' })}`;
}
