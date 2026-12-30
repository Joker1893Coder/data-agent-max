import { badge, bindRetry, checkbox, confirmDialog, dataTable, emptyState, field, formValues, openModal, pageHeader, skeletonPage, statCard, toast } from '../core/components.js?v=4.0.0';
import { icon } from '../core/icons.js?v=4.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=4.0.0';
import { can } from '../core/permissions.js?v=4.0.0';
import { asArray, escapeHtml, formatDate, formatNumber, formatPercent } from '../core/utils.js?v=4.0.0';

const TABS = Object.freeze([
  { id: 'domains', label: '数据域', icon: 'domain' },
  { id: 'glossary', label: '业务术语', icon: 'knowledge' },
  { id: 'rules', label: '质量规则', icon: 'quality' },
  { id: 'results', label: '质量结果', icon: 'history' },
]);
const RULE_TYPES = Object.freeze([
  { value: 'NULL_RATIO', label: '空值率', parameter: '检查列', threshold: '最大空值率（0–1）' },
  { value: 'DUPLICATE_KEY', label: '主键重复', parameter: '唯一键列', threshold: '允许重复数' },
  { value: 'NEGATIVE_AMOUNT', label: '负数金额', parameter: '金额列', threshold: '允许负数记录数' },
  { value: 'FRESHNESS', label: '数据时效', parameter: '时间列', threshold: '最大延迟小时数' },
  { value: 'ROW_COUNT', label: '记录行数', parameter: '', threshold: '最少记录行数' },
]);

function list(value, keys = []) {
  const direct = asArray(value);
  if (direct.length) return direct;
  for (const key of keys) if (Array.isArray(value?.[key])) return value[key];
  return [];
}

export function templateParameters(expression) {
  if (!expression) return {};
  if (typeof expression === 'object') return expression;
  try {
    const parsed = JSON.parse(expression);
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) return parsed;
  } catch (_) { /* key-value template syntax */ }
  return String(expression).split(/[;,&\n]/).reduce((result, pair) => {
    const separator = pair.indexOf('=');
    if (separator > 0) result[pair.slice(0, separator).trim()] = pair.slice(separator + 1).trim();
    return result;
  }, {});
}

export function buildRuleExpression(ruleType, columnName, thresholdValue) {
  if (ruleType === 'ROW_COUNT') {
    const minRows = thresholdValue === '' || thresholdValue === undefined || thresholdValue === null ? 1 : Number(thresholdValue);
    if (!Number.isInteger(minRows) || minRows < 0) throw new Error('ROW_COUNT 的 minRows 必须是非负整数');
    return `minRows=${minRows}`;
  }
  const column = String(columnName || '').trim();
  if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(column)) throw new Error('模板列名须以字母或下划线开头，且仅包含字母、数字和下划线');
  if (ruleType === 'FRESHNESS') {
    const maxHours = thresholdValue === '' || thresholdValue === undefined || thresholdValue === null ? 720 : Number(thresholdValue);
    if (!Number.isInteger(maxHours) || maxHours <= 0) throw new Error('FRESHNESS 的 maxHours 必须是正整数');
    return `column=${column}&maxHours=${maxHours}`;
  }
  return `column=${column}`;
}

function domainName(domains, id) {
  return domains.find((domain) => String(domain.id) === String(id))?.name || '未分配数据域';
}

function passed(result) {
  if (typeof result?.passed === 'boolean') return result.passed;
  return !['FAILED', 'FAIL', 'ERROR', '失败'].includes(String(result?.status || '').toUpperCase());
}

export async function renderGovernance(ctx) {
  const { root, api, state } = ctx;
  let activeTab = 'domains';
  let overview = {};
  let domains = [];
  let glossary = [];
  let rules = [];
  let results = [];
  let hiveSources = [];
  let filters = { q: '', domainId: '', ruleId: '' };
  const pages = {
    domains: normalizePage([], { size: 10 }), glossary: normalizePage([], { size: 10 }),
    rules: normalizePage([], { size: 10 }), results: normalizePage([], { size: 20 }),
  };
  const creatable = can(state, 'governance.create');
  const editable = can(state, 'governance.edit');
  const deletable = can(state, 'governance.delete');
  const evaluable = can(state, 'governance.evaluate');
  root.innerHTML = skeletonPage(4);

  async function load() {
    try {
      const requests = [api.get('/governance/overview'), api.get('/governance/domains')];
      if (activeTab === 'glossary') requests.push(api.get('/governance/glossary', { q: filters.q, domainId: filters.domainId, page: pages.glossary.page, size: pages.glossary.size }));
      if (activeTab === 'rules') requests.push(api.get('/governance/quality/rules'));
      if (activeTab === 'results') {
        requests.push(api.get('/governance/quality/results', { ruleId: filters.ruleId, page: pages.results.page, size: pages.results.size }));
        requests.push(api.get('/governance/quality/rules'));
      }
      const responses = await Promise.all(requests);
      overview = responses[0] || {};
      domains = list(responses[1], ['domains', 'items']);
      pages.domains = normalizePage(domains, pages.domains);
      if (activeTab === 'glossary') {
        pages.glossary = normalizePage(responses[2], { ...pages.glossary, keys: ['terms'] });
        glossary = pages.glossary.items;
      }
      if (activeTab === 'rules') {
        rules = list(responses[2], ['rules', 'items']);
        pages.rules = normalizePage(rules, pages.rules);
      }
      if (activeTab === 'results') {
        pages.results = normalizePage(responses[2], { ...pages.results, keys: ['results'] });
        results = pages.results.items;
      }
      if (activeTab === 'results') rules = list(responses[3], ['rules', 'items']);
      render();
    } catch (error) { bindRetry(root, error, load); }
  }

  function render() {
    const createLabels = { domains: '新建数据域', glossary: '新建术语', rules: '新建质量规则' };
    const actions = `${evaluable && (activeTab === 'rules' || activeTab === 'results') ? `<button class="btn btn--secondary" id="evaluate-quality">${icon('play', 16)}评估全部启用规则</button>` : ''}${creatable && createLabels[activeTab] ? `<button class="btn btn--primary" id="create-governance">${icon('plus', 16)}${createLabels[activeTab]}</button>` : ''}`;
    root.innerHTML = `${pageHeader('数据治理', '统一维护数据域、业务术语、认证状态与质量规则，以可追溯的评估历史持续提升数据可信度。', actions, 'DATA GOVERNANCE & QUALITY')}
      ${renderOverview()}
      <div class="tabs governance-tabs" role="tablist" aria-label="数据治理视图">${TABS.map((tab) => `<button class="tab ${tab.id === activeTab ? 'is-active' : ''}" role="tab" id="governance-tab-${tab.id}" aria-controls="governance-panel" aria-selected="${tab.id === activeTab}" tabindex="${tab.id === activeTab ? '0' : '-1'}" data-governance-tab="${tab.id}">${icon(tab.icon, 16)}${tab.label}</button>`).join('')}</div>
      <section id="governance-panel" role="tabpanel" aria-labelledby="governance-tab-${activeTab}">${renderActiveTab()}</section>`;
    bindPagination(root, pages[activeTab], async ({ page, size }) => {
      pages[activeTab] = { ...pages[activeTab], page, size };
      if (activeTab === 'domains') pages.domains = normalizePage(domains, pages.domains);
      if (activeTab === 'rules') pages.rules = normalizePage(rules, pages.rules);
      if (activeTab === 'glossary' || activeTab === 'results') await load();
      else render();
    });
    root.querySelectorAll('[data-governance-tab]').forEach((button) => button.addEventListener('click', async () => {
      if (activeTab === button.dataset.governanceTab) return;
      activeTab = button.dataset.governanceTab;
      root.querySelector('#governance-panel').innerHTML = '<div class="skeleton skeleton-panel"></div>';
      await load();
    }));
    root.querySelector('.governance-tabs').addEventListener('keydown', (event) => {
      if (!['ArrowLeft', 'ArrowRight'].includes(event.key)) return;
      event.preventDefault();
      const index = TABS.findIndex((tab) => tab.id === activeTab);
      const next = TABS[(index + (event.key === 'ArrowRight' ? 1 : -1) + TABS.length) % TABS.length];
      root.querySelector(`[data-governance-tab="${next.id}"]`)?.click();
      root.querySelector(`[data-governance-tab="${next.id}"]`)?.focus();
    });
    root.querySelector('#create-governance')?.addEventListener('click', () => {
      if (activeTab === 'domains') openDomainEditor();
      if (activeTab === 'glossary') openGlossaryEditor();
      if (activeTab === 'rules') openRuleEditor().catch((error) => toast(error.message, 'danger'));
    });
    root.querySelector('#evaluate-quality')?.addEventListener('click', () => evaluateRules());
    root.querySelector('#glossary-filter')?.addEventListener('submit', async (event) => {
      event.preventDefault();
      const values = Object.fromEntries(new FormData(event.currentTarget).entries());
      filters.q = values.q || ''; filters.domainId = values.domainId || ''; pages.glossary.page = 1;
      await load();
    });
    root.querySelector('#clear-glossary-filter')?.addEventListener('click', async () => { filters.q = ''; filters.domainId = ''; pages.glossary.page = 1; await load(); });
    root.querySelector('#quality-history-filter')?.addEventListener('submit', async (event) => {
      event.preventDefault();
      const values = Object.fromEntries(new FormData(event.currentTarget).entries());
      filters.ruleId = values.ruleId || ''; pages.results.page = 1;
      await load();
    });
    root.querySelector('#clear-quality-filter')?.addEventListener('click', async () => { filters.ruleId = ''; pages.results.page = 1; await load(); });
  }

  function renderOverview() {
    const passRate = Number(overview.passRate ?? overview.qualityPassRate);
    const passText = Number.isFinite(passRate) ? formatPercent(passRate, { alreadyPercent: passRate > 1 }) : '—';
    return `<div class="stat-grid governance-stats">${statCard({ label: '数据域', value: formatNumber(overview.domains ?? overview.domainCount ?? domains.length), iconName: 'domain', hint: `${formatNumber(overview.assets ?? overview.assetCount)} 项治理资产` })}${statCard({ label: '认证术语', value: formatNumber(overview.certifiedTerms ?? overview.certified ?? overview.certifiedCount), iconName: 'certified', hint: '业务定义已审核', tone: 'teal' })}${statCard({ label: '质量规则', value: formatNumber(overview.rules ?? overview.ruleCount), iconName: 'quality', hint: `${formatNumber(overview.staleCount)} 项结果待更新`, tone: 'purple' })}${statCard({ label: '质量通过率', value: passText, iconName: 'governance', hint: `${formatNumber(overview.failingCount)} 项未通过`, tone: 'orange' })}</div>`;
  }

  function renderActiveTab() {
    if (activeTab === 'domains') return renderDomains();
    if (activeTab === 'glossary') return renderGlossary();
    if (activeTab === 'rules') return renderRules();
    return renderResults();
  }

  function actionButtons(type, item) {
    return `<div class="actions">${editable ? `<button class="btn btn--ghost btn--sm" data-edit-${type}="${escapeHtml(item.id)}">${icon('edit', 14)}编辑</button>` : ''}${deletable ? `<button class="btn btn--danger-ghost btn--sm" data-delete-${type}="${escapeHtml(item.id)}" aria-label="删除">${icon('trash', 14)}</button>` : ''}</div>`;
  }

  function renderDomains() {
    return `<section class="panel"><div class="panel__header"><div><h2>数据域目录</h2><p>${domains.length} 个数据域 · 按业务职责划分资产归属</p></div></div>${dataTable({
      rows: pages.domains.items, empty: '暂无数据域',
      columns: [
        { label: '数据域', value: (domain) => `<div class="primary-cell">${escapeHtml(domain.name)}</div><code>${escapeHtml(domain.code)}</code>`, html: true },
        { label: '描述', value: (domain) => domain.description || '—' },
        { label: '关键级别', value: (domain) => badge(domain.criticality || 'MEDIUM', domain.criticality === 'CRITICAL' || domain.criticality === 'HIGH' ? 'warning' : 'neutral'), html: true },
        { label: '负责人', value: (domain) => domain.owner || '—' },
        ...((editable || deletable) ? [{ label: '操作', align: 'right', value: (domain) => actionButtons('domain', domain), html: true }] : []),
      ],
    })}${pagination(pages.domains, { label: '数据域分页' })}</section>`;
  }

  function renderGlossary() {
    return `<form class="filter-bar filter-panel" id="glossary-filter"><div class="search-box">${icon('search', 17)}<input name="q" type="search" value="${escapeHtml(filters.q)}" placeholder="搜索术语、定义、同义词或物理映射" aria-label="搜索业务术语"></div><select name="domainId" aria-label="按数据域筛选"><option value="">全部数据域</option>${domains.map((domain) => `<option value="${escapeHtml(domain.id)}" ${String(domain.id) === String(filters.domainId) ? 'selected' : ''}>${escapeHtml(domain.name)}</option>`).join('')}</select><button class="btn btn--secondary" type="submit">筛选</button><button class="btn btn--ghost" type="button" id="clear-glossary-filter">清除</button></form><section class="panel"><div class="panel__header"><div><h2>业务术语与认证</h2><p>共 ${pages.glossary.total} 个术语 · 认证标记表示定义已审核</p></div></div>${dataTable({
      rows: glossary, empty: '未找到业务术语',
      columns: [
        { label: '术语', value: (term) => `<div class="primary-cell">${escapeHtml(term.termName)}</div><code>${escapeHtml(term.termCode)}</code>`, html: true },
        { label: '数据域', value: (term) => term.domainName || domainName(domains, term.domainId) },
        { label: '定义 / 同义词', value: (term) => `<div>${escapeHtml(term.definition || '—')}</div><small class="cell-subtitle">${escapeHtml(term.synonyms || '无同义词')}</small>`, html: true },
        { label: '物理映射', value: (term) => `<code>${escapeHtml(term.physicalMapping || '—')}</code>`, html: true },
        { label: '认证状态', value: (term) => badge(term.certified ? '已认证' : '待认证', term.certified ? 'success' : 'warning'), html: true },
        ...((editable || deletable) ? [{ label: '操作', align: 'right', value: (term) => `<div class="actions">${editable ? `<button class="btn btn--secondary btn--sm" data-certify-term="${escapeHtml(term.id)}">${icon('certified', 13)}${term.certified ? '取消认证' : '认证'}</button>` : ''}${actionButtons('glossary', term)}</div>`, html: true }] : []),
      ],
    })}${pagination(pages.glossary, { label: '业务术语分页' })}</section>`;
  }

  function renderRules() {
    return `<section class="panel"><div class="panel__header"><div><h2>质量规则</h2><p>${rules.length} 条规则 · 仅执行服务端内置安全模板，不支持任意 SQL</p></div>${badge('SAFE TEMPLATES', 'brand')}</div>${dataTable({
      rows: pages.rules.items, empty: '暂无质量规则',
      columns: [
        { label: '规则', value: (rule) => `<div class="primary-cell">${escapeHtml(rule.ruleName || rule.name)}</div><code>${escapeHtml(rule.ruleType)}</code>`, html: true },
        { label: '目标表', value: (rule) => `<code>${escapeHtml(`${rule.databaseName || ''}.${rule.tableName || ''}`)}</code><small class="cell-subtitle">数据源 ${escapeHtml(rule.datasourceId ?? '默认')}</small>`, html: true },
        { label: '模板参数', value: (rule) => `<code>${escapeHtml(rule.expression || '{}')}</code>`, html: true },
        { label: '阈值 / 严重度', value: (rule) => `${escapeHtml(formatNumber(rule.thresholdValue))} · ${badge(rule.severity || 'MEDIUM', rule.severity === 'HIGH' || rule.severity === 'CRITICAL' ? 'danger' : 'neutral')}`, html: true },
        { label: '状态', value: (rule) => badge(rule.enabled === false ? '停用' : '启用', rule.enabled === false ? 'neutral' : 'success'), html: true },
        ...((editable || deletable || evaluable) ? [{ label: '操作', align: 'right', value: (rule) => `<div class="actions">${evaluable ? `<button class="btn btn--secondary btn--sm" data-evaluate-rule="${escapeHtml(rule.id)}">${icon('play', 13)}评估</button>` : ''}${actionButtons('rule', rule)}</div>`, html: true }] : []),
      ],
    })}${pagination(pages.rules, { label: '质量规则分页' })}</section>`;
  }

  function renderResults() {
    return `<form class="filter-bar filter-panel" id="quality-history-filter"><select name="ruleId" aria-label="按质量规则筛选"><option value="">全部规则</option>${rules.map((rule) => `<option value="${escapeHtml(rule.id)}" ${String(rule.id) === String(filters.ruleId) ? 'selected' : ''}>${escapeHtml(rule.ruleName || rule.name)}</option>`).join('')}</select><button class="btn btn--secondary" type="submit">查询历史</button><button class="btn btn--ghost" type="button" id="clear-quality-filter">重置</button></form><section class="panel"><div class="panel__header"><div><h2>质量评估历史</h2><p>共 ${pages.results.total} 条结果 · 保留实际值、阈值与执行时间</p></div><button class="icon-btn" id="refresh-quality-results" aria-label="刷新质量历史">${icon('refresh', 16)}</button></div>${dataTable({
      rows: results, empty: '暂无质量评估历史',
      columns: [
        { label: '评估时间', value: (result) => formatDate(result.evaluatedAt || result.createdAt || result.executedAt), nowrap: true },
        { label: '规则', value: (result) => result.ruleName || rules.find((rule) => String(rule.id) === String(result.ruleId))?.ruleName || result.ruleId || '—' },
        { label: '结果', value: (result) => badge(passed(result) ? '通过' : '未通过', passed(result) ? 'success' : 'danger'), html: true },
        { label: '实际值 / 阈值', value: (result) => `${escapeHtml(formatNumber(result.actualValue ?? result.observedValue))} / ${escapeHtml(formatNumber(result.thresholdValue))}`, html: true },
        { label: '详情', value: (result) => result.message || result.detail || result.errorMessage || '—' },
        { label: '耗时', value: (result) => result.executionMs !== undefined || result.durationMs !== undefined ? `${formatNumber(result.executionMs ?? result.durationMs)} ms` : '—' },
      ],
    })}${pagination(pages.results, { label: '质量结果分页' })}</section>`;
  }

  function openDomainEditor(domain = null) {
    openModal({
      title: domain ? '编辑数据域' : '新建数据域', description: '数据域用于明确资产分类、责任人与关键级别。', submitText: '保存数据域',
      content: `<div class="form-grid">${field('code', '数据域编码', { value: domain?.code, required: true, placeholder: '例如：FINANCE' })}${field('name', '数据域名称', { value: domain?.name, required: true, placeholder: '例如：财务经营域' })}${field('criticality', '关键级别', { options: ['LOW', 'NORMAL', 'HIGH', 'CRITICAL'], value: domain?.criticality || 'NORMAL', required: true })}${field('owner', '负责人', { value: domain?.owner, required: true, placeholder: '团队或负责人' })}<div class="span-2">${field('description', '数据域说明', { type: 'textarea', value: domain?.description, required: true, placeholder: '说明业务范围、资产边界与治理目标' })}</div></div>`,
      onSubmit: async (data, _form, close) => {
        const values = Object.fromEntries(data.entries());
        if (domain) await api.put(`/governance/domains/${encodeURIComponent(domain.id)}`, values);
        else await api.post('/governance/domains', values);
        close(); toast('数据域已保存'); await load();
      },
    });
  }

  function openGlossaryEditor(term = null) {
    openModal({
      title: term ? '编辑业务术语' : '新建业务术语', description: '术语定义与物理映射将帮助业务和技术使用一致的数据语言。', size: 'lg', submitText: '保存术语',
      content: `<div class="form-grid">${field('termCode', '术语编码', { value: term?.termCode, required: true, placeholder: '例如：REVENUE' })}${field('termName', '术语名称', { value: term?.termName, required: true, placeholder: '例如：营业收入' })}${field('domainId', '所属数据域', { options: domains.map((domain) => ({ value: domain.id, label: domain.name })), value: term?.domainId || '', required: true })}${field('owner', '业务负责人', { value: term?.owner, required: true })}<div class="span-2">${field('definition', '业务定义', { type: 'textarea', rows: 5, value: term?.definition, required: true, placeholder: '明确业务含义、统计范围与口径' })}</div><div class="span-2">${field('synonyms', '同义词', { value: Array.isArray(term?.synonyms) ? term.synonyms.join(', ') : term?.synonyms, placeholder: '营收, 收入, 销售额' })}</div><div class="span-2">${field('physicalMapping', '物理映射', { value: term?.physicalMapping, placeholder: '例如：orders.order_amount 或语义指标 revenue' })}</div><div class="span-2">${checkbox('certified', '认证此术语', Boolean(term?.certified), '仅在定义、负责人和映射均已审核后启用')}</div></div>`,
      onSubmit: async (data, form, close) => {
        const values = formValues(data, form);
        if (!values.domainId) delete values.domainId;
        if (term) await api.put(`/governance/glossary/${encodeURIComponent(term.id)}`, values);
        else await api.post('/governance/glossary', values);
        close(); toast('业务术语已保存'); await load();
      },
    });
  }

  async function ensureRuleDependencies() {
    if (!rules.length) rules = list(await api.get('/governance/quality/rules'), ['rules', 'items']);
    if (!hiveSources.length) {
      try { hiveSources = list(await api.get('/hive/datasources'), ['datasources', 'items']); } catch (_) { hiveSources = []; }
    }
  }

  async function openRuleEditor(rule = null) {
    await ensureRuleDependencies();
    const parameters = templateParameters(rule?.expression);
    const selectedType = rule?.ruleType || 'NULL_RATIO';
    const initialThreshold = rule?.thresholdValue ?? parameters.maxHours ?? parameters.maxDays ?? parameters.minRows ?? (selectedType === 'FRESHNESS' ? 720 : selectedType === 'ROW_COUNT' ? 1 : 0);
    const modal = openModal({
      title: rule ? '编辑质量规则' : '新建质量规则', description: '只配置内置模板参数。表达式由界面生成，后端负责白名单映射与安全执行。', size: 'lg', submitText: '保存规则',
      content: `<div class="form-grid">${field('ruleName', '规则名称', { value: rule?.ruleName || rule?.name, required: true, placeholder: '例如：订单金额非负检查' })}${field('ruleType', '规则模板', { options: RULE_TYPES.map((type) => ({ value: type.value, label: type.label })), value: selectedType, required: true })}${field('datasourceId', 'Hive 数据源', { options: [{ value: '', label: '默认数据源' }, ...hiveSources.map((source) => ({ value: source.id, label: source.name }))], value: rule?.datasourceId || '', help: '仅列出当前可访问的 Hive 连接；留空使用服务端默认数据源' })}${field('owner', '负责人', { value: rule?.owner || state.user.username, required: true })}${field('databaseName', '数据库名', { value: rule?.databaseName, required: true, placeholder: '例如：dwd' })}${field('tableName', '数据表名', { value: rule?.tableName, required: true, placeholder: '例如：orders' })}<div id="rule-column-field">${field('columnName', '模板列名', { value: parameters.columnName || parameters.column || parameters.key || '', placeholder: '仅填写一个合法列标识，不输入 SQL' })}</div>${field('thresholdValue', '阈值', { type: 'number', value: initialThreshold, step: 'any', help: '必填；FRESHNESS 用作 maxHours，ROW_COUNT 用作 minRows，其余模板按后端规则解释', required: true })}${field('severity', '严重级别', { options: ['INFO', 'WARN', 'ERROR', 'CRITICAL'], value: rule?.severity || 'WARN', required: true })}<div class="span-2 template-notice" id="rule-template-help">${icon('quality', 16)}<span></span></div><div class="span-2">${checkbox('enabled', '启用规则', rule?.enabled !== false, '只有启用规则会被“评估全部”执行')}</div></div>`,
      onSubmit: async (data, form, close) => {
        const values = formValues(data, form);
        const expression = buildRuleExpression(values.ruleType, values.columnName, values.thresholdValue);
        delete values.columnName;
        values.expression = expression;
        if (values.thresholdValue === '') delete values.thresholdValue;
        else values.thresholdValue = Number(values.thresholdValue);
        if (!values.datasourceId) delete values.datasourceId;
        if (rule) await api.put(`/governance/quality/rules/${encodeURIComponent(rule.id)}`, values);
        else await api.post('/governance/quality/rules', values);
        close(); toast('质量规则已保存'); await load();
      },
    });
    const typeInput = modal.dialog.querySelector('#field-ruleType');
    const columnInput = modal.dialog.querySelector('#field-columnName');
    const thresholdInput = modal.dialog.querySelector('#field-thresholdValue');
    const updateTemplate = () => {
      const type = RULE_TYPES.find((item) => item.value === typeInput.value) || RULE_TYPES[0];
      const rowCount = type.value === 'ROW_COUNT';
      if ((rowCount || type.value === 'FRESHNESS') && Number(thresholdInput.value) <= 0) thresholdInput.value = rowCount ? 1 : 720;
      columnInput.disabled = rowCount;
      columnInput.required = !rowCount;
      columnInput.closest('.form-field').querySelector('.form-label').textContent = type.parameter || '模板列名（行数模板无需列）';
      modal.dialog.querySelector('#rule-template-help span').textContent = rowCount ? '生成 expression：minRows=阈值（默认 1），不读取列参数' : `${type.value} · 生成纯文本模板参数（如 ${type.value === 'FRESHNESS' ? 'column=order_date&maxHours=720' : 'column=customer_id'}），绝不作为 SQL 执行`;
    };
    typeInput.addEventListener('change', updateTemplate);
    updateTemplate();
  }

  async function evaluateRules(ruleId) {
    const button = root.querySelector(ruleId ? `[data-evaluate-rule="${CSS.escape(String(ruleId))}"]` : '#evaluate-quality');
    if (button) { button.disabled = true; button.innerHTML = '<span class="spinner"></span>评估中'; }
    try {
      const response = await api.post('/governance/quality/evaluate', ruleId ? { ruleId } : {}, { timeout: 180000 });
      toast(response?.message || '质量评估已完成，结果已写入历史');
      activeTab = 'results';
      filters.ruleId = ruleId || '';
      pages.results.page = 1;
      rules = list(await api.get('/governance/quality/rules'), ['rules', 'items']);
      await load();
    } catch (error) { toast(error.message, 'danger', 7000); }
    finally { if (button?.isConnected) { button.disabled = false; button.innerHTML = `${icon('play', 13)}评估`; } }
  }

  root.addEventListener('click', async (event) => {
    const editDomain = event.target.closest('[data-edit-domain]');
    if (editDomain) { openDomainEditor(domains.find((item) => String(item.id) === editDomain.dataset.editDomain)); return; }
    const editTerm = event.target.closest('[data-edit-glossary]');
    if (editTerm) { openGlossaryEditor(glossary.find((item) => String(item.id) === editTerm.dataset.editGlossary)); return; }
    const editRule = event.target.closest('[data-edit-rule]');
    if (editRule) {
      try { await openRuleEditor(rules.find((item) => String(item.id) === editRule.dataset.editRule)); }
      catch (error) { toast(error.message, 'danger'); }
      return;
    }
    const evaluate = event.target.closest('[data-evaluate-rule]');
    if (evaluate) { await evaluateRules(evaluate.dataset.evaluateRule); return; }
    const certify = event.target.closest('[data-certify-term]');
    if (certify) {
      const term = glossary.find((item) => String(item.id) === certify.dataset.certifyTerm);
      const payload = {
        domainId: term.domainId || undefined, termCode: term.termCode, termName: term.termName,
        definition: term.definition, synonyms: Array.isArray(term.synonyms) ? term.synonyms.join(', ') : term.synonyms || '', physicalMapping: term.physicalMapping || '',
        owner: term.owner, certified: !term.certified,
      };
      try { await api.put(`/governance/glossary/${encodeURIComponent(term.id)}`, payload); toast(term.certified ? '已取消术语认证' : '术语已认证'); await load(); }
      catch (error) { toast(error.message, 'danger'); }
      return;
    }
    if (event.target.closest('#refresh-quality-results')) { await load(); return; }
    const configurations = [
      { selector: '[data-delete-domain]', items: () => domains, endpoint: 'domains', label: '数据域', name: (item) => item.name },
      { selector: '[data-delete-glossary]', items: () => glossary, endpoint: 'glossary', label: '业务术语', name: (item) => item.termName },
      { selector: '[data-delete-rule]', items: () => rules, endpoint: 'quality/rules', label: '质量规则', name: (item) => item.ruleName || item.name },
    ];
    for (const config of configurations) {
      const button = event.target.closest(config.selector);
      if (!button) continue;
      const id = button.dataset.deleteDomain || button.dataset.deleteGlossary || button.dataset.deleteRule;
      const item = config.items().find((entry) => String(entry.id) === String(id));
      if (!await confirmDialog({ title: `删除${config.label}`, message: `确定删除“${config.name(item)}”吗？关联资产或历史结果可能受影响。`, confirmText: '删除', danger: true })) return;
      try { await api.delete(`/governance/${config.endpoint}/${encodeURIComponent(id)}`); toast(`${config.label}已删除`); await load(); }
      catch (error) { toast(error.message, 'danger'); }
      return;
    }
  });
  await load();
}
