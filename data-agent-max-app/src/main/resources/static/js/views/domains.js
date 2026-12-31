import { badge, bindRetry, checkbox, confirmDialog, dataTable, emptyState, field, formValues, openModal, pageHeader, skeletonPage, toast } from '../core/components.js?v=5.0.0';
import { icon } from '../core/icons.js?v=5.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=5.0.0';
import { can } from '../core/permissions.js?v=5.0.0';
import { escapeHtml, formatDate } from '../core/utils.js?v=5.0.0';
import { jsonDetails, statusBadge } from './v4-common.js?v=5.0.0';

export function validDomainCode(value) {
  return /^[A-Za-z][A-Za-z0-9_-]{0,79}$/.test(String(value || ''));
}

export async function renderDomains(ctx) {
  const { root, api, state, navigate } = ctx;
  let domainsPage = normalizePage([], { size: 10 });
  let documentsPage = normalizePage([], { size: 10 });
  let membersPage = normalizePage([], { size: 10 });
  let selected = null;
  let tab = 'documents';
  let detailError = null;
  root.innerHTML = skeletonPage(3);

  async function load() {
    try {
      const payload = await api.get('/domains', { page: domainsPage.page, size: domainsPage.size });
      domainsPage = normalizePage(payload, { ...domainsPage, keys: ['domains'] });
      selected = domainsPage.items.find((item) => item.code === selected?.code) || domainsPage.items[0] || null;
      render();
      if (selected) await loadDetail();
    } catch (error) { bindRetry(root, error, load); }
  }

  async function loadDetail() {
    detailError = null;
    try {
      const [documents, members] = await Promise.all([
        api.get(`/domains/${encodeURIComponent(selected.code)}/documents`, { page: documentsPage.page, size: documentsPage.size }),
        api.get(`/domains/${encodeURIComponent(selected.code)}/members`, { page: membersPage.page, size: membersPage.size }),
      ]);
      documentsPage = normalizePage(documents, { ...documentsPage, keys: ['documents'] });
      membersPage = normalizePage(members, { ...membersPage, keys: ['members'] });
    } catch (error) { detailError = error; documentsPage = normalizePage([], documentsPage); membersPage = normalizePage([], membersPage); }
    render();
  }

  function render() {
    root.innerHTML = `${pageHeader('业务域与知识隔离', '以域成员资格隔离文档、检索、任务与运行；全局知识仅在明确继承时参与检索。', can(state, 'domains.create') ? `<button class="btn btn--primary" id="create-domain">${icon('plus', 16)}新建业务域</button>` : '', 'DOMAIN WORKSPACE · RETRIEVAL ISOLATION')}
      <div class="v4-split"><section class="panel v4-master"><div class="panel__header"><div><h2>业务域</h2><p>${domainsPage.total} 个可访问工作空间</p></div></div><div class="v4-list">${renderDomainList()}</div>${pagination(domainsPage, { label: '业务域分页', name: 'domain-list' })}</section><section class="panel v4-detail">${renderDomainDetail()}</section></div>`;
    bindPagination(root, domainsPage, async ({ page, size }) => { domainsPage = { ...domainsPage, page, size }; selected = null; await load(); }, 'domain-list');
    bindPagination(root, documentsPage, async ({ page, size }) => { documentsPage = { ...documentsPage, page, size }; await loadDetail(); }, 'domain-documents');
    bindPagination(root, membersPage, async ({ page, size }) => { membersPage = { ...membersPage, page, size }; await loadDetail(); }, 'domain-members');
    root.querySelector('#create-domain')?.addEventListener('click', () => openDomainEditor());
  }

  function renderDomainList() {
    if (!domainsPage.items.length) return emptyState('暂无业务域', can(state, 'domains.create') ? '创建独立业务域并配置成员和文档' : '当前没有可访问业务域');
    return domainsPage.items.map((domain) => `<button class="v4-list-item ${domain.code === selected?.code ? 'is-active' : ''}" data-select-domain="${escapeHtml(domain.code)}"><span class="v4-list-item__top"><strong>${escapeHtml(domain.name)}</strong>${badge(domain.enabled === false ? '禁用' : '启用', domain.enabled === false ? 'neutral' : 'success')}</span><span class="v4-list-item__meta"><code>${escapeHtml(domain.code)}</code><span>${domain.inheritGlobal === false ? '不继承全局' : '继承全局知识'}</span></span><span class="v4-item-description">${escapeHtml(domain.description || '暂无域说明')}</span></button>`).join('');
  }

  function renderDomainDetail() {
    if (!selected) return emptyState('选择一个业务域', '管理文档、成员和检索边界');
    return `<div class="panel__header"><div><div class="cluster">${badge(selected.code, 'brand')}${badge(selected.inheritGlobal === false ? '私有域 · 不继承全局' : '明确继承 GLOBAL', selected.inheritGlobal === false ? 'warning' : 'neutral')}</div><h2 class="mt-16">${escapeHtml(selected.name)}</h2><p>${escapeHtml(selected.description || '暂无描述')}</p></div><div class="cluster">${can(state, 'domains.edit') ? `<button class="btn btn--ghost btn--sm" data-edit-domain="${escapeHtml(selected.code)}">${icon('edit', 14)}编辑</button>` : ''}${can(state, 'domains.delete') ? `<button class="btn btn--danger-ghost btn--sm" data-delete-domain="${escapeHtml(selected.code)}">${icon('trash', 14)}删除</button>` : ''}</div></div><div class="panel__body"><div class="tabs governance-tabs" role="tablist" aria-label="业务域详情"><button class="tab ${tab === 'documents' ? 'is-active' : ''}" data-domain-tab="documents">${icon('knowledge', 15)}文档</button><button class="tab ${tab === 'members' ? 'is-active' : ''}" data-domain-tab="members">${icon('users', 15)}成员</button><button class="tab ${tab === 'isolation' ? 'is-active' : ''}" data-domain-tab="isolation">${icon('permission', 15)}检索隔离</button></div>${detailError ? `<div class="error-state" role="alert"><h3>域详情加载失败</h3><p>${escapeHtml(detailError.message)}</p><button class="btn btn--secondary" data-reload-domain>重试</button></div>` : tab === 'documents' ? renderDocuments() : tab === 'members' ? renderMembers() : renderIsolation()}</div>`;
  }

  function renderDocuments() {
    const action = can(state, 'domains.create') ? `<button class="btn btn--primary btn--sm" id="create-domain-document">${icon('plus', 14)}导入 UTF-8 文档</button>` : '';
    return `<div class="v4-section-title"><div><h3>域文档与本地索引</h3><span>创建 / 更新原子替换当前文档 chunks；删除同步移除索引</span></div>${action}</div>${documentsPage.items.length ? dataTable({ rows: documentsPage.items, columns: [
      { label: '文档', value: (doc) => `<strong>${escapeHtml(doc.title)}</strong><span class="cell-subtitle">${escapeHtml(doc.sourceName || doc.docType || 'TEXT')} · ${escapeHtml(doc.tags || '无标签')}</span>`, html: true },
      { label: '内容摘要', value: (doc) => `<span class="table-description">${escapeHtml(doc.content || '正文已安全存储')}</span>`, html: true },
      { label: '索引状态', value: (doc) => statusBadge(doc.status), html: true },
      { label: '更新', value: (doc) => escapeHtml(formatDate(doc.updatedAt || doc.createdAt)), html: true },
      { label: '操作', align: 'right', value: (doc) => can(state, 'domains.delete') ? `<button class="btn btn--danger-ghost btn--sm" data-delete-document="${escapeHtml(doc.id)}">${icon('trash', 13)}删除</button>` : '<span class="text-muted">只读</span>', html: true },
    ] }) : emptyState('暂无域文档', can(state, 'domains.create') ? '导入 UTF-8 文本或 Markdown，建立带引用的本地检索索引' : '当前域没有可访问文档')}${pagination(documentsPage, { label: '域文档分页', name: 'domain-documents' })}`;
  }

  function renderMembers() {
    return `<div class="v4-section-title"><div><h3>域成员</h3><span>服务端在文档、检索、任务和 runs 上强制校验成员资格</span></div>${can(state, 'domains.manage') ? `<button class="btn btn--primary btn--sm" id="add-domain-member">${icon('plus', 14)}添加 / 更新成员</button>` : ''}</div>${membersPage.items.length ? dataTable({ rows: membersPage.items, columns: [
      { label: '用户', value: (member) => `<strong>${escapeHtml(member.displayName || member.username || `用户 ${member.userId}`)}</strong><span class="cell-subtitle">ID ${escapeHtml(member.userId)}</span>`, html: true },
      { label: '访问级别', value: (member) => badge(member.accessLevel || 'READ', member.accessLevel === 'WRITE' || member.accessLevel === 'ADMIN' ? 'brand' : 'neutral'), html: true },
      { label: '加入时间', value: (member) => escapeHtml(formatDate(member.createdAt)), html: true },
      { label: '操作', align: 'right', value: (member) => can(state, 'domains.manage') ? `<button class="btn btn--danger-ghost btn--sm" data-remove-member="${escapeHtml(member.userId)}">${icon('trash', 13)}移除</button>` : '<span class="text-muted">只读</span>', html: true },
    ] }) : emptyState('暂无成员记录', '域创建者与 ADMIN 的隐含权限由服务端控制；显式成员将在这里显示')}${pagination(membersPage, { label: '域成员分页', name: 'domain-members' })}`;
  }

  function renderIsolation() {
    return `<div class="v4-isolation"><div class="v4-isolation__hero">${icon('permission', 28)}<div><h3>${escapeHtml(selected.code)} 检索边界</h3><p>私有域 chunks 永远不会泄漏到其他域；跨用户会话所有权由服务端校验。</p></div></div><dl class="definition-list"><div><dt>域成员校验</dt><dd>文档、RAG、Agent 任务与 Skill runs 均强制</dd></div><div><dt>全局知识</dt><dd>${selected.inheritGlobal === false ? '不继承，仅检索当前域' : 'inheritGlobal=true，明确包含 GLOBAL'}</dd></div><div><dt>本地索引</dt><dd>特征哈希向量 + 余弦 / 词法，不默认调用外部 embedding</dd></div><div><dt>会话所有权</dt><dd>仅会话本人或 ADMIN 可继续访问</dd></div></dl>${jsonDetails({ domainCode: selected.code, inheritGlobal: selected.inheritGlobal !== false, isolation: 'SERVER_ENFORCED', externalEmbedding: false }, '有效检索策略', true)}${can(state, 'fusion.execute') ? `<button class="btn btn--primary" data-domain-rag="${escapeHtml(selected.code)}">${icon('search', 16)}在此域进行 RAG 检索</button>` : '<p class="text-muted">需要 fusion.execute 权限才能发起检索。</p>'}</div>`;
  }

  function openDomainEditor(domain = null) {
    openModal({
      title: domain ? '编辑业务域' : '新建业务域', description: '域编码是有界标识；私有知识默认按成员隔离。', submitText: domain ? '保存业务域' : '创建业务域',
      content: `<div class="form-stack">${domain ? '' : field('code', '域编码', { required: true, placeholder: 'SALES', help: '字母开头，仅字母、数字、下划线和连字符，最长 80 字符' })}${field('name', '域名称', { value: domain?.name, required: true, placeholder: '销售经营域' })}${field('description', '域说明', { value: domain?.description, type: 'textarea', rows: 5, placeholder: '说明业务范围、数据边界与适用团队' })}${checkbox('inheritGlobal', '继承 GLOBAL 全局知识', domain?.inheritGlobal !== false, '关闭后仅检索当前私有域文档')}${checkbox('enabled', '启用此业务域', domain?.enabled !== false)}</div>`,
      onSubmit: async (data, form, close) => {
        const values = formValues(data, form);
        if (!domain && !validDomainCode(values.code)) throw new Error('域编码格式不正确：请使用字母开头的 1–80 位安全标识');
        if (domain) await api.put(`/domains/${encodeURIComponent(domain.code)}`, values); else await api.post('/domains', values);
        close(); if (!domain) selected = { code: values.code }; toast(domain ? '业务域已更新' : '业务域已创建'); await load();
      },
    });
  }

  function openDocumentEditor() {
    openModal({
      title: `导入文档到 ${selected.code}`, description: '仅接受 UTF-8 文本 / Markdown；分块和索引在本地完成，不调用外部 embedding。', size: 'lg', submitText: '导入并索引',
      content: `<div class="form-grid">${field('title', '文档标题', { required: true })}${field('docType', '文档类型', { options: [{ value: 'TEXT', label: 'UTF-8 纯文本' }, { value: 'MARKDOWN', label: 'Markdown' }], value: 'MARKDOWN', required: true })}${field('sourceName', '来源名称', { placeholder: '例如：销售指标口径_v3.md' })}${field('tags', '标签', { placeholder: '销售,指标,口径', help: '逗号分隔' })}<div class="span-2">${field('content', '文档正文', { type: 'textarea', rows: 14, required: true, placeholder: '粘贴需要检索的真实业务文档内容…' })}</div></div>`,
      onSubmit: async (data, _form, close) => { await api.post(`/domains/${encodeURIComponent(selected.code)}/documents`, Object.fromEntries(data.entries())); close(); toast('文档已导入，索引状态以列表为准'); await loadDetail(); },
    });
  }

  function openMemberEditor() {
    openModal({
      title: `管理 ${selected.code} 成员`, description: '访问级别由服务端校验；ADMIN 可管理所有域。', submitText: '保存成员权限',
      content: `<div class="form-stack">${field('userId', '用户 ID', { type: 'number', min: 1, required: true, placeholder: '输入平台用户 ID' })}${field('accessLevel', '访问级别', { options: [{ value: 'READ', label: 'READ · 检索与查看' }, { value: 'WRITE', label: 'WRITE · 文档与分析写入' }, { value: 'MANAGE', label: 'MANAGE · 域成员管理' }], value: 'READ', required: true })}</div>`,
      onSubmit: async (data, _form, close) => { const values = Object.fromEntries(data.entries()); await api.put(`/domains/${encodeURIComponent(selected.code)}/members/${encodeURIComponent(values.userId)}`, { accessLevel: values.accessLevel }); close(); toast('域成员权限已保存'); await loadDetail(); },
    });
  }

  root.addEventListener('click', async (event) => {
    const selectButton = event.target.closest('[data-select-domain]');
    if (selectButton) { selected = domainsPage.items.find((item) => item.code === selectButton.dataset.selectDomain); documentsPage.page = 1; membersPage.page = 1; detailError = null; render(); await loadDetail(); return; }
    const tabButton = event.target.closest('[data-domain-tab]');
    if (tabButton) { tab = tabButton.dataset.domainTab; render(); return; }
    if (event.target.closest('[data-reload-domain]')) { await loadDetail(); return; }
    if (event.target.closest('#create-domain-document')) { openDocumentEditor(); return; }
    if (event.target.closest('#add-domain-member')) { openMemberEditor(); return; }
    const rag = event.target.closest('[data-domain-rag]');
    if (rag) { navigate(`fusion/rag/${rag.dataset.domainRag}`); return; }
    const edit = event.target.closest('[data-edit-domain]');
    if (edit) { openDomainEditor(selected); return; }
    const removeDomain = event.target.closest('[data-delete-domain]');
    if (removeDomain) {
      if (!await confirmDialog({ title: '删除业务域', message: `确定删除“${selected.name}”吗？文档与索引的删除约束由服务端执行，操作不可撤销。`, confirmText: '删除业务域', danger: true })) return;
      try { await api.delete(`/domains/${encodeURIComponent(selected.code)}`); selected = null; toast('业务域已删除'); await load(); } catch (error) { toast(error.message, 'danger'); }
      return;
    }
    const removeDocument = event.target.closest('[data-delete-document]');
    if (removeDocument) {
      const doc = documentsPage.items.find((item) => String(item.id) === removeDocument.dataset.deleteDocument);
      if (!await confirmDialog({ title: '删除域文档', message: `确定删除“${doc?.title}”吗？该文档的本地 chunks 将同步删除，不影响其他文档。`, confirmText: '删除文档与索引', danger: true })) return;
      try { await api.delete(`/domains/documents/${encodeURIComponent(doc.id)}`); toast('文档及其 chunks 已删除'); await loadDetail(); } catch (error) { toast(error.message, 'danger'); }
      return;
    }
    const removeMember = event.target.closest('[data-remove-member]');
    if (removeMember) {
      if (!await confirmDialog({ title: '移除域成员', message: `确定从 ${selected.code} 移除用户 ${removeMember.dataset.removeMember} 吗？其后续私有域检索将被拒绝。`, confirmText: '移除成员', danger: true })) return;
      try { await api.delete(`/domains/${encodeURIComponent(selected.code)}/members/${encodeURIComponent(removeMember.dataset.removeMember)}`); toast('成员已移除，后续访问由服务端隔离'); await loadDetail(); } catch (error) { toast(error.message, 'danger'); }
    }
  });
  await load();
}
