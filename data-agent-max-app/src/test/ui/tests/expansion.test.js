import test from 'node:test';
import assert from 'node:assert/strict';
import { can, permissionParts, policyAllows, visibleItems } from '../../../main/resources/static/js/core/permissions.js';
import { changedPolicies, extractRolePolicies, normalizePolicyCatalog, POLICY_ROLES } from '../../../main/resources/static/js/views/policies.js';
import { buildLineageLayout, normalizeHiveTable, normalizeImpactPaths } from '../../../main/resources/static/js/views/hive.js';
import { buildRuleExpression, templateParameters } from '../../../main/resources/static/js/views/governance.js';
import { datasourceProtocol } from '../../../main/resources/static/js/views/datasources.js';
import { MODEL_PRESETS, modelProtocolHelp } from '../../../main/resources/static/js/views/models.js';
import { ROLE_LABELS } from '../../../main/resources/static/js/core/utils.js';

test('mine policies override role constants for routes and actions', () => {
  const mine = { role: 'VIEWER', policies: [{ resource: 'users', action: 'view', allowed: true }, { resource: 'users', action: 'delete', allowed: false }] };
  const routes = [{ path: 'overview', minRole: 'VIEWER' }, { path: 'users', minRole: 'ADMIN' }];
  assert.deepEqual(visibleItems(routes, mine).map((route) => route.path), ['users']);
  assert.equal(can(mine, 'users.delete'), false);
  assert.equal(can({ role: 'ADMIN', policies: [] }, 'users.view'), false, 'role name alone must not grant access');
  assert.equal(can({ role: 'VIEWER', isAdmin: true, policies: [] }, 'users.delete'), true);
});

test('policy matching is case-insensitive, explicit and last-upsert wins', () => {
  const policies = [{ resource: 'HIVE', action: 'EDIT', allowed: false }, { resource: 'hive', action: 'edit', allowed: true }];
  assert.equal(policyAllows(policies, 'hive', 'edit'), true);
  assert.equal(policyAllows(policies, 'hive', 'delete'), false);
  assert.equal(policyAllows(null, 'hive', 'edit'), undefined);
  assert.deepEqual(permissionParts('metric.edit'), ['metrics', 'edit']);
  assert.deepEqual(permissionParts('governance.evaluate'), ['governance', 'evaluate']);
});

test('all five roles have Chinese labels and policy role tabs', () => {
  assert.deepEqual([...POLICY_ROLES], ['ADMIN', 'DATA_ENGINEER', 'DATA_STEWARD', 'ANALYST', 'VIEWER']);
  assert.equal(ROLE_LABELS.DATA_ENGINEER, '数据工程师');
  assert.equal(ROLE_LABELS.DATA_STEWARD, '数据治理员');
});

test('permission catalog accepts object resources and keyed role policies', () => {
  const catalog = normalizePolicyCatalog({
    resources: [{ resource: 'hive', label: 'Hive 资产' }], actions: [{ action: 'view' }, { action: 'edit' }],
    policies: { ANALYST: [{ resource: 'hive', action: 'edit', allowed: true }] },
  }, 'ANALYST');
  assert.equal(catalog.resources[0].label, 'Hive 资产');
  assert.equal(catalog.policies.length, 1);
  assert.equal(extractRolePolicies({ matrix: [] }, 'ADMIN').length, 0);
  const original = new Map([['hive.view', true], ['hive.edit', false]]);
  const draft = new Map([['hive.view', true], ['hive.edit', true]]);
  assert.deepEqual(changedPolicies(catalog.resources, catalog.actions, original, draft), [{ resource: 'hive', action: 'edit', allowed: true }]);
});

test('Hive table aliases and directional lineage layout tolerate optional fields', () => {
  const table = normalizeHiveTable({ tableId: 7, database: 'dwd', name: 'orders', humanDescription: '订单事实' });
  assert.equal(table.id, 7);
  assert.equal(table.tableName, 'orders');
  assert.equal(table.description, '订单事实');
  const lineage = {
    nodes: [{ id: 1, databaseName: 'dwd', tableName: 'orders' }, { id: 2, databaseName: 'ads', tableName: 'revenue' }],
    edges: [{ id: 9, sourceDatabase: 'dwd', sourceTable: 'orders', targetDatabase: 'ads', targetTable: 'revenue', transformType: 'AGGREGATE' }],
  };
  const downstream = buildLineageLayout(lineage, 'DOWNSTREAM');
  const upstream = buildLineageLayout(lineage, 'UPSTREAM');
  assert.equal(downstream.edges[0].source.tableName, 'orders');
  assert.equal(upstream.edges[0].source.tableName, 'revenue');
  assert.equal(downstream.edges[0].label, 'AGGREGATE');
  assert.deepEqual(normalizeImpactPaths({ paths: [[{ tableName: 'orders' }, { tableName: 'revenue' }]] }).length, 1);
  assert.deepEqual(normalizeImpactPaths(['dwd.orders', 'ads.revenue']), [['dwd.orders', 'ads.revenue']]);
});

test('governance expressions use safe plain-text template parameters', () => {
  assert.equal(buildRuleExpression('NULL_RATIO', 'customer_id'), 'column=customer_id');
  assert.equal(buildRuleExpression('DUPLICATE_KEY', 'order_no'), 'column=order_no');
  assert.equal(buildRuleExpression('NEGATIVE_AMOUNT', 'net_amount'), 'column=net_amount');
  assert.equal(buildRuleExpression('FRESHNESS', 'order_date', 720), 'column=order_date&maxHours=720');
  assert.equal(buildRuleExpression('ROW_COUNT', '', 1), 'minRows=1');
  assert.equal(buildRuleExpression('ROW_COUNT', 'ignored', ''), 'minRows=1');
  assert.throws(() => buildRuleExpression('NULL_RATIO', 'id;DROP TABLE orders'), /模板列名/);
  assert.deepEqual(templateParameters('column=order_date&maxHours=720'), { column: 'order_date', maxHours: '720' });
  assert.deepEqual(templateParameters('{"columnName":"order_id"}'), { columnName: 'order_id' });
});

test('Hive and model protocol hints describe real endpoints without secrets', () => {
  assert.equal(datasourceProtocol('HIVE').placeholder, 'jdbc:hive2://host:10000/database');
  assert.match(datasourceProtocol('HIVE').hint, /CDH6/);
  assert.match(modelProtocolHelp('OPENAI'), /chat\/completions/);
  assert.match(modelProtocolHelp('ANTHROPIC'), /v1\/messages/);
  assert.match(modelProtocolHelp('ANTHROPIC'), /2023-06-01/);
  assert.ok(MODEL_PRESETS.some((preset) => preset.protocol === 'ANTHROPIC' && preset.model === 'k3-pro'));
  assert.ok(MODEL_PRESETS.some((preset) => preset.protocol === 'OPENAI' && preset.baseUrl.includes('moonshot')));
});
