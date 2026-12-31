import { badge, bindRetry, confirmDialog, emptyState, field, openModal, pageHeader, skeletonPage, toast } from '../core/components.js?v=5.0.0';
import { icon } from '../core/icons.js?v=5.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=5.0.0';
import { can } from '../core/permissions.js?v=5.0.0';
import { escapeHtml, formatDate, parseTags } from '../core/utils.js?v=5.0.0';

export async function renderKnowledge(ctx) {
  const { root, api, state } = ctx;
  let tab = 'knowledge';
  let documents = [];
  let documentPage = normalizePage([], { size: 10 });
  let lineage = { nodes: [], edges: [] };
  let lineageEdgePage = normalizePage([], { size: 10 });
  let query = '';
  const creatable = can(state, 'knowledge.create');
  const deletable = can(state, 'knowledge.delete');
  root.innerHTML = skeletonPage(3);

  async function load() {
    try {
      if (tab === 'knowledge') {
        const response = await api.get('/knowledge', { q: query, page: documentPage.page, size: documentPage.size });
        documentPage = normalizePage(response, documentPage);
        documents = documentPage.items;
      } else {
        lineage = await api.get('/lineage');
        lineageEdgePage = normalizePage(lineage.edges || [], lineageEdgePage);
      }
      render();
    } catch (error) { bindRetry(root, error, load); }
  }

  function render() {
    root.innerHTML = `${pageHeader('知识库 / 血缘', '沉淀业务知识并追溯数据表、语义模型与指标之间的关联。', `<div class="cluster">${can(state, 'domains.view') ? `<a class="btn btn--ghost" href="#/domains">${icon('domain', 16)}业务域知识</a>` : ''}${can(state, 'fusion.view') ? `<a class="btn btn--ghost" href="#/fusion">${icon('lineage', 16)}RAG 检索</a>` : ''}${tab === 'knowledge' && creatable ? `<button class="btn btn--primary" id="create-knowledge">${icon('plus', 16)}新增知识</button>` : ''}</div>`, 'KNOWLEDGE & LINEAGE')}
      <div class="tabs" role="tablist" aria-label="知识与血缘视图"><button class="tab ${tab === 'knowledge' ? 'is-active' : ''}" role="tab" aria-selected="${tab === 'knowledge'}" data-tab="knowledge">${icon('knowledge', 16)}业务知识</button><button class="tab ${tab === 'lineage' ? 'is-active' : ''}" role="tab" aria-selected="${tab === 'lineage'}" data-tab="lineage">${icon('model', 16)}数据血缘</button></div>
      <div id="knowledge-content">${tab === 'knowledge' ? renderKnowledgeContent() : renderLineage()}</div>`;
    root.querySelectorAll('[data-tab]').forEach((button) => button.addEventListener('click', async () => {
      if (tab === button.dataset.tab) return;
      tab = button.dataset.tab;
      root.querySelector('#knowledge-content').innerHTML = '<div class="skeleton skeleton-panel"></div>';
      await load();
    }));
    root.querySelector('#create-knowledge')?.addEventListener('click', openEditor);
    root.querySelector('#knowledge-search-form')?.addEventListener('submit', async (event) => {
      event.preventDefault(); query = root.querySelector('#knowledge-search').value.trim(); documentPage.page = 1; await load();
    });
    root.querySelector('#lineage-refresh')?.addEventListener('click', load);
    bindPagination(root, documentPage, async ({ page, size }) => { documentPage = { ...documentPage, page, size }; await load(); }, 'knowledge-documents');
    bindPagination(root, lineageEdgePage, ({ page, size }) => { lineageEdgePage = normalizePage(lineage.edges || [], { page, size }); render(); }, 'knowledge-lineage');
  }

  function renderKnowledgeContent() {
    return `<form class="filter-bar filter-panel" id="knowledge-search-form"><div class="search-box">${icon('search', 17)}<input id="knowledge-search" type="search" value="${escapeHtml(query)}" placeholder="搜索标题、分类、标签或正文" aria-label="搜索知识库"></div><button class="btn btn--secondary" type="submit">搜索</button>${query ? '<button class="btn btn--ghost" type="button" id="clear-knowledge-search">清除</button>' : ''}<span class="text-muted">共 ${documentPage.total} 篇文档</span></form><div id="knowledge-results">${renderDocuments()}</div>`;
  }

  function renderDocuments() {
    const content = documents.length ? `<div class="knowledge-grid">${documents.map((doc) => `<article class="knowledge-card"><div class="card-top"><div class="card-top__icon">${icon('knowledge', 20)}</div><div class="card-top__title"><h3>${escapeHtml(doc.title)}</h3><span>${escapeHtml(doc.category || '未分类')}</span></div></div><div class="tag-list">${parseTags(doc.tags).map((tag) => `<span class="tag">${escapeHtml(tag)}</span>`).join('')}</div><div class="knowledge-content">${escapeHtml(doc.content)}</div><div class="card-meta"><span>${escapeHtml(doc.owner || doc.createdBy || '')}</span><span>${escapeHtml(formatDate(doc.updatedAt || doc.createdAt, false))}</span></div>${deletable ? `<div class="card-actions"><span class="spacer"></span><button class="btn btn--danger-ghost btn--sm" data-delete-knowledge="${escapeHtml(doc.id)}">${icon('trash', 14)}删除</button></div>` : ''}</article>`).join('')}</div>` : emptyState(query ? '未找到相关知识' : '知识库暂无内容', query ? '尝试减少关键词或清除搜索条件' : (creatable ? '新增业务术语、口径说明与分析经验' : '当前尚未发布知识文档'));
    return `${content}${pagination(documentPage, { label: '知识文档分页', name: 'knowledge-documents' })}`;
  }

  function renderLineage() {
    const nodes = lineage.nodes || [];
    const edges = lineage.edges || [];
    if (!nodes.length) return emptyState('暂无血缘数据', '数据源和语义模型配置后将在这里呈现');
    const groups = [
      { title: '数据来源', nodes: nodes.filter((node) => /source|table|datasource|表/i.test(node.type)) },
      { title: '数据模型', nodes: nodes.filter((node) => /model|view|semantic|模型/i.test(node.type)) },
      { title: '业务应用', nodes: nodes.filter((node) => !/source|table|datasource|表|model|view|semantic|模型/i.test(node.type)) },
    ];
    const nodeName = (id) => nodes.find((node) => String(node.id) === String(id))?.name || id;
    return `<section class="panel"><div class="panel__header"><div><h2>端到端数据血缘</h2><p>${nodes.length} 个节点 · ${edges.length} 条关联</p></div><button class="btn btn--ghost btn--sm" id="lineage-refresh">${icon('refresh', 14)}刷新</button></div><div class="lineage-wrap"><div class="lineage-flow">${groups.map((group) => `<div class="lineage-column"><h3>${escapeHtml(group.title)} · ${group.nodes.length}</h3>${group.nodes.length ? group.nodes.map((node) => `<article class="lineage-node"><strong>${escapeHtml(node.name)}</strong><span>${escapeHtml(node.type)} · ${escapeHtml(Array.isArray(node.columns) ? node.columns.join(' / ') : node.columns || '')}</span></article>`).join('') : '<div class="empty-state"><p>暂无此类型节点</p></div>'}</div>`).join('')}</div><div class="lineage-edges"><h3>关联明细</h3>${edges.length ? `<div class="table-scroll"><table class="data-table"><thead><tr><th>来源节点</th><th>关系</th><th>目标节点</th></tr></thead><tbody>${lineageEdgePage.items.map((edge) => `<tr><td>${escapeHtml(nodeName(edge.source))}</td><td>${badge(edge.relation || '关联', 'brand')}</td><td>${escapeHtml(nodeName(edge.target))}</td></tr>`).join('')}</tbody></table></div>${pagination(lineageEdgePage, { label: '知识血缘边分页', name: 'knowledge-lineage' })}` : '<p class="text-muted">暂无关联记录</p>'}</div></div></section>`;
  }

  function openEditor() {
    openModal({
      title: '新增业务知识', description: '清晰的业务定义有助于提高智能问数的准确率。', size: 'lg', submitText: '发布知识',
      content: `<div class="form-grid">${field('title', '知识标题', { required: true, placeholder: '例如：营业收入统计口径' })}${field('category', '知识分类', { required: true, placeholder: '业务术语 / 数据口径 / 分析经验' })}<div class="span-2">${field('tags', '标签', { placeholder: '财务, 营收, 月度', help: '多个标签使用逗号分隔' })}</div><div class="span-2">${field('content', '知识正文', { type: 'textarea', rows: 10, required: true, placeholder: '详细描述业务定义、适用范围、计算方式与注意事项' })}</div></div>`,
      onSubmit: async (data, _form, close) => {
        await api.post('/knowledge', Object.fromEntries(data.entries()));
        close(); toast('业务知识已发布'); await load();
      },
    });
  }

  root.addEventListener('click', async (event) => {
    if (event.target.closest('#clear-knowledge-search')) { query = ''; documentPage.page = 1; await load(); return; }
    const remove = event.target.closest('[data-delete-knowledge]');
    if (remove) {
      const doc = documents.find((item) => String(item.id) === remove.dataset.deleteKnowledge);
      if (!await confirmDialog({ title: '删除知识文档', message: `确定删除“${doc?.title}”吗？此操作不可撤销。`, confirmText: '删除', danger: true })) return;
      try { await api.delete(`/knowledge/${encodeURIComponent(doc.id)}`); toast('知识文档已删除'); await load(); }
      catch (error) { toast(error.message, 'danger'); }
    }
  });
  await load();
}
