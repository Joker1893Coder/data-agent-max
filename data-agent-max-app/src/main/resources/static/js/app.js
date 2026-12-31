import { ApiClient } from './core/api.js?v=5.0.0';
import { icon } from './core/icons.js?v=5.0.0';
import { field, openModal, skeletonPage, toast, userAvatar } from './core/components.js?v=5.0.0';
import { escapeHtml, ROLE_LABELS } from './core/utils.js?v=5.0.0';
import { can, visibleItems } from './core/permissions.js?v=5.0.0';
import { renderOverview } from './views/overview.js?v=5.0.0';
import { renderChat } from './views/chat.js?v=5.0.0';
import { renderSql } from './views/sql.js?v=5.0.0';
import { renderMetrics } from './views/metrics.js?v=5.0.0';
import { renderKnowledge } from './views/knowledge.js?v=5.0.0';
import { renderDashboards } from './views/dashboards.js?v=5.0.0';
import { renderReports } from './views/reports.js?v=5.0.0';
import { renderAlerts } from './views/alerts.js?v=5.0.0';
import { renderDatasources } from './views/datasources.js?v=5.0.0';
import { renderModels } from './views/models.js?v=5.0.0';
import { renderUsers } from './views/users.js?v=5.0.0';
import { renderAudit } from './views/audit.js?v=5.0.0';
import { renderSystem } from './views/system.js?v=5.0.0';
import { renderHive } from './views/hive.js?v=5.0.0';
import { renderGovernance } from './views/governance.js?v=5.0.0';
import { renderPolicies } from './views/policies.js?v=5.0.0';
import { renderClusters } from './views/clusters.js?v=5.0.0';
import { renderAgent } from './views/agent.js?v=5.0.0';
import { renderSemantic } from './views/semantic.js?v=5.0.0';
import { renderFusion } from './views/fusion.js?v=5.0.0';
import { renderDeliverables } from './views/deliverables.js?v=5.0.0';
import { renderSkills } from './views/skills.js?v=5.0.0';
import { renderTraces } from './views/traces.js?v=5.0.0';
import { renderDomains } from './views/domains.js?v=5.0.0';
import { renderClusterOps } from './views/cluster-ops.js?v=5.0.0';
import { renderAssets } from './views/assets.js?v=5.0.0';
import { renderModeling } from './views/modeling.js?v=5.0.0';
import { renderOrchestration } from './views/orchestration.js?v=5.0.0';
import { renderAiScenarios } from './views/ai-scenarios.js?v=5.0.0';

const routes = [
  { path: 'overview', label: '经营概览', description: '核心经营指标与趋势', icon: 'overview', section: '工作台', render: renderOverview },
  { path: 'chat', label: '智能问数', description: '自然语言数据分析', icon: 'chat', section: '工作台', render: renderChat },
  { path: 'agent', label: '自主分析 Agent', description: '开放问题、计划执行与可验证结论', icon: 'sparkles', section: '工作台', render: renderAgent },
  { path: 'sql', label: 'SQL 工作台', description: '查询执行与片段管理', icon: 'sql', section: '工作台', minRole: 'ANALYST', render: renderSql },
  { path: 'metrics', label: '语义指标', description: '统一业务指标口径', icon: 'metric', section: '数据资产', render: renderMetrics },
  { path: 'semantic', label: '语义视图', description: '口径编译、受控查询与解释', icon: 'metric', section: '数据资产', render: renderSemantic },
  { path: 'fusion', label: '跨源融合与 RAG', description: '有界 Join、本地检索与文档引用', icon: 'lineage', section: '数据资产', render: renderFusion },
  { path: 'domains', label: '业务域与知识隔离', description: '域文档、成员与检索边界', icon: 'domain', section: '数据资产', render: renderDomains },
  { path: 'assets', label: '统一资产 360', description: '资产搜索、健康评分、问题工作流与评审', icon: 'governance', section: '数据资产', resource: 'assets', render: renderAssets },
  { path: 'knowledge', label: '知识库 / 血缘', description: '业务知识与数据关联', icon: 'knowledge', section: '数据资产', render: renderKnowledge },
  { path: 'hive', label: 'Hive 表与血缘', description: 'CDH 元数据、AI 解读与影响分析', icon: 'hive', section: '数据资产', render: renderHive },
  { path: 'dashboards', label: '可视化看板', description: '经营快照与团队共享', icon: 'dashboard', section: '数据资产', render: renderDashboards },
  { path: 'governance', label: '数据治理', description: '数据域、术语、质量与认证', icon: 'governance', section: '数据治理', render: renderGovernance },
  { path: 'deliverables', label: '分析交付中心', description: 'HTML、Markdown、PPTX 与 JSON 交付', icon: 'report', section: '分析输出', render: renderDeliverables },
  { path: 'skills', label: '技能自动化', description: '生命周期、调度、审批与通知', icon: 'model', section: '分析输出', render: renderSkills },
  { path: 'traces', label: '执行轨迹与证据', description: '时间线、SQL、证据与指标解释', icon: 'history', section: '分析输出', render: renderTraces },
  { path: 'reports', label: '报告中心', description: '生成与下载分析报告', icon: 'report', section: '分析输出', render: renderReports },
  { path: 'alerts', label: '告警中心', description: '指标规则与触发事件', icon: 'alert', section: '分析输出', render: renderAlerts },
  { path: 'datasources', label: '数据源', description: '数据库连接管理', icon: 'database', section: '系统管理', minRole: 'ADMIN', render: renderDatasources },
  { path: 'clusters', label: '集群管理', description: 'CDH 集群、节点、服务与安全操作', icon: 'hive', section: '系统管理', render: renderClusters },
  { path: 'cluster-ops', label: '集群专业运维', description: '指标趋势、告警诊断与计划巡检', icon: 'system', section: '专业工作台', resource: 'cluster_ops', render: renderClusterOps },
  { path: 'modeling', label: '数仓建模', description: 'Kimball、Snowflake 与 Data Vault 建模', icon: 'model', section: '专业工作台', render: renderModeling },
  { path: 'orchestration', label: '任务编排', description: 'DAG、连接、生命周期与下游重试', icon: 'lineage', section: '专业工作台', render: renderOrchestration },
  { path: 'ai-scenarios', label: 'AI 场景中心', description: '场景运行、历史证据与实测评估', icon: 'sparkles', section: '专业工作台', resource: 'ai_scenarios', render: renderAiScenarios },
  { path: 'models', label: '模型中心', description: '模型配置与默认路由', icon: 'model', section: '系统管理', minRole: 'ADMIN', render: renderModels },
  { path: 'users', label: '用户权限', description: '账户、角色与区域范围', icon: 'users', section: '系统管理', minRole: 'ADMIN', render: renderUsers },
  { path: 'permissions', label: '权限策略', description: '五类角色的资源动作矩阵', icon: 'permission', section: '系统管理', minRole: 'ADMIN', render: renderPolicies },
  { path: 'audit', label: '审计追踪', description: '端到端操作追踪', icon: 'audit', section: '系统管理', minRole: 'ADMIN', render: renderAudit },
  { path: 'system', label: '系统状态', description: '服务健康与数据规模', icon: 'system', section: '系统管理', render: renderSystem },
];

const app = document.querySelector('#app');
const state = { user: null, permissions: null, permissionError: '', route: null, navigationId: 0 };
const api = new ApiClient({ onUnauthorized: () => {
  if (state.user) showLogin('登录状态已失效，请重新登录');
} });

function currentRoute() {
  const path = window.location.hash.replace(/^#\/?/, '').split('/')[0] || 'overview';
  return routes.find((route) => route.path === path) || routes[0];
}

async function loadPermissions() {
  try {
    state.permissions = await api.get('/permissions/mine');
    state.permissionError = '';
  } catch (error) {
    state.permissions = null;
    state.permissionError = error.message || '动态权限暂不可用';
  }
  return state.permissions;
}

async function refreshPermissions() {
  await loadPermissions();
  if (!state.user) return;
  renderShell();
  await navigate();
  if (state.permissionError) toast('权限已保存，但动态权限刷新失败，请重新登录后验证', 'warning');
}

function showLogin(message = '') {
  state.user = null;
  state.permissions = null;
  state.navigationId += 1;
  api.setCsrf('');
  document.body.classList.remove('nav-open');
  document.title = '登录 · Data Agent Max';
  app.innerHTML = `<main class="login-page" id="main-content"><section class="login-hero" aria-label="平台介绍"><div class="login-brand"><span class="brand-mark">D</span><span>Data Agent Max<small>INTELLIGENT ANALYTICS</small></span></div><div class="login-hero__content"><div class="login-kicker">${icon('model', 14)}企业级数据智能体</div><h1>让数据洞察<span>触手可及</span></h1><p>融合语义指标、自然语言问数与可视化分析，为每一次业务决策提供可解释、可验证的数据答案。</p><div class="login-features"><div class="login-feature">${icon('chat', 21)}<strong>智能问数</strong><span>自然语言直达洞察</span></div><div class="login-feature">${icon('audit', 21)}<strong>安全可信</strong><span>权限与审计全链路</span></div><div class="login-feature">${icon('dashboard', 21)}<strong>实时可视</strong><span>经营动态一目了然</span></div></div></div><div class="login-hero__footer">DATA AGENT MAX · 企业数据智能分析平台</div></section>
    <section class="login-panel"><button class="icon-btn icon-btn--border login-theme-toggle" id="login-theme" aria-label="切换明暗主题">${icon(document.documentElement.dataset.theme === 'dark' ? 'sun' : 'moon', 18)}</button><div class="login-box"><div class="login-mobile-brand"><span class="brand-mark">D</span>Data Agent Max</div><h2>欢迎回来</h2><p>登录你的账户，继续探索数据价值</p><form class="login-form" id="login-form"><div id="login-error" class="login-error" role="alert" ${message ? '' : 'hidden'}>${escapeHtml(message)}</div><label class="form-field"><span class="form-label">用户名</span><input id="login-username" name="username" autocomplete="username" required placeholder="请输入用户名" autofocus></label><label class="form-field"><span class="form-label">密码</span><input id="login-password" name="password" type="password" autocomplete="current-password" required placeholder="请输入密码"></label><button class="btn btn--primary btn--lg" id="login-submit" type="submit">登录平台${icon('chevron', 17)}</button></form><div class="demo-accounts"><div class="demo-accounts__title">演示账户 · 点击快捷填入</div><div class="account-list"><button class="account-card" data-username="admin" data-password="Admin@123"><strong>管理员</strong><span>admin</span></button><button class="account-card" data-username="analyst" data-password="Analyst@123"><strong>分析师</strong><span>analyst</span></button><button class="account-card" data-username="viewer" data-password="Viewer@123"><strong>查看者</strong><span>viewer</span></button><button class="account-card" data-username="engineer" data-password="Engineer@123"><strong>数据工程师</strong><span>engineer</span></button><button class="account-card" data-username="steward" data-password="Steward@123"><strong>数据治理员</strong><span>steward</span></button></div></div><div class="login-security">${icon('key', 13)}同源安全会话 · CSRF 防护 · 权限隔离</div></div></section></main>`;
  const form = app.querySelector('#login-form');
  const username = app.querySelector('#login-username');
  const password = app.querySelector('#login-password');
  app.querySelectorAll('[data-username]').forEach((button) => button.addEventListener('click', () => {
    username.value = button.dataset.username; password.value = button.dataset.password;
    app.querySelector('#login-error').hidden = true;
    password.focus();
  }));
  app.querySelector('#login-theme').addEventListener('click', toggleTheme);
  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    const button = app.querySelector('#login-submit');
    const error = app.querySelector('#login-error');
    error.hidden = true; button.disabled = true; button.innerHTML = '<span class="spinner"></span>正在验证身份';
    try {
      const result = await api.post('/auth/login', { username: username.value.trim(), password: password.value });
      api.setCsrf(result.csrfToken);
      state.user = result.user;
      await loadPermissions();
      if (!window.location.hash) window.location.hash = '#/overview';
      renderShell();
      await navigate();
      if (state.permissionError) toast('动态权限暂不可用，当前使用兼容角色权限；请检查服务版本', 'warning', 6000);
      toast(`欢迎回来，${state.user.displayName || state.user.username}`);
    } catch (exception) {
      error.textContent = exception.message || '登录失败，请检查用户名和密码';
      error.hidden = false;
      password.select();
    } finally { button.disabled = false; button.innerHTML = `登录平台${icon('chevron', 17)}`; }
  });
}

function renderShell() {
  const allowedRoutes = visibleItems(routes, state);
  const sections = [...new Set(allowedRoutes.map((route) => route.section))];
  app.innerHTML = `<div class="app-shell"><aside class="sidebar" id="sidebar" aria-label="主导航"><a class="sidebar-brand" href="#/overview"><span class="brand-mark">D</span><span class="sidebar-brand__text">Data Agent Max<small>INTELLIGENT ANALYTICS</small></span></a><button class="icon-btn sidebar-close" id="sidebar-close" aria-label="关闭导航">${icon('close', 20)}</button><nav class="sidebar-nav">${sections.map((section) => `<div class="nav-section">${section}</div>${allowedRoutes.filter((route) => route.section === section).map((route) => `<a class="nav-link" href="#/${route.path}" data-route="${route.path}">${icon(route.icon, 18)}<span>${route.label}</span></a>`).join('')}`).join('')}</nav><div class="sidebar-footer"><div class="sidebar-status"><span class="status-dot"></span><span>安全连接 · ${escapeHtml(ROLE_LABELS[state.user.role] || state.user.role)}</span></div></div></aside><button class="sidebar-backdrop" id="sidebar-backdrop" aria-label="关闭导航"></button><div class="main-shell"><header class="topbar"><button class="icon-btn mobile-menu" id="mobile-menu" aria-label="打开导航" aria-expanded="false">${icon('menu', 21)}</button><div class="topbar-title"><strong id="topbar-page">经营概览</strong><span id="topbar-description">核心经营指标与趋势</span></div><button class="command-trigger" id="command-trigger" aria-label="打开全局搜索和命令面板">${icon('search', 16)}<span>搜索页面或执行命令</span><kbd>Ctrl K</kbd></button><button class="icon-btn theme-toggle" id="theme-toggle" aria-label="切换明暗主题">${icon(document.documentElement.dataset.theme === 'dark' ? 'sun' : 'moon', 18)}</button><div class="topbar-user"><button class="user-trigger" id="user-trigger" aria-haspopup="menu" aria-expanded="false">${userAvatar(state.user)}<span class="user-trigger__text"><strong>${escapeHtml(state.user.displayName || state.user.username)}</strong><span>${escapeHtml(ROLE_LABELS[state.user.role] || state.user.role)}</span></span>${icon('down', 14)}</button><div class="user-menu" id="user-menu" role="menu" hidden><div class="user-menu__header">${userAvatar(state.user, 'lg')}<div><strong>${escapeHtml(state.user.displayName || state.user.username)}</strong><span>@${escapeHtml(state.user.username)} · ${escapeHtml(state.user.regionScope === '*' ? '全部区域' : state.user.regionScope || '')}</span></div></div><button id="user-theme" role="menuitem">${icon('moon', 17)}切换明暗主题</button><button id="feedback" role="menuitem">${icon('like', 17)}意见反馈</button><button id="logout" role="menuitem">${icon('logout', 17)}退出登录</button></div></div></header><main class="main-content" id="main-content" tabindex="-1"></main></div></div>`;
  app.querySelector('#theme-toggle').addEventListener('click', toggleTheme);
  app.querySelector('#user-theme').addEventListener('click', toggleTheme);
  app.querySelector('#feedback').addEventListener('click', openFeedback);
  if (!can(state, 'system.feedback')) app.querySelector('#feedback').hidden = true;
  app.querySelector('#logout').addEventListener('click', logout);
  app.querySelector('#command-trigger').addEventListener('click', openCommandPalette);
  app.querySelector('#mobile-menu').addEventListener('click', () => toggleMobileMenu(true));
  app.querySelector('#sidebar-close').addEventListener('click', () => toggleMobileMenu(false));
  app.querySelector('#sidebar-backdrop').addEventListener('click', () => toggleMobileMenu(false));
  app.querySelectorAll('.nav-link').forEach((link) => link.addEventListener('click', () => toggleMobileMenu(false)));
  const trigger = app.querySelector('#user-trigger');
  const menu = app.querySelector('#user-menu');
  trigger.addEventListener('click', () => {
    menu.hidden = !menu.hidden;
    trigger.setAttribute('aria-expanded', String(!menu.hidden));
  });
}

async function navigate() {
  if (!state.user) return;
  const route = currentRoute();
  if (!visibleItems(routes, state).some((item) => item.path === route.path)) {
    const fallback = visibleItems(routes, state)[0];
    toast('当前权限策略未允许访问该页面', 'warning');
    if (fallback && fallback.path !== route.path) window.location.hash = `#/${fallback.path}`;
    else {
      const main = app.querySelector('#main-content');
      if (main) main.innerHTML = '<div class="empty-state"><h2>暂无可用页面</h2><p>请联系管理员为你的角色分配资源查看权限。</p></div>';
    }
    return;
  }
  const navigationId = ++state.navigationId;
  state.route = route.path;
  document.title = `${route.label} · Data Agent Max`;
  app.querySelectorAll('[data-route]').forEach((link) => {
    const active = link.dataset.route === route.path;
    link.classList.toggle('is-active', active);
    if (active) link.setAttribute('aria-current', 'page'); else link.removeAttribute('aria-current');
  });
  const title = app.querySelector('#topbar-page');
  const description = app.querySelector('#topbar-description');
  if (title) title.textContent = route.label;
  if (description) description.textContent = route.description;
  const main = app.querySelector('#main-content');
  if (!main) return;
  const viewRoot = document.createElement('div');
  viewRoot.className = 'view-root';
  viewRoot.dataset.view = route.path;
  main.replaceChildren(viewRoot);
  viewRoot.innerHTML = skeletonPage(4);
  try {
    if (navigationId === state.navigationId) await route.render({ root: viewRoot, api, state, refreshPermissions, navigate: (path) => { window.location.hash = `#/${path}`; } });
  } catch (error) {
    if (navigationId === state.navigationId && viewRoot.isConnected) {
      viewRoot.innerHTML = `<div class="error-state" role="alert"><h3>页面加载失败</h3><p>${escapeHtml(error.message)}</p><button class="btn btn--secondary" id="view-retry">重新加载</button></div>`;
      viewRoot.querySelector('#view-retry').addEventListener('click', navigate);
    }
  }
}

function toggleMobileMenu(open) {
  const sidebar = app.querySelector('#sidebar');
  const backdrop = app.querySelector('#sidebar-backdrop');
  const trigger = app.querySelector('#mobile-menu');
  sidebar?.classList.toggle('is-open', open);
  backdrop?.classList.toggle('is-open', open);
  trigger?.setAttribute('aria-expanded', String(open));
  document.body.classList.toggle('nav-open', open);
  if (open) sidebar?.querySelector('.nav-link')?.focus();
  else if (trigger && document.activeElement?.closest('.sidebar')) trigger.focus();
}

function toggleTheme() {
  const dark = document.documentElement.dataset.theme !== 'dark';
  document.documentElement.dataset.theme = dark ? 'dark' : 'light';
  try { localStorage.setItem('max-theme', dark ? 'dark' : 'light'); } catch (_) { /* storage unavailable */ }
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', dark ? '#0d1524' : '#0b1f3a');
  app.querySelectorAll('#theme-toggle, #login-theme').forEach((button) => { button.innerHTML = icon(dark ? 'sun' : 'moon', 18); });
}

async function logout() {
  try { await api.post('/auth/logout', {}); }
  catch (error) { if (error.status !== 401) toast(error.message, 'warning'); }
  finally { window.location.hash = ''; showLogin('已安全退出登录'); }
}

function openFeedback() {
  app.querySelector('#user-menu').hidden = true;
  openModal({
    title: '意见反馈', description: '你的评价会持久化保存，用于改进数据智能体验。', submitText: '提交反馈',
    content: `<div class="form-stack">${field('feature', '反馈功能', { options: [{ value: 'overview', label: '经营概览' }, { value: 'chat', label: '智能问数' }, { value: 'sql', label: 'SQL 工作台' }, { value: 'dashboards', label: '可视化看板' }, { value: 'reports', label: '报告中心' }, { value: 'other', label: '其他功能' }], value: state.route || 'other', required: true })}${field('rating', '总体评分', { options: [{ value: 5, label: '5 分 · 非常满意' }, { value: 4, label: '4 分 · 满意' }, { value: 3, label: '3 分 · 一般' }, { value: 2, label: '2 分 · 待改进' }, { value: 1, label: '1 分 · 不满意' }], value: 5, required: true })}${field('comment', '意见与建议', { type: 'textarea', rows: 6, required: true, placeholder: '请描述你的使用体验、遇到的问题或希望改进的功能' })}</div>`,
    onSubmit: async (data, _form, close) => {
      const values = Object.fromEntries(data.entries());
      values.rating = Number(values.rating);
      await api.post('/feedback', values);
      close(); toast('反馈已提交，感谢你的建议');
    },
  });
}

function openCommandPalette() {
  if (!state.user || document.querySelector('.command-dialog')) return;
  const available = visibleItems(routes, state);
  const dialog = document.createElement('dialog');
  dialog.className = 'command-dialog';
  dialog.setAttribute('aria-label', '全局搜索和命令面板');
  dialog.innerHTML = `<div class="command-search">${icon('search', 20)}<input id="command-input" type="search" autocomplete="off" placeholder="搜索页面或输入命令…" aria-label="搜索命令"><kbd>ESC</kbd></div><div class="command-results" id="command-results"></div><div class="command-footer"><span><kbd>↑</kbd> <kbd>↓</kbd> 选择</span><span><kbd>Enter</kbd> 打开</span><span>支持中文名称、英文路径与功能描述搜索</span></div>`;
  document.body.append(dialog);
  const input = dialog.querySelector('#command-input');
  const results = dialog.querySelector('#command-results');
  let filtered = [];
  let selected = 0;
  const commands = [
    ...available.map((route) => ({ type: '页面', label: route.label, description: route.description, icon: route.icon, keywords: `${route.path} ${route.description}`, action: () => { window.location.hash = `#/${route.path}`; } })),
    { type: '命令', label: '切换明暗主题', description: '切换界面外观', icon: 'moon', keywords: 'theme dark light 主题 暗色', action: toggleTheme },
    ...(can(state, 'chat.create') ? [{ type: '命令', label: '新建智能问数', description: '打开问数并开始新对话', icon: 'plus', keywords: 'chat new 问数 新建', action: () => { window.location.hash = '#/chat'; } }] : []),
    ...(can(state, 'system.feedback') ? [{ type: '命令', label: '提交意见反馈', description: '评价功能并提出建议', icon: 'like', keywords: 'feedback 反馈 建议', action: openFeedback }] : []),
    { type: '命令', label: '退出登录', description: '结束当前安全会话', icon: 'logout', keywords: 'logout 退出', action: logout },
  ];
  function renderCommands() {
    const query = input.value.trim().toLowerCase();
    filtered = commands.filter((command) => `${command.label} ${command.keywords}`.toLowerCase().includes(query));
    selected = Math.min(selected, Math.max(0, filtered.length - 1));
    results.innerHTML = filtered.length ? filtered.map((command, index) => `${index === 0 || filtered[index - 1].type !== command.type ? `<div class="command-group">${command.type}</div>` : ''}<button class="command-item ${index === selected ? 'is-selected' : ''}" data-command-index="${index}">${icon(command.icon, 18)}<strong>${command.label}</strong><span>${command.description}</span></button>`).join('') : '<div class="empty-state"><p>没有匹配的页面或命令</p></div>';
  }
  function execute(index) {
    const command = filtered[index];
    if (!command) return;
    dialog.close(); command.action();
  }
  input.addEventListener('input', () => { selected = 0; renderCommands(); });
  input.addEventListener('keydown', (event) => {
    if (event.key === 'ArrowDown') { event.preventDefault(); selected = (selected + 1) % Math.max(filtered.length, 1); renderCommands(); }
    if (event.key === 'ArrowUp') { event.preventDefault(); selected = (selected - 1 + Math.max(filtered.length, 1)) % Math.max(filtered.length, 1); renderCommands(); }
    if (event.key === 'Enter') { event.preventDefault(); execute(selected); }
  });
  results.addEventListener('click', (event) => {
    const button = event.target.closest('[data-command-index]');
    if (button) execute(Number(button.dataset.commandIndex));
  });
  dialog.addEventListener('close', () => dialog.remove(), { once: true });
  dialog.addEventListener('click', (event) => { if (event.target === dialog) dialog.close(); });
  renderCommands(); dialog.showModal(); input.focus();
}

document.addEventListener('keydown', (event) => {
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'k') {
    event.preventDefault(); openCommandPalette();
  }
  if (event.key === 'Escape' && app.querySelector('.sidebar.is-open')) toggleMobileMenu(false);
});
document.addEventListener('click', (event) => {
  const menu = app.querySelector('#user-menu');
  const trigger = app.querySelector('#user-trigger');
  if (menu && !menu.hidden && !event.target.closest('.topbar-user')) {
    menu.hidden = true;
    trigger?.setAttribute('aria-expanded', 'false');
  }
});
window.addEventListener('hashchange', navigate);

async function boot() {
  try {
    const result = await api.get('/auth/me');
    state.user = result.user;
    api.setCsrf(result.csrfToken);
    await loadPermissions();
    if (!window.location.hash) window.location.hash = '#/overview';
    renderShell();
    await navigate();
    if (state.permissionError) toast('动态权限暂不可用，当前使用兼容角色权限；请检查服务版本', 'warning', 6000);
  } catch (error) {
    showLogin(error.status === 401 ? '' : '暂时无法验证登录状态，请尝试重新登录');
  }
}

boot();
