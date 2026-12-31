const LEVEL = Object.freeze({ VIEWER: 1, ANALYST: 2, DATA_ENGINEER: 2, DATA_STEWARD: 2, ADMIN: 3 });

const ACTION_ALIASES = Object.freeze({
  'sql.snippet.save': ['sql', 'create'],
  'metric.edit': ['metrics', 'edit'], 'metric.delete': ['metrics', 'delete'],
  'knowledge.edit': ['knowledge', 'edit'], 'knowledge.delete': ['knowledge', 'delete'],
  'dashboard.edit': ['dashboards', 'edit'], 'report.create': ['reports', 'create'],
  'alert.edit': ['alerts', 'edit'], 'alert.evaluate': ['alerts', 'evaluate'],
  'datasource.manage': ['datasources', 'manage'], 'model.manage': ['models', 'manage'],
  'user.manage': ['users', 'manage'], 'audit.view': ['audit', 'view'],
});

const LEGACY_ACTIONS = Object.freeze({
  'sql.execute': 'ANALYST', 'sql.create': 'ANALYST', 'sql.delete': 'ANALYST', 'sql.snippet.save': 'ANALYST',
  'metric.edit': 'ANALYST', 'metric.delete': 'ADMIN',
  'knowledge.edit': 'ANALYST', 'knowledge.delete': 'ADMIN',
  'dashboard.edit': 'ANALYST', 'report.create': 'ANALYST',
  'alert.edit': 'ANALYST', 'alert.evaluate': 'ADMIN',
  'datasource.manage': 'ADMIN', 'model.manage': 'ADMIN', 'user.manage': 'ADMIN', 'audit.view': 'ADMIN',
  'metrics.create': 'ANALYST', 'metrics.edit': 'ANALYST', 'metrics.delete': 'ADMIN',
  'knowledge.create': 'ANALYST', 'knowledge.edit': 'ANALYST', 'knowledge.delete': 'ADMIN',
  'dashboards.create': 'ANALYST', 'dashboards.edit': 'ANALYST', 'dashboards.delete': 'ANALYST',
  'reports.create': 'ANALYST',
  'alerts.create': 'ANALYST', 'alerts.edit': 'ANALYST', 'alerts.evaluate': 'ADMIN',
  'hive.create': 'ANALYST', 'hive.edit': 'ANALYST', 'hive.delete': 'ANALYST', 'hive.explain': 'ANALYST', 'hive.sync': 'ADMIN',
  'governance.create': 'ANALYST', 'governance.edit': 'ANALYST', 'governance.delete': 'ANALYST', 'governance.evaluate': 'ANALYST',
});

const ADMIN_RESOURCES = new Set(['datasources', 'models', 'users', 'audit', 'permissions']);

// Offline fallback mirrors the V4/V5 server catalog. Explicit mine policies always
// take precedence; ADMIN remains allowed for every resource and action.
const V4_DEFAULTS = Object.freeze({
  agent: Object.freeze({ ANALYST: 'view execute create', VIEWER: 'view execute', DATA_ENGINEER: 'view execute create', DATA_STEWARD: 'view' }),
  semantic: Object.freeze({ ANALYST: 'view execute create edit', VIEWER: 'view execute', DATA_ENGINEER: 'view execute', DATA_STEWARD: 'view create edit' }),
  fusion: Object.freeze({ ANALYST: 'view execute create', VIEWER: 'view execute', DATA_ENGINEER: 'view execute create edit delete', DATA_STEWARD: 'view' }),
  deliverables: Object.freeze({ ANALYST: 'view execute create download', VIEWER: 'view execute download', DATA_ENGINEER: 'view execute download', DATA_STEWARD: 'view' }),
  skills: Object.freeze({ ANALYST: 'view execute create edit delete test', VIEWER: 'view', DATA_ENGINEER: 'view execute create edit test', DATA_STEWARD: 'view' }),
  traces: Object.freeze({ ANALYST: 'view export', VIEWER: 'view', DATA_ENGINEER: 'view export', DATA_STEWARD: 'view' }),
  domains: Object.freeze({ ANALYST: 'view create edit', VIEWER: 'view', DATA_ENGINEER: 'view', DATA_STEWARD: 'view create edit delete' }),
});

const V5_DEFAULTS = Object.freeze({
  cluster_ops: Object.freeze({
    ANALYST: 'view download', VIEWER: 'view download', DATA_STEWARD: 'view download',
    DATA_ENGINEER: 'view execute create edit manage sync test download evaluate',
  }),
  assets: Object.freeze({
    ANALYST: 'view create edit', VIEWER: 'view download',
    DATA_ENGINEER: 'view execute create edit delete download evaluate',
    DATA_STEWARD: 'view create edit evaluate manage download',
  }),
  modeling: Object.freeze({
    ANALYST: 'view execute create edit', VIEWER: 'view download',
    DATA_ENGINEER: 'view execute create edit delete download evaluate',
    DATA_STEWARD: 'view create edit execute download',
  }),
  orchestration: Object.freeze({
    ANALYST: 'view execute create edit', VIEWER: 'view download', DATA_STEWARD: 'view download',
    DATA_ENGINEER: 'view execute create edit delete manage sync test activate',
  }),
  ai_scenarios: Object.freeze({
    ANALYST: 'view execute create edit', VIEWER: 'view execute', DATA_STEWARD: 'view execute',
    DATA_ENGINEER: 'view execute evaluate',
  }),
});

export function normalizeRole(role) {
  return String(role || 'VIEWER').toUpperCase();
}

export function hasRole(role, minimum = 'VIEWER') {
  return (LEVEL[normalizeRole(role)] || 0) >= (LEVEL[normalizeRole(minimum)] || 1);
}

function subjectDetails(subject, explicitPolicies) {
  if (typeof subject === 'string' || subject === undefined || subject === null) {
    return { role: normalizeRole(subject), policies: explicitPolicies, isAdmin: false };
  }
  const mine = subject.permissions || subject.mine || subject.user?.permissions;
  return {
    role: normalizeRole(subject.role || subject.user?.role),
    policies: explicitPolicies ?? subject.policies ?? mine?.policies ?? subject.user?.policies,
    isAdmin: Boolean(subject.isAdmin ?? mine?.isAdmin ?? subject.user?.isAdmin),
  };
}

export function permissionParts(permission) {
  const alias = ACTION_ALIASES[permission];
  if (alias) return alias;
  const value = String(permission || '');
  const separator = value.lastIndexOf('.');
  return separator > 0 ? [value.slice(0, separator), value.slice(separator + 1)] : [value, 'view'];
}

export function policyAllows(policies, resource, action) {
  if (!Array.isArray(policies)) return undefined;
  const expectedResource = String(resource || '').toLowerCase();
  const expectedAction = String(action || 'view').toLowerCase();
  const matches = policies.filter((policy) => String(policy?.resource || '').toLowerCase() === expectedResource
    && String(policy?.action || '').toLowerCase() === expectedAction);
  // Most recent entries win, which also makes partially upserted responses safe.
  return matches.length ? matches.at(-1)?.allowed === true : false;
}

export function can(subject, action, explicitPolicies) {
  const { role, policies, isAdmin } = subjectDetails(subject, explicitPolicies);
  if (isAdmin) return true;
  const [resource, operation] = permissionParts(action);
  if (Array.isArray(policies)) return policyAllows(policies, resource, operation) === true;
  if (resource === 'clusters') {
    if (role === 'ADMIN' || operation === 'view') return true;
    return role === 'DATA_ENGINEER' && operation === 'sync';
  }
  if (V4_DEFAULTS[resource]) {
    if (role === 'ADMIN') return true;
    return (V4_DEFAULTS[resource][role] || '').split(' ').includes(operation);
  }
  if (V5_DEFAULTS[resource]) {
    if (role === 'ADMIN') return true;
    return (V5_DEFAULTS[resource][role] || '').split(' ').includes(operation);
  }
  const legacyKey = ACTION_ALIASES[action] ? action : `${resource}.${operation}`;
  if (LEGACY_ACTIONS[legacyKey]) return hasRole(role, LEGACY_ACTIONS[legacyKey]);
  if (operation !== 'view') {
    if (ADMIN_RESOURCES.has(resource)) return hasRole(role, 'ADMIN');
    return true;
  }
  if (resource === 'sql') return hasRole(role, 'ANALYST');
  if (ADMIN_RESOURCES.has(resource)) return hasRole(role, 'ADMIN');
  return hasRole(role, 'VIEWER');
}

export function permissionState(subject, action, policies) {
  const allowed = can(subject, action, policies);
  return {
    allowed,
    hidden: !allowed,
    disabled: !allowed,
    title: allowed ? '' : '当前角色无此操作权限',
    ariaDisabled: String(!allowed),
  };
}

export function visibleItems(items, subject, policies) {
  const details = subjectDetails(subject, policies);
  if (Array.isArray(details.policies) || details.isAdmin) {
    return items.filter((item) => can(subject, item.permission || `${item.resource || item.path}.view`, policies));
  }
  return items.filter((item) => !item.minRole || hasRole(details.role, item.minRole));
}
