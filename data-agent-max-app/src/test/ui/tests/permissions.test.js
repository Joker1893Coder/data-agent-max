import test from 'node:test';
import assert from 'node:assert/strict';
import { can, hasRole, normalizeRole, permissionState, visibleItems } from '../../../main/resources/static/js/core/permissions.js';

test('role hierarchy is normalized and enforced', () => {
  assert.equal(normalizeRole('admin'), 'ADMIN');
  assert.equal(normalizeRole(undefined), 'VIEWER');
  assert.equal(hasRole('ADMIN', 'VIEWER'), true);
  assert.equal(hasRole('ANALYST', 'ADMIN'), false);
  assert.equal(hasRole('unknown', 'VIEWER'), false);
});

test('viewer sees analysis but cannot mutate governed resources', () => {
  for (const action of ['sql.execute', 'metric.edit', 'knowledge.edit', 'dashboard.edit', 'report.create', 'alert.edit']) {
    assert.equal(can('VIEWER', action), false, action);
  }
  for (const action of ['metric.delete', 'knowledge.delete', 'alert.evaluate', 'datasource.manage', 'model.manage', 'user.manage', 'audit.view']) {
    assert.equal(can('ANALYST', action), false, action);
  }
  assert.equal(can('ANALYST', 'sql.execute'), true);
  assert.equal(can('ADMIN', 'user.manage'), true);
});

test('permission display state is explicit and testable', () => {
  assert.deepEqual(permissionState('VIEWER', 'metric.edit'), {
    allowed: false, hidden: true, disabled: true, title: '当前角色无此操作权限', ariaDisabled: 'true',
  });
  assert.equal(permissionState('ADMIN', 'metric.delete').allowed, true);
  assert.equal(permissionState('ADMIN', 'metric.delete').hidden, false);
});

test('navigation filtering hides admin-only routes', () => {
  const routes = [{ path: 'overview' }, { path: 'sql', minRole: 'ANALYST' }, { path: 'users', minRole: 'ADMIN' }];
  assert.deepEqual(visibleItems(routes, 'VIEWER').map((route) => route.path), ['overview']);
  assert.deepEqual(visibleItems(routes, 'ANALYST').map((route) => route.path), ['overview', 'sql']);
  assert.deepEqual(visibleItems(routes, 'ADMIN').map((route) => route.path), ['overview', 'sql', 'users']);
});
