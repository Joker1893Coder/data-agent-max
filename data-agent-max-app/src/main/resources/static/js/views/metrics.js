import { badge, bindRetry, checkbox, confirmDialog, emptyState, field, formValues, openModal, pageHeader, skeletonPage, toast } from '../core/components.js?v=4.0.0';
import { icon } from '../core/icons.js?v=4.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=4.0.0';
import { can } from '../core/permissions.js?v=4.0.0';
import { escapeHtml, parseTags } from '../core/utils.js?v=4.0.0';

export async function renderMetrics(ctx) {
  const { root, api, state } = ctx;
  let metrics = [];
  let pageInfo = normalizePage([], { size: 10 });
  let query = '';
  const creatable = can(state, 'metrics.create');
  const editable = can(state, 'metrics.edit');
  const deletable = can(state, 'metrics.delete');
  root.innerHTML = skeletonPage(4);

  const load = async () => {
    try {
      metrics = await api.get('/metrics');
      render();
    } catch (error) { bindRetry(root, error, load); }
  };

  function render() {
    root.innerHTML = `${pageHeader('语义指标', '统一管理业务口径与计算表达式，让问数和分析使用一致的数据语言。', `<div class="cluster">${can(state, 'semantic.view') ? `<a class="btn btn--ghost" href="#/semantic">${icon('metric', 16)}语义视图工作台</a>` : ''}${creatable ? `<button class="btn btn--primary" id="create-metric">${icon('plus', 16)}新建指标</button>` : ''}</div>`, 'SEMANTIC LAYER')}
      <div class="filter-bar"><div class="search-box">${icon('search', 17)}<input id="metric-search" type="search" value="${escapeHtml(query)}" placeholder="搜索指标名称、编码或描述" aria-label="搜索指标"></div><span class="text-muted">共 ${metrics.length} 个指标</span></div>
      <div id="metric-content"></div>`;
    updateCards();
    root.querySelector('#metric-search').addEventListener('input', (event) => {
      query = event.target.value;
      pageInfo.page = 1;
      updateCards();
    });
    root.querySelector('#create-metric')?.addEventListener('click', () => openEditor());
  }

  function filteredMetrics() {
    return metrics.filter((metric) => `${metric.name} ${metric.code} ${metric.description}`.toLowerCase().includes(query.toLowerCase()));
  }

  function updateCards() {
    pageInfo = normalizePage(filteredMetrics(), pageInfo);
    root.querySelector('#metric-content').innerHTML = renderCards(pageInfo.items);
    bindPagination(root, pageInfo, ({ page, size }) => { pageInfo = { ...pageInfo, page, size }; updateCards(); });
  }

  function renderCards(rows) {
    const content = rows.length ? `<div class="metric-grid">${rows.map((metric) => `<article class="metric-card"><div class="card-top"><div class="card-top__icon">${icon('metric', 20)}</div><div class="card-top__title"><h3 title="${escapeHtml(metric.name)}">${escapeHtml(metric.name)}</h3><code>${escapeHtml(metric.code)}</code></div>${badge(metric.enabled === false ? '禁用' : '启用', metric.enabled === false ? 'neutral' : 'success')}</div><p class="card-description">${escapeHtml(metric.description || '暂无指标描述')}</p><div class="metric-expression" title="${escapeHtml(metric.expression)}">${escapeHtml(metric.expression)}</div><div class="tag-list">${parseTags(metric.dimensions).map((dimension) => `<span class="tag">${escapeHtml(dimension)}</span>`).join('')}</div><div class="card-meta"><span>单位：${escapeHtml(metric.unit || '—')}</span><span>负责人：${escapeHtml(metric.owner || '—')}</span></div>${editable || deletable ? `<div class="card-actions"><span class="spacer"></span>${editable ? `<button class="btn btn--ghost btn--sm" data-edit-metric="${escapeHtml(metric.id)}">${icon('edit', 14)}编辑</button>` : ''}${deletable ? `<button class="btn btn--danger-ghost btn--sm" data-delete-metric="${escapeHtml(metric.id)}">${icon('trash', 14)}删除</button>` : ''}</div>` : ''}</article>`).join('')}</div>` : emptyState(query ? '没有匹配的指标' : '暂无语义指标', query ? '尝试更换关键词' : (creatable ? '点击“新建指标”定义第一个业务口径' : '当前尚未配置语义指标'));
    return `${content}${pagination(pageInfo, { label: '语义指标分页' })}`;
  }

  function openEditor(metric = null) {
    openModal({
      title: metric ? '编辑语义指标' : '新建语义指标',
      description: '指标表达式应使用数据源支持的有效聚合 SQL。',
      size: 'lg', submitText: metric ? '保存修改' : '创建指标',
      content: `<div class="form-grid">${field('name', '指标名称', { value: metric?.name, required: true, placeholder: '例如：营业收入' })}${field('code', '指标编码', { value: metric?.code, required: true, placeholder: '例如：revenue' })}${field('expression', '计算表达式', { value: metric?.expression, required: true, placeholder: 'SUM(order_amount)', help: '仅填写聚合表达式，不包含 SELECT' })}${field('unit', '计量单位', { value: metric?.unit, placeholder: '元 / 单 / 人' })}<div class="span-2">${field('dimensions', '可用维度', { value: Array.isArray(metric?.dimensions) ? metric.dimensions.join(', ') : metric?.dimensions, placeholder: '地区, 渠道, 月份', help: '多个维度使用逗号分隔' })}</div><div class="span-2">${field('description', '业务定义', { value: metric?.description, type: 'textarea', required: true, placeholder: '说明指标含义、统计范围与使用场景' })}</div><div class="span-2">${checkbox('enabled', '启用此指标', metric?.enabled !== false, '禁用后不会用于新的智能问数')}</div></div>`,
      onSubmit: async (data, form, close) => {
        const values = formValues(data, form);
        if (metric) await api.put(`/metrics/${encodeURIComponent(metric.id)}`, values);
        else await api.post('/metrics', values);
        close(); toast(metric ? '指标已更新' : '指标已创建'); await load();
      },
    });
  }

  root.addEventListener('click', async (event) => {
    const edit = event.target.closest('[data-edit-metric]');
    if (edit) {
      openEditor(metrics.find((item) => String(item.id) === edit.dataset.editMetric));
      return;
    }
    const remove = event.target.closest('[data-delete-metric]');
    if (remove) {
      const metric = metrics.find((item) => String(item.id) === remove.dataset.deleteMetric);
      if (!await confirmDialog({ title: '删除语义指标', message: `确定删除“${metric?.name}”吗？关联的问数口径可能受到影响。`, confirmText: '删除', danger: true })) return;
      try { await api.delete(`/metrics/${encodeURIComponent(metric.id)}`); toast('指标已删除'); await load(); }
      catch (error) { toast(error.message, 'danger'); }
    }
  });
  await load();
}
