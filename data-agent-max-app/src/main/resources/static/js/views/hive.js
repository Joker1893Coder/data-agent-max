import { badge, bindRetry, confirmDialog, emptyState, field, openModal, pageHeader, skeletonPage, toast } from '../core/components.js?v=4.0.0';
import { icon } from '../core/icons.js?v=4.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=4.0.0';
import { can } from '../core/permissions.js?v=4.0.0';
import { asArray, escapeHtml, formatDate, formatNumber, parseTags } from '../core/utils.js?v=4.0.0';

function list(value, keys = []) {
  const direct = asArray(value);
  if (direct.length) return direct;
  for (const key of keys) if (Array.isArray(value?.[key])) return value[key];
  return [];
}

export function normalizeHiveTable(table = {}) {
  return {
    ...table,
    id: table.id ?? table.tableId,
    datasourceId: table.datasourceId ?? table.sourceId ?? '',
    databaseName: table.databaseName || table.database || table.dbName || '',
    tableName: table.tableName || table.table || table.name || '',
    description: table.description ?? table.humanDescription ?? table.comment ?? '',
    columns: list(table.columns || table.columnList),
  };
}

function normalizeNode(node = {}) {
  const table = normalizeHiveTable(node);
  const databaseName = table.databaseName || node.sourceDatabase || '';
  const tableName = table.tableName || node.sourceTable || '';
  return { ...table, databaseName, tableName, key: String(node.id ?? `${databaseName}.${tableName}`) };
}

function edgeEnds(edge = {}) {
  return {
    source: String(edge.source ?? edge.sourceId ?? `${edge.sourceDatabase || ''}.${edge.sourceTable || ''}`),
    target: String(edge.target ?? edge.targetId ?? `${edge.targetDatabase || ''}.${edge.targetTable || ''}`),
  };
}

export function buildLineageLayout(lineage = {}, direction = 'DOWNSTREAM', limit = 15) {
  const nodes = list(lineage.nodes, ['items']).map(normalizeNode).filter((node) => node.tableName || node.key);
  const aliases = new Map();
  nodes.forEach((node, index) => {
    [node.key, node.id, `${node.databaseName}.${node.tableName}`, node.tableName].filter((value) => value !== undefined && value !== '').forEach((value) => aliases.set(String(value), index));
  });
  const visible = nodes.slice(0, limit);
  const positions = visible.map((node, index) => {
    const columns = Math.min(3, visible.length);
    const rows = Math.ceil(visible.length / columns);
    const column = Math.floor(index / rows);
    const row = index % rows;
    return { ...node, x: 125 + column * 250, y: 48 + row * 78 };
  });
  const positionedAliases = new Map();
  visible.forEach((node, index) => {
    [node.key, node.id, `${node.databaseName}.${node.tableName}`, node.tableName].filter(Boolean).forEach((value) => positionedAliases.set(String(value), positions[index]));
  });
  const edges = list(lineage.edges, ['items']).flatMap((edge) => {
    const ends = edgeEnds(edge);
    let source = positionedAliases.get(ends.source);
    let target = positionedAliases.get(ends.target);
    if (!source || !target || source === target) return [];
    if (direction === 'UPSTREAM') [source, target] = [target, source];
    return [{ ...edge, id: edge.id ?? edge.edgeId, source, target, label: edge.transformType || edge.relation || '转换' }];
  });
  return { nodes: positions, edges, hiddenCount: Math.max(0, nodes.length - visible.length), aliases };
}

export function normalizeImpactPaths(payload) {
  const value = payload?.paths ?? payload?.path ?? payload?.nodes ?? payload ?? [];
  if (!Array.isArray(value) || !value.length) return [];
  if (value.every((item) => typeof item === 'string' || typeof item === 'number')) return [value];
  if (value.every((item) => item && typeof item === 'object' && !Array.isArray(item.path) && !Array.isArray(item.nodes))) return [value];
  return value.map((path) => path?.path || path?.nodes || path).filter(Array.isArray);
}

function tableLabel(table) {
  return [table?.databaseName, table?.tableName].filter(Boolean).join('.') || table?.name || '未命名表';
}

export async function renderHive(ctx) {
  const { root, api, state } = ctx;
  let sources = [];
  let tables = [];
  let tablePage = normalizePage([], { size: 10 });
  let lineageEdgePage = normalizePage([], { size: 10 });
  let lineage = { nodes: [], edges: [] };
  let filters = { datasourceId: '', database: '', q: '' };
  let direction = 'DOWNSTREAM';
  let focusTable = null;
  let loading = false;
  const syncable = can(state, 'hive.sync');
  const explainable = can(state, 'hive.explain');
  const editable = can(state, 'hive.edit');
  const creatable = can(state, 'hive.create');
  const deletable = can(state, 'hive.delete');
  root.innerHTML = skeletonPage(4);

  async function load() {
    if (loading) return;
    loading = true;
    try {
      sources = list(await api.get('/hive/datasources'), ['items', 'datasources']);
      await refreshAssets(false);
      render();
    } catch (error) { bindRetry(root, error, load); }
    finally { loading = false; }
  }

  async function refreshAssets(redraw = true) {
    const [tableResult, lineageResult] = await Promise.all([
      api.get('/hive/tables', { ...filters, page: tablePage.page, size: tablePage.size }),
      api.get('/hive/lineage', { datasourceId: filters.datasourceId, table: focusTable?.tableName || '' }),
    ]);
    tablePage = normalizePage(tableResult, { ...tablePage, keys: ['tables'] });
    tables = tablePage.items.map(normalizeHiveTable);
    lineage = { nodes: list(lineageResult?.nodes), edges: list(lineageResult?.edges) };
    lineageEdgePage = normalizePage(lineage.edges, lineageEdgePage);
    if (redraw) render();
  }

  function sourceName(id) {
    return sources.find((source) => String(source.id) === String(id))?.name || '全部 Hive 数据源';
  }

  function render() {
    const databases = [...new Set(tables.map((table) => table.databaseName).filter(Boolean))].sort();
    const demo = sources.filter((source) => !filters.datasourceId || String(source.id) === String(filters.datasourceId))
      .some((source) => source.demo || source.isDemo || source.source === 'DEMO');
    root.innerHTML = `${pageHeader('Hive 表与血缘', '检索 CDH6 / Hive 元数据，维护表描述与方向血缘，并通过影响路径评估变更范围。', syncable ? `<button class="btn btn--secondary" id="sync-hive" ${filters.datasourceId ? '' : 'disabled title="请先选择一个 Hive 数据源"'}>${icon('refresh', 16)}同步元数据</button>` : '', 'CDH6 · HIVE DATA CATALOG')}
      ${demo ? `<div class="notice notice--warning">${icon('info', 17)}<strong>DEMO 元数据</strong><span>当前包含演示 CDH 结构，不代表已连接或验证真实集群。</span></div>` : ''}
      <form class="filter-bar hive-filter" id="hive-filter"><select name="datasourceId" aria-label="选择 Hive 数据源"><option value="">全部 Hive 数据源</option>${sources.map((source) => `<option value="${escapeHtml(source.id)}" ${String(source.id) === String(filters.datasourceId) ? 'selected' : ''}>${escapeHtml(source.name)}${source.demo || source.isDemo ? '（DEMO）' : ''}</option>`).join('')}</select><input name="database" list="hive-databases" value="${escapeHtml(filters.database)}" placeholder="数据库（全部）" aria-label="按数据库筛选"><datalist id="hive-databases">${databases.map((database) => `<option value="${escapeHtml(database)}"></option>`).join('')}</datalist><div class="search-box">${icon('search', 17)}<input name="q" type="search" value="${escapeHtml(filters.q)}" placeholder="搜索表名或描述" aria-label="搜索 Hive 表"></div><button class="btn btn--secondary" type="submit">搜索</button><button class="btn btn--ghost" type="button" id="clear-hive-filter">清除</button></form>
      <div class="hive-summary"><span>${icon('database', 15)}${sources.length} 个连接</span><span>${icon('table', 15)}${tables.length} 张表</span><span>${icon('lineage', 15)}${lineage.edges.length} 条血缘</span><span class="spacer"></span><span class="text-muted">${escapeHtml(sourceName(filters.datasourceId))}</span></div>
      <div class="hive-layout"><section class="panel hive-tables-panel"><div class="panel__header"><div><h2>表资产</h2><p>点击表名查看字段、描述与 AI 解读</p></div>${badge('JDBC Metadata', 'brand')}</div>${renderTables()}</section>
      <section class="panel hive-lineage-panel"><div class="panel__header"><div><h2>方向血缘</h2><p>${focusTable ? `中心表：${escapeHtml(tableLabel(focusTable))}` : '选择节点作为影响分析中心表'}</p></div>${creatable ? `<button class="btn btn--primary btn--sm" id="create-lineage">${icon('plus', 14)}创建边</button>` : ''}</div><div class="panel__body"><div class="lineage-toolbar"><div class="segmented" role="group" aria-label="血缘方向"><button class="${direction === 'UPSTREAM' ? 'is-active' : ''}" data-lineage-direction="UPSTREAM" aria-pressed="${direction === 'UPSTREAM'}">上游来源</button><button class="${direction === 'DOWNSTREAM' ? 'is-active' : ''}" data-lineage-direction="DOWNSTREAM" aria-pressed="${direction === 'DOWNSTREAM'}">下游影响</button></div><button class="btn btn--ghost btn--sm" id="refresh-lineage">${icon('refresh', 14)}刷新</button></div>${renderLineage()}<section class="impact-section" aria-labelledby="impact-title"><div class="impact-section__header"><div><h3 id="impact-title">影响路径</h3><p>服务端有界遍历，自动避免循环</p></div><button class="btn btn--secondary btn--sm" id="analyze-impact" ${focusTable ? '' : 'disabled'}>${icon('lineage', 14)}分析路径</button></div><div id="impact-content" aria-live="polite">${emptyState('等待影响分析', focusTable ? `分析 ${escapeHtml(tableLabel(focusTable))} 的${direction === 'UPSTREAM' ? '上游来源' : '下游影响'}路径` : '先从血缘节点或表详情选择中心表')}</div></section></div></section></div>`;
    root.querySelector('#hive-filter').addEventListener('submit', async (event) => {
      event.preventDefault();
      filters = Object.fromEntries(new FormData(event.currentTarget).entries());
      tablePage.page = 1; lineageEdgePage.page = 1; focusTable = null;
      root.innerHTML = skeletonPage(3);
      try { await refreshAssets(false); render(); } catch (error) { bindRetry(root, error, load); }
    });
    root.querySelector('#clear-hive-filter').addEventListener('click', async () => {
      filters = { datasourceId: '', database: '', q: '' }; tablePage.page = 1; lineageEdgePage.page = 1; focusTable = null;
      root.innerHTML = skeletonPage(3);
      try { await refreshAssets(false); render(); } catch (error) { bindRetry(root, error, load); }
    });
    root.querySelector('#sync-hive')?.addEventListener('click', sync);
    root.querySelector('#create-lineage')?.addEventListener('click', openEdgeEditor);
    root.querySelector('#refresh-lineage')?.addEventListener('click', refreshLineage);
    root.querySelectorAll('[data-lineage-direction]').forEach((button) => button.addEventListener('click', async () => {
      direction = button.dataset.lineageDirection;
      render();
      if (focusTable) await loadImpact();
    }));
    root.querySelector('#analyze-impact')?.addEventListener('click', loadImpact);
    bindPagination(root, tablePage, async ({ page, size }) => {
      tablePage = { ...tablePage, page, size };
      await refreshAssets();
    }, 'hive-tables');
    bindPagination(root, lineageEdgePage, ({ page, size }) => {
      lineageEdgePage = normalizePage(lineage.edges, { page, size });
      render();
    }, 'hive-lineage');
  }

  function renderTables() {
    if (!tables.length) return emptyState('未找到 Hive 表', filters.datasourceId ? '可调整筛选或同步该数据源的 JDBC 元数据' : '配置 Hive 数据源后同步库表与字段');
    return `<div class="table-scroll"><table class="data-table hive-table"><caption class="sr-only">Hive 表资产，共 ${tablePage.total} 张</caption><thead><tr><th scope="col">库表</th><th scope="col">字段 / 行数</th><th scope="col">描述</th><th scope="col">操作</th></tr></thead><tbody>${tables.map((table) => `<tr><td><button class="table-name-link" data-hive-table="${escapeHtml(table.id)}"><strong>${escapeHtml(table.tableName)}</strong><code>${escapeHtml(table.databaseName || 'default')}</code></button>${table.demo || table.isDemo ? '<small class="demo-label">DEMO</small>' : ''}</td><td><span>${escapeHtml(formatNumber(table.columnCount ?? table.columns.length))} 字段</span><small class="cell-subtitle">${escapeHtml(formatNumber(table.rowCount ?? table.numRows))} 行</small></td><td><span class="table-description">${escapeHtml(table.description || '暂无人工描述')}</span></td><td><button class="btn btn--ghost btn--sm" data-hive-table="${escapeHtml(table.id)}">详情${icon('chevron', 13)}</button></td></tr>`).join('')}</tbody></table></div>${pagination(tablePage, { label: 'Hive 表分页', name: 'hive-tables' })}`;
  }

  function renderLineage() {
    const layout = buildLineageLayout(lineage, direction);
    if (!layout.nodes.length) return emptyState('暂无血缘节点', '同步元数据或创建第一条方向血缘边');
    const height = Math.max(...layout.nodes.map((node) => node.y)) + 45;
    return `<div class="lineage-canvas"><svg viewBox="0 0 750 ${height}" role="img" aria-label="${direction === 'UPSTREAM' ? '上游' : '下游'}血缘图，${layout.nodes.length} 个节点，${layout.edges.length} 条边"><defs><marker id="hive-arrow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse"><path d="M 0 0 L 10 5 L 0 10 z" fill="currentColor"/></marker></defs>${layout.edges.map((edge) => `<line class="lineage-edge-line" x1="${edge.source.x}" y1="${edge.source.y}" x2="${edge.target.x}" y2="${edge.target.y}" marker-end="url(#hive-arrow)"><title>${escapeHtml(edge.label)}</title></line>`).join('')}${layout.nodes.map((node) => `<g class="lineage-svg-node" transform="translate(${node.x - 88} ${node.y - 25})"><rect width="176" height="50" rx="10"></rect><text x="12" y="20">${escapeHtml(node.tableName.slice(0, 22))}</text><text class="lineage-svg-subtitle" x="12" y="37">${escapeHtml((node.databaseName || 'default').slice(0, 24))}</text></g>`).join('')}</svg>${layout.hiddenCount ? `<p class="table-note">图形仅展示前 ${layout.nodes.length} 个节点，另有 ${layout.hiddenCount} 个节点可在下方边明细中查看。</p>` : ''}</div><div class="lineage-node-picker" aria-label="选择影响分析中心表">${layout.nodes.map((node) => `<button class="${focusTable && tableLabel(focusTable) === tableLabel(node) ? 'is-active' : ''}" data-focus-lineage="${escapeHtml(node.key)}">${escapeHtml(tableLabel(node))}</button>`).join('')}</div>${renderEdges()}`;
  }

  function renderEdges() {
    const edges = list(lineage.edges);
    if (!edges.length) return '<p class="text-muted">暂无血缘边，可从“创建边”建立来源到目标的转换关系。</p>';
    return `<details class="lineage-edge-details" open><summary>血缘边明细（${edges.length}）</summary><div class="table-scroll"><table class="data-table data-table--compact"><thead><tr><th>来源</th><th>转换</th><th>目标</th><th>置信度</th>${deletable ? '<th>操作</th>' : ''}</tr></thead><tbody>${lineageEdgePage.items.map((edge) => `<tr><td>${escapeHtml(`${edge.sourceDatabase || ''}.${edge.sourceTable || edge.source || ''}`)}</td><td>${badge(edge.transformType || edge.relation || 'TRANSFORM', 'brand')}</td><td>${escapeHtml(`${edge.targetDatabase || ''}.${edge.targetTable || edge.target || ''}`)}</td><td>${escapeHtml(edge.confidence ?? '—')}</td>${deletable ? `<td><button class="icon-btn" data-delete-lineage="${escapeHtml(edge.id ?? edge.edgeId)}" aria-label="删除血缘边">${icon('trash', 14)}</button></td>` : ''}</tr>`).join('')}</tbody></table></div>${pagination(lineageEdgePage, { label: '表血缘边分页', name: 'hive-lineage' })}</details>`;
  }

  async function refreshLineage() {
    try {
      const result = await api.get('/hive/lineage', { datasourceId: filters.datasourceId, table: focusTable?.tableName || '' });
      lineage = { nodes: list(result?.nodes), edges: list(result?.edges) };
      lineageEdgePage = normalizePage(lineage.edges, lineageEdgePage);
      render(); toast('血缘已刷新');
    } catch (error) { toast(error.message, 'danger'); }
  }

  async function sync() {
    const button = root.querySelector('#sync-hive');
    button.disabled = true; button.innerHTML = '<span class="spinner"></span>正在同步元数据';
    try {
      const result = await api.post(`/hive/datasources/${encodeURIComponent(filters.datasourceId)}/sync`, {}, { timeout: 180000 });
      toast(result?.message || `元数据同步完成${result?.tableCount !== undefined ? `，导入 ${result.tableCount} 张表` : ''}`);
      await refreshAssets(false); render();
    } catch (error) { toast(error.message, 'danger', 7000); }
    finally { if (button.isConnected) { button.disabled = false; button.innerHTML = `${icon('refresh', 16)}同步元数据`; } }
  }

  function openTable(id, row) {
    const dialog = document.createElement('dialog');
    dialog.className = 'side-drawer hive-drawer';
    dialog.setAttribute('aria-labelledby', 'hive-drawer-title');
    dialog.innerHTML = '<div class="drawer-loading"><span class="spinner"></span>正在加载表详情…</div>';
    document.querySelector('#modal-root').append(dialog);
    const close = () => { if (dialog.open) dialog.close(); dialog.remove(); };
    dialog.addEventListener('cancel', (event) => { event.preventDefault(); close(); });
    dialog.addEventListener('click', (event) => { if (event.target === dialog) close(); });
    dialog.showModal();
    const drawerState = { columnPage: normalizePage([], { size: 10 }), lineagePage: normalizePage([], { size: 10 }), columnEdges: [] };
    api.get(`/hive/tables/${encodeURIComponent(id)}`).then(async (detail) => {
      const table = normalizeHiveTable({ ...row, ...detail });
      try {
        const columnResult = await api.get(`/hive/tables/${encodeURIComponent(id)}/columns`);
        table.columns = list(columnResult, ['columns']).map((column) => ({ ...column, name: column.name || column.columnName }));
      } catch (_) { /* pre-v3 servers return physical columns in table detail */ }
      renderDrawer(dialog, table, close, drawerState);
    }).catch((error) => {
      dialog.innerHTML = `<div class="error-state"><p>${escapeHtml(error.message)}</p><button class="btn btn--secondary" data-drawer-close>关闭</button></div>`;
      dialog.querySelector('[data-drawer-close]').addEventListener('click', close);
    });
  }

  function renderDrawer(dialog, table, close, drawerState) {
    drawerState.columnPage = normalizePage(table.columns, drawerState.columnPage);
    dialog.innerHTML = `<div class="drawer-header"><div><span class="eyebrow">HIVE TABLE ASSET</span><h2 id="hive-drawer-title">${escapeHtml(table.tableName)}</h2><p>${escapeHtml(table.databaseName)} · ${escapeHtml(sourceName(table.datasourceId))}</p></div><button class="icon-btn" data-drawer-close aria-label="关闭表详情">${icon('close', 20)}</button></div><div class="drawer-body"><div class="drawer-actions">${explainable ? `<button class="btn btn--secondary btn--sm" id="interpret-table">${icon('sparkles', 15)}AI 解读</button>` : ''}${editable ? `<button class="btn btn--ghost btn--sm" id="edit-table-description">${icon('edit', 15)}编辑描述</button>` : ''}<button class="btn btn--ghost btn--sm" id="drawer-impact">${icon('lineage', 15)}影响路径</button></div><section class="drawer-section"><h3>人工描述</h3><p class="table-detail-description">${escapeHtml(table.description || '尚未维护描述。清晰的人工说明有助于理解业务语义。')}</p><dl class="definition-list"><div><dt>表类型</dt><dd>${escapeHtml(table.tableType || table.type || 'TABLE')}</dd></div><div><dt>记录数</dt><dd>${escapeHtml(formatNumber(table.rowCount ?? table.numRows))}</dd></div><div><dt>存储格式</dt><dd>${escapeHtml(table.storageFormat || table.format || '—')}</dd></div><div><dt>更新时间</dt><dd>${escapeHtml(formatDate(table.updatedAt || table.lastModified))}</dd></div></dl></section><section class="drawer-section"><div class="section-heading"><div><h3>字段治理 <span class="text-muted">${table.columns.length} 列</span></h3><p>物理字段与人工治理策略合并展示</p></div>${badge('COLUMN POLICY', 'brand')}</div>${renderColumnGovernance(table, drawerState)}</section><section class="drawer-section" id="column-lineage-section"><div class="drawer-loading"><span class="spinner"></span>正在加载列血缘…</div></section><section class="drawer-section" id="interpretation-section" aria-live="polite"></section></div>`;
    dialog.querySelector('[data-drawer-close]').addEventListener('click', close);
    dialog.querySelector('#edit-table-description')?.addEventListener('click', () => editDescription(table, () => renderDrawer(dialog, table, close, drawerState)));
    dialog.querySelector('#interpret-table')?.addEventListener('click', () => interpretTable(dialog, table));
    dialog.querySelector('#drawer-impact').addEventListener('click', () => {
      focusTable = table;
      if (table.datasourceId) filters.datasourceId = String(table.datasourceId);
      close(); render(); loadImpact();
      root.querySelector('.impact-section')?.scrollIntoView({ behavior: 'smooth', block: 'center' });
    });
    bindPagination(dialog, drawerState.columnPage, ({ page, size }) => {
      drawerState.columnPage = { ...drawerState.columnPage, page, size };
      renderDrawer(dialog, table, close, drawerState);
    }, 'hive-columns');
    dialog.querySelectorAll('[data-edit-column]').forEach((button) => button.addEventListener('click', () => {
      const column = table.columns.find((item) => String(item.name || item.columnName) === button.dataset.editColumn);
      if (column) openColumnEditor(table, column, () => renderDrawer(dialog, table, close, drawerState));
    }));
    loadColumnLineage(dialog, table, drawerState);
  }

  function renderColumnGovernance(table, drawerState) {
    if (!table.columns.length) return emptyState('接口未返回字段明细', '旧版服务可返回空列结构，同步元数据后重试');
    const tone = (sensitivity) => ({ PUBLIC: 'success', INTERNAL: 'neutral', SENSITIVE: 'warning', RESTRICTED: 'danger' })[sensitivity] || 'neutral';
    return `<div class="table-scroll"><table class="data-table data-table--compact column-policy-table"><caption class="sr-only">${escapeHtml(table.tableName)} 字段治理策略</caption><thead><tr><th scope="col">字段</th><th scope="col">敏感级别</th><th scope="col">术语 / 负责人</th><th scope="col">质量 / 审核</th>${editable ? '<th scope="col">操作</th>' : ''}</tr></thead><tbody>${drawerState.columnPage.items.map((column) => {
      const name = column.name || column.columnName;
      return `<tr><td><strong>${escapeHtml(name)}</strong><code>${escapeHtml(column.dataType || column.type || '—')}</code><p class="cell-description">${escapeHtml(column.description || column.comment || '暂无字段说明')}</p>${column.partition || column.isPartition ? badge('分区键', 'brand') : ''}</td><td>${badge(column.sensitivity || 'PUBLIC', tone(column.sensitivity))}<div class="tag-list">${parseTags(column.tags).map((tag) => `<span class="tag">${escapeHtml(tag)}</span>`).join('')}</div></td><td><code>${escapeHtml(column.termCode || '—')}</code><small class="cell-subtitle">${escapeHtml(column.owner || '未指定 owner')}</small></td><td><strong>${escapeHtml(column.qualityScore ?? '—')}</strong><small class="cell-subtitle">${escapeHtml(column.reviewStatus || 'DRAFT')}</small></td>${editable ? `<td><button class="btn btn--ghost btn--sm" data-edit-column="${escapeHtml(name)}">${icon('edit', 13)}编辑</button></td>` : ''}</tr>`;
    }).join('')}</tbody></table></div>${pagination(drawerState.columnPage, { label: '字段分页', name: 'hive-columns' })}`;
  }

  function openColumnEditor(table, column, refreshed) {
    const columnName = column.name || column.columnName;
    openModal({
      title: `编辑字段 ${columnName}`, description: `${table.databaseName}.${table.tableName} · 策略保存到 hive_column_policy，物理字段不会被修改。`, size: 'lg', submitText: '保存字段策略',
      content: `<div class="form-grid">${field('sensitivity', '敏感级别', { options: ['PUBLIC', 'INTERNAL', 'SENSITIVE', 'RESTRICTED'], value: column.sensitivity || 'PUBLIC', required: true })}${field('termCode', '业务术语编码', { value: column.termCode, placeholder: '例如：CUSTOMER_ID' })}${field('owner', '字段负责人', { value: column.owner, placeholder: '团队或负责人' })}${field('reviewStatus', '审核状态', { options: ['DRAFT', 'IN_REVIEW', 'APPROVED', 'REJECTED'], value: column.reviewStatus || 'DRAFT', required: true })}${field('qualityScore', '质量分（0–100）', { type: 'number', value: column.qualityScore, min: 0, max: 100, step: 'any', placeholder: '未评分' })}${field('tags', '标签', { value: parseTags(column.tags).join(', '), placeholder: '主键, 个人信息' })}<div class="span-2">${field('description', '字段业务描述', { type: 'textarea', rows: 5, value: column.description || column.comment, placeholder: '说明业务含义、口径、脱敏与使用注意事项' })}</div></div>`,
      onSubmit: async (data, _form, closeModal) => {
        const values = Object.fromEntries(data.entries());
        values.qualityScore = values.qualityScore === '' ? null : Number(values.qualityScore);
        values.tags = parseTags(values.tags).join(', ');
        const saved = await api.put(`/hive/tables/${encodeURIComponent(table.id)}/columns/${encodeURIComponent(columnName)}`, values);
        Object.assign(column, values, saved || {});
        closeModal(); toast('字段治理策略已保存'); refreshed();
      },
    });
  }

  async function loadColumnLineage(dialog, table, drawerState) {
    const section = dialog.querySelector('#column-lineage-section');
    if (!section) return;
    try {
      const response = await api.get('/hive/column-lineage', {
        datasourceId: table.datasourceId || filters.datasourceId, table: table.tableName,
        page: drawerState.lineagePage.page, size: drawerState.lineagePage.size,
      });
      drawerState.lineagePage = normalizePage(response, { ...drawerState.lineagePage, keys: ['edges', 'lineage'] });
      drawerState.columnEdges = drawerState.lineagePage.items;
      section.innerHTML = renderColumnLineage(table, drawerState);
      bindColumnLineage(dialog, table, drawerState);
    } catch (error) {
      section.innerHTML = `<div class="section-heading"><div><h3>列血缘</h3><p>手动维护字段级来源与转换</p></div></div><div class="notice notice--warning">${icon('info', 16)}${escapeHtml(error.message)}</div><button class="btn btn--ghost btn--sm" id="retry-column-lineage">重试</button>`;
      dialog.querySelector('#retry-column-lineage')?.addEventListener('click', () => loadColumnLineage(dialog, table, drawerState));
    }
  }

  function renderColumnLineage(table, drawerState) {
    const rows = drawerState.columnEdges;
    return `<div class="section-heading"><div><h3>列血缘 <span class="text-muted">${drawerState.lineagePage.total} 条</span></h3><p>手动维护的字段映射，不代表 Hive Hook 自动采集</p></div><div class="actions">${creatable ? `<button class="btn btn--primary btn--sm" id="create-column-lineage">${icon('plus', 13)}新建列血缘</button>` : ''}<button class="icon-btn" id="refresh-column-lineage" aria-label="刷新列血缘">${icon('refresh', 14)}</button></div></div><div class="notice notice--info">${icon('info', 15)}<span>服务端会校验物理列、自映射和循环；手动来源记录会保留来源标识。</span></div>${rows.length ? `<div class="table-scroll"><table class="data-table data-table--compact"><thead><tr><th>来源列</th><th>转换</th><th>目标列</th><th>来源</th>${deletable ? '<th>操作</th>' : ''}</tr></thead><tbody>${rows.map((edge) => `<tr><td><code>${escapeHtml(`${edge.sourceDatabase || ''}.${edge.sourceTable || ''}.${edge.sourceColumn || ''}`)}</code></td><td>${badge(edge.transformType || 'TRANSFORM', 'brand')}<small class="cell-subtitle">${escapeHtml(edge.expression || edge.transformSql || '无转换说明')}</small></td><td><code>${escapeHtml(`${edge.targetDatabase || table.databaseName}.${edge.targetTable || table.tableName}.${edge.targetColumn || ''}`)}</code></td><td>${badge(edge.source || edge.lineageSource || 'MANUAL', 'neutral')}</td>${deletable ? `<td><button class="icon-btn" data-delete-column-lineage="${escapeHtml(edge.id ?? edge.edgeId)}" aria-label="删除列血缘">${icon('trash', 13)}</button></td>` : ''}</tr>`).join('')}</tbody></table></div>` : emptyState('暂无列血缘', creatable ? '创建来源列到当前表字段的手动映射' : '当前表尚未维护字段级映射')}${pagination(drawerState.lineagePage, { label: '列血缘分页', name: 'column-lineage' })}`;
  }

  function bindColumnLineage(dialog, table, drawerState) {
    bindPagination(dialog, drawerState.lineagePage, ({ page, size }) => {
      drawerState.lineagePage = { ...drawerState.lineagePage, page, size };
      loadColumnLineage(dialog, table, drawerState);
    }, 'column-lineage');
    dialog.querySelector('#refresh-column-lineage')?.addEventListener('click', () => loadColumnLineage(dialog, table, drawerState));
    dialog.querySelector('#create-column-lineage')?.addEventListener('click', () => openColumnLineageEditor(table, () => loadColumnLineage(dialog, table, drawerState)));
    dialog.querySelectorAll('[data-delete-column-lineage]').forEach((button) => button.addEventListener('click', async () => {
      const id = button.dataset.deleteColumnLineage;
      if (!id || id === 'undefined') { toast('接口未返回列血缘 ID，无法删除', 'warning'); return; }
      if (!await confirmDialog({ title: '删除列血缘', message: '确定删除这个字段级来源映射吗？物理字段与表血缘不会删除。', confirmText: '删除', danger: true })) return;
      try { await api.delete(`/hive/column-lineage/${encodeURIComponent(id)}`); toast('列血缘已删除'); await loadColumnLineage(dialog, table, drawerState); }
      catch (error) { toast(error.message, 'danger'); }
    }));
  }

  function openColumnLineageEditor(table, refreshed) {
    const nodes = edgeNodes();
    if (!nodes.some((node) => tableLabel(node) === tableLabel(table))) nodes.push(normalizeNode(table));
    const sourceOptions = nodes.map((node, index) => ({ value: index, label: tableLabel(node) }));
    const targetOptions = table.columns.map((column) => ({ value: column.name || column.columnName, label: column.name || column.columnName }));
    if (!targetOptions.length) { toast('当前表没有物理列，无法创建列血缘', 'warning'); return; }
    openModal({
      title: '新建手动列血缘', description: '方向固定为“来源列 → 目标列”。表达式只作为转换元数据保存，不会执行。', size: 'lg', submitText: '创建列血缘',
      content: `<div class="form-grid">${field('sourceNode', '来源表', { options: sourceOptions, required: true })}${field('sourceColumn', '来源物理列', { required: true, placeholder: 'source_column', help: '必须存在于来源表，服务端会再次校验' })}${field('targetColumn', '目标物理列', { options: targetOptions, required: true })}${field('transformType', '转换类型', { options: ['DIRECT', 'SELECT', 'EXPRESSION', 'AGGREGATE', 'JOIN', 'FILTER', 'OTHER'], value: 'DIRECT', required: true })}<div class="span-2">${field('expression', '转换表达式 / 说明', { type: 'textarea', rows: 5, placeholder: '例如：TRIM(source_column)；仅记录元数据，不在此执行' })}</div></div>`,
      onSubmit: async (data, _form, closeModal) => {
        const values = Object.fromEntries(data.entries());
        const source = nodes[Number(values.sourceNode)];
        const datasourceId = table.datasourceId || filters.datasourceId || source.datasourceId;
        if (!datasourceId) throw new Error('当前表缺少 datasourceId，无法创建列血缘');
        if (tableLabel(source) === tableLabel(table) && values.sourceColumn === values.targetColumn) throw new Error('来源列与目标列不能相同');
        await api.post('/hive/column-lineage', {
          datasourceId, sourceDatabase: source.databaseName, sourceTable: source.tableName, sourceColumn: values.sourceColumn,
          targetDatabase: table.databaseName, targetTable: table.tableName, targetColumn: values.targetColumn,
          expression: values.expression || '', transformType: values.transformType,
        });
        closeModal(); toast('手动列血缘已创建'); await refreshed();
      },
    });
  }

  function editDescription(table, refreshed) {
    openModal({
      title: `编辑 ${table.tableName} 描述`, description: '人工描述独立于 JDBC 注释保存，同步元数据不会覆盖业务维护内容。',
      content: `<div class="form-stack">${field('description', '表描述', { type: 'textarea', rows: 7, value: table.description, placeholder: '说明业务含义、数据粒度、更新频率与使用注意事项' })}</div>`, submitText: '保存描述',
      onSubmit: async (data, _form, closeModal) => {
        const description = String(data.get('description') || '');
        await api.put(`/hive/tables/${encodeURIComponent(table.id)}/description`, { description });
        table.description = description;
        const row = tables.find((item) => String(item.id) === String(table.id));
        if (row) row.description = description;
        closeModal(); render(); refreshed(); toast('表描述已保存');
      },
    });
  }

  async function interpretTable(dialog, table) {
    const section = dialog.querySelector('#interpretation-section');
    const button = dialog.querySelector('#interpret-table');
    button.disabled = true;
    section.innerHTML = '<div class="chat-loading"><span class="spinner"></span>正在理解字段、粒度、关联与质量风险…</div>';
    try {
      const result = await api.post(`/hive/tables/${encodeURIComponent(table.id)}/interpret`, {}, { timeout: 120000 });
      section.innerHTML = renderInterpretation(result);
    } catch (error) { section.innerHTML = `<div class="notice notice--danger">${icon('error', 16)}${escapeHtml(error.message)}</div>`; }
    finally { button.disabled = false; }
  }

  async function loadImpact() {
    if (!focusTable) return;
    const container = root.querySelector('#impact-content');
    if (!container) return;
    container.innerHTML = '<div class="chat-loading"><span class="spinner"></span>正在计算有界影响路径…</div>';
    try {
      const result = await api.get('/hive/lineage/impact', {
        datasourceId: focusTable.datasourceId || filters.datasourceId,
        database: focusTable.databaseName, table: focusTable.tableName, direction,
      });
      const paths = normalizeImpactPaths(result);
      container.innerHTML = paths.length ? `<div class="impact-paths">${paths.map((path, index) => `<article class="impact-path"><strong>路径 ${index + 1}<span>${path.length} 个节点</span></strong><ol>${path.map((item) => {
        const label = typeof item === 'object' ? tableLabel(normalizeNode(item)) : String(item);
        return `<li>${escapeHtml(label)}</li>`;
      }).join('')}</ol></article>`).join('')}</div>` : emptyState('没有额外影响路径', `该表当前方向没有可遍历的${direction === 'UPSTREAM' ? '上游' : '下游'}关系`);
    } catch (error) { container.innerHTML = `<div class="notice notice--danger" role="alert">${icon('error', 16)}${escapeHtml(error.message)}</div>`; }
  }

  function edgeNodes() {
    const nodes = list(lineage.nodes).map(normalizeNode);
    const known = new Set(nodes.map(tableLabel));
    tables.forEach((table) => { if (!known.has(tableLabel(table))) nodes.push(normalizeNode(table)); });
    return nodes;
  }

  function openEdgeEditor() {
    const nodes = edgeNodes();
    if (nodes.length < 2) { toast('至少需要两个表节点才能创建方向血缘', 'warning'); return; }
    const options = nodes.map((node, index) => ({ value: index, label: tableLabel(node) }));
    openModal({
      title: '创建方向血缘边', description: '方向固定为“来源表 → 目标表”。转换 SQL 仅作为血缘说明保存，不会在此执行。', size: 'lg', submitText: '创建血缘',
      content: `<div class="form-grid">${field('sourceNode', '来源表', { options, required: true })}${field('targetNode', '目标表', { options: options.slice().reverse(), required: true })}${field('transformType', '转换类型', { options: ['SELECT', 'INSERT', 'JOIN', 'AGGREGATE', 'FILTER', 'OTHER'], value: 'SELECT', required: true })}${field('confidence', '置信度（0–1）', { type: 'number', value: 1, min: 0, max: 1, step: '0.01', required: true })}<div class="span-2">${field('transformSql', '转换 SQL 说明（可选）', { type: 'textarea', rows: 6, placeholder: '记录产生目标表的转换逻辑，仅作为元数据保存' })}</div></div>`,
      onSubmit: async (data, _form, close) => {
        const values = Object.fromEntries(data.entries());
        const source = nodes[Number(values.sourceNode)];
        const target = nodes[Number(values.targetNode)];
        if (source === target || tableLabel(source) === tableLabel(target)) throw new Error('来源表与目标表不能相同');
        const datasourceId = filters.datasourceId || source.datasourceId || target.datasourceId;
        if (!datasourceId) throw new Error('请先筛选一个 Hive 数据源，再创建血缘边');
        await api.post('/hive/lineage', {
          datasourceId, sourceDatabase: source.databaseName, sourceTable: source.tableName,
          targetDatabase: target.databaseName, targetTable: target.tableName,
          transformType: values.transformType, transformSql: values.transformSql || '', confidence: Number(values.confidence),
        });
        close(); toast('方向血缘已创建'); await refreshLineage();
      },
    });
  }

  root.addEventListener('click', async (event) => {
    const tableButton = event.target.closest('[data-hive-table]');
    if (tableButton) {
      const row = tables.find((table) => String(table.id) === tableButton.dataset.hiveTable);
      openTable(tableButton.dataset.hiveTable, row); return;
    }
    const focus = event.target.closest('[data-focus-lineage]');
    if (focus) {
      focusTable = list(lineage.nodes).map(normalizeNode).find((node) => node.key === focus.dataset.focusLineage);
      render(); await loadImpact(); return;
    }
    const remove = event.target.closest('[data-delete-lineage]');
    if (remove) {
      if (!remove.dataset.deleteLineage || remove.dataset.deleteLineage === 'undefined') { toast('接口未返回血缘边 ID，无法删除', 'warning'); return; }
      if (!await confirmDialog({ title: '删除血缘边', message: '确定删除这条来源到目标的转换关系吗？表资产本身不会删除。', confirmText: '删除', danger: true })) return;
      try { await api.delete(`/hive/lineage/${encodeURIComponent(remove.dataset.deleteLineage)}`); toast('血缘边已删除'); await refreshLineage(); }
      catch (error) { toast(error.message, 'danger'); }
    }
  });
  await load();
}

function interpretList(value) {
  const items = Array.isArray(value) ? value : (value ? [value] : []);
  return items.length ? `<ul>${items.map((item) => `<li>${escapeHtml(typeof item === 'object' ? Object.entries(item).map(([key, entry]) => `${key}: ${entry}`).join(' · ') : item)}</li>`).join('')}</ul>` : '<p class="text-muted">未返回</p>';
}

function renderInterpretation(result = {}) {
  const fallback = /local|fallback|deterministic|demo|本地|降级/i.test(String(result.source || ''));
  return `<div class="interpretation-card"><div class="interpretation-card__header"><h3>${icon('sparkles', 18)}AI 资产解读</h3>${badge(fallback ? '本地确定性回退' : (result.source || '模型解读'), fallback ? 'warning' : 'brand')}</div><p class="interpretation-summary">${escapeHtml(result.summary || '未返回摘要')}</p><dl class="definition-list"><div><dt>数据粒度</dt><dd>${escapeHtml(result.grain || '—')}</dd></div><div><dt>模型</dt><dd>${escapeHtml(typeof result.model === 'object' ? result.model.name || result.model.model : result.model || '—')}</dd></div></dl><details open><summary>键与分区</summary><h4>业务 / 主键</h4>${interpretList(result.keys)}<h4>分区</h4>${interpretList(result.partitions)}</details><details open><summary>推荐关联</summary>${interpretList(result.joins)}</details><details open><summary>质量建议</summary>${interpretList(result.qualitySuggestions)}</details><details open><summary>使用场景</summary>${interpretList(result.usageScenarios)}</details></div>`;
}
