import { badge, bindRetry, checkbox, confirmDialog, dataTable, emptyState, field, formValues, openModal, pageHeader, resultTable, skeletonPage, statCard, toast } from '../core/components.js?v=4.0.0';
import { icon } from '../core/icons.js?v=4.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=4.0.0';
import { can } from '../core/permissions.js?v=4.0.0';
import { escapeHtml, formatDate, formatNumber } from '../core/utils.js?v=4.0.0';
import { citationsOf, citationTitle, jsonDetails, normalizeQueryResult } from './v4-common.js?v=4.0.0';

export function fusionWarnings(result = {}) {
  const warnings = [...(Array.isArray(result.warnings) ? result.warnings : [])];
  if ((result.leftNullKeyCount || 0) + (result.rightNullKeyCount || 0) > 0) warnings.push(`空 Join Key：左 ${result.leftNullKeyCount || 0} 行，右 ${result.rightNullKeyCount || 0} 行，不参与匹配`);
  if ((result.leftDuplicateKeyCount || 0) + (result.rightDuplicateKeyCount || 0) > 0) warnings.push(`重复 Join Key：左 ${result.leftDuplicateKeyCount || 0} 个，右 ${result.rightDuplicateKeyCount || 0} 个，请核对扇出`);
  if (result.leftTruncated || result.rightTruncated || result.outputTruncated) warnings.push('输入或输出达到行数上限，结果已明确截断');
  if (Number(result.maxFanOut) > 1) warnings.push(`最大 Join 扇出为 ${result.maxFanOut}，合计值可能重复，不能直接解释为独立事实`);
  if (result.matchedCount === 0) warnings.push('没有匹配记录，结果为空而非查询失败');
  return [...new Set(warnings.map(String))];
}

export function ragModelOutcome(result = {}, useModel = false) {
  const answerMode = String(result.answerMode || result.retrieval?.answerMode || 'LOCAL_GROUNDED').toUpperCase();
  const modelStatus = String(result.modelStatus || (useModel ? 'UNKNOWN' : 'NOT_REQUESTED')).toUpperCase();
  if (!useModel) return { kind: 'local', modelSuccess: false, answerMode, modelStatus, message: '本地检索回答已完成，未请求模型生成。' };
  const fallback = /FALLBACK|DEGRADED|FAILED|ERROR|UNAVAILABLE|CONFIG_REQUIRED|NOT_CONFIGURED/.test(`${answerMode} ${modelStatus}`);
  const modelSuccess = answerMode === 'MODEL_GROUNDED_RESPONSE' && modelStatus === 'SUCCESS' && !fallback;
  const reason = String(result.modelFallbackReason || '').trim();
  return {
    kind: modelSuccess ? 'model' : 'fallback', modelSuccess, answerMode, modelStatus,
    message: modelSuccess ? '模型回答已生成，请继续核对文档引用。' : `模型未成功生成，当前为本地检索或降级回答；不视为模型调用成功。${reason ? ` 原因：${reason}` : ''}`,
  };
}

export async function renderFusion(ctx) {
  const { root, api, state } = ctx;
  const hashParts = window.location.hash.split('/');
  let tab = hashParts[2] === 'rag' ? 'rag' : 'datasets';
  let preferredDomain = hashParts[2] === 'rag' ? hashParts[3] || 'GLOBAL' : 'GLOBAL';
  let overview = { total: 0, byType: {} };
  let datasets = [];
  let pageInfo = normalizePage([], { size: 10 });
  let joinResult = null;
  let ragResult = null;
  let sqlPage = normalizePage([], { size: 10 });
  let citationPage = normalizePage([], { size: 10 });
  root.innerHTML = skeletonPage(4);

  async function load() {
    try {
      const [summary, all, paged] = await Promise.all([
        api.get('/fusion/overview'), api.get('/fusion/datasets'),
        api.get('/fusion/datasets', { page: pageInfo.page, size: pageInfo.size }),
      ]);
      overview = summary || { total: 0, byType: {} };
      datasets = normalizePage(all, { size: 1000, keys: ['datasets'] }).items;
      pageInfo = normalizePage(paged, { ...pageInfo, keys: ['datasets'] });
      render();
    } catch (error) { bindRetry(root, error, load); }
  }

  function render() {
    root.innerHTML = `${pageHeader('跨源融合与 RAG', '以独立 AST 白名单读取有界数据集，在内存中完成可审计 Join，并用本地向量检索提供文档引用。', can(state, 'fusion.create') && tab === 'datasets' ? `<button class="btn btn--primary" id="create-fusion-dataset">${icon('plus', 16)}新建数据集</button>` : '', 'BOUNDED FUSION · GROUNDED LOCAL RAG')}
      <div class="stat-grid">${statCard({ label: '融合数据集', value: overview.total ?? datasets.length, iconName: 'database', hint: '独立只读连接与超时控制' })}${['H2', 'MYSQL', 'POSTGRESQL'].map((type, index) => statCard({ label: `${type} 数据集`, value: overview.byType?.[type] || 0, iconName: 'sql', tone: ['teal', 'purple', 'orange'][index], hint: type === 'H2' ? '本地 / 演示库不代表外部连接' : '按服务端实际配置统计' })).join('')}</div>
      <div class="tabs governance-tabs" role="tablist" aria-label="融合工作区"><button class="tab ${tab === 'datasets' ? 'is-active' : ''}" data-fusion-tab="datasets">${icon('database', 16)}数据集</button><button class="tab ${tab === 'join' ? 'is-active' : ''}" data-fusion-tab="join">${icon('lineage', 16)}跨源 Join</button><button class="tab ${tab === 'rag' ? 'is-active' : ''}" data-fusion-tab="rag">${icon('knowledge', 16)}RAG 问答与引用</button></div>
      <div id="fusion-workspace">${tab === 'datasets' ? renderDatasets() : tab === 'join' ? renderJoin() : renderRag()}</div>`;
    root.querySelector('#create-fusion-dataset')?.addEventListener('click', openDatasetEditor);
    root.querySelector('#fusion-join-form')?.addEventListener('submit', executeJoin);
    root.querySelector('#fusion-rag-form')?.addEventListener('submit', executeRag);
    bindPagination(root, pageInfo, async ({ page, size }) => { pageInfo = { ...pageInfo, page, size }; await load(); }, 'fusion-datasets');
    bindPagination(root, sqlPage, ({ page, size }) => { sqlPage = normalizePage(joinResult?.sqlTrace || [], { page, size }); render(); }, 'fusion-sql-trace');
    bindPagination(root, citationPage, ({ page, size }) => { citationPage = normalizePage(citationsOf(ragResult), { page, size }); render(); }, 'fusion-citations');
  }

  function renderDatasets() {
    return `<section class="panel"><div class="panel__header"><div><h2>有界只读数据集</h2><p>数据集 SQL 与跨源 Join 分离校验，禁止远程写入和无限笛卡尔积</p></div><button class="icon-btn" id="refresh-fusion" aria-label="刷新数据集">${icon('refresh', 17)}</button></div>${pageInfo.items.length ? dataTable({ rows: pageInfo.items, columns: [
      { label: '数据集', value: (item) => `<div class="primary-cell">${escapeHtml(item.name)}</div><code>ID ${escapeHtml(item.id)}</code>${item.demo ? '<span class="demo-label">DEMO · 演示数据</span>' : ''}`, html: true },
      { label: '数据源', value: (item) => `${escapeHtml(item.datasourceName || item.datasourceId)}<span class="cell-subtitle">${escapeHtml(item.dbType || '—')}</span>`, html: true },
      { label: '只读定义', value: (item) => `<code>${escapeHtml(item.sqlText)}</code>`, html: true },
      { label: '状态', value: (item) => badge(item.enabled === false ? '禁用' : '启用', item.enabled === false ? 'neutral' : 'success'), html: true },
      { label: '更新时间', value: (item) => escapeHtml(formatDate(item.updatedAt || item.createdAt)), html: true },
      { label: '操作', align: 'right', value: (item) => can(state, 'fusion.delete') ? `<button class="btn btn--danger-ghost btn--sm" data-delete-dataset="${escapeHtml(item.id)}">${icon('trash', 14)}删除</button>` : '<span class="text-muted">只读</span>', html: true },
    ] }) : emptyState('暂无融合数据集', can(state, 'fusion.create') ? '创建一个有行数上限的只读 SELECT 数据集' : '当前没有可访问的数据集')}${pagination(pageInfo, { label: '融合数据集分页', name: 'fusion-datasets' })}</section>`;
  }

  function renderJoin() {
    if (!datasets.length) return emptyState('没有可用数据集', '请先在“数据集”页创建左右两个只读数据集');
    const options = datasets.map((item) => ({ value: item.id, label: `${item.name} · ${item.dbType || item.datasourceName}` }));
    return `<div class="content-grid"><section class="panel col-4"><div class="panel__header"><div><h2>内存 Join</h2><p>左右数据集分别独立执行</p></div></div><div class="panel__body">${can(state, 'fusion.execute') ? `<form class="form-stack" id="fusion-join-form">${field('leftDatasetId', '左侧数据集', { options, required: true })}${field('rightDatasetId', '右侧数据集', { options, value: options[1]?.value || options[0]?.value, required: true })}${field('joinKey', '共同 Join Key', { required: true, placeholder: '例如：region', help: '高级左右键名可在返回契约支持后扩展，默认两侧使用同名列' })}${field('joinType', 'Join 类型', { options: [{ value: 'INNER', label: 'INNER · 仅匹配行' }, { value: 'LEFT', label: 'LEFT · 保留左侧未匹配行' }], value: 'INNER', required: true })}${field('limit', '输出行数上限', { type: 'number', value: 100, min: 1, max: 200, required: true })}${field('maxFanOut', '最大允许扇出', { type: 'number', value: 100, min: 1, max: 10000, required: true })}<button class="btn btn--primary" type="submit">${icon('play', 16)}执行受控 Join</button></form>` : emptyState('当前仅可查看', '需要 fusion.execute 权限才能执行 Join')}</div></section><section class="panel col-8"><div class="panel__header"><div><h2>Join 结果与审计</h2><p>重复键、空键、截断和扇出不会被隐藏</p></div>${joinResult?.traceId ? `<code>TRACE ${escapeHtml(joinResult.traceId)}</code>` : ''}</div><div class="panel__body">${renderJoinResult()}</div></section></div>`;
  }

  function renderJoinResult() {
    if (!joinResult) return '<div class="v4-result-placeholder">执行后展示匹配行、左右输入行数、Join 质量告警和两侧 SQL Trace。</div>';
    const warnings = fusionWarnings(joinResult);
    return `${warnings.length ? `<div class="notice notice--warning">${icon('alert', 17)}<span>${escapeHtml(warnings.join('；'))}</span></div>` : ''}<dl class="definition-list v4-metrics"><div><dt>左 / 右输入</dt><dd>${formatNumber(joinResult.leftCount)} / ${formatNumber(joinResult.rightCount)}</dd></div><div><dt>匹配 / 返回</dt><dd>${formatNumber(joinResult.matchedCount)} / ${formatNumber(joinResult.returnedCount)}</dd></div><div><dt>左侧未匹配</dt><dd>${formatNumber(joinResult.leftUnmatchedCount)}</dd></div><div><dt>最大扇出 / 上限</dt><dd>${formatNumber(joinResult.maxFanOut)} / ${formatNumber(joinResult.fanOutLimit)}</dd></div></dl>${normalizeQueryResult(joinResult).rows.length ? resultTable(normalizeQueryResult(joinResult), 200) : emptyState('Join 无返回记录', '请结合空键、重复键和匹配统计检查条件')}<div class="v4-section-title mt-16"><h3>两侧 SQL Trace</h3><span>只读、超时、行数上限独立记录</span></div>${renderSqlTrace()}`;
  }

  function renderSqlTrace() {
    if (!sqlPage.items.length) return `${emptyState('暂无 SQL Trace', '执行 Join 后记录两侧审计')}${pagination(sqlPage, { label: 'Join SQL Trace 分页', name: 'fusion-sql-trace' })}`;
    return `${sqlPage.items.map((trace) => `<article class="v4-sql-trace"><div><strong>${escapeHtml(trace.side)} · ${escapeHtml(trace.datasetName)}</strong>${badge(trace.dbType, 'neutral')}${badge(trace.readOnly === false ? '未确认只读' : 'READ ONLY', trace.readOnly === false ? 'danger' : 'success')}</div><p>${trace.rowCount ?? 0} 行 · ${trace.durationMs ?? 0} ms · 上限 ${trace.rowCap ?? '—'} · ${trace.truncated ? '已截断' : '未截断'}</p><details class="sql-details"><summary>TRACE ${escapeHtml(trace.traceId || '')}</summary><pre>${escapeHtml(trace.sql)}</pre></details></article>`).join('')}${pagination(sqlPage, { label: 'Join SQL Trace 分页', name: 'fusion-sql-trace' })}`;
  }

  function renderRag() {
    const citations = citationsOf(ragResult);
    const answer = ragResult?.answer?.answer || ragResult?.answer?.text || ragResult?.answer || ragResult?.conclusion || ragResult?.message || '';
    const requestedModel = ragResult?.useModel === true || Boolean(ragResult?.modelStatus && ragResult.modelStatus !== 'NOT_REQUESTED');
    const outcome = ragModelOutcome(ragResult || {}, requestedModel);
    return `<div class="content-grid"><section class="panel col-5"><div class="panel__header"><div><h2>域内知识问答</h2><p>文档由“业务域”工作台导入并建立本地索引</p></div></div><div class="panel__body">${can(state, 'fusion.execute') ? `<form class="form-stack" id="fusion-rag-form">${field('domainCode', '业务域编码', { value: preferredDomain, required: true, help: '服务端强制校验成员资格；私有域 chunk 不跨域检索' })}${field('sessionId', '会话 ID（可选）', { placeholder: '留空创建新会话；仅本人可继续已有会话' })}${field('question', '问题', { type: 'textarea', rows: 7, required: true, placeholder: '例如：营业收入的统计口径是什么？请给出文档依据。' })}${checkbox('useModel', '使用已配置模型生成回答', requestedModel, '默认关闭；检索始终使用本地向量。模型失败时仅显示降级结果，不伪称模型成功')}<button class="btn btn--primary" type="submit">${icon('search', 16)}检索并回答</button></form>` : emptyState('当前仅可查看', '需要 fusion.execute 权限才能进行 RAG 检索')}<div class="notice mt-16">${icon('info', 15)}LOCAL VECTOR · 确定性特征哈希 + 余弦与词法评分；默认不调用外部 embedding，也不依赖模型生成。</div></div></section><section class="panel col-7"><div class="panel__header"><div><h2>可引用回答</h2><p>${ragResult?.sessionId ? `会话 ${escapeHtml(ragResult.sessionId)}` : '证据不足时明确说明不足'}</p></div>${badge(ragResult?.retrieval?.method || 'LOCAL · 非外部向量模型', 'brand')}</div><div class="panel__body">${!ragResult ? '<div class="v4-result-placeholder">提问后展示本地 grounded answer，以及来源文档和 chunk 引用。</div>' : `<article class="v4-answer"><div class="cluster">${badge(`answerMode: ${outcome.answerMode}`, 'neutral')}${badge(`modelStatus: ${outcome.modelStatus}`, outcome.kind === 'model' ? 'success' : outcome.kind === 'fallback' ? 'warning' : 'neutral')}</div><h3>回答</h3><p>${escapeHtml(typeof answer === 'string' ? answer : JSON.stringify(answer))}</p>${outcome.kind === 'fallback' ? `<div class="notice notice--warning">${icon('alert', 16)}${escapeHtml(outcome.message)}</div>` : ''}${ragResult.sufficientEvidence === false || ragResult.insufficient === true || (!citations.length && !answer) ? '<div class="notice notice--warning">证据不足，无法形成有引用的答案。</div>' : ''}${jsonDetails(ragResult.retrieval, '本地检索证据')}</article><div class="v4-section-title"><h3>来源文档 / Chunk</h3><span>${citations.length} 条引用</span></div>${renderCitations()}`}</div></section></div>`;
  }

  function renderCitations() {
    if (!citationPage.items.length) return `${emptyState('未返回文档引用', '没有引用的内容不能视为已验证知识')}${pagination(citationPage, { label: 'RAG 引用分页', name: 'fusion-citations' })}`;
    return `<div class="v4-citation-list">${citationPage.items.map((citation, index) => `<article><span class="v4-citation-index">${(citationPage.page - 1) * citationPage.size + index + 1}</span><div><h4>${escapeHtml(citationTitle(citation, index))}</h4><p>${escapeHtml(citation.content || citation.text || citation.snippet || citation.excerpt || citation.explanation || '')}</p><code>${escapeHtml(citation.chunkId || citation.chunk || citation.documentId || citation.traceId || '本地索引引用')}</code>${citation.score !== undefined ? `<small>相关度 ${escapeHtml(citation.score)}</small>` : ''}</div></article>`).join('')}</div>${pagination(citationPage, { label: 'RAG 引用分页', name: 'fusion-citations' })}`;
  }

  function openDatasetEditor() {
    openModal({
      title: '新建融合数据集', description: '这里仅定义单源有界只读 SELECT；服务端使用独立 AST 白名单，不执行任意跨源 SQL。', size: 'lg', submitText: '创建数据集',
      content: `<div class="form-stack">${field('name', '数据集名称', { required: true, placeholder: '例如：月度区域销售' })}${field('datasourceId', '数据源 ID', { type: 'number', min: 1, required: true, placeholder: '1', help: '使用当前用户可访问且已配置只读连接的数据源' })}${field('sqlText', '单源只读 SELECT', { type: 'textarea', rows: 8, required: true, placeholder: 'SELECT region, category, order_date, amount FROM sales WHERE ...', help: '禁止写入、多语句、跨源 Join 和无界危险查询；服务端仍会独立校验' })}${checkbox('enabled', '启用数据集', true)}</div>`,
      onSubmit: async (data, form, close) => { const values = formValues(data, form); values.datasourceId = Number(values.datasourceId); await api.post('/fusion/datasets', values); close(); toast('融合数据集已创建'); await load(); },
    });
  }

  async function executeJoin(event) {
    event.preventDefault();
    const button = event.currentTarget.querySelector('[type="submit"]'); button.disabled = true;
    const values = Object.fromEntries(new FormData(event.currentTarget).entries());
    values.leftDatasetId = Number(values.leftDatasetId); values.rightDatasetId = Number(values.rightDatasetId);
    values.limit = Number(values.limit); values.maxFanOut = Number(values.maxFanOut);
    try { joinResult = await api.post('/fusion/query', values, { timeout: 120000 }); sqlPage = normalizePage(joinResult.sqlTrace || [], { size: 10 }); toast(`Join 已完成，返回 ${joinResult.returnedCount ?? 0} 行`); render(); }
    catch (error) { joinResult = null; toast(error.message, 'danger', 7000); render(); }
    finally { if (button.isConnected) button.disabled = false; }
  }

  async function executeRag(event) {
    event.preventDefault();
    const button = event.currentTarget.querySelector('[type="submit"]'); button.disabled = true;
    const values = formValues(new FormData(event.currentTarget), event.currentTarget);
    if (!values.sessionId) delete values.sessionId;
    preferredDomain = values.domainCode || preferredDomain;
    try {
      ragResult = await api.post('/fusion/rag', values, { timeout: 120000 });
      ragResult.useModel = values.useModel === true;
      citationPage = normalizePage(citationsOf(ragResult), { size: 10 });
      const outcome = ragModelOutcome(ragResult, values.useModel === true);
      if (values.useModel && !outcome.modelSuccess) toast(outcome.message, 'warning', 7000);
      else if (!citationsOf(ragResult).length) toast(values.useModel ? '模型响应已返回，但未附文档引用' : '检索完成，但未返回文档引用', 'warning');
      else toast(values.useModel ? '模型回答已生成并附文档引用' : '本地检索完成，已返回文档引用');
      render();
    }
    catch (error) { ragResult = null; toast(error.message, 'danger', 7000); render(); }
    finally { if (button.isConnected) button.disabled = false; }
  }

  root.addEventListener('click', async (event) => {
    const tabButton = event.target.closest('[data-fusion-tab]');
    if (tabButton) { tab = tabButton.dataset.fusionTab; render(); return; }
    if (event.target.closest('#refresh-fusion')) { await load(); return; }
    const remove = event.target.closest('[data-delete-dataset]');
    if (remove) {
      const item = pageInfo.items.find((entry) => String(entry.id) === remove.dataset.deleteDataset);
      if (!await confirmDialog({ title: '删除融合数据集', message: `确定删除“${item?.name}”吗？不会删除远程源表或修改源数据。`, confirmText: '删除定义', danger: true })) return;
      try { await api.delete(`/fusion/datasets/${encodeURIComponent(item.id)}`); toast('数据集定义已删除，远程源数据未改变'); joinResult = null; await load(); }
      catch (error) { toast(error.message, 'danger'); }
    }
  });
  await load();
}
