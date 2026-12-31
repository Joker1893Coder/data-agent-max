import { badge } from '../core/components.js?v=5.0.0';
import { escapeHtml, safeJson } from '../core/utils.js?v=5.0.0';

export const STATUS_LABELS = Object.freeze({
  DRAFT: '草稿', READY: '就绪', RUNNING: '执行中', WAITING_REVIEW: '等待人工复核',
  SUCCEEDED: '已完成', SUCCESS: '成功', FAILED: '失败', PENDING: '待审批',
  APPROVED: '已批准', REJECTED: '已驳回', INDEXED: '已索引', DELIVERED: '已投递',
  CONFIG_REQUIRED: '需要配置', SKIPPED: '已跳过', DISABLED: '已禁用', ENABLED: '已启用',
});

export function statusBadge(value) {
  const status = String(value || 'UNKNOWN').toUpperCase();
  const tone = ['SUCCEEDED', 'SUCCESS', 'READY', 'DELIVERED', 'INDEXED', 'APPROVED', 'ENABLED'].includes(status) ? 'success'
    : ['FAILED', 'REJECTED', 'ERROR'].includes(status) ? 'danger'
      : ['RUNNING', 'WAITING_REVIEW', 'PENDING', 'CONFIG_REQUIRED'].includes(status) ? 'warning' : 'neutral';
  return badge(STATUS_LABELS[status] || value || '未知', tone);
}

export function stepProgress(steps = [], status = '') {
  const list = Array.isArray(steps) ? steps : [];
  const completed = list.filter((step) => ['SUCCEEDED', 'SUCCESS', 'COMPLETED', 'SKIPPED'].includes(String(step?.status).toUpperCase())).length;
  const total = list.length;
  const percent = total ? Math.round(completed / total * 100) : (String(status).toUpperCase() === 'SUCCEEDED' ? 100 : 0);
  return { completed, total, percent };
}

export function jsonDetails(value, title = '查看结构化数据', open = false) {
  if (value === undefined || value === null || value === '') return '';
  const parsed = typeof value === 'string' ? (safeJson(value, value)) : value;
  const text = typeof parsed === 'string' ? parsed : JSON.stringify(parsed, null, 2);
  return `<details class="v4-code" ${open ? 'open' : ''}><summary>${escapeHtml(title)}</summary><pre>${escapeHtml(text)}</pre></details>`;
}

export function normalizeQueryResult(payload) {
  const source = payload?.result || payload?.queryResult || payload?.query || payload?.data || payload || {};
  let columns = Array.isArray(source.columns) ? source.columns.map((column) => String(column?.name || column?.label || column)) : [];
  let rows = Array.isArray(source.rows) ? source.rows : (Array.isArray(source.records) ? source.records : []);
  if (rows.length && !Array.isArray(rows[0]) && typeof rows[0] === 'object') {
    if (!columns.length) columns = [...new Set(rows.flatMap((row) => Object.keys(row || {})))];
    rows = rows.map((row) => columns.map((column) => row?.[column]));
  }
  return { columns, rows };
}

export function citationsOf(payload) {
  if (!payload || typeof payload !== 'object') return [];
  const direct = ['citations', 'evidence', 'documentCitations', 'sources', 'documents'];
  for (const key of direct) if (Array.isArray(payload[key])) return payload[key];
  for (const key of ['answer', 'result', 'rag', 'output']) {
    if (payload[key] && typeof payload[key] === 'object') {
      const nested = citationsOf(payload[key]);
      if (nested.length) return nested;
    }
  }
  return [];
}

export function citationTitle(citation, index = 0) {
  if (typeof citation === 'string') return citation;
  return citation?.title || citation?.documentTitle || citation?.sourceName || citation?.source
    || citation?.metric || citation?.chunkId || citation?.traceId || `证据 ${index + 1}`;
}

export function analysisLabels(payload) {
  const text = JSON.stringify(payload || {}).toUpperCase();
  const labels = [];
  if (text.includes('DEMO')) labels.push({ text: 'DEMO · 演示数据', tone: 'warning' });
  if (text.includes('DETERMINISTIC') || text.includes('LOCAL_ANALYSIS') || text.includes('LOCAL')) {
    labels.push({ text: 'LOCAL · 本地确定性分析', tone: 'brand' });
  }
  if (text.includes('STATISTICAL_FORECAST')) labels.push({ text: 'STATISTICAL_FORECAST · 统计外推', tone: 'warning' });
  return labels;
}

export function renderAnalysisLabels(payload) {
  return analysisLabels(payload).map((item) => badge(item.text, item.tone)).join('');
}

export function deliverableExtension(format) {
  return ({ HTML: 'html', MARKDOWN: 'md', PPTX: 'pptx', JSON: 'json' })[String(format || '').toUpperCase()] || 'txt';
}

export function notificationOutcome(payload = {}) {
  const status = String(payload.status || payload.deliveryStatus || payload.code || '').toUpperCase();
  const message = String(payload.message || payload.errorMessage || '');
  if (status === 'CONFIG_REQUIRED' || payload.configRequired === true || /CONFIG_REQUIRED|未配置/i.test(message)) {
    return { kind: 'config', delivered: false, message: message || '通知渠道未配置，未发起网络请求，也未投递。' };
  }
  if (payload.dryRun === true || status === 'DRY_RUN') {
    return { kind: 'dryRun', delivered: false, message: message || 'DRY-RUN 测试完成，未发送外部通知。' };
  }
  const code = Number(payload.responseCode ?? payload.httpStatus);
  const httpSuccess = Number.isFinite(code) && code >= 200 && code < 300;
  const delivered = payload.delivered === true || status === 'DELIVERED' || (httpSuccess && ['SUCCESS', 'SUCCEEDED', 'SENT'].includes(status));
  if (delivered && !['FAILED', 'ERROR'].includes(status)) {
    return { kind: 'delivered', delivered: true, message: message || `通知已投递${httpSuccess ? `（HTTP ${code}）` : ''}。` };
  }
  return { kind: 'unconfirmed', delivered: false, message: message || '测试请求已结束，但服务端未确认外部投递，请勿视为发送成功。' };
}

export function parseDefinition(value) {
  const parsed = typeof value === 'string' ? safeJson(value, null) : value;
  if (!parsed || Array.isArray(parsed) || typeof parsed !== 'object') throw new Error('定义必须是有效的 JSON 对象');
  return parsed;
}

export function downloadJson(value, filename) {
  const blob = new Blob([JSON.stringify(value, null, 2)], { type: 'application/json;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url; link.download = filename; link.hidden = true;
  document.body.append(link); link.click(); link.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
