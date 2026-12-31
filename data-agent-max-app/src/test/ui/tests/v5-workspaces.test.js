import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { can } from '../../../main/resources/static/js/core/permissions.js';
import { normalizePolicyCatalog } from '../../../main/resources/static/js/views/policies.js';
import {
  dagLayout, downstreamTaskIds, listFrom, metricGroups, metricTrendChart, modelGraphIssues,
  normalizeAssetDetail, normalizeDag, normalizeEvaluation, normalizeMetricSamples, normalizeModelProject, normalizeScenarioRun,
  operationOutcome, renderV5Labels, safeFilename,
} from '../../../main/resources/static/js/views/v5-common.js';
import { parseGoldenQuestions } from '../../../main/resources/static/js/views/ai-scenarios.js';

const here = path.dirname(fileURLToPath(import.meta.url));
const staticRoot = path.resolve(here, '../../../main/resources/static');
const view = (name) => readFileSync(path.join(staticRoot, 'js/views', `${name}.js`), 'utf8');

test('all five view modules link real ESM exports without a browser', async () => {
  const expected = { 'cluster-ops': 'renderClusterOps', assets: 'renderAssets', modeling: 'renderModeling', orchestration: 'renderOrchestration', 'ai-scenarios': 'renderAiScenarios' };
  for (const [name, exported] of Object.entries(expected)) {
    const module = await import(pathToFileURL(path.join(staticRoot, 'js/views', `${name}.js`)).href);
    assert.equal(typeof module[exported], 'function', `${name}.${exported}`);
  }
});

test('all five V5 workspaces are routed, permission-aware and use shared accessible pagination', () => {
  const app = readFileSync(path.join(staticRoot, 'js/app.js'), 'utf8');
  const routes = {
    'cluster-ops': 'cluster_ops', assets: 'assets', modeling: 'modeling', orchestration: 'orchestration', 'ai-scenarios': 'ai_scenarios',
  };
  for (const [route, resource] of Object.entries(routes)) {
    assert.match(app, new RegExp(`path: '${route}'`), route);
    const source = view(route);
    assert.match(source, /can\(state, /, `${route} mine-aware buttons`);
    assert.ok(source.includes(resource), `${route} uses ${resource} permission resource`);
    assert.match(source, /normalizePage\(/, `${route} normalization`);
    assert.match(source, /pagination\(/, `${route} shared pagination`);
    assert.match(source, /bindPagination\(/, `${route} accessible pagination binding`);
    assert.match(source, /v5-common\.js\?v=5\.0\.0/, `${route} shared V5 behavior`);
  }
  assert.match(app, /resource: 'cluster_ops'/);
  assert.match(app, /resource: 'ai_scenarios'/);
});

test('V5 views call contract endpoints and preserve links to old workspaces', () => {
  const cluster = view('cluster-ops');
  for (const endpoint of ['/cluster-ops/overview', '/collect', '/diagnose', '/inspections', '/download', '/schedule', '/recommendations/', '/cluster-ops/sources']) assert.ok(cluster.includes(endpoint), endpoint);
  const assets = view('assets');
  for (const endpoint of ['/assets/overview', '/assets/sync', '/assets/issues', '/reviews', '/subscribe']) assert.ok(assets.includes(endpoint), endpoint);
  const modeling = view('modeling');
  for (const endpoint of ['/modeling/projects', '/entities', '/relations', '/validate', '/auto-design', '/generate', '/modeling/generations/']) assert.ok(modeling.includes(endpoint), endpoint);
  const orchestration = view('orchestration');
  for (const endpoint of ['/orchestration/connections', '/orchestration/workflows', '/orchestration/tasks/', '/retry-downstream', '/runs', '/lineage', '/plan']) assert.ok(orchestration.includes(endpoint), endpoint);
  const ai = view('ai-scenarios');
  for (const endpoint of ['/ai-scenarios/capabilities', '/run', '/ai-scenarios/evaluate']) assert.ok(ai.includes(endpoint), endpoint);
  const combined = [cluster, assets, modeling, orchestration, ai].join('\n');
  for (const oldRoute of ['#/clusters', '#/governance', '#/agent', '#/skills']) assert.ok(combined.includes(oldRoute), oldRoute);
  for (const method of ['KIMBALL', 'SNOWFLAKE', 'DATA_VAULT']) assert.ok(modeling.includes(method), method);
  for (const dialect of ['H2', 'POSTGRESQL', 'HIVE']) assert.ok(modeling.includes(dialect), dialect);
});

test('29 by 14 policy fallback and labels mirror V5 server defaults', () => {
  const catalog = normalizePolicyCatalog();
  assert.equal(catalog.resources.length, 29);
  assert.equal(catalog.actions.length, 14);
  assert.equal(catalog.resources.length * catalog.actions.length, 406);
  for (const [resource, label] of Object.entries({ cluster_ops: '集群专业运维', assets: '统一资产 360', modeling: '数仓建模', orchestration: '任务编排与血缘', ai_scenarios: 'AI 分析场景' })) {
    assert.equal(catalog.resources.find((item) => item.name === resource)?.label, label);
  }
  for (const resource of catalog.resources) for (const action of catalog.actions) assert.equal(can('ADMIN', `${resource.name}.${action.name}`), true);
  assert.equal(can('VIEWER', 'cluster_ops.view'), true);
  assert.equal(can('VIEWER', 'cluster_ops.download'), true);
  assert.equal(can('VIEWER', 'cluster_ops.sync'), false);
  assert.equal(can('DATA_ENGINEER', 'cluster_ops.evaluate'), true);
  assert.equal(can('DATA_ENGINEER', 'orchestration.activate'), true);
  assert.equal(can('DATA_ENGINEER', 'ai_scenarios.evaluate'), true);
  assert.equal(can('ANALYST', 'orchestration.manage'), false);
  assert.equal(can('ANALYST', 'orchestration.create'), true);
  assert.equal(can('ANALYST', 'modeling.evaluate'), false);
  assert.equal(can('ANALYST', 'ai_scenarios.evaluate'), false);
  assert.equal(can('DATA_STEWARD', 'assets.manage'), true);
  assert.equal(can('DATA_STEWARD', 'orchestration.manage'), false);
  assert.equal(can('DATA_STEWARD', 'modeling.download'), true);
  const mine = { role: 'VIEWER', policies: [{ resource: 'orchestration', action: 'manage', allowed: true }, { resource: 'assets', action: 'edit', allowed: false }] };
  assert.equal(can(mine, 'orchestration.manage'), true);
  assert.equal(can(mine, 'assets.edit'), false);
  assert.equal(can({ role: 'VIEWER', isAdmin: true, policies: [] }, 'ai_scenarios.evaluate'), true);
});

test('DEMO, dryRun, missing configuration and unsupported remote operations never report success', () => {
  const cases = [
    [{ status: 'SUCCESS', demo: true }, 'demo'], [{ status: 'SUCCESS', dryRun: true }, 'dryRun'],
    [{ status: 'CONFIG_REQUIRED' }, 'config'], [{ status: 'UNSUPPORTED_REMOTE_OPERATION' }, 'unsupported'],
    [{ status: 'FAILED', httpStatus: 500 }, 'failed'],
  ];
  for (const [payload, kind] of cases) {
    const outcome = operationOutcome(payload, { remote: true });
    assert.equal(outcome.kind, kind);
    assert.equal(outcome.success, false);
    assert.equal(outcome.confirmed, false);
  }
  assert.equal(operationOutcome({ status: 'SUCCESS' }, { remote: true }).kind, 'unconfirmed');
  assert.equal(operationOutcome({ status: 'SUCCESS', remoteConfirmed: true }, { remote: true }).kind, 'unconfirmed');
  assert.equal(operationOutcome({ status: 'SUCCESS', httpStatus: 200 }, { remote: true }).success, true);
  assert.equal(operationOutcome({ status: 'SUCCESS', jdbcResponse: true }, { remote: true }).success, true);
  assert.equal(operationOutcome({ status: 'SUCCESS', demo: false }, { remote: true }).kind, 'unconfirmed');
  assert.equal(operationOutcome({ status: 'SUCCEEDED' }).success, true);
  assert.equal(operationOutcome({ id: 7 }).success, true, 'resolved local entity mutation is confirmed');
  assert.match(operationOutcome({ status: 'CONFIG_REQUIRED' }).message, /未配置|尚未配置/);
  assert.match(operationOutcome({ status: 'UNSUPPORTED_REMOTE_OPERATION' }).message, /未变更远端状态/);
  assert.match(renderV5Labels({ demo: true, dryRun: true }), /DEMO/);
});

test('successful local domain states are not misreported as unconfirmed operations', () => {
  for (const status of ['OK', 'OPEN', 'IN_PROGRESS', 'APPROVED', 'REJECTED', 'GENERATED', 'PASSED', 'REVIEW_REQUIRED']) {
    const outcome = operationOutcome({ status });
    assert.equal(outcome.kind, 'success', status);
    assert.equal(outcome.success, true, status);
  }
  const action = operationOutcome({ status: 'ACTION_REQUIRED' });
  assert.equal(action.kind, 'actionRequired');
  assert.equal(action.success, false);
  assert.match(action.message, /未生成交付结果/);
  assert.equal(operationOutcome({ status: 'OK' }, { remote: true }).kind, 'unconfirmed');
});

test('metric samples preserve negative values, time, source and DEMO provenance', () => {
  const samples = normalizeMetricSamples({ source: 'PROMETHEUS', demo: true, samples: [
    { metricName: 'latency', metricValue: '12.5', metricUnit: 'ms', time: '2026-12-31T02:00:00Z', hostname: 'node-b' },
    { name: 'jvm_delta', value: -4.5, timestamp: '2026-12-31T01:00:00Z', serviceName: 'HDFS' },
    { name: 'invalid', value: 'not-a-number' },
  ] });
  assert.equal(samples.length, 2);
  assert.equal(samples[0].value, -4.5);
  assert.equal(samples[0].service, 'HDFS');
  assert.equal(samples[1].node, 'node-b');
  assert.equal(samples[1].unit, 'ms');
  assert.equal(samples.every((sample) => sample.demo), true);
  assert.equal(metricGroups(samples).length, 2);
  const chart = metricTrendChart(samples, { title: '<真实指标>' });
  assert.match(chart, /role="img"/);
  assert.match(chart, /&lt;真实指标&gt;/);
  assert.match(chart, /-4\.5/);
  assert.doesNotMatch(chart, /<真实指标>/);
  assert.match(metricTrendChart([]), /未绘制趋势/);
});

test('all modeling methods normalize entities and graph validation finds unsafe definitions', () => {
  for (const method of ['KIMBALL', 'SNOWFLAKE', 'DATA_VAULT']) {
    const project = normalizeModelProject({ project: { id: 1, method }, entities: [{ entityId: 10, entityCode: 'orders', type: method === 'DATA_VAULT' ? 'HUB' : 'FACT', columns: '[{"name":"order_id"}]' }] });
    assert.equal(project.method, method);
    assert.equal(project.entities[0].id, 10);
    assert.equal(project.entities[0].fields[0].name, 'order_id');
  }
  const cyclic = {
    method: 'KIMBALL',
    entities: [{ id: 'a', code: 'same', entityType: 'FACT', grain: 'one row', fields: [] }, { id: 'b', code: 'same', entityType: 'DIMENSION', fields: [] }],
    relations: [{ sourceEntityId: 'a', targetEntityId: 'b' }, { sourceEntityId: 'b', targetEntityId: 'a' }, { sourceEntityId: 'b', targetEntityId: 'missing' }],
  };
  const codes = modelGraphIssues(cyclic).map((issue) => issue.code);
  assert.ok(codes.includes('DUPLICATE_ENTITY'));
  assert.ok(codes.includes('INCOMPLETE_FACT'));
  assert.ok(codes.includes('ORPHAN_RELATION'));
  assert.ok(codes.includes('CYCLIC_RELATION'));
  const vaultIssues = modelGraphIssues({ method: 'DATA_VAULT', entities: [{ id: 'sat', code: 'sat', entityType: 'SATELLITE', fields: [] }, { id: 'link', code: 'link', entityType: 'LINK', fields: [] }], relations: [] });
  assert.ok(vaultIssues.some((issue) => issue.code === 'INVALID_SATELLITE_REFERENCE'));
  assert.ok(vaultIssues.some((issue) => issue.code === 'INVALID_LINK_REFERENCE'));
});

test('DAG normalization computes topological layers, cycles and actual downstream scope', () => {
  const tasks = [{ id: 1, taskKey: 'extract' }, { id: 2, taskKey: 'model' }, { id: 3, taskKey: 'quality' }, { id: 4, taskKey: 'report' }];
  const dependencies = [{ sourceTaskId: 1, targetTaskId: 2 }, { upstreamTaskId: 2, downstreamTaskId: 3 }, { from: 3, to: 4 }];
  const dag = normalizeDag({ tasks, dependencies });
  const layout = dagLayout(dag.tasks, dag.dependencies);
  assert.equal(layout.cycle, false);
  assert.deepEqual(layout.layers.map((layer) => layer.map((task) => String(task.id))), [['1'], ['2'], ['3'], ['4']]);
  assert.deepEqual(downstreamTaskIds(2, dag.tasks, dag.dependencies), ['3', '4']);
  assert.deepEqual(downstreamTaskIds(4, dag.tasks, dag.dependencies), []);
  const cycle = dagLayout(dag.tasks, [...dag.dependencies, { upstreamTaskId: 4, downstreamTaskId: 2 }]);
  assert.equal(cycle.cycle, true);
  assert.deepEqual(cycle.cyclicTaskIds, ['2', '3', '4']);
  assert.equal(dagLayout([], []).layers.length, 0);
});

test('AI runs and evaluations preserve evidence, limitations and measured outcomes', () => {
  const run = normalizeScenarioRun({ run: { id: 9, scenarioCode: 'ROOT_CAUSE' }, status: 'SUCCEEDED', agentTaskId: 3, answer: { text: '实际回答', citations: [{ chunkId: 'evidence-1' }] }, limitations: ['本地确定性结果'] });
  assert.equal(run.runId, 9);
  assert.equal(run.taskId, 3);
  assert.equal(run.answer, '实际回答');
  assert.equal(run.citations[0].chunkId, 'evidence-1');
  assert.equal(run.limitations[0], '本地确定性结果');
  const evaluation = normalizeEvaluation({ results: [{ status: 'SUCCEEDED', latencyMs: 12 }, { status: 'FAILED', error: 'actual error', latencyMs: 20 }] });
  assert.equal(evaluation.total, 2);
  assert.equal(evaluation.succeeded, 1);
  assert.equal(evaluation.measured, true);
  assert.equal(evaluation.remoteModelAccuracy, false);
  assert.deepEqual(parseGoldenQuestions('问题一\n\n问题二'), ['问题一', '问题二']);
  assert.deepEqual(parseGoldenQuestions('["问题一",{"question":"问题二"}]'), ['问题一', { question: '问题二' }]);
  assert.deepEqual(parseGoldenQuestions(''), []);
});

test('asset 360 normalization keeps quality errors, lineage, reviews and score components', () => {
  const detail = normalizeAssetDetail({ asset: { assetId: 12, type: 'HIVE_TABLE', name: 'orders' }, healthScore: { score: 82, factors: [{ name: ' completeness ', score: 80 }] }, quality: { errors: [{ status: 'FAILED', message: 'null keys' }] }, lineage: { edges: [{ source: 'ods.orders', target: 'dwd.orders' }] }, reviewHistory: [{ decision: 'APPROVED' }], columns: [{ columnName: 'order_id' }] });
  assert.equal(detail.id, 12);
  assert.equal(detail.assetType, 'HIVE_TABLE');
  assert.equal(detail.health.score, 82);
  assert.equal(detail.health.components.length, 1);
  assert.equal(detail.quality.errors[0].status, 'FAILED');
  assert.equal(detail.lineage.edges.length, 1);
  assert.equal(detail.reviews[0].decision, 'APPROVED');
  assert.equal(detail.columns[0].columnName, 'order_id');
  assert.equal(normalizeAssetDetail({ healthScore: 0 }).health.score, 0);
});

test('shared list, labels and filenames remain defensive', () => {
  assert.deepEqual(listFrom({ data: { records: [{ id: 1 }] } }), [{ id: 1 }]);
  assert.deepEqual(listFrom(null), []);
  assert.equal(safeFilename('../bad:name*.sql', 'model.sql'), 'bad-name-.sql');
  assert.equal(safeFilename('...', 'model.sql'), 'model.sql');
});
