import { badge, bindRetry, checkbox, confirmDialog, dataTable, emptyState, field, formValues, openModal, pageHeader, resultTable, skeletonPage, toast } from '../core/components.js?v=4.0.0';
import { icon } from '../core/icons.js?v=4.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=4.0.0';
import { can } from '../core/permissions.js?v=4.0.0';
import { escapeHtml, parseTags } from '../core/utils.js?v=4.0.0';
import { jsonDetails, normalizeQueryResult } from './v4-common.js?v=4.0.0';

export async function renderSemantic(ctx) {
  const { root, api, state } = ctx;
  let pageInfo = normalizePage([], { size: 10 });
  let selectedCode = '';
  let result = null;
  let mode = 'compile';
  root.innerHTML = skeletonPage(3);

  async function load() {
    try {
      const payload = await api.get('/semantic/views', { page: pageInfo.page, size: pageInfo.size });
      pageInfo = normalizePage(payload, { ...pageInfo, keys: ['views'] });
      if (!pageInfo.items.some((view) => view.code === selectedCode)) selectedCode = pageInfo.items[0]?.code || '';
      render();
    } catch (error) { bindRetry(root, error, load); }
  }

  function render() {
    root.innerHTML = `${pageHeader('语义视图工作台', '将业务名称、已批准指标口径、日期与维度白名单绑定为可解释、可复用的语义视图。', can(state, 'semantic.create') ? `<button class="btn btn--primary" id="create-semantic-view">${icon('plus', 16)}新建语义视图</button>` : '', 'SEMANTIC CONTRACT · QUERY GUARD')}
      <div class="notice">${icon('permission', 17)}<span>仅白名单指标和维度可编译；生成 SQL 仍经过 QueryGuard 与区域 RLS。编译不会执行查询，查询结果会带回同一口径证据。</span></div>
      <div class="v4-split v4-split--wide"><section class="panel v4-master"><div class="panel__header"><div><h2>语义视图</h2><p>${pageInfo.total} 个版本化业务口径</p></div></div><div class="v4-list">${renderViews()}</div>${pagination(pageInfo, { label: '语义视图分页', name: 'semantic-views' })}</section><section class="panel"><div class="panel__header"><div><h2>口径编译与查询</h2><p>显式上下文，不使用隐藏全局状态</p></div>${badge('READ ONLY', 'brand')}</div><div class="panel__body">${renderWorkspace()}</div></section></div>`;
    bindPagination(root, pageInfo, async ({ page, size }) => { pageInfo = { ...pageInfo, page, size }; result = null; await load(); }, 'semantic-views');
    root.querySelector('#create-semantic-view')?.addEventListener('click', () => openEditor());
    root.querySelector('#semantic-execute-form')?.addEventListener('submit', execute);
  }

  function renderViews() {
    if (!pageInfo.items.length) return emptyState('暂无语义视图', can(state, 'semantic.create') ? '创建第一个受控业务口径' : '当前没有可访问的语义视图');
    return pageInfo.items.map((view) => `<article class="v4-list-item ${view.code === selectedCode ? 'is-active' : ''}"><button class="v4-item-select" data-select-view="${escapeHtml(view.code)}"><span class="v4-list-item__top"><strong>${escapeHtml(view.name)}</strong>${badge(view.enabled === false ? '禁用' : `v${view.version || 1}`, view.enabled === false ? 'neutral' : 'brand')}</span><span class="v4-list-item__meta"><code>${escapeHtml(view.code)}</code><span>${escapeHtml(view.domainCode || 'GLOBAL')}</span></span><span class="v4-item-description">${escapeHtml(view.description || view.definition || '暂无自然语言定义')}</span></button><div class="v4-item-actions"><span>${escapeHtml(view.metricCode)} · ${escapeHtml(view.owner || '—')}</span>${can(state, 'semantic.edit') ? `<button class="btn btn--ghost btn--sm" data-edit-view="${escapeHtml(view.id)}">${icon('edit', 13)}编辑</button>` : ''}${can(state, 'semantic.delete') ? `<button class="btn btn--danger-ghost btn--sm" data-delete-view="${escapeHtml(view.id)}">${icon('trash', 13)}删除</button>` : ''}</div></article>`).join('');
  }

  function renderWorkspace() {
    if (!pageInfo.items.length) return emptyState('无法编译', '请先创建或选择一个语义视图');
    const selected = pageInfo.items.find((view) => view.code === selectedCode) || pageInfo.items[0];
    const dimensions = Array.isArray(selected?.allowedDimensions) ? selected.allowedDimensions : String(selected?.allowedDimensions || selected?.dimensionWhitelist || '').split(/[,，]/).map((item) => item.trim()).filter(Boolean);
    return `<form class="form-stack" id="semantic-execute-form"><input type="hidden" name="viewId" value="${escapeHtml(selected?.id || '')}"><input type="hidden" name="viewCode" value="${escapeHtml(selected?.code || '')}"><input type="hidden" name="metricCode" value="${escapeHtml(selected?.metricCode || '')}"><div class="v4-selected-contract"><strong>${escapeHtml(selected?.name)}</strong><code>${escapeHtml(selected?.metricExpression || '—')}</code><span>${escapeHtml(selected?.description || '')}</span></div>${field('dimension', '分析维度', { options: [{ value: '', label: '不拆分维度' }, ...dimensions.map((item) => ({ value: item, label: item }))], help: dimensions.length ? `允许：${dimensions.join('、')}` : '当前视图未声明可拆分维度' })}<div class="form-grid">${field('startDate', '开始日期', { type: 'date' })}${field('endDate', '结束日期', { type: 'date' })}</div>${field('limit', '结果行数上限', { type: 'number', value: 100, min: 1, max: 1000, required: true })}${can(state, 'semantic.execute') ? `<div class="cluster"><button class="btn btn--secondary" type="submit" data-mode="compile">${icon('sql', 16)}编译口径</button><button class="btn btn--primary" type="submit" data-mode="query">${icon('play', 16)}编译并查询</button></div>` : emptyState('当前仅可查看', '需要 semantic.execute 权限才能编译或查询')}</form><div id="semantic-result" aria-live="polite">${renderResult()}</div>`;
  }

  function renderResult() {
    if (!result) return '<div class="v4-result-placeholder">编译后将在这里展示 SQL、维度、指标定义与假设；查询后追加真实结果。</div>';
    const normalized = normalizeQueryResult(result);
    const semantic = result.semantic || result;
    return `<div class="v4-result"><div class="v4-section-title"><h3>${mode === 'query' ? '语义查询结果' : '编译结果（未执行）'}</h3>${badge(mode === 'query' ? 'QUERY GUARD + RLS' : 'COMPILE ONLY', 'brand')}</div>${semantic.guardedSql || semantic.sql ? `<details class="sql-details" open><summary>受控 SQL</summary><pre>${escapeHtml(semantic.guardedSql || semantic.sql)}</pre></details>` : ''}<dl class="definition-list"><div><dt>指标定义</dt><dd>${escapeHtml(semantic.definition || semantic.explanation || semantic.metricExpression || '—')}</dd></div><div><dt>分析维度</dt><dd>${escapeHtml(semantic.dimension || '不分组')}</dd></div><div class="span-2"><dt>口径假设</dt><dd>${escapeHtml(Array.isArray(semantic.assumptions) ? semantic.assumptions.join('；') : semantic.assumptions || '无额外假设')}</dd></div></dl>${mode === 'query' ? (normalized.rows.length ? resultTable(normalized) : emptyState('查询无记录', '这是真实空结果，不会生成替代数据')) : ''}${jsonDetails(semantic, '语义证据')}</div>`;
  }

  async function execute(event) {
    event.preventDefault();
    mode = event.submitter?.dataset.mode || 'compile';
    const values = Object.fromEntries(new FormData(event.currentTarget).entries());
    values.limit = Number(values.limit);
    values.viewId = Number(values.viewId);
    const buttons = event.currentTarget.querySelectorAll('button[type="submit"]');
    buttons.forEach((button) => { button.disabled = true; });
    try {
      result = await api.post(mode === 'query' ? '/semantic/query' : '/semantic/compile', values, { timeout: mode === 'query' ? 120000 : 60000 });
      toast(mode === 'query' ? '语义查询已完成' : '口径编译成功，未执行 SQL'); render();
    } catch (error) { toast(error.message, 'danger', 7000); }
    finally { buttons.forEach((button) => { if (button.isConnected) button.disabled = false; }); }
  }

  function openEditor(view = null) {
    openModal({
      title: view ? '编辑语义视图' : '新建语义视图', description: '编辑会生成新版本；只有经过批准的指标表达式才应进入白名单。', size: 'lg', submitText: view ? '保存新版本' : '创建视图',
      content: `<div class="form-grid">${field('code', '视图编码', { value: view?.code, required: true, placeholder: 'sales_monthly' })}${field('name', '业务名称', { value: view?.name, required: true, placeholder: '月度销售分析' })}${field('domainCode', '业务域', { value: view?.domainCode || 'GLOBAL', required: true })}${field('metricCode', '指标编码', { value: view?.metricCode, required: true, placeholder: 'revenue' })}${field('metricExpression', '已批准指标表达式', { value: view?.metricExpression, required: true, placeholder: 'SUM(order_amount)' })}${field('dateColumn', '日期字段', { value: view?.dateColumn || 'order_date', required: true })}${field('allowedDimensions', '维度白名单', { value: Array.isArray(view?.allowedDimensions) ? view.allowedDimensions.join(', ') : view?.allowedDimensions, placeholder: 'region,channel,category', help: '逗号分隔；查询只能选择这里的维度' })}<div class="span-2">${field('description', '自然语言定义', { value: view?.description, type: 'textarea', rows: 5, required: true, placeholder: '说明统计范围、指标含义、日期口径与使用限制' })}</div><div class="span-2">${checkbox('enabled', '启用此语义视图', view?.enabled !== false)}</div></div>`,
      onSubmit: async (data, form, close) => {
        const values = formValues(data, form); values.allowedDimensions = parseTags(values.allowedDimensions);
        if (view) await api.put(`/semantic/views/${encodeURIComponent(view.id)}`, values); else await api.post('/semantic/views', values);
        close(); selectedCode = values.code; toast(view ? '语义视图已更新并生成新版本' : '语义视图已创建'); await load();
      },
    });
  }

  root.addEventListener('click', async (event) => {
    const select = event.target.closest('[data-select-view]');
    if (select) { selectedCode = select.dataset.selectView; result = null; render(); return; }
    const edit = event.target.closest('[data-edit-view]');
    if (edit) { openEditor(pageInfo.items.find((view) => String(view.id) === edit.dataset.editView)); return; }
    const remove = event.target.closest('[data-delete-view]');
    if (remove) {
      const view = pageInfo.items.find((item) => String(item.id) === remove.dataset.deleteView);
      if (!await confirmDialog({ title: '删除语义视图', message: `确定删除“${view?.name}”吗？已有任务证据不会被修改。`, confirmText: '删除', danger: true })) return;
      try { await api.delete(`/semantic/views/${encodeURIComponent(view.id)}`); toast('语义视图已删除'); result = null; await load(); }
      catch (error) { toast(error.message, 'danger'); }
    }
  });
  await load();
}
