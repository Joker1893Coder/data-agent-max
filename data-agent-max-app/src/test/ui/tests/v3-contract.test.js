import test from 'node:test';
import assert from 'node:assert/strict';
import { can } from '../../../main/resources/static/js/core/permissions.js';
import { normalizePolicyCatalog } from '../../../main/resources/static/js/views/policies.js';
import { dryRunLabel } from '../../../main/resources/static/js/views/clusters.js';
import { normalizePage } from '../../../main/resources/static/js/core/pagination.js';

test('V5 fallback permission catalog contains 29 resources by 14 actions', () => {
  const catalog = normalizePolicyCatalog();
  assert.equal(catalog.resources.length, 29);
  assert.equal(catalog.actions.length, 14);
  assert.equal(catalog.resources.length * catalog.actions.length, 406);
  assert.ok(catalog.resources.some((resource) => resource.name === 'clusters'));
  for (const resource of ['agent', 'semantic', 'fusion', 'deliverables', 'skills', 'traces', 'domains', 'cluster_ops', 'assets', 'modeling', 'orchestration', 'ai_scenarios']) {
    assert.ok(catalog.resources.some((item) => item.name === resource), resource);
  }
});

test('cluster fallback permissions match role contract and ADMIN is immutable all', () => {
  assert.equal(can('ADMIN', 'clusters.manage'), true);
  assert.equal(can('ADMIN', 'clusters.delete'), true);
  assert.equal(can('DATA_ENGINEER', 'clusters.view'), true);
  assert.equal(can('DATA_ENGINEER', 'clusters.sync'), true);
  assert.equal(can('DATA_ENGINEER', 'clusters.manage'), false);
  assert.equal(can('DATA_STEWARD', 'clusters.view'), true);
  assert.equal(can('DATA_STEWARD', 'clusters.sync'), false);
  assert.equal(can('VIEWER', 'clusters.view'), true);
});

test('cluster operations always identify simulated dry-run records', () => {
  assert.match(dryRunLabel({ dryRun: true }), /DRY-RUN/);
  assert.match(dryRunLabel({ dryRun: false }), /DRY-RUN/);
  assert.doesNotMatch(dryRunLabel({}), /真实操作/);
});

test('legacy keyed wrappers and server PageResponse both keep correct page data', () => {
  const legacy = normalizePage({ clusters: Array.from({ length: 12 }, (_, id) => ({ id })) }, { page: 2, size: 10, keys: ['clusters'] });
  assert.equal(legacy.items.length, 2);
  assert.equal(legacy.total, 12);
  const server = normalizePage({ items: [{ id: 10 }], page: 2, size: 10, total: 11, totalPages: 2 });
  assert.equal(server.items[0].id, 10);
  assert.equal(server.totalPages, 2);
});
