import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { can } from '../../../main/resources/static/js/core/permissions.js';
import { normalizePolicyCatalog } from '../../../main/resources/static/js/views/policies.js';
import {
  citationsOf, deliverableExtension, normalizeQueryResult, notificationOutcome, parseDefinition, stepProgress,
} from '../../../main/resources/static/js/views/v4-common.js';
import { fusionWarnings, ragModelOutcome } from '../../../main/resources/static/js/views/fusion.js';
import { normalizeForecastPoints } from '../../../main/resources/static/js/views/deliverables.js';
import { validDomainCode } from '../../../main/resources/static/js/views/domains.js';

const here = path.dirname(fileURLToPath(import.meta.url));
const staticRoot = path.resolve(here, '../../../main/resources/static');

test('ADMIN fallback allows all 406 policies and mine remains authoritative', () => {
  const catalog = normalizePolicyCatalog();
  assert.equal(catalog.resources.length * catalog.actions.length, 406);
  for (const resource of catalog.resources) {
    for (const action of catalog.actions) assert.equal(can('ADMIN', `${resource.name}.${action.name}`), true, `${resource.name}.${action.name}`);
  }
  const mine = { role: 'VIEWER', policies: [{ resource: 'agent', action: 'create', allowed: true }, { resource: 'skills', action: 'manage', allowed: false }] };
  assert.equal(can(mine, 'agent.create'), true);
  assert.equal(can(mine, 'skills.manage'), false);
  assert.equal(can({ role: 'ADMIN', isAdmin: true, policies: [] }, 'domains.delete'), true);
});

test('V4 role fallback follows server defaults instead of permissive mutations', () => {
  assert.equal(can('ANALYST', 'agent.execute'), true);
  assert.equal(can('ANALYST', 'skills.manage'), false);
  assert.equal(can('ANALYST', 'skills.test'), true);
  assert.equal(can('DATA_ENGINEER', 'skills.test'), true);
  assert.equal(can('VIEWER', 'skills.test'), false);
  assert.equal(can('ANALYST', 'domains.manage'), false);
  assert.equal(can('VIEWER', 'fusion.execute'), true);
  assert.equal(can('VIEWER', 'fusion.create'), false);
  assert.equal(can('DATA_ENGINEER', 'fusion.delete'), true);
  assert.equal(can('DATA_STEWARD', 'domains.delete'), true);
  assert.equal(can('DATA_STEWARD', 'deliverables.create'), false);
  assert.equal(can('ANALYST', 'deliverables.execute'), true);
  assert.equal(can('VIEWER', 'deliverables.execute'), true);
  assert.equal(can('DATA_ENGINEER', 'deliverables.execute'), true);
});

test('notification test never labels dry-run or missing configuration as delivered', () => {
  assert.deepEqual(notificationOutcome({ status: 'CONFIG_REQUIRED' }).delivered, false);
  assert.match(notificationOutcome({ status: 'CONFIG_REQUIRED' }).message, /未配置/);
  assert.equal(notificationOutcome({ dryRun: true, status: 'SUCCESS' }).delivered, false);
  assert.match(notificationOutcome({ dryRun: true }).message, /未发送/);
  assert.equal(notificationOutcome({ status: 'SUCCESS' }).delivered, false, 'unconfirmed success is not delivery');
  assert.equal(notificationOutcome({ status: 'DELIVERED', responseCode: 200 }).delivered, true);
  assert.equal(notificationOutcome({ status: 'SUCCESS', responseCode: 202 }).delivered, true);
  assert.equal(notificationOutcome({ status: 'SUCCEEDED', responseCode: 200, delivered: true }).delivered, true);
  assert.equal(notificationOutcome({ status: 'FAILED', responseCode: 500 }).delivered, false);
});

test('task progress and deliverable file types reflect real state', () => {
  assert.deepEqual(stepProgress([{ status: 'SUCCEEDED' }, { status: 'FAILED' }, { status: 'RUNNING' }]), { completed: 1, total: 3, percent: 33 });
  assert.deepEqual(stepProgress([], 'SUCCEEDED'), { completed: 0, total: 0, percent: 100 });
  assert.equal(deliverableExtension('HTML'), 'html');
  assert.equal(deliverableExtension('MARKDOWN'), 'md');
  assert.equal(deliverableExtension('PPTX'), 'pptx');
  assert.equal(deliverableExtension('JSON'), 'json');
});

test('fusion warnings expose null keys, duplicates, truncation and fan-out', () => {
  const warnings = fusionWarnings({ leftNullKeyCount: 1, rightDuplicateKeyCount: 2, outputTruncated: true, maxFanOut: 4, matchedCount: 3 });
  assert.ok(warnings.some((warning) => warning.includes('空 Join Key')));
  assert.ok(warnings.some((warning) => warning.includes('重复 Join Key')));
  assert.ok(warnings.some((warning) => warning.includes('截断')));
  assert.ok(warnings.some((warning) => warning.includes('扇出')));
  assert.deepEqual(fusionWarnings({}), []);
});

test('RAG only claims model success for grounded model response with SUCCESS', () => {
  assert.equal(ragModelOutcome({ answerMode: 'EXTRACTIVE_DETERMINISTIC', modelStatus: 'NOT_REQUESTED' }, false).kind, 'local');
  assert.equal(ragModelOutcome({ answerMode: 'MODEL_GROUNDED_RESPONSE', modelStatus: 'SUCCESS' }, true).modelSuccess, true);
  const fallback = ragModelOutcome({ answerMode: 'EXTRACTIVE_DETERMINISTIC', modelStatus: 'FALLBACK', modelFallbackReason: '模型未配置' }, true);
  assert.equal(fallback.kind, 'fallback');
  assert.match(fallback.message, /模型未配置/);
  assert.equal(ragModelOutcome({ answerMode: 'EXTRACTIVE_DETERMINISTIC', modelStatus: 'SUCCESS' }, true).modelSuccess, false);
});

test('forecast points preserve actual and statistical values without fabricating labels', () => {
  const points = normalizeForecastPoints([{ month: '2026-12', value: 120 }, { month: '2027-01', value: 135.5 }]);
  assert.deepEqual(points.map(({ label, value }) => ({ label, value })), [{ label: '2026-12', value: 120 }, { label: '2027-01', value: 135.5 }]);
  assert.equal(normalizeForecastPoints([{ month: '2027-02' }])[0].value, null);
  assert.equal(normalizeForecastPoints(null).length, 0);
});

test('query, citations, domain identifiers and skill definitions are normalized safely', () => {
  const query = normalizeQueryResult({ rows: [{ region: 'East', amount: 10 }, { region: 'West', amount: 20 }] });
  assert.deepEqual(query.columns, ['region', 'amount']);
  assert.deepEqual(query.rows[0], ['East', 10]);
  assert.equal(citationsOf({ answer: { citations: [{ chunkId: 'c1' }] } })[0].chunkId, 'c1');
  assert.equal(validDomainCode('SALES_2026'), true);
  assert.equal(validDomainCode('BAD;DROP'), false);
  assert.equal(validDomainCode(''), false);
  assert.deepEqual(parseDefinition('{"metricCode":"revenue"}'), { metricCode: 'revenue' });
  assert.throws(() => parseDefinition('[1,2]'), /JSON 对象/);
});

test('all seven workspaces are routed and use mine permissions plus shared pagination', () => {
  const app = readFileSync(path.join(staticRoot, 'js/app.js'), 'utf8');
  for (const route of ['agent', 'semantic', 'fusion', 'deliverables', 'skills', 'traces', 'domains']) {
    assert.match(app, new RegExp(`path: '${route}'`), route);
    const source = readFileSync(path.join(staticRoot, `js/views/${route}.js`), 'utf8');
    assert.match(source, /can\(state, '/, `${route} dynamic permissions`);
    assert.match(source, /pagination\(/, `${route} shared pagination`);
    assert.match(source, /bindPagination\(/, `${route} accessible pagination binding`);
  }
  for (const endpoint of ['/agent/tasks', '/semantic/compile', '/fusion/query', '/deliverables', '/skills/approvals', '/traces', '/domains']) {
    const found = readdirSync(path.join(staticRoot, 'js/views')).some((name) => name.endsWith('.js') && readFileSync(path.join(staticRoot, 'js/views', name), 'utf8').includes(endpoint));
    assert.equal(found, true, endpoint);
  }
  assert.match(readFileSync(path.join(staticRoot, 'js/views/agent.js'), 'utf8'), /\/replay/);
  const skills = readFileSync(path.join(staticRoot, 'js/views/skills.js'), 'utf8');
  assert.match(skills, /\/skills\/runs\/\$\{encodeURIComponent\(rerun\.dataset\.rerunSkillRun\)\}\/rerun/);
  assert.match(skills, /definition\.question/);
  assert.match(skills, /publicationStatus/);
  assert.match(skills, /endpointConfigured/);
  assert.match(skills, /approval\?\.status === 'PENDING'/);
  const delivery = readFileSync(path.join(staticRoot, 'js/views/deliverables.js'), 'utf8');
  assert.match(delivery, /\/deliverables\/forecast/);
  assert.match(delivery, /STATISTICAL_FORECAST/);
  assert.match(delivery, /actualPoints/);
  assert.match(delivery, /forecastPoints/);
  assert.match(delivery, /max: 6/);
  assert.match(delivery, /deliverables\.execute/);
  const forecastForm = delivery.match(/function renderForecast\(\)[\s\S]*?function renderForecastResult\(\)/)?.[0] || '';
  assert.match(forecastForm, /field\('taskId'/);
  assert.doesNotMatch(forecastForm, /field\('domainCode'/);
  const fusion = readFileSync(path.join(staticRoot, 'js/views/fusion.js'), 'utf8');
  assert.match(fusion, /checkbox\('useModel'/);
  assert.match(fusion, /modelFallbackReason/);
  assert.match(fusion, /answerMode/);
  assert.match(fusion, /modelStatus/);
});

test('every static entry and relative browser import uses cache version 5.0.0', () => {
  const files = [];
  const walk = (directory) => {
    for (const name of readdirSync(directory, { withFileTypes: true })) {
      const target = path.join(directory, name.name);
      if (name.isDirectory()) walk(target); else if (name.name.endsWith('.js')) files.push(target);
    }
  };
  walk(path.join(staticRoot, 'js'));
  for (const file of files) {
    const source = readFileSync(file, 'utf8');
    const imports = source.match(/from\s+['"]\.{1,2}\/[^'"]+['"]/g) || [];
    assert.ok(imports.length === 0 || imports.every((item) => item.includes('.js?v=5.0.0')), `${path.relative(staticRoot, file)}: ${imports.join(', ')}`);
    assert.doesNotMatch(source, /\?v=3\.0\.1/);
  }
  const index = readFileSync(path.join(staticRoot, 'index.html'), 'utf8');
  assert.equal((index.match(/\?v=5\.0\.0/g) || []).length, 3);
  assert.doesNotMatch(index, /\?v=3\.0\.1/);
});
