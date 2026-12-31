import { badge, bindRetry, dataTable, emptyState, field, openModal, pageHeader, skeletonPage, statCard, toast } from '../core/components.js?v=5.0.0';
import { icon } from '../core/icons.js?v=5.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=5.0.0';
import { can } from '../core/permissions.js?v=5.0.0';
import { escapeHtml, formatDate, formatNumber } from '../core/utils.js?v=5.0.0';
import { citationsOf, citationTitle, jsonDetails } from './v4-common.js?v=5.0.0';
import { listFrom, normalizeEvaluation, normalizeScenarioRun, notifyOperation, parseJsonField, renderV5Labels, v5StatusBadge } from './v5-common.js?v=5.0.0';

const TABS = Object.freeze([{ id: 'scenarios', label: '场景运行' }, { id: 'runs', label: '运行历史' }, { id: 'evaluations', label: '实测评估' }]);
const COMMERCIAL_REFERENCES = Object.freeze([
  { name: 'ThoughtSpot', capability: '搜索式分析与自然语言交互' }, { name: 'Power BI Copilot', capability: '报表语境下的辅助分析' },
  { name: 'Snowflake Cortex', capability: '数仓语境中的智能函数与治理' }, { name: 'Databricks Genie', capability: '数据空间中的对话式探索' },
  { name: 'Tableau', capability: '可视化探索与解释体验' }, { name: '国内 BI 产品', capability: '本地化部署、中文语义与行业实践参考' },
]);

export function parseGoldenQuestions(value) {
  const text = String(value || '').trim();
  if (!text) return [];
  if (text.startsWith('[')) {
    const parsed = parseJsonField(text, { array: true, label: 'Golden questions' });
    return parsed.map((item) => typeof item === 'string' ? item : item).filter((item) => typeof item === 'string' ? item.trim() : String(item?.question || '').trim());
  }
  return text.split(/\r?\n/).map((line) => line.trim()).filter(Boolean);
}

export async function renderAiScenarios(ctx) {
  const { root, api, state, navigate } = ctx;
  let activeTab = 'scenarios';
  let capabilities = {};
  let selectedRun = null;
  let evaluationResult = null;
  const pages = Object.fromEntries(['scenarios', 'runs', 'evaluations', 'capabilities'].map((name) => [name, normalizePage([], { size: name === 'capabilities' ? 6 : 10 })]));
  const executable = can(state, 'ai_scenarios.execute');
  const evaluable = can(state, 'ai_scenarios.evaluate');
  root.innerHTML = skeletonPage(4);

  function researchItems() {
    const items = listFrom(capabilities, ['commercialResearch', 'products', 'research', 'references']);
    return items.length ? items : COMMERCIAL_REFERENCES;
  }

  async function loadCapabilities() {
    capabilities = await api.get('/ai-scenarios/capabilities') || {};
    pages.capabilities = normalizePage(researchItems(), pages.capabilities);
  }

  async function loadActive() {
    if (activeTab === 'scenarios') {
      const payload = await api.get('/ai-scenarios', { page: pages.scenarios.page, size: pages.scenarios.size });
      pages.scenarios = normalizePage(payload, { ...pages.scenarios, keys: ['scenarios'] });
    } else {
      const payload = await api.get(`/ai-scenarios/${activeTab}`, { page: pages[activeTab].page, size: pages[activeTab].size });
      pages[activeTab] = normalizePage(payload, { ...pages[activeTab], keys: [activeTab, 'items'] });
    }
  }

  async function load() {
    try { await Promise.all([loadCapabilities(), loadActive()]); render(); }
    catch (error) { bindRetry(root, error, load); }
  }

  function render() {
    const actions = activeTab === 'evaluations' && evaluable ? `<button class="btn btn--primary" id="create-evaluation">${icon('quality', 16)}新建实测评估</button>` : '';
    root.innerHTML = `${pageHeader('AI 场景中心', '将根因、趋势、对比、TopN、预测、合规 RAG 与报告生成沉淀为可复用场景，以运行证据和 golden questions 实测质量。', actions, 'AI SCENARIOS · MEASURED, NOT CLAIMED')}
      <div class="notice">${icon('info', 17)}<span>运行沿用当前用户、业务域与数据权限；本地确定性结果不会被换算成远程模型准确率。商业产品仅作能力研究参考，不宣称等价或已集成。</span><a href="#/agent">自主 Agent</a><a href="#/skills">技能自动化</a><a href="#/traces">执行轨迹 →</a></div>
      <div class="stat-grid">${statCard({ label: '可复用场景', value: formatNumber(capabilities.scenarioCount ?? pages.scenarios.total), iconName: 'sparkles', hint: '七类受控分析能力' })}${statCard({ label: '运行记录', value: formatNumber(capabilities.runCount ?? pages.runs.total), iconName: 'history', hint: '答案、任务、轨迹与引用', tone: 'teal' })}${statCard({ label: '实测评估', value: formatNumber(capabilities.evaluationCount ?? pages.evaluations.total), iconName: 'quality', hint: '真实成功 / 错误 / 延迟', tone: 'purple' })}${statCard({ label: '证据边界', value: capabilities.evidenceMode || '逐次核验', iconName: 'audit', hint: 'DEMO 与限制始终标识', tone: 'orange' })}</div>
      <div class="tabs governance-tabs" role="tablist" aria-label="AI 场景视图">${TABS.map((tab) => `<button class="tab ${activeTab === tab.id ? 'is-active' : ''}" data-ai-tab="${tab.id}">${tab.label}</button>`).join('')}</div>
      <div id="ai-workspace">${activeTab === 'scenarios' ? renderScenarios() : activeTab === 'runs' ? renderRuns() : renderEvaluations()}</div>
      ${selectedRun ? renderRunResult(selectedRun) : ''}${renderResearch()}`;
    for (const name of Object.keys(pages)) bindPagination(root, pages[name], async ({ page, size }) => {
      if (name === 'capabilities') pages.capabilities = normalizePage(researchItems(), { page, size });
      else { pages[name] = { ...pages[name], page, size }; await loadActive(); }
      render();
    }, `ai-${name}`);
    root.querySelectorAll('[data-ai-tab]').forEach((button) => button.addEventListener('click', async () => { activeTab = button.dataset.aiTab; await loadActive(); render(); }));
    root.querySelector('#create-evaluation')?.addEventListener('click', openEvaluationEditor);
    root.querySelectorAll('[data-open-task]').forEach((button) => button.addEventListener('click', () => navigate(`agent/${button.dataset.openTask}`)));
    root.querySelectorAll('[data-open-trace]').forEach((button) => button.addEventListener('click', () => navigate(`traces/${button.dataset.openTrace}`)));
  }

  function renderScenarios() {
    return `<section class="panel"><div class="panel__header"><div><h2>智能分析场景</h2><p>每个场景都有固定输入边界、证据与限制说明</p></div></div><div class="panel__body"><div class="v5-scenario-grid">${pages.scenarios.items.map((scenario) => `<article class="v5-scenario-card"><div class="cluster">${badge(scenario.scenarioType || scenario.type || scenario.code, 'brand')}${renderV5Labels(scenario)}</div><h3>${escapeHtml(scenario.name || scenario.title || scenario.code)}</h3><code>${escapeHtml(scenario.code)}</code><p>${escapeHtml(scenario.description || '受控智能分析场景')}</p><dl><div><dt>输入</dt><dd>${escapeHtml(scenario.inputDescription || '自然语言问题与业务域')}</dd></div><div><dt>能力边界</dt><dd>${escapeHtml(scenario.limitation || scenario.limitations || '以实际运行返回为准')}</dd></div></dl>${executable ? `<button class="btn btn--primary" data-run-scenario="${escapeHtml(scenario.code)}">${icon('play', 14)}运行场景</button>` : ''}</article>`).join('') || emptyState('暂无可用场景', '服务端尚未返回当前用户可访问的 AI 场景')}</div></div>${pagination(pages.scenarios, { label: 'AI 场景分页', name: 'ai-scenarios' })}</section>`;
  }

  function renderRuns() {
    return `<section class="panel"><div class="panel__header"><div><h2>场景运行历史</h2><p>实际状态、延迟、任务与轨迹标识</p></div></div>${dataTable({ rows: pages.runs.items, empty: '暂无运行历史', columns: [
      { label: '运行', value: (item) => `<button class="table-name-link" data-select-run="${escapeHtml(item.runId || item.id)}"><strong>#${escapeHtml(item.runId || item.id)}</strong><code>${escapeHtml(item.scenarioCode || item.code)}</code></button>`, html: true },
      { label: '状态', value: (item) => `${v5StatusBadge(item.status)}${renderV5Labels(item)}`, html: true },
      { label: '问题', value: (item) => item.question || item.input?.question || '—' },
      { label: '延迟', value: (item) => `${formatNumber(item.latencyMs ?? item.durationMs)} ms` },
      { label: '用户 / 时间', value: (item) => `${escapeHtml(item.username || item.createdBy || '—')}<small class="cell-subtitle">${escapeHtml(formatDate(item.createdAt || item.startedAt))}</small>`, html: true },
    ] })}${pagination(pages.runs, { label: 'AI 运行历史分页', name: 'ai-runs' })}</section>`;
  }

  function renderEvaluations() {
    return `${evaluationResult ? `<section class="v5-result-card"><div class="cluster">${v5StatusBadge(evaluationResult.status || 'SUCCEEDED')}${renderV5Labels(evaluationResult)}${badge('实测结果 · 非远程模型准确率', 'neutral')}</div><h3>本次 Golden Questions 实测</h3><p>共 ${formatNumber(evaluationResult.total)} 题，实际完成 ${formatNumber(evaluationResult.succeeded)} 题。错误与延迟按每次真实执行记录。</p>${jsonDetails(evaluationResult, '逐题问题、实际结果、错误与延迟', true)}</section>` : ''}<section class="panel"><div class="panel__header"><div><h2>评估历史</h2><p>只报告实际执行指标，不声称外部模型精度</p></div></div>${dataTable({ rows: pages.evaluations.items, empty: '暂无评估历史', columns: [
      { label: '评估', value: (item) => `<strong>#${escapeHtml(item.id)}</strong><small class="cell-subtitle">${escapeHtml(item.scenarioCode || 'ALL')}</small>`, html: true },
      { label: '状态', value: (item) => `${v5StatusBadge(item.status)}${renderV5Labels(item)}`, html: true },
      { label: '评测问题', value: (item) => item.question || item.expected?.question || '—' },
      { label: '得分 / 实际延迟', value: (item) => `${formatNumber(item.score)} / ${formatNumber(item.latencyMs)} ms` },
      { label: '执行人 / 时间', value: (item) => `${escapeHtml(item.username || item.userId || '—')}<small class="cell-subtitle">${escapeHtml(formatDate(item.createdAt))}</small>`, html: true },
      { label: '实测详情', value: (item) => `<button class="btn btn--ghost btn--sm" data-select-evaluation="${escapeHtml(item.id)}">查看</button>`, html: true },
    ] })}${pagination(pages.evaluations, { label: 'AI 评估历史分页', name: 'ai-evaluations' })}</section>`;
  }

  function renderRunResult(runInput) {
    const run = normalizeScenarioRun(runInput);
    const citations = run.citations.length ? run.citations : citationsOf(run);
    return `<section class="panel v5-ai-result" aria-live="polite"><div class="panel__header"><div><div class="cluster">${v5StatusBadge(run.status)}${renderV5Labels(run)}</div><h2 class="mt-16">运行 #${escapeHtml(run.runId)}</h2><p>${escapeHtml(run.scenarioCode || run.code || '')} · ${escapeHtml(formatDate(run.createdAt || run.finishedAt))}</p></div><button class="icon-btn" id="close-ai-result" aria-label="关闭运行结果">${icon('close', 17)}</button></div><div class="panel__body"><div class="v5-action-row">${run.taskId && can(state, 'agent.view') ? `<button class="btn btn--ghost btn--sm" data-open-task="${escapeHtml(run.taskId)}">Agent 任务 #${escapeHtml(run.taskId)}</button>` : ''}${run.traceId && can(state, 'traces.view') ? `<button class="btn btn--ghost btn--sm" data-open-trace="${escapeHtml(run.traceId)}">执行轨迹 ${escapeHtml(run.traceId)}</button>` : ''}</div><div class="v4-answer"><h3>实际回答</h3><p>${escapeHtml(run.answer || run.errorMessage || '未形成回答；请核验状态、限制和错误。')}</p></div>${run.limitations.length ? `<div class="notice notice--warning">${icon('alert', 16)}<strong>限制</strong><span>${run.limitations.map((item) => escapeHtml(typeof item === 'string' ? item : item.message || item.description || JSON.stringify(item))).join('；')}</span></div>` : ''}<div class="v5-citations">${citations.map((citation, index) => `<span>${icon('audit', 12)}${escapeHtml(citationTitle(citation, index))}</span>`).join('')}</div>${jsonDetails(run, '完整运行响应与证据')}</div></section>`;
  }

  function renderResearch() {
    return `<section class="panel v5-research"><div class="panel__header"><div><h2>商业能力研究参考</h2><p>仅映射可借鉴能力，不宣称功能等价、兼容或已建立外部集成</p></div>${badge('RESEARCH ONLY', 'neutral')}</div><div class="panel__body"><div class="v5-research-grid">${pages.capabilities.items.map((item) => `<article><strong>${escapeHtml(item.name || item.product || item.vendor)}</strong><p>${escapeHtml(item.capability || item.usefulCapability || item.description || '能力研究参考')}</p><small>${escapeHtml(item.boundary || '未宣称等价或集成')}</small></article>`).join('')}</div>${jsonDetails(capabilities, '服务端能力边界与商业研究说明')}</div>${pagination(pages.capabilities, { label: '商业研究分页', name: 'ai-capabilities' })}</section>`;
  }

  function openRunEditor(scenario) {
    openModal({
      title: `运行 ${scenario.name || scenario.code}`, description: '使用当前用户与业务域执行；响应会包含 run、状态、任务/轨迹、引用和限制。', size: 'lg', submitText: '执行场景',
      content: `<div class="form-stack">${field('question', '分析问题', { type: 'textarea', rows: 5, required: true, placeholder: scenario.exampleQuestion || scenario.questionTemplate || '请输入明确、可验证的业务问题' })}${field('domainCode', '业务域', { value: scenario.domainCode || 'GLOBAL', required: true })}${field('inputJson', '附加输入 JSON（可选）', { type: 'textarea', rows: 6, value: '{}', help: '例如 {"period":"2026-12","limit":10}；不能绕过服务端数据权限' })}</div>`,
      onSubmit: async (data, _form, close) => {
        const values = Object.fromEntries(data.entries());
        const extra = parseJsonField(values.inputJson || '{}', { label: '附加输入' });
        const allowed = ['modelId', 'humanReview', 'useModel', 'months', 'taskId', 'format'];
        for (const key of Object.keys(extra)) if (!allowed.includes(key)) throw new Error(`不支持的附加输入字段：${key}`);
        Object.assign(values, extra); delete values.inputJson;
        if (values.taskId === '') delete values.taskId; if (values.months !== undefined) values.months = Number(values.months);
        const payload = await api.post(`/ai-scenarios/${encodeURIComponent(scenario.code)}/run`, values, { timeout: 240000 });
        selectedRun = normalizeScenarioRun(payload); close(); notifyOperation(payload, { successMessage: '场景运行已完成，答案、证据与限制已展示' }); await loadActive(); render();
      },
    });
  }

  function openEvaluationEditor() {
    openModal({
      title: '新建 Golden Questions 实测', description: '逐题实际执行并记录成功、错误与延迟；不会把本地结果包装成远程模型准确率。', size: 'lg', submitText: '开始实测',
      content: `<div class="form-stack">${field('scenarioCode', '场景编码', { required: true, placeholder: 'ROOT_CAUSE / TREND / COMPARISON / TOPN / FORECAST / COMPLIANCE_RAG / REPORT' })}${field('domainCode', '业务域', { value: 'GLOBAL', required: true })}${field('goldenQuestions', 'Golden Questions', { type: 'textarea', rows: 9, required: true, placeholder: '每行一个明确问题；也可粘贴 JSON 数组', help: '必须显式提供，不会自动编造评测题或预期成功率' })}<div class="notice notice--warning">评估可能执行多次受控分析。结果只代表本次环境、数据和问题，不构成商业产品对比结论。</div></div>`,
      onSubmit: async (data, _form, close) => {
        const values = Object.fromEntries(data.entries()); values.goldenQuestions = parseGoldenQuestions(values.goldenQuestions).map((question, index) => ({ id: `Q${index + 1}`, question }));
        if (!values.goldenQuestions.length) throw new Error('至少提供一个明确的 golden question');
        const payload = await api.post('/ai-scenarios/evaluate', values, { timeout: 300000 }); evaluationResult = normalizeEvaluation(payload); close(); notifyOperation(payload, { successMessage: 'Golden Questions 实测已完成，仅报告真实执行结果' }); await loadActive(); render();
      },
    });
  }

  root.addEventListener('click', (event) => {
    const run = event.target.closest('[data-run-scenario]');
    if (run) { openRunEditor(pages.scenarios.items.find((item) => item.code === run.dataset.runScenario)); return; }
    const selectRun = event.target.closest('[data-select-run]');
    if (selectRun) { selectedRun = normalizeScenarioRun(pages.runs.items.find((item) => String(item.runId || item.id) === selectRun.dataset.selectRun)); render(); return; }
    const selectEvaluation = event.target.closest('[data-select-evaluation]');
    if (selectEvaluation) { evaluationResult = normalizeEvaluation(pages.evaluations.items.find((item) => String(item.id) === selectEvaluation.dataset.selectEvaluation)); render(); return; }
    if (event.target.closest('#close-ai-result')) { selectedRun = null; render(); }
  });
  await load();
}
