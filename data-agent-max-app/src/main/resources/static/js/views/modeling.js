import { badge, bindRetry, confirmDialog, dataTable, emptyState, field, openModal, pageHeader, skeletonPage, toast } from '../core/components.js?v=5.0.0';
import { icon } from '../core/icons.js?v=5.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=5.0.0';
import { can } from '../core/permissions.js?v=5.0.0';
import { escapeHtml, formatDate, formatNumber, parseTags } from '../core/utils.js?v=5.0.0';
import { jsonDetails } from './v4-common.js?v=5.0.0';
import { modelGraphIssues, normalizeModelProject, notifyOperation, parseJsonField, renderV5Labels, safeFilename, v5StatusBadge } from './v5-common.js?v=5.0.0';

const METHODS = Object.freeze({
  KIMBALL: { label: 'Kimball 维度建模', types: ['DIMENSION', 'FACT'], hint: '维度、事实、粒度与总线关系' },
  SNOWFLAKE: { label: 'Snowflake 雪花建模', types: ['DIMENSION', 'FACT'], hint: '规范化维度层级与事实关联' },
  DATA_VAULT: { label: 'Data Vault', types: ['HUB', 'LINK', 'SATELLITE'], hint: '业务键、哈希键、加载时间与记录来源' },
});
const DETAIL_TABS = Object.freeze([{ id: 'design', label: '实体关系' }, { id: 'validation', label: '校验历史' }, { id: 'generations', label: 'DDL 生成' }]);

export async function renderModeling(ctx) {
  const { root, api, state } = ctx;
  let selectedId = window.location.hash.split('/')[2] || '';
  let project = null;
  let activeTab = 'design';
  let validationResult = null;
  let generated = null;
  let autoDesignResult = null;
  const pages = Object.fromEntries(['projects', 'entities', 'relations', 'validations', 'generations'].map((name) => [name, normalizePage([], { size: name === 'projects' ? 10 : 5 })]));
  const permissions = Object.fromEntries(['create', 'edit', 'delete', 'execute', 'evaluate', 'download'].map((action) => [action, can(state, `modeling.${action}`)]));
  root.innerHTML = skeletonPage(4);

  async function loadProjects() {
    const payload = await api.get('/modeling/projects', { page: pages.projects.page, size: pages.projects.size });
    pages.projects = normalizePage(payload, { ...pages.projects, keys: ['projects'] });
    pages.projects.items = pages.projects.items.map(normalizeModelProject);
    if (!pages.projects.items.some((item) => String(item.id) === String(selectedId))) selectedId = pages.projects.items[0]?.id || '';
    if (selectedId) await loadDetail(false); else project = null;
  }

  async function loadDetail(redraw = true) {
    const payload = await api.get(`/modeling/projects/${encodeURIComponent(selectedId)}`);
    project = normalizeModelProject(payload);
    for (const name of ['entities', 'relations', 'validations', 'generations']) pages[name] = normalizePage(project[name], { ...pages[name], page: 1 });
    if (redraw) render();
  }

  async function load() {
    try { await loadProjects(); render(); } catch (error) { bindRetry(root, error, load); }
  }

  function render() {
    const actions = `${project && permissions.evaluate ? `<button class="btn btn--secondary" id="validate-model">${icon('quality', 16)}校验模型</button>` : ''}${project && permissions.execute ? `<button class="btn btn--secondary" id="auto-design">${icon('sparkles', 16)}元数据自动设计</button><button class="btn btn--primary" id="generate-ddl">${icon('sql', 16)}生成 DDL</button>` : ''}${permissions.create ? `<button class="btn btn--primary" id="create-project">${icon('plus', 16)}新建项目</button>` : ''}`;
    root.innerHTML = `${pageHeader('数仓建模', '在同一个专业工作台中开发 Kimball、Snowflake 与 Data Vault 模型，以实体关系和可解释校验生成安全 DDL 与文档。', actions, 'WAREHOUSE MODELING · DDL NEVER AUTO-EXECUTES')}
      <div class="notice notice--warning">${icon('alert', 17)}<strong>生成不等于执行</strong><span>DDL 与文档只供评审和下载，平台不会自动连接数据库执行。自动设计仅基于真实源元数据，并记录假设。</span><a href="#/semantic">语义视图</a><a href="#/hive">源表元数据 →</a></div>
      <div class="v4-split v4-split--wide"><section class="panel v4-master"><div class="panel__header"><div><h2>模型项目</h2><p>三种方法 · 可编辑 DEMO 项目明确标识</p></div></div>${dataTable({ rows: pages.projects.items, empty: '暂无模型项目', columns: [
        { label: '项目', value: (item) => `<button class="table-name-link" data-select-project="${escapeHtml(item.id)}"><strong>${escapeHtml(item.name)}</strong><code>${escapeHtml(item.code || item.id)}</code></button>`, html: true },
        { label: '方法', value: (item) => `${badge(item.method || item.modelMethod, 'brand')}${renderV5Labels(item)}`, html: true },
        { label: '实体 / 关系', value: (item) => `${formatNumber(item.entityCount)} / ${formatNumber(item.relationCount)}` },
        { label: '更新', value: (item) => formatDate(item.updatedAt), nowrap: true },
        { label: '操作', align: 'right', value: (item) => `<div class="actions">${permissions.edit ? `<button class="btn btn--ghost btn--sm" data-edit-project="${escapeHtml(item.id)}" aria-label="编辑项目">${icon('edit', 13)}</button>` : ''}${permissions.delete ? `<button class="btn btn--danger-ghost btn--sm" data-delete-project="${escapeHtml(item.id)}" aria-label="删除项目">${icon('trash', 13)}</button>` : ''}</div>`, html: true },
      ] })}${pagination(pages.projects, { label: '模型项目分页', name: 'model-projects' })}</section><section class="panel v4-detail">${renderProjectDetail()}</section></div>`;
    for (const name of Object.keys(pages)) bindPagination(root, pages[name], async ({ page, size }) => {
      if (name === 'projects') { pages.projects = { ...pages.projects, page, size }; await loadProjects(); }
      else pages[name] = normalizePage(project?.[name] || [], { page, size });
      render();
    }, `model-${name}`);
    root.querySelector('#create-project')?.addEventListener('click', () => openProjectEditor());
    root.querySelector('#validate-model')?.addEventListener('click', validateModel);
    root.querySelector('#auto-design')?.addEventListener('click', openAutoDesign);
    root.querySelector('#generate-ddl')?.addEventListener('click', openGenerate);
    root.querySelector('#create-entity')?.addEventListener('click', () => openEntityEditor());
    root.querySelector('#create-relation')?.addEventListener('click', openRelationEditor);
    root.querySelectorAll('[data-model-tab]').forEach((button) => button.addEventListener('click', () => { activeTab = button.dataset.modelTab; render(); }));
  }

  function renderProjectDetail() {
    if (!project) return emptyState('选择模型项目', '新建或选择项目后维护实体、键、粒度、关系和源映射');
    const method = METHODS[project.method] || METHODS.KIMBALL;
    return `<div class="panel__header"><div><div class="cluster">${badge(project.method, 'brand')}${renderV5Labels(project)}</div><h2 class="mt-16">${escapeHtml(project.name)}</h2><p>${escapeHtml(method.label)} · ${escapeHtml(method.hint)}</p></div><span class="text-muted">更新 ${escapeHtml(formatDate(project.updatedAt))}</span></div><div class="panel__body"><p>${escapeHtml(project.description || '暂无项目描述')}</p>
      <div class="tabs governance-tabs" role="tablist" aria-label="模型项目详情">${DETAIL_TABS.map((tab) => `<button class="tab ${activeTab === tab.id ? 'is-active' : ''}" data-model-tab="${tab.id}">${tab.label}</button>`).join('')}</div>
      ${activeTab === 'design' ? renderDesign() : activeTab === 'validation' ? renderValidation() : renderGenerations()}</div>`;
  }

  function renderDesign() {
    const localIssues = modelGraphIssues(project);
    return `<div class="v5-action-row">${permissions.create ? `<button class="btn btn--secondary btn--sm" id="create-entity">${icon('plus', 13)}新增实体</button><button class="btn btn--secondary btn--sm" id="create-relation" ${project.entities.length < 2 ? 'disabled' : ''}>${icon('lineage', 13)}连接实体</button>` : ''}${localIssues.length ? badge(`本地预检 ${localIssues.length} 项`, 'warning') : badge('本地图预检通过', 'success')}</div>
      ${localIssues.length ? `<div class="notice notice--warning">${icon('alert', 16)}<span>本地预检仅辅助编辑，最终结果以服务端“校验模型”为准：${escapeHtml(localIssues[0].message)}${localIssues.length > 1 ? ` 等 ${localIssues.length} 项` : ''}</span></div>` : ''}
      <div class="v5-er-canvas" aria-label="实体关系图">${project.entities.map((entity) => `<article class="v5-er-entity"><div>${badge(entity.entityType, entity.entityType === 'FACT' || entity.entityType === 'LINK' ? 'warning' : 'brand')}<strong>${escapeHtml(entity.name)}</strong></div><code>${escapeHtml(entity.code)}</code><p>${escapeHtml(entity.grain || entity.description || '未定义粒度')}</p><small>${entity.fields.length} 个字段 · ${escapeHtml(entity.classification || '未分类')}</small></article>`).join('') || emptyState('暂无实体', '从真实源元数据自动设计或手动新增实体')}</div>${autoDesignResult ? `<section class="v5-result-card"><h3>自动设计结果 · 假设必须评审</h3>${renderV5Labels(autoDesignResult)}${jsonDetails(autoDesignResult, '真实源元数据、设计结果与假设', true)}</section>` : ''}
      <div class="v5-section-title"><h3>实体定义</h3><span>字段、键、粒度、源映射、分类与 Data Vault 属性</span></div>${dataTable({ rows: pages.entities.items, empty: '暂无实体', compact: true, columns: [
        { label: '实体', value: (item) => `<strong>${escapeHtml(item.name)}</strong><code>${escapeHtml(item.code)}</code>`, html: true },
        { label: '类型', value: (item) => badge(item.entityType, 'brand'), html: true },
        { label: '粒度 / 键', value: (item) => `${escapeHtml(item.grain || '—')}<small class="cell-subtitle">${escapeHtml(item.businessKey || item.hashKey || item.keys || '—')}</small>`, html: true },
        { label: '字段 / 来源', value: (item) => `${formatNumber(item.fields.length)}<small class="cell-subtitle">${escapeHtml(item.sourceMapping || item.recordSourceField || '—')}</small>`, html: true },
        { label: '操作', align: 'right', value: (item) => `<div class="actions">${permissions.edit ? `<button class="btn btn--ghost btn--sm" data-edit-entity="${escapeHtml(item.id)}">${icon('edit', 12)}</button>` : ''}${permissions.delete ? `<button class="btn btn--danger-ghost btn--sm" data-delete-entity="${escapeHtml(item.id)}">${icon('trash', 12)}</button>` : ''}</div>`, html: true },
      ] })}${pagination(pages.entities, { label: '模型实体分页', name: 'model-entities' })}
      <div class="v5-section-title"><h3>实体关系</h3><span>孤儿、重复与循环关系由服务端校验</span></div>${dataTable({ rows: pages.relations.items, empty: '暂无实体关系', compact: true, columns: [
        { label: '上游实体', value: (item) => entityName(item.sourceEntityId) }, { label: '下游实体', value: (item) => entityName(item.targetEntityId) },
        { label: '关系 / 基数', value: (item) => `${escapeHtml(item.relationType)}<small class="cell-subtitle">${escapeHtml(item.cardinality || '—')}</small>`, html: true },
        { label: 'Join Keys', value: (item) => typeof item.joinKeys === 'string' ? item.joinKeys : JSON.stringify(item.joinKeys || []) },
        { label: '操作', align: 'right', value: (item) => permissions.delete ? `<button class="btn btn--danger-ghost btn--sm" data-delete-relation="${escapeHtml(item.id)}">${icon('trash', 12)}</button>` : '—', html: true },
      ] })}${pagination(pages.relations, { label: '模型关系分页', name: 'model-relations' })}`;
  }

  function entityName(id) { return project?.entities.find((entity) => String(entity.id) === String(id))?.name || `未知实体 ${id}`; }

  function renderValidation() {
    return `${validationResult ? `<section class="v5-result-card"><div class="cluster">${v5StatusBadge(validationResult.status || (validationResult.valid ? 'SUCCEEDED' : 'FAILED'))}${renderV5Labels(validationResult)}</div><h3>最近校验结果</h3><p>${escapeHtml(validationResult.message || `发现 ${validationResult.issues?.length || 0} 项问题`)}</p>${jsonDetails(validationResult, '完整校验问题与证据', true)}</section>` : ''}${dataTable({ rows: pages.validations.items, empty: '暂无校验历史', columns: [
      { label: '校验', value: (item) => `#${item.id}` }, { label: '状态', value: (item) => v5StatusBadge(item.status || (item.valid ? 'SUCCEEDED' : 'FAILED')), html: true },
      { label: '问题数', value: (item) => formatNumber(item.issueCount ?? item.issues?.length) }, { label: '执行人', value: (item) => item.createdBy || item.validatedBy || '—' },
      { label: '时间', value: (item) => formatDate(item.createdAt || item.validatedAt), nowrap: true }, { label: '结果', value: (item) => `<details><summary>查看</summary><pre class="v5-inline-json">${escapeHtml(JSON.stringify(item.issues || item.result || {}, null, 2))}</pre></details>`, html: true },
    ] })}${pagination(pages.validations, { label: '模型校验分页', name: 'model-validations' })}`;
  }

  function renderGenerations() {
    return `${generated ? `<section class="v5-result-card"><div class="cluster">${v5StatusBadge(generated.status || 'SUCCEEDED')}${renderV5Labels(generated)}</div><h3>DDL 预览 · 未执行</h3><pre class="v5-ddl">${escapeHtml(generated.ddl || generated.content || generated.script || '服务端未返回内联 DDL，请使用下载。')}</pre>${jsonDetails(generated.documentation || generated.assumptions, '文档与生成假设')}</section>` : ''}${dataTable({ rows: pages.generations.items, empty: '暂无生成记录', columns: [
      { label: '生成', value: (item) => `<strong>#${escapeHtml(item.id)}</strong><small class="cell-subtitle">${escapeHtml(item.dialect || '—')}</small>`, html: true },
      { label: '状态', value: (item) => `${v5StatusBadge(item.status)}${renderV5Labels(item)}`, html: true },
      { label: '生成人', value: (item) => item.createdBy || item.generatedBy || '—' }, { label: '时间', value: (item) => formatDate(item.createdAt), nowrap: true },
      { label: '下载', align: 'right', value: (item) => permissions.download ? `<button class="btn btn--secondary btn--sm" data-download-generation="${escapeHtml(item.id)}">${icon('download', 12)}DDL / 文档</button>` : '—', html: true },
    ] })}${pagination(pages.generations, { label: 'DDL 生成分页', name: 'model-generations' })}`;
  }

  function openProjectEditor(existing = null) {
    openModal({
      title: existing ? '编辑模型项目' : '新建模型项目', description: '每种方法都有独立校验规则；DEMO 项目也可以编辑和生成示例。', submitText: existing ? '保存项目' : '创建项目',
      content: `<div class="form-grid">${field('name', '项目名称', { value: existing?.name, required: true })}${field('code', '项目编码', { value: existing?.code, required: true, placeholder: 'sales_kimball' })}${field('methodology', '建模方法', { options: Object.entries(METHODS).map(([value, item]) => ({ value, label: item.label })), value: existing?.method || existing?.methodology || 'KIMBALL', required: true })}${field('sourceDatasourceId', '源数据源 ID（可选）', { type: 'number', min: 1, value: existing?.sourceDatasourceId })}${field('sourceSchema', '源 Schema（可选）', { value: existing?.sourceSchema, placeholder: '例如：public' })}${field('status', '项目状态', { options: ['DRAFT', 'VALIDATED', 'ARCHIVED'], value: existing?.status || 'DRAFT', required: true })}<div class="span-2">${field('description', '项目描述', { type: 'textarea', rows: 4, value: existing?.description })}</div></div>`,
      onSubmit: async (data, _form, close) => { const values = Object.fromEntries(data.entries()); const payload = existing ? await api.put(`/modeling/projects/${encodeURIComponent(existing.id)}`, values) : await api.post('/modeling/projects', values); close(); selectedId = payload.id || existing?.id; notifyOperation(payload, { successMessage: '模型项目已保存' }); await loadProjects(); render(); },
    });
  }

  function openEntityEditor(entity = null) {
    const types = METHODS[project.method]?.types || ['DIMENSION', 'FACT'];
    const defaultFields = entity?.fields?.length ? entity.fields : [{ name: 'id', type: 'BIGINT', pk: true, nullable: false }];
    openModal({
      title: entity ? `编辑实体 ${entity.name}` : '新增模型实体', description: `${METHODS[project.method]?.hint || ''}；字段使用 JSON 数组显式定义。`, size: 'lg', submitText: '保存实体',
      content: `<div class="form-grid">${field('name', '实体名称', { value: entity?.name, required: true })}${field('entityType', '实体类型', { options: types, value: entity?.entityType || types[0], required: true })}${field('classification', '数据分类', { value: entity?.classification || 'INTERNAL' })}<div class="span-2">${field('grain', '粒度定义', { value: entity?.grain, placeholder: '例如：每行一个订单明细' })}</div><div class="span-2">${field('sourceMapping', '源映射', { value: typeof entity?.sourceMapping === 'string' ? entity.sourceMapping : JSON.stringify(entity?.sourceMapping || ''), placeholder: 'source_schema.source_table 或映射说明' })}</div><div class="span-2">${field('fieldsJson', '字段 JSON 数组', { type: 'textarea', rows: 10, value: JSON.stringify(defaultFields, null, 2), required: true, help: '字段使用 name/type/nullable/pk；Data Vault 可额外使用 businessKey/hashKey/loadTimestamp/recordSource=true' })}</div><div class="span-2">${field('description', '实体描述', { type: 'textarea', rows: 3, value: entity?.description })}</div></div>`,
      onSubmit: async (data, _form, close) => {
        const values = Object.fromEntries(data.entries()); values.fields = parseJsonField(values.fieldsJson, { array: true, label: '字段定义' }); delete values.fieldsJson;
        const payload = entity ? await api.put(`/modeling/entities/${encodeURIComponent(entity.id)}`, values) : await api.post(`/modeling/projects/${encodeURIComponent(project.id)}/entities`, values);
        close(); notifyOperation(payload, { successMessage: '模型实体与字段定义已保存' }); await loadDetail();
      },
    });
  }

  function openRelationEditor() {
    openModal({
      title: '连接模型实体', description: '服务端会拒绝重复边与循环关系；Data Vault 还会校验 HUB/LINK/SATELLITE 引用。', submitText: '保存关系',
      content: `<div class="form-grid">${field('sourceEntityId', '上游 / 被引用实体', { options: project.entities.map((item) => ({ value: item.id, label: `${item.name} (${item.entityType})` })), required: true })}${field('targetEntityId', '下游 / 引用实体', { options: project.entities.map((item) => ({ value: item.id, label: `${item.name} (${item.entityType})` })), required: true })}${field('relationType', '关系类型', { options: ['FOREIGN_KEY', 'REFERENCE', 'HUB_LINK', 'LINK_SATELLITE', 'HUB_SATELLITE'], value: project.method === 'DATA_VAULT' ? 'REFERENCE' : 'FOREIGN_KEY', required: true })}${field('cardinality', '基数', { options: ['ONE_TO_MANY', 'ONE_TO_ONE', 'MANY_TO_MANY'], value: 'ONE_TO_MANY', required: true })}<div class="span-2">${field('joinKeys', 'Join Keys', { placeholder: 'source_id=target_id', help: '只保存关系元数据，不执行 SQL' })}</div></div>`,
      onSubmit: async (data, _form, close) => { const values = Object.fromEntries(data.entries()); const payload = await api.post(`/modeling/projects/${encodeURIComponent(project.id)}/relations`, values); close(); notifyOperation(payload, { successMessage: '实体关系已保存' }); await loadDetail(); },
    });
  }

  async function validateModel() {
    activeTab = 'validation'; render();
    try { validationResult = await api.post(`/modeling/projects/${encodeURIComponent(project.id)}/validate`, {}); notifyOperation(validationResult, { successMessage: '模型校验已完成，请核验全部问题' }); await loadDetail(false); activeTab = 'validation'; render(); }
    catch (error) { toast(error.message, 'danger', 7000); }
  }

  function openGenerate() {
    openModal({
      title: '生成 DDL 与文档', description: '支持 H2、PostgreSQL 与 Hive；只生成持久化文件，绝不自动执行。', submitText: '生成安全 DDL',
      content: `<div class="form-stack">${field('dialect', 'SQL 方言', { options: [{ value: 'H2', label: 'H2' }, { value: 'POSTGRESQL', label: 'PostgreSQL' }, { value: 'HIVE', label: 'Hive' }], value: 'HIVE', required: true })}<div class="notice notice--warning">生成后请评审标识符、键与关系；下载不代表已在任何数据库执行。</div></div>`,
      onSubmit: async (data, _form, close) => { const values = Object.fromEntries(data.entries()); generated = await api.post(`/modeling/projects/${encodeURIComponent(project.id)}/generate`, values); close(); notifyOperation(generated, { successMessage: 'DDL 与文档已生成，未自动执行' }); await loadDetail(false); activeTab = 'generations'; render(); },
    });
  }

  function openAutoDesign() {
    openModal({
      title: '基于真实源元数据自动设计', description: '读取指定数据源的实际表和列元数据；不会使用虚构字段，所有假设会返回供评审。', submitText: '检查元数据并生成草稿',
      content: `<div class="form-stack">${field('sourceDatasourceId', '数据源 ID', { type: 'number', min: 1, required: true, value: project.sourceDatasourceId, placeholder: '已配置的真实数据源 ID' })}${field('sourceSchema', 'Schema / Database', { required: true, value: project.sourceSchema, placeholder: 'public' })}<div class="notice">先保存项目的源配置，再由服务端有界读取真实元数据；不执行建模 DDL，也不自动发布到生产。</div></div>`,
      onSubmit: async (data, _form, close) => {
        const values = Object.fromEntries(data.entries()); values.sourceDatasourceId = Number(values.sourceDatasourceId);
        await api.put(`/modeling/projects/${encodeURIComponent(project.id)}`, { code: project.code, name: project.name,
          methodology: project.method, description: project.description, sourceDatasourceId: values.sourceDatasourceId,
          sourceSchema: values.sourceSchema, status: project.status });
        autoDesignResult = await api.post(`/modeling/projects/${encodeURIComponent(project.id)}/auto-design`, {}, { timeout: 120000 });
        close(); notifyOperation(autoDesignResult, { remote: true, successMessage: '已根据真实源元数据生成模型草稿，请评审假设' }); await loadDetail();
      },
    });
  }

  root.addEventListener('click', async (event) => {
    const select = event.target.closest('[data-select-project]');
    if (select) { selectedId = select.dataset.selectProject; project = null; validationResult = null; generated = null; render(); try { await loadDetail(); } catch (error) { toast(error.message, 'danger'); } return; }
    const editProject = event.target.closest('[data-edit-project]');
    if (editProject) { openProjectEditor(pages.projects.items.find((item) => String(item.id) === editProject.dataset.editProject)); return; }
    const deleteProject = event.target.closest('[data-delete-project]');
    if (deleteProject && await confirmDialog({ title: '删除模型项目', message: '将删除该项目及实体关系定义；已生成文件和审计记录按服务端策略处理。', confirmText: '删除', danger: true })) {
      try { await api.delete(`/modeling/projects/${encodeURIComponent(deleteProject.dataset.deleteProject)}`); toast('模型项目已删除'); selectedId = ''; await loadProjects(); render(); } catch (error) { toast(error.message, 'danger'); } return;
    }
    const editEntity = event.target.closest('[data-edit-entity]');
    if (editEntity) { openEntityEditor(project.entities.find((item) => String(item.id) === editEntity.dataset.editEntity)); return; }
    const deleteEntity = event.target.closest('[data-delete-entity]');
    if (deleteEntity && await confirmDialog({ title: '删除模型实体', message: '相关关系可能一并删除，请先确认下游影响。', confirmText: '删除', danger: true })) {
      try { await api.delete(`/modeling/entities/${encodeURIComponent(deleteEntity.dataset.deleteEntity)}`); toast('模型实体已删除'); await loadDetail(); } catch (error) { toast(error.message, 'danger'); } return;
    }
    const deleteRelation = event.target.closest('[data-delete-relation]');
    if (deleteRelation) {
      try { await api.delete(`/modeling/relations/${encodeURIComponent(deleteRelation.dataset.deleteRelation)}`); toast('实体关系已删除'); await loadDetail(); } catch (error) { toast(error.message, 'danger'); } return;
    }
    const download = event.target.closest('[data-download-generation]');
    if (download) {
      download.disabled = true;
      try { const filename = await api.download(`/modeling/generations/${encodeURIComponent(download.dataset.downloadGeneration)}/download`, `${safeFilename(project?.code, 'model')}-${download.dataset.downloadGeneration}.sql`); toast(`生成文件已下载：${filename}；未执行 DDL`); }
      catch (error) { toast(error.message, 'danger'); }
      finally { if (download.isConnected) download.disabled = false; }
    }
  });
  await load();
}
