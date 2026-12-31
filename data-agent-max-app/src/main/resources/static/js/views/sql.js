import { resultChart } from '../core/charts.js?v=5.0.0';
import { badge, checkbox, confirmDialog, downloadCSV, emptyState, field, formValues, openModal, pageHeader, resultTable, toast } from '../core/components.js?v=5.0.0';
import { icon } from '../core/icons.js?v=5.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=5.0.0';
import { can } from '../core/permissions.js?v=5.0.0';
import { escapeHtml, formatNumber } from '../core/utils.js?v=5.0.0';

export async function renderSql(ctx) {
  const { root, api, state } = ctx;
  let snippets = [];
  let allSnippets = [];
  let snippetPage = normalizePage([], { size: 10 });
  const executable = can(state, 'sql.execute');
  const explainable = can(state, 'sql.explain');
  const creatable = can(state, 'sql.create');
  const deletable = can(state, 'sql.delete');
  const exportable = can(state, 'sql.export');
  root.innerHTML = `${pageHeader('SQL 工作台', '编写、解释并执行只读 SQL，管理个人或共享查询片段。', creatable ? `<button class="btn btn--secondary" id="save-snippet">${icon('save', 16)}保存片段</button>` : '', 'SQL STUDIO')}
    <div class="sql-workspace"><section class="panel"><div class="panel__header"><div class="panel-title">${icon('sql', 18)}<h2>查询编辑器</h2></div><span class="badge badge--success">只读保护</span></div><div class="panel__body"><form id="sql-form"><label class="sr-only" for="sql-input">SQL 查询语句</label><div class="sql-editor"><textarea id="sql-input" spellcheck="false" placeholder="输入 SELECT 查询…&#10;Ctrl + Enter 快速执行" required></textarea><div class="sql-editor__footer"><label>行数上限 <input id="sql-limit" type="number" min="1" max="1000" value="200"></label><span class="spacer"></span>${explainable ? `<button class="btn btn--ghost btn--sm" id="explain-sql" type="button">${icon('explain', 15)}解释</button>` : ''}${executable ? `<button class="btn btn--primary btn--sm" id="execute-sql" type="submit">${icon('play', 15)}执行查询</button>` : ''}</div></div></form><div id="explain-result" class="mt-16"></div><div id="sql-result" class="mt-16">${emptyState(executable ? '等待执行查询' : '当前仅可查看片段', executable ? '输入 SQL 后可先解释检查安全性，再执行查看结果' : '当前权限策略未授予 SQL 执行权限')}</div></div></section>
      <aside class="panel"><div class="panel__header"><div><h2>已保存片段</h2><p>个人与团队共享查询</p></div><button class="icon-btn" id="refresh-snippets" aria-label="刷新片段">${icon('refresh', 16)}</button></div><div class="panel__body"><div class="snippet-list" id="snippet-list"><div class="chat-loading"><span class="spinner"></span>正在加载…</div></div></div></aside></div>`;
  const editor = root.querySelector('#sql-input');
  const resultEl = root.querySelector('#sql-result');
  const explainEl = root.querySelector('#explain-result');
  const snippetEl = root.querySelector('#snippet-list');

  function renderSnippets() {
    if (!snippets.length) { snippetEl.innerHTML = emptyState('暂无查询片段', '保存常用 SQL，提高分析效率'); return; }
    snippetEl.innerHTML = `${snippets.map((snippet) => `<article class="snippet-card"><div class="snippet-card__top"><strong>${escapeHtml(snippet.name)}</strong>${snippet.shared ? badge('共享', 'brand') : ''}${deletable ? `<button class="icon-btn" data-delete-snippet="${escapeHtml(snippet.id)}" aria-label="删除 ${escapeHtml(snippet.name)}">${icon('trash', 14)}</button>` : ''}</div><p>${escapeHtml(snippet.description || '无描述')}</p><button class="link-btn" data-load-snippet="${escapeHtml(snippet.id)}"><code>${escapeHtml(snippet.sql)}</code></button></article>`).join('')}${pagination(snippetPage, { label: 'SQL 片段分页', name: 'sql-snippets' })}`;
    bindPagination(root, snippetPage, ({ page, size }) => { snippetPage = normalizePage(allSnippets, { page, size }); snippets = snippetPage.items; renderSnippets(); }, 'sql-snippets');
  }

  async function loadSnippets() {
    try { allSnippets = await api.get('/sql/snippets'); snippetPage = normalizePage(allSnippets, snippetPage); snippets = snippetPage.items; renderSnippets(); }
    catch (error) { snippetEl.innerHTML = emptyState('片段加载失败', error.message); }
  }

  async function explain() {
    if (!editor.value.trim()) { toast('请先输入 SQL', 'warning'); return; }
    explainEl.innerHTML = '<div class="chat-loading"><span class="spinner"></span>正在分析执行计划…</div>';
    try {
      const plan = await api.post('/sql/explain', { sql: editor.value });
      explainEl.innerHTML = `<section class="panel"><div class="panel__header"><h3>安全性与执行计划</h3>${badge(plan.safe ? '安全检查通过' : '存在风险', plan.safe ? 'success' : 'danger')}</div><div class="panel__body"><div class="explain-grid"><div class="explain-item"><span>涉及数据表</span><strong>${escapeHtml((plan.tables || []).join(', ') || '—')}</strong></div><div class="explain-item"><span>预估扫描行数</span><strong>${escapeHtml(formatNumber(plan.estimatedRows))}</strong></div><div class="explain-item"><span>规范化语句</span><strong>${escapeHtml(plan.normalizedSql || '—')}</strong></div></div>${plan.risks?.length ? `<ul class="risk-list">${plan.risks.map((risk) => `<li>${escapeHtml(risk)}</li>`).join('')}</ul>` : ''}<pre class="code">${escapeHtml(plan.plan || '未返回执行计划')}</pre></div></section>`;
    } catch (error) { explainEl.innerHTML = emptyState('解释失败', error.message); }
  }

  async function execute() {
    if (!editor.value.trim()) return;
    const button = root.querySelector('#execute-sql');
    button.disabled = true; button.innerHTML = '<span class="spinner"></span>执行中';
    resultEl.innerHTML = '<div class="skeleton skeleton-panel"></div>';
    try {
      const result = await api.post('/sql/execute', { sql: editor.value, limit: Number(root.querySelector('#sql-limit').value) || 200 }, { timeout: 120000 });
      resultEl.innerHTML = `<div class="query-meta">${badge('执行成功', 'success')}<span>${formatNumber(result.rowCount ?? result.rows?.length)} 行</span><span>${formatNumber(result.executionMs)} ms</span>${result.traceId ? `<code>${escapeHtml(result.traceId)}</code>` : ''}<span class="spacer"></span>${exportable ? `<button class="btn btn--ghost btn--sm" id="download-sql-result">${icon('download', 14)}导出 CSV</button>` : ''}</div>${resultTable(result)}${resultChart(result) ? `<div class="chart-container mt-16">${resultChart(result)}</div>` : ''}`;
      root.querySelector('#download-sql-result')?.addEventListener('click', () => downloadCSV(result.columns, result.rows));
    } catch (error) {
      resultEl.innerHTML = emptyState('查询执行失败', `${error.message}${error.traceId ? ` · 追踪 ID ${error.traceId}` : ''}`);
      toast(error.message, 'danger', 6000);
    } finally { button.disabled = false; button.innerHTML = `${icon('play', 15)}执行查询`; }
  }

  root.querySelector('#sql-form').addEventListener('submit', (event) => { event.preventDefault(); execute(); });
  root.querySelector('#explain-sql')?.addEventListener('click', explain);
  root.querySelector('#refresh-snippets').addEventListener('click', loadSnippets);
  editor.addEventListener('keydown', (event) => {
    if (event.key === 'Enter' && (event.ctrlKey || event.metaKey)) { event.preventDefault(); execute(); }
    if (event.key === 'Tab') { event.preventDefault(); editor.setRangeText('  ', editor.selectionStart, editor.selectionEnd, 'end'); }
  });
  root.querySelector('#save-snippet')?.addEventListener('click', () => {
    if (!editor.value.trim()) { toast('请先输入要保存的 SQL', 'warning'); editor.focus(); return; }
    openModal({
      title: '保存 SQL 片段', submitText: '保存片段',
      content: `<div class="form-stack">${field('name', '片段名称', { required: true, placeholder: '例如：月度地区营收汇总' })}${field('description', '用途描述', { type: 'textarea', rows: 3 })}${field('sql', 'SQL 语句', { type: 'textarea', rows: 7, value: editor.value, required: true })}${checkbox('shared', '共享给团队成员', false, '共享后其他用户可以查看和使用此片段')}</div>`,
      onSubmit: async (data, form, close) => {
        const values = formValues(data, form);
        await api.post('/sql/snippets', values);
        close(); toast('SQL 片段已保存'); await loadSnippets();
      },
    });
  });
  snippetEl.addEventListener('click', async (event) => {
    const load = event.target.closest('[data-load-snippet]');
    if (load) {
      const snippet = snippets.find((item) => String(item.id) === load.dataset.loadSnippet);
      if (snippet) { editor.value = snippet.sql; editor.focus(); }
      return;
    }
    const remove = event.target.closest('[data-delete-snippet]');
    if (remove) {
      const snippet = snippets.find((item) => String(item.id) === remove.dataset.deleteSnippet);
      if (!await confirmDialog({ title: '删除 SQL 片段', message: `确定删除“${snippet?.name || '此片段'}”吗？此操作不可撤销。`, confirmText: '删除', danger: true })) return;
      try { await api.delete(`/sql/snippets/${encodeURIComponent(remove.dataset.deleteSnippet)}`); toast('片段已删除'); await loadSnippets(); }
      catch (error) { toast(error.message, 'danger'); }
    }
  });
  await loadSnippets();
}
