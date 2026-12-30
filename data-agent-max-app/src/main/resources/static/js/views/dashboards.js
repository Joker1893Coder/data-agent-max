import { lineChart } from '../core/charts.js?v=4.0.0';
import { badge, bindRetry, checkbox, confirmDialog, emptyState, field, formValues, openModal, pageHeader, skeletonPage, statCard, toast } from '../core/components.js?v=4.0.0';
import { icon } from '../core/icons.js?v=4.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=4.0.0';
import { can } from '../core/permissions.js?v=4.0.0';
import { escapeHtml, formatCurrency, formatDate, formatNumber, safeJson } from '../core/utils.js?v=4.0.0';

export async function renderDashboards(ctx) {
  const { root, api, state } = ctx;
  let summary;
  let dashboards = [];
  let allDashboards = [];
  let pageInfo = normalizePage([], { size: 10 });
  const creatable = can(state, 'dashboards.create');
  const deletable = can(state, 'dashboards.delete');
  root.innerHTML = skeletonPage(4);

  async function load() {
    try {
      [summary, allDashboards] = await Promise.all([api.get('/dashboard/summary'), api.get('/dashboards')]);
      pageInfo = normalizePage(allDashboards, pageInfo);
      dashboards = pageInfo.items;
      render();
    } catch (error) { bindRetry(root, error, load); }
  }

  function render() {
    root.innerHTML = `${pageHeader('可视化看板', '将经营概览保存为可共享看板，并快速回顾关键业务快照。', creatable ? `<button class="btn btn--primary" id="save-dashboard">${icon('plus', 16)}保存当前看板</button>` : '', 'VISUAL DASHBOARDS')}
      <section class="panel mb-0"><div class="panel__header"><div><h2>经营实时看板</h2><p>来自 dashboard/summary 的当前经营快照</p></div>${badge('实时', 'success')}</div><div class="panel__body"><div class="stat-grid">${statCard({ label: '营业收入', value: formatCurrency(summary.revenue), iconName: 'metric', trend: summary.revenueGrowth })}${statCard({ label: '订单总量', value: formatNumber(summary.orders), iconName: 'report', trend: summary.orderGrowth, tone: 'teal' })}${statCard({ label: '客户数量', value: formatNumber(summary.customers), iconName: 'users', tone: 'purple' })}${statCard({ label: '平均客单价', value: formatCurrency(summary.averageOrderValue), iconName: 'dashboard', tone: 'orange' })}</div>${lineChart(summary.trendRows || [], { title: '实时看板营收趋势' })}</div></section>
      <div class="page-header mt-16"><div><h2>我的看板</h2><p>个人保存及团队共享的看板快照</p></div></div>
      ${renderDashboardCards()}`;
    bindPagination(root, pageInfo, ({ page, size }) => {
      pageInfo = { ...pageInfo, page, size };
      pageInfo = normalizePage(allDashboards, { page, size });
      dashboards = pageInfo.items;
      render();
    });
    root.querySelector('#save-dashboard')?.addEventListener('click', openSave);
  }

  function renderDashboardCards() {
    if (!dashboards.length) return emptyState('暂无已保存看板', creatable ? '将当前实时经营数据保存为看板快照' : '团队共享的看板将在这里显示');
    return `<div class="dashboard-grid">${dashboards.map((dashboard) => {
      const layout = safeJson(dashboard.layoutJson, {}) || {};
      const kpis = layout.kpis || layout.summary || {};
      const trend = layout.trendRows || [];
      return `<article class="dashboard-card"><div class="card-top"><div class="card-top__icon">${icon('dashboard', 20)}</div><div class="card-top__title"><h3>${escapeHtml(dashboard.name)}</h3><span>${escapeHtml(formatDate(dashboard.updatedAt || dashboard.createdAt))}</span></div>${badge(dashboard.shared ? '团队共享' : '个人', dashboard.shared ? 'brand' : 'neutral')}</div>${trend.length ? `<div class="dashboard-card__visual">${lineChart(trend, { title: `${dashboard.name}趋势` })}</div>` : ''}${Object.keys(kpis).length ? `<div class="dashboard-kpis">${Object.entries(kpis).slice(0, 4).map(([key, value]) => `<div class="dashboard-kpi"><span>${escapeHtml(kpiLabel(key))}</span><strong>${escapeHtml(['revenue', 'averageOrderValue'].includes(key) ? formatCurrency(value) : formatNumber(value))}</strong></div>`).join('')}</div>` : '<p class="card-description">此看板使用自定义布局，可查看保存的布局信息。</p>'}<div class="card-actions"><button class="btn btn--ghost btn--sm" data-view-dashboard="${escapeHtml(dashboard.id)}">${icon('external', 14)}查看</button><span class="spacer"></span>${deletable ? `<button class="btn btn--danger-ghost btn--sm" data-delete-dashboard="${escapeHtml(dashboard.id)}">${icon('trash', 14)}删除</button>` : ''}</div></article>`;
    }).join('')}</div>${pagination(pageInfo, { label: '已保存看板分页' })}`;
  }

  function openSave() {
    openModal({
      title: '保存当前经营看板', description: '将当前 summary 返回的指标与趋势保存为真实数据快照。', submitText: '保存看板',
      content: `<div class="form-stack">${field('name', '看板名称', { required: true, placeholder: '例如：十二月经营复盘' })}${checkbox('shared', '共享给团队成员', false, '共享后团队成员可以查看此看板')}</div>`,
      onSubmit: async (data, form, close) => {
        const values = formValues(data, form);
        await api.post('/dashboards', {
          name: values.name, shared: values.shared,
          layoutJson: JSON.stringify({
            source: '/api/dashboard/summary', savedAt: new Date().toISOString(),
            kpis: { revenue: summary.revenue, orders: summary.orders, customers: summary.customers, averageOrderValue: summary.averageOrderValue },
            trendRows: summary.trendRows || [], regionRows: summary.regionRows || [], channelRows: summary.channelRows || [],
          }),
        });
        close(); toast('经营看板已保存'); await load();
      },
    });
  }

  root.addEventListener('click', async (event) => {
    const view = event.target.closest('[data-view-dashboard]');
    if (view) {
      const dashboard = dashboards.find((item) => String(item.id) === view.dataset.viewDashboard);
      const layout = safeJson(dashboard.layoutJson, {}) || {};
      const kpis = layout.kpis || layout.summary || {};
      openModal({
        title: dashboard.name, description: `保存于 ${formatDate(dashboard.createdAt)}`, size: 'xl',
        content: `${Object.keys(kpis).length ? `<div class="stat-grid">${Object.entries(kpis).slice(0, 4).map(([key, value]) => statCard({ label: kpiLabel(key), value: ['revenue', 'averageOrderValue'].includes(key) ? formatCurrency(value) : formatNumber(value) })).join('')}</div>` : ''}${layout.trendRows?.length ? lineChart(layout.trendRows, { title: `${dashboard.name}营收趋势` }) : ''}<details class="sql-details"><summary>查看布局 JSON</summary><pre>${escapeHtml(JSON.stringify(layout, null, 2))}</pre></details>`,
      });
      return;
    }
    const remove = event.target.closest('[data-delete-dashboard]');
    if (remove) {
      const dashboard = dashboards.find((item) => String(item.id) === remove.dataset.deleteDashboard);
      if (!await confirmDialog({ title: '删除看板', message: `确定删除“${dashboard?.name}”吗？`, confirmText: '删除', danger: true })) return;
      try { await api.delete(`/dashboards/${encodeURIComponent(dashboard.id)}`); toast('看板已删除'); await load(); }
      catch (error) { toast(error.message, 'danger'); }
    }
  });
  await load();
}

function kpiLabel(key) {
  return ({ revenue: '营业收入', orders: '订单总量', customers: '客户数量', averageOrderValue: '平均客单价', revenueGrowth: '营收增长', orderGrowth: '订单增长' })[key] || key;
}
