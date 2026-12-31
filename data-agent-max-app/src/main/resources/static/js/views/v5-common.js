import { badge, toast } from '../core/components.js?v=5.0.0';
import { escapeHtml, formatNumber, safeJson } from '../core/utils.js?v=5.0.0';

export const V5_STATUS_LABELS = Object.freeze({
  OPEN: '待处理', IN_PROGRESS: '处理中', RESOLVED: '已解决', VERIFIED: '已验证', CLOSED: '已关闭',
  DRAFT: '草稿', PUBLISHED: '已发布', OFFLINE: '已下线', ENABLED: '已启用', DISABLED: '已停用',
  RUNNING: '执行中', SUCCEEDED: '已完成', SUCCESS: '成功', FAILED: '失败', PENDING: '等待中',
  CONFIG_REQUIRED: '需要配置', UNSUPPORTED_REMOTE_OPERATION: '远端不支持', DRY_RUN: 'DRY-RUN',
  ACTION_REQUIRED: '需要补充输入', OK: '已完成', GENERATED: '已生成', VALIDATED: '已校验',
  APPROVED: '已批准', REJECTED: '已驳回', DEMO: 'DEMO 演示', UNKNOWN: '未知',
});

export function listFrom(payload, keys = []) {
  if (Array.isArray(payload)) return payload;
  if (!payload || typeof payload !== 'object') return [];
  for (const key of keys) if (Array.isArray(payload[key])) return payload[key];
  for (const key of ['items', 'records', 'content']) if (Array.isArray(payload[key])) return payload[key];
  for (const key of ['result', 'data']) {
    if (payload[key] && typeof payload[key] === 'object') {
      const nested = listFrom(payload[key], keys);
      if (nested.length) return nested;
    }
  }
  return [];
}

export function v5StatusBadge(value) {
  const status = String(value || 'UNKNOWN').toUpperCase();
  const tone = ['SUCCEEDED', 'SUCCESS', 'VERIFIED', 'CLOSED', 'APPROVED', 'ENABLED', 'PUBLISHED'].includes(status) ? 'success'
    : ['FAILED', 'REJECTED'].includes(status) ? 'danger'
      : ['RUNNING', 'PENDING', 'OPEN', 'IN_PROGRESS', 'RESOLVED', 'CONFIG_REQUIRED', 'DRY_RUN', 'UNSUPPORTED_REMOTE_OPERATION'].includes(status) ? 'warning' : 'neutral';
  return badge(V5_STATUS_LABELS[status] || value || '未知', tone);
}

function payloadText(payload) {
  const values = [];
  const visit = (value) => {
    if (typeof value === 'string') values.push(value);
    else if (Array.isArray(value)) value.forEach(visit);
    else if (value && typeof value === 'object') Object.values(value).forEach(visit);
  };
  try { visit(payload); return values.join(' ').toUpperCase(); } catch (_) { return ''; }
}

function responseCode(payload) {
  const value = Number(payload?.responseCode ?? payload?.httpStatus ?? payload?.remoteHttpStatus ?? payload?.statusCode);
  return Number.isFinite(value) ? value : null;
}

/**
 * Interpret an operation without turning transport success into business success.
 * Remote operations additionally require a real response/confirmation. DEMO,
 * dryRun, missing configuration and unsupported operations are never successful.
 */
export function operationOutcome(payload = {}, { remote = false, successMessage = '操作已完成并记录审计证据' } = {}) {
  const source = payload?.operation && typeof payload.operation === 'object' ? { ...payload, ...payload.operation } : (payload || {});
  const status = String(source.status || source.operationStatus || source.code || '').toUpperCase();
  const text = payloadText(source);
  const originalMessage = String(source.message || source.errorMessage || source.detail || '');
  const code = responseCode(source);
  const httpSuccess = code !== null && code >= 200 && code < 300;
  const demo = source.demo === true || source.isDemo === true || /\bDEMO\b/.test(text);
  const dryRun = source.dryRun === true || status === 'DRY_RUN' || /DRY[-_ ]RUN/.test(status);
  const configRequired = source.configRequired === true || status === 'CONFIG_REQUIRED' || /CONFIG_REQUIRED|未配置|尚未配置/.test(text);
  const unsupported = source.unsupported === true || status.includes('UNSUPPORTED') || /UNSUPPORTED_REMOTE_OPERATION/.test(text);
  const actionRequired = status === 'ACTION_REQUIRED';
  const failed = source.success === false || ['FAILED', 'FAIL', 'ERROR'].includes(status) || (remote && status === 'REJECTED');
  // A boolean "confirmed" flag alone is not connector evidence. HTTP requires
  // a real 2xx response; JDBC can use the explicit real-response evidence flag.
  const remoteConfirmed = (httpSuccess || source.jdbcResponse === true || source.realJdbcResponse === true)
    && source.remoteExecuted !== false;
  const successStatus = ['SUCCESS', 'SUCCEEDED', 'COMPLETED', 'CREATED', 'UPDATED', 'READY', 'DELIVERED', 'PUBLISHED',
    'OK', 'OPEN', 'IN_PROGRESS', 'RESOLVED', 'VERIFIED', 'CLOSED', 'APPROVED', 'REJECTED', 'GENERATED',
    'VALIDATED', 'PASSED', 'IN_REVIEW', 'REVIEW_REQUIRED', 'ENABLED', 'DISABLED', 'OFFLINE', 'PENDING'].includes(status);
  let kind = 'unconfirmed';
  let message = originalMessage || '请求已结束，但服务端未明确确认操作结果，请勿视为成功。';
  if (configRequired) {
    kind = 'config';
    message = originalMessage || 'CONFIG_REQUIRED · 尚未配置所需端点或凭据，未发起外部请求。';
  } else if (unsupported) {
    kind = 'unsupported';
    message = originalMessage || 'UNSUPPORTED_REMOTE_OPERATION · 当前连接器不支持此远端操作，未变更远端状态。';
  } else if (actionRequired) {
    kind = 'actionRequired';
    message = originalMessage || 'ACTION_REQUIRED · 需要补充真实任务或输入，未生成交付结果。';
  } else if (dryRun) {
    kind = 'dryRun';
    message = originalMessage || 'DRY-RUN 已完成，仅生成本地计划或记录，未变更外部系统。';
  } else if (demo) {
    kind = 'demo';
    message = originalMessage || 'DEMO · 当前为演示数据或模拟结果，不代表真实环境执行成功。';
  } else if (failed) {
    kind = 'failed';
    message = originalMessage || '操作失败，请查看安全错误与审计证据。';
  } else if (remote && !remoteConfirmed) {
    kind = 'unconfirmed';
    message = originalMessage || '未获得真实 HTTP/JDBC 响应确认，不视为远端操作成功。';
  } else if (successStatus || source.success === true || remoteConfirmed || (!remote && !status && Object.keys(source).length > 0)) {
    kind = 'success';
    message = originalMessage || (remote && code !== null ? `远端已返回真实响应（HTTP ${code}）。` : successMessage);
  }
  return { kind, success: kind === 'success', confirmed: kind === 'success', remoteConfirmed, status, httpStatus: code, message };
}

export function notifyOperation(payload, options = {}) {
  const outcome = operationOutcome(payload, options);
  const tone = outcome.kind === 'success' ? 'success' : outcome.kind === 'failed' || outcome.kind === 'unconfirmed' ? 'danger' : 'warning';
  toast(outcome.message, tone, options.duration || 6500);
  return outcome;
}

export function v5Labels(payload) {
  const text = payloadText(payload);
  const labels = [];
  if (payload?.demo === true || payload?.isDemo === true || /\bDEMO\b/.test(text)) labels.push({ text: 'DEMO · 演示', tone: 'warning' });
  if (payload?.dryRun === true || /DRY[-_ ]RUN/.test(text)) labels.push({ text: 'DRY-RUN · 未变更远端', tone: 'warning' });
  if (payload?.configRequired === true || /CONFIG_REQUIRED/.test(text)) labels.push({ text: 'CONFIG_REQUIRED · 待配置', tone: 'warning' });
  if (payload?.unsupported === true || /UNSUPPORTED_REMOTE_OPERATION/.test(text)) labels.push({ text: 'UNSUPPORTED · 未执行远端操作', tone: 'danger' });
  return labels;
}

export function renderV5Labels(payload) {
  return v5Labels(payload).map((item) => badge(item.text, item.tone)).join('');
}

export function normalizeMetricSamples(payload) {
  const inherited = { demo: payload?.demo === true || payload?.dataMode === 'DEMO', source: payload?.source };
  return listFrom(payload, ['samples', 'metrics', 'points']).map((sample, index) => {
    const numeric = Number(sample?.value ?? sample?.metricValue ?? sample?.sampleValue);
    return {
      id: sample?.id ?? `${sample?.metricName || sample?.name || 'metric'}-${index}`,
      node: sample?.node || sample?.nodeName || sample?.hostname || '',
      service: sample?.service || sample?.serviceName || '',
      name: String(sample?.name || sample?.metricName || sample?.metric || '未命名指标'),
      value: Number.isFinite(numeric) ? numeric : null,
      unit: sample?.unit || sample?.metricUnit || '',
      timestamp: sample?.timestamp || sample?.time || sample?.collectedAt || sample?.createdAt || '',
      source: sample?.source || inherited.source || 'UNKNOWN',
      demo: sample?.demo === true || inherited.demo,
      raw: sample,
    };
  }).filter((sample) => sample.value !== null).sort((left, right) => String(left.timestamp).localeCompare(String(right.timestamp)));
}

export function metricGroups(samples) {
  const groups = new Map();
  for (const sample of samples || []) {
    const key = [sample.name, sample.node, sample.service].filter(Boolean).join(' · ');
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(sample);
  }
  return [...groups.entries()].map(([name, values]) => ({ name, values }));
}

export function metricTrendChart(samples, { title = '指标趋势' } = {}) {
  const points = (samples || []).filter((sample) => Number.isFinite(Number(sample?.value)));
  if (!points.length) return '<div class="v5-chart-empty" role="status">暂无真实指标采样，未绘制趋势</div>';
  const width = 760; const height = 280; const left = 62; const right = 24; const top = 28; const bottom = 48;
  const values = points.map((point) => Number(point.value));
  let minimum = Math.min(...values); let maximum = Math.max(...values);
  if (minimum === maximum) { minimum -= 1; maximum += 1; }
  const x = (index) => left + (points.length === 1 ? (width - left - right) / 2 : index * (width - left - right) / (points.length - 1));
  const y = (value) => top + (maximum - value) * (height - top - bottom) / (maximum - minimum);
  const polyline = points.map((point, index) => `${x(index).toFixed(1)},${y(Number(point.value)).toFixed(1)}`).join(' ');
  const dots = points.map((point, index) => `<circle cx="${x(index)}" cy="${y(Number(point.value))}" r="4" class="chart-point"><title>${escapeHtml(point.timestamp || `采样 ${index + 1}`)}：${escapeHtml(formatNumber(point.value))} ${escapeHtml(point.unit || '')}</title></circle>`).join('');
  const labels = points.map((point, index) => {
    if (index !== 0 && index !== points.length - 1 && index % Math.ceil(points.length / 6) !== 0) return '';
    return `<text x="${x(index)}" y="${height - 17}" text-anchor="middle" class="chart-axis">${escapeHtml(String(point.timestamp || index + 1).slice(5, 16))}</text>`;
  }).join('');
  return `<svg class="chart-svg v5-metric-chart" viewBox="0 0 ${width} ${height}" role="img" aria-label="${escapeHtml(title)}"><title>${escapeHtml(title)}</title><line x1="${left}" y1="${y(maximum)}" x2="${width - right}" y2="${y(maximum)}" class="chart-grid"/><line x1="${left}" y1="${y(minimum)}" x2="${width - right}" y2="${y(minimum)}" class="chart-grid"/><text x="${left - 9}" y="${y(maximum) + 4}" text-anchor="end" class="chart-axis">${escapeHtml(formatNumber(maximum))}</text><text x="${left - 9}" y="${y(minimum) + 4}" text-anchor="end" class="chart-axis">${escapeHtml(formatNumber(minimum))}</text><polyline points="${polyline}" class="chart-line"/>${dots}${labels}</svg>`;
}

function normalizeAssetLineage(payload = {}) {
  const edges = [...listFrom(payload, ['tableEdges']), ...listFrom(payload, ['columnEdges']), ...listFrom(payload, ['edges'])];
  return { ...payload, edges };
}

export function normalizeAssetDetail(payload = {}) {
  const source = payload?.asset && typeof payload.asset === 'object' ? { ...payload.asset, ...payload } : (payload || {});
  const healthSource = source.health && typeof source.health === 'object' ? source.health
    : source.healthScore && typeof source.healthScore === 'object' ? source.healthScore : {};
  const scalarScore = source.healthScore !== null && typeof source.healthScore !== 'object' ? source.healthScore : undefined;
  const rawScore = scalarScore ?? healthSource.score ?? source.score;
  const numericScore = rawScore === '' || rawScore === undefined || rawScore === null ? Number.NaN : Number(rawScore);
  return {
    ...source,
    id: source.id ?? source.assetId ?? source.sourceKey,
    assetType: source.assetType || source.type || 'TABLE',
    certificationStatus: source.certificationStatus ?? source.certification ?? 'UNCERTIFIED',
    columns: listFrom(source, ['columns', 'fields']),
    policies: listFrom(source, ['policies', 'accessPolicies']),
    quality: source.quality || source.qualitySummary || source.qualityResult || {},
    lineage: normalizeAssetLineage(source.lineage || source.assetLineage || {}),
    reviews: listFrom(source, ['reviews', 'reviewHistory']),
    health: {
      score: Number.isFinite(numericScore) ? numericScore : null,
      components: listFrom(healthSource, ['components', 'factors', 'dimensions']),
    },
  };
}

function jsonArray(value) {
  if (Array.isArray(value)) return value;
  const parsed = safeJson(value, []);
  return Array.isArray(parsed) ? parsed : [];
}

export function normalizeModelProject(payload = {}) {
  const source = payload?.project && typeof payload.project === 'object' ? { ...payload.project, ...payload } : (payload || {});
  const entities = listFrom(source, ['entities', 'modelEntities']).map((entity, index) => ({
    ...entity,
    id: entity?.id ?? entity?.entityId ?? `entity-${index}`,
    name: entity?.name || entity?.entityName || entity?.code || `实体 ${index + 1}`,
    code: entity?.code || entity?.entityCode || entity?.name || '',
    entityType: String(entity?.entityType || entity?.type || 'DIMENSION').toUpperCase(),
    grain: entity?.grain || entity?.grainDefinition || '',
    fields: jsonArray(entity?.fields ?? entity?.columns ?? entity?.attributes),
  }));
  const relations = listFrom(source, ['relations', 'modelRelations']).map((relation, index) => ({
    ...relation,
    id: relation?.id ?? relation?.relationId ?? `relation-${index}`,
    sourceEntityId: String(relation?.sourceEntityId ?? relation?.sourceId ?? relation?.fromEntityId ?? relation?.from ?? ''),
    targetEntityId: String(relation?.targetEntityId ?? relation?.targetId ?? relation?.toEntityId ?? relation?.to ?? ''),
    relationType: relation?.relationType || relation?.type || 'FOREIGN_KEY',
  }));
  return {
    ...source,
    method: String(source.method || source.methodology || source.modelMethod || source.projectMethod || 'KIMBALL').toUpperCase(),
    entities,
    relations,
    generations: listFrom(source, ['generations', 'modelGenerations']),
    validations: listFrom(source, ['validations', 'modelValidations']),
  };
}

export function modelGraphIssues(input) {
  const project = normalizeModelProject(input);
  const issues = [];
  const identifiers = new Map();
  const ids = new Set(project.entities.map((entity) => String(entity.id)));
  for (const entity of project.entities) {
    const key = String(entity.code || entity.name).toLowerCase();
    if (key && identifiers.has(key)) issues.push({ code: 'DUPLICATE_ENTITY', entityId: entity.id, message: `实体标识重复：${entity.code || entity.name}` });
    identifiers.set(key, entity.id);
    if (entity.entityType === 'FACT' && (!entity.grain || !entity.fields.length)) issues.push({ code: 'INCOMPLETE_FACT', entityId: entity.id, message: `事实实体 ${entity.name} 缺少粒度或字段` });
  }
  for (const relation of project.relations) {
    if (!ids.has(relation.sourceEntityId) || !ids.has(relation.targetEntityId)) issues.push({ code: 'ORPHAN_RELATION', relationId: relation.id, message: '关系引用了不存在的实体' });
  }
  const graph = dagLayout(project.entities.map((entity) => ({ id: entity.id, name: entity.name })), project.relations.map((relation) => ({ upstreamTaskId: relation.sourceEntityId, downstreamTaskId: relation.targetEntityId })));
  if (graph.cycle) issues.push({ code: 'CYCLIC_RELATION', message: `实体关系存在环：${graph.cyclicTaskIds.join(', ')}` });
  if (project.method === 'DATA_VAULT') {
    for (const entity of project.entities) {
      const parents = project.relations.filter((relation) => relation.targetEntityId === String(entity.id)).map((relation) => project.entities.find((item) => String(item.id) === relation.sourceEntityId)).filter(Boolean);
      if (entity.entityType === 'SATELLITE' && !parents.some((parent) => ['HUB', 'LINK'].includes(parent.entityType))) issues.push({ code: 'INVALID_SATELLITE_REFERENCE', entityId: entity.id, message: `SATELLITE ${entity.name} 必须引用 HUB 或 LINK` });
      if (entity.entityType === 'LINK' && parents.filter((parent) => parent.entityType === 'HUB').length < 2) issues.push({ code: 'INVALID_LINK_REFERENCE', entityId: entity.id, message: `LINK ${entity.name} 至少需要两个 HUB 引用` });
    }
  }
  return issues;
}

export function normalizeDag(payload = {}) {
  const source = payload?.workflow && typeof payload.workflow === 'object' ? { ...payload.workflow, ...payload } : (payload || {});
  const tasks = listFrom(source, ['tasks', 'nodes', 'workflowTasks']).map((task, index) => ({
    ...task,
    id: task?.id ?? task?.taskId ?? task?.key ?? `task-${index}`,
    taskKey: task?.taskKey || task?.key || task?.code || String(task?.id ?? `task-${index}`),
    name: task?.name || task?.taskName || task?.taskKey || `任务 ${index + 1}`,
    status: String(task?.status || task?.lastRunStatus || 'DRAFT').toUpperCase(),
  }));
  const dependencies = listFrom(source, ['dependencies', 'edges', 'workflowDependencies']).map((edge, index) => ({
    ...edge,
    id: edge?.id ?? edge?.dependencyId ?? `edge-${index}`,
    upstreamTaskId: String(edge?.upstreamTaskId ?? edge?.sourceTaskId ?? edge?.fromTaskId ?? edge?.sourceId ?? edge?.from ?? edge?.upstream ?? ''),
    downstreamTaskId: String(edge?.downstreamTaskId ?? edge?.targetTaskId ?? edge?.toTaskId ?? edge?.targetId ?? edge?.to ?? edge?.downstream ?? ''),
  })).filter((edge) => edge.upstreamTaskId && edge.downstreamTaskId);
  return { ...source, tasks, dependencies, demo: source.demo === true || source.dataMode === 'DEMO' };
}

export function dagLayout(tasksInput, dependenciesInput) {
  const { tasks, dependencies } = normalizeDag({ tasks: tasksInput, dependencies: dependenciesInput });
  const ids = new Set(tasks.map((task) => String(task.id)));
  const indegree = new Map(tasks.map((task) => [String(task.id), 0]));
  const outgoing = new Map(tasks.map((task) => [String(task.id), []]));
  const seen = new Set();
  for (const edge of dependencies) {
    if (!ids.has(edge.upstreamTaskId) || !ids.has(edge.downstreamTaskId)) continue;
    const key = `${edge.upstreamTaskId}->${edge.downstreamTaskId}`;
    if (seen.has(key)) continue;
    seen.add(key);
    indegree.set(edge.downstreamTaskId, indegree.get(edge.downstreamTaskId) + 1);
    outgoing.get(edge.upstreamTaskId).push(edge.downstreamTaskId);
  }
  let frontier = tasks.filter((task) => indegree.get(String(task.id)) === 0).map((task) => String(task.id));
  const layers = [];
  const visited = new Set();
  while (frontier.length) {
    const current = frontier;
    layers.push(current.map((id) => tasks.find((task) => String(task.id) === id)));
    frontier = [];
    for (const id of current) {
      visited.add(id);
      for (const next of outgoing.get(id) || []) {
        indegree.set(next, indegree.get(next) - 1);
        if (indegree.get(next) === 0) frontier.push(next);
      }
    }
  }
  const cyclicTaskIds = tasks.map((task) => String(task.id)).filter((id) => !visited.has(id));
  return { layers, cycle: cyclicTaskIds.length > 0, cyclicTaskIds, tasks, dependencies };
}

export function downstreamTaskIds(taskId, tasksInput, dependenciesInput) {
  const graph = normalizeDag({ tasks: tasksInput, dependencies: dependenciesInput });
  const origin = String(taskId);
  const outgoing = new Map();
  for (const edge of graph.dependencies) {
    if (!outgoing.has(edge.upstreamTaskId)) outgoing.set(edge.upstreamTaskId, []);
    outgoing.get(edge.upstreamTaskId).push(edge.downstreamTaskId);
  }
  const affected = new Set();
  const queue = [...(outgoing.get(origin) || [])];
  while (queue.length) {
    const id = queue.shift();
    if (id === origin || affected.has(id)) continue;
    affected.add(id);
    queue.push(...(outgoing.get(id) || []));
  }
  const layout = dagLayout(graph.tasks, graph.dependencies);
  const topological = layout.layers.flat().map((task) => String(task.id)).filter((id) => affected.has(id));
  for (const task of graph.tasks) if (affected.has(String(task.id)) && !topological.includes(String(task.id))) topological.push(String(task.id));
  return topological;
}

export function normalizeScenarioRun(payload = {}) {
  const source = payload?.run && typeof payload.run === 'object' ? { ...payload.run, ...payload } : (payload || {});
  const answerObject = source.answer && typeof source.answer === 'object' ? source.answer : {};
  const citations = listFrom(source, ['citations', 'evidence', 'sources']).length
    ? listFrom(source, ['citations', 'evidence', 'sources']) : listFrom(answerObject, ['citations', 'evidence', 'sources']);
  const limitations = typeof source.limitations === 'string' ? [source.limitations] : listFrom(source, ['limitations', 'warnings']);
  return {
    ...source,
    runId: source.runId ?? source.id ?? '',
    taskId: source.taskId ?? source.agentTaskId ?? '',
    traceId: source.traceId ?? source.executionTraceId ?? '',
    status: String(source.status || source.runStatus || 'UNKNOWN').toUpperCase(),
    answer: typeof source.answer === 'string' ? source.answer : answerObject.text || answerObject.answer || source.summary || '',
    citations,
    limitations: limitations.length ? limitations : (source.limitation ? [source.limitation] : []),
  };
}

export function normalizeEvaluation(payload = {}) {
  const source = payload?.evaluation && typeof payload.evaluation === 'object' ? { ...payload.evaluation, ...payload } : (payload || {});
  const results = listFrom(source, ['results', 'cases', 'questions']);
  const succeeded = results.filter((item) => ['SUCCESS', 'SUCCEEDED'].includes(String(item.status || '').toUpperCase()) || item.success === true).length;
  return {
    ...source,
    results,
    total: Number(source.total ?? source.totalCount ?? results.length),
    succeeded: Number(source.succeeded ?? source.successCount ?? succeeded),
    measured: true,
    remoteModelAccuracy: false,
  };
}

export function parseJsonField(value, { array = false, label = 'JSON' } = {}) {
  const parsed = typeof value === 'string' ? safeJson(value, null) : value;
  if (!parsed || typeof parsed !== 'object' || (array ? !Array.isArray(parsed) : Array.isArray(parsed))) throw new Error(`${label}必须是有效的 JSON ${array ? '数组' : '对象'}`);
  return parsed;
}

export function safeFilename(value, fallback = 'download') {
  const name = String(value || '').replace(/[<>:"/\\|?*\u0000-\u001f]/g, '-').replace(/^[.\-/\s]+/, '').trim();
  return name || fallback;
}
