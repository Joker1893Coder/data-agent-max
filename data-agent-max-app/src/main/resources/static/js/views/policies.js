import { badge, bindRetry, confirmDialog, emptyState, pageHeader, skeletonPage, toast } from '../core/components.js?v=5.0.0';
import { icon } from '../core/icons.js?v=5.0.0';
import { can, policyAllows } from '../core/permissions.js?v=5.0.0';
import { escapeHtml, ROLE_LABELS } from '../core/utils.js?v=5.0.0';

export const POLICY_ROLES = Object.freeze(['ADMIN', 'DATA_ENGINEER', 'DATA_STEWARD', 'ANALYST', 'VIEWER']);
const RESOURCE_LABELS = Object.freeze({
  overview: '经营概览', chat: '智能问数', sql: 'SQL 工作台', metrics: '语义指标', knowledge: '知识库',
  dashboards: '可视化看板', hive: 'Hive 表与血缘', governance: '数据治理', reports: '报告中心', alerts: '告警中心',
  datasources: '数据源', clusters: '集群管理', models: '模型中心', users: '用户权限', permissions: '权限策略', audit: '审计追踪', system: '系统状态',
  agent: '自主分析 Agent', semantic: '语义视图', fusion: '跨源融合与 RAG', deliverables: '分析交付中心',
  skills: '技能自动化', traces: '执行轨迹与证据', domains: '业务域与知识隔离',
  cluster_ops: '集群专业运维', assets: '统一资产 360', modeling: '数仓建模',
  orchestration: '任务编排与血缘', ai_scenarios: 'AI 分析场景',
});
const ACTION_LABELS = Object.freeze({
  view: '查看', execute: '执行', create: '创建', edit: '编辑', delete: '删除', test: '测试', activate: '激活',
  evaluate: '评估', download: '下载', manage: '管理', sync: '同步', explain: '解读', feedback: '反馈', export: '导出',
});
const DEFAULT_RESOURCES = Object.freeze(Object.keys(RESOURCE_LABELS));
const DEFAULT_ACTIONS = Object.freeze(Object.keys(ACTION_LABELS));

function namedItems(value, labels, fallback) {
  const source = Array.isArray(value) && value.length ? value : fallback;
  return source.map((item) => {
    const name = String(typeof item === 'object' ? item.resource || item.action || item.key || item.name || item.code : item);
    return { name, label: String(typeof item === 'object' ? item.label || item.displayName || labels[name] || name : labels[name] || name) };
  }).filter((item) => item.name);
}

export function extractRolePolicies(payload, role) {
  if (Array.isArray(payload?.policies)) return payload.policies;
  if (Array.isArray(payload?.matrix)) return payload.matrix;
  if (Array.isArray(payload?.defaults)) return payload.defaults;
  if (Array.isArray(payload?.items)) return payload.items;
  const keyed = payload?.policies?.[role] || payload?.matrix?.[role] || payload?.defaults?.[role];
  return Array.isArray(keyed) ? keyed : [];
}

export function normalizePolicyCatalog(payload = {}, role = '') {
  return {
    resources: namedItems(payload.resources || payload.resourceCatalog, RESOURCE_LABELS, DEFAULT_RESOURCES),
    actions: namedItems(payload.actions || payload.actionCatalog, ACTION_LABELS, DEFAULT_ACTIONS),
    policies: extractRolePolicies(payload, role),
  };
}

export function changedPolicies(resources, actions, original, draft) {
  const changes = [];
  for (const resource of resources) {
    for (const action of actions) {
      const key = `${resource.name}.${action.name}`;
      if (Boolean(original.get(key)) !== Boolean(draft.get(key))) {
        changes.push({ resource: resource.name, action: action.name, allowed: Boolean(draft.get(key)) });
      }
    }
  }
  return changes;
}

export async function renderPolicies(ctx) {
  const { root, api, state, refreshPermissions } = ctx;
  let catalog = null;
  let matrix = null;
  let mine = state.permissions;
  let selectedRole = 'ANALYST';
  let original = new Map();
  let draft = new Map();
  let loadingRole = false;
  const manageable = can(state, 'permissions.manage');
  root.innerHTML = skeletonPage(4);

  async function load() {
    try {
      const [catalogResult, mineResult] = await Promise.all([
        api.get('/permissions/catalog'), api.get('/permissions/mine'),
      ]);
      catalog = catalogResult || {};
      mine = mineResult || { role: state.user.role, policies: [] };
      state.permissions = mine;
      state.permissionError = '';
      selectedRole = catalog.role && catalog.role !== 'ADMIN' ? catalog.role : 'ANALYST';
      await loadRole(selectedRole, false);
    } catch (error) { bindRetry(root, error, load); }
  }

  async function loadRole(role, redraw = true) {
    if (loadingRole) return;
    loadingRole = true;
    selectedRole = role;
    if (redraw) {
      root.querySelector('#policy-matrix').innerHTML = '<div class="skeleton skeleton-panel"></div>';
      root.querySelectorAll('[data-policy-role]').forEach((button) => {
        button.classList.toggle('is-active', button.dataset.policyRole === role);
        button.setAttribute('aria-pressed', String(button.dataset.policyRole === role));
      });
    }
    try {
      matrix = await api.get('/permissions/matrix', { role });
      const normalized = normalizePolicyCatalog({ ...catalog, ...matrix }, role);
      original = new Map();
      draft = new Map();
      for (const resource of normalized.resources) {
        for (const action of normalized.actions) {
          const allowed = role === 'ADMIN' || policyAllows(normalized.policies, resource.name, action.name) === true;
          original.set(`${resource.name}.${action.name}`, allowed);
          draft.set(`${resource.name}.${action.name}`, allowed);
        }
      }
      render();
    } catch (error) {
      if (redraw) root.querySelector('#policy-matrix').innerHTML = `<div class="error-state" role="alert"><p>${escapeHtml(error.message)}</p><button class="btn btn--secondary" id="retry-policy-role">重试</button></div>`;
      else bindRetry(root, error, load);
      root.querySelector('#retry-policy-role')?.addEventListener('click', () => loadRole(role));
    } finally { loadingRole = false; }
  }

  function normalized() {
    return normalizePolicyCatalog({ ...catalog, ...matrix }, selectedRole);
  }

  function render() {
    const { resources, actions } = normalized();
    const adminLocked = selectedRole === 'ADMIN';
    root.innerHTML = `${pageHeader('权限策略', '按角色配置资源与动作权限。导航、命令和操作按钮均实时使用当前用户 mine 策略，服务端仍是最终权限边界。', `<button class="btn btn--ghost" id="reset-policies" ${adminLocked || !manageable ? 'disabled' : ''}>${icon('refresh', 16)}恢复默认</button><button class="btn btn--primary" id="save-policies" ${adminLocked || !manageable ? 'disabled' : ''}>${icon('save', 16)}保存策略</button>`, 'DYNAMIC ACCESS CONTROL')}
      ${state.permissionError ? `<div class="notice notice--warning" role="status">${icon('alert', 17)}动态权限接口曾加载失败，当前显示最近一次成功结果：${escapeHtml(state.permissionError)}</div>` : ''}
      <div class="policy-role-bar"><div><strong>选择角色</strong><span>五类角色共享同一动作目录，管理员策略不可修改</span></div><div class="policy-roles" role="group" aria-label="切换权限角色">${POLICY_ROLES.map((role) => `<button class="policy-role ${role === selectedRole ? 'is-active' : ''}" data-policy-role="${role}" aria-pressed="${role === selectedRole}">${escapeHtml(ROLE_LABELS[role] || role)}${role === 'ADMIN' ? '<small>只读</small>' : ''}</button>`).join('')}</div></div>
      <div class="policy-layout"><section class="panel policy-matrix-panel"><div class="panel__header"><div><h2>${escapeHtml(ROLE_LABELS[selectedRole] || selectedRole)} · 资源 / 动作矩阵</h2><p>${resources.length} 类资源 · ${actions.length} 种动作${adminLocked ? ' · ADMIN 始终拥有全部权限' : ''}</p></div>${badge(adminLocked ? '系统保护' : '可编辑', adminLocked ? 'neutral' : 'brand')}</div><div id="policy-matrix">${renderMatrix(resources, actions, adminLocked)}</div><div class="policy-dirty" id="policy-dirty" aria-live="polite">${dirtyText()}</div></section>
      <aside class="panel mine-panel"><div class="panel__header"><div><h2>当前用户权限</h2><p>GET /permissions/mine</p></div>${icon('permission', 20)}</div><div class="panel__body"><div class="mine-identity"><span class="mine-identity__icon">${icon('users', 21)}</span><div><strong>${escapeHtml(state.user.displayName || state.user.username)}</strong><span>${escapeHtml(ROLE_LABELS[mine?.role || state.user.role] || mine?.role || state.user.role)}</span></div>${mine?.isAdmin ? badge('管理员', 'brand') : ''}</div><p class="text-secondary">以下策略会在登录及保存后刷新，页面访问和按钮展示不依赖角色静态常量。</p><div class="mine-policy-list">${renderMine()}</div></div></aside></div>`;
    root.querySelectorAll('[data-policy-role]').forEach((button) => button.addEventListener('click', () => {
      if (button.dataset.policyRole !== selectedRole) loadRole(button.dataset.policyRole);
    }));
    root.querySelectorAll('[data-policy-check]').forEach((input) => input.addEventListener('change', () => {
      draft.set(input.dataset.policyCheck, input.checked);
      updateDirty();
    }));
    root.querySelector('#save-policies')?.addEventListener('click', save);
    root.querySelector('#reset-policies')?.addEventListener('click', reset);
  }

  function renderMatrix(resources, actions, adminLocked) {
    if (!resources.length || !actions.length) return emptyState('权限目录为空', '服务端尚未返回可配置的资源和动作');
    return `<div class="table-scroll policy-table-scroll"><table class="data-table policy-table"><caption class="sr-only">${escapeHtml(ROLE_LABELS[selectedRole])}资源动作权限矩阵</caption><thead><tr><th scope="col" class="policy-resource-heading">资源</th>${actions.map((action) => `<th scope="col"><span title="${escapeHtml(action.name)}">${escapeHtml(action.label)}</span></th>`).join('')}</tr></thead><tbody>${resources.map((resource) => `<tr><th scope="row"><span>${escapeHtml(resource.label)}</span><code>${escapeHtml(resource.name)}</code></th>${actions.map((action) => {
      const key = `${resource.name}.${action.name}`;
      const checked = draft.get(key) === true;
      return `<td><label class="matrix-check" title="${escapeHtml(`${resource.label} · ${action.label}`)}"><input type="checkbox" data-policy-check="${escapeHtml(key)}" aria-label="${escapeHtml(`${resource.label}：${action.label}`)}" ${checked ? 'checked' : ''} ${adminLocked || !manageable ? 'disabled' : ''}><span aria-hidden="true">${checked ? icon('check', 13) : ''}</span></label></td>`;
    }).join('')}</tr>`).join('')}</tbody></table></div>`;
  }

  function renderMine() {
    const policies = Array.isArray(mine?.policies) ? mine.policies : [];
    if (mine?.isAdmin) return '<div class="mine-all-access">全部资源与动作均由 ADMIN 系统策略允许</div>';
    if (!policies.length) return emptyState('未返回策略明细', '当前用户可能没有已配置的资源权限');
    const grouped = policies.reduce((result, policy) => {
      const resource = String(policy.resource || 'unknown');
      result[resource] ||= [];
      result[resource].push(policy);
      return result;
    }, {});
    return Object.entries(grouped).map(([resource, entries]) => `<details class="mine-policy" ${entries.some((entry) => entry.allowed) ? 'open' : ''}><summary><span>${escapeHtml(RESOURCE_LABELS[resource] || resource)}</span>${badge(`${entries.filter((entry) => entry.allowed).length} 项允许`, entries.some((entry) => entry.allowed) ? 'brand' : 'neutral')}</summary><div class="mine-policy-actions">${entries.map((entry) => `<span class="${entry.allowed ? 'is-allowed' : 'is-denied'}">${icon(entry.allowed ? 'check' : 'close', 11)}${escapeHtml(ACTION_LABELS[entry.action] || entry.action)}</span>`).join('')}</div></details>`).join('');
  }

  function changes() {
    const { resources, actions } = normalized();
    return changedPolicies(resources, actions, original, draft);
  }

  function dirtyText() {
    const count = changes().length;
    return count ? `<span class="text-warning">${count} 项未保存更改</span><button class="link-btn" id="discard-policy-changes">放弃更改</button>` : '<span class="text-muted">所有更改均已保存</span>';
  }

  function updateDirty() {
    const dirty = root.querySelector('#policy-dirty');
    if (dirty) dirty.innerHTML = dirtyText();
    root.querySelector('#discard-policy-changes')?.addEventListener('click', () => {
      draft = new Map(original);
      render();
    });
    const saveButton = root.querySelector('#save-policies');
    if (saveButton && selectedRole !== 'ADMIN') saveButton.disabled = !manageable || changes().length === 0;
  }

  async function save() {
    const pending = changes();
    if (!pending.length) { toast('没有需要保存的权限更改', 'info'); return; }
    const button = root.querySelector('#save-policies');
    button.disabled = true;
    button.innerHTML = `<span class="spinner"></span>正在保存 0/${pending.length}`;
    try {
      for (let index = 0; index < pending.length; index += 1) {
        const change = pending[index];
        await api.put(`/permissions/${encodeURIComponent(selectedRole)}/${encodeURIComponent(change.resource)}/${encodeURIComponent(change.action)}`, { allowed: change.allowed });
        original.set(`${change.resource}.${change.action}`, change.allowed);
        button.innerHTML = `<span class="spinner"></span>正在保存 ${index + 1}/${pending.length}`;
      }
      toast(`${ROLE_LABELS[selectedRole]}的 ${pending.length} 项权限已保存`);
      if (selectedRole === String(state.user.role).toUpperCase() && refreshPermissions) await refreshPermissions();
      else { mine = await api.get('/permissions/mine'); state.permissions = mine; render(); }
    } catch (error) {
      toast(`保存中止：${error.message}。已完成的更改会保留，请核对矩阵后重试。`, 'danger', 7000);
      render();
    } finally { if (button.isConnected) { button.disabled = false; button.innerHTML = `${icon('save', 16)}保存策略`; } }
  }

  async function reset() {
    if (!await confirmDialog({ title: '恢复默认权限', message: `确定将“${ROLE_LABELS[selectedRole]}”恢复为系统默认策略吗？当前自定义配置会被覆盖。`, confirmText: '恢复默认', danger: true })) return;
    try {
      await api.post('/permissions/reset', { role: selectedRole });
      toast('已恢复默认权限');
      if (selectedRole === String(state.user.role).toUpperCase() && refreshPermissions) await refreshPermissions();
      else await loadRole(selectedRole);
    } catch (error) { toast(error.message, 'danger'); }
  }

  await load();
}
