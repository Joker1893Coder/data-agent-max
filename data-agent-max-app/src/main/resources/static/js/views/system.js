import { badge, bindRetry, dataTable, pageHeader, skeletonPage, statCard } from '../core/components.js?v=4.0.0';
import { icon } from '../core/icons.js?v=4.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=4.0.0';
import { escapeHtml, formatDuration, formatNumber } from '../core/utils.js?v=4.0.0';

export async function renderSystem(ctx) {
  const { root, api } = ctx;
  let health = {};
  let counts = [];
  let volumePage = normalizePage([], { size: 10 });
  let tablePage = normalizePage([], { size: 10 });
  root.innerHTML = skeletonPage(4);

  async function load() {
    try {
      const [healthResult, stats] = await Promise.all([api.get('/system/health'), api.get('/system/demo-stats')]);
      health = healthResult;
      counts = flattenCounts(stats);
      volumePage = normalizePage(counts, volumePage);
      tablePage = normalizePage(counts, tablePage);
      renderPage();
    } catch (error) { bindRetry(root, error, load); }
  }

  function renderPage() {
    const total = counts.reduce((sum, item) => sum + item.value, 0);
    const max = Math.max(...counts.map((item) => item.value), 1);
    root.innerHTML = `${pageHeader('系统状态', '查看服务健康、运行环境与主要数据表规模，验证平台数据完整性。', `<button class="btn btn--ghost" id="refresh-system">${icon('refresh', 16)}刷新状态</button>`, 'SYSTEM OBSERVABILITY')}
      <div class="system-hero"><div class="system-hero__icon">${icon('system', 28)}</div><div><h2>Data Agent Max 服务${health.status === 'UP' ? '运行正常' : '状态待检查'}</h2><p>版本 ${escapeHtml(health.version || '—')} · Java ${escapeHtml(health.javaVersion || '—')} · 已运行 ${escapeHtml(formatDuration(health.uptimeSeconds))}</p></div>${badge(health.status || '未知', health.status === 'UP' ? 'success' : 'warning')}</div>
      <div class="stat-grid">${statCard({ label: '数据库状态', value: health.database || '—', iconName: 'database', hint: '持久化连接', tone: 'teal' })}${statCard({ label: '订单数据', value: formatNumber(health.orderCount), iconName: 'report', hint: '业务订单记录' })}${statCard({ label: '语义指标', value: formatNumber(health.metricCount), iconName: 'metric', hint: '已定义指标', tone: 'purple' })}${statCard({ label: '数据记录总量', value: formatNumber(total), iconName: 'system', hint: '主要数据表合计', tone: 'orange' })}</div>
      <div class="content-grid"><section class="panel col-5"><div class="panel__header"><div><h2>运行环境</h2><p>服务自检返回信息</p></div></div><div class="panel__body"><dl class="definition-list"><div><dt>服务状态</dt><dd>${escapeHtml(health.status)}</dd></div><div><dt>数据库</dt><dd>${escapeHtml(health.database)}</dd></div><div><dt>默认模型</dt><dd>${escapeHtml(health.defaultModel || '—')}</dd></div><div><dt>平台版本</dt><dd>${escapeHtml(health.version)}</dd></div><div><dt>Java 版本</dt><dd>${escapeHtml(health.javaVersion || '—')}</dd></div><div><dt>持续运行</dt><dd>${escapeHtml(formatDuration(health.uptimeSeconds))}</dd></div></dl></div></section>
      <section class="panel col-7"><div class="panel__header"><div><h2>主要表数据量</h2><p>${counts.length} 张核心表 · 共 ${formatNumber(total)} 条记录</p></div>${badge('服务端实时统计', 'brand')}</div><div class="panel__body">${counts.length ? `<div class="volume-list">${volumePage.items.map((item) => `<div class="volume-row"><div class="volume-row__top"><strong>${escapeHtml(tableLabel(item.key))}</strong><span>${escapeHtml(formatNumber(item.value))} 条</span></div><progress class="progress" max="${max}" value="${item.value}" aria-label="${escapeHtml(tableLabel(item.key))} ${item.value} 条"></progress></div>`).join('')}</div>${pagination(volumePage, { label: '表数据量图表分页', name: 'system-volumes' })}` : '<div class="empty-state"><p>暂无表统计数据</p></div>'}</div></section>
      <section class="panel col-12"><div class="panel__header"><div><h2>原始统计数据</h2><p>用于部署验收与数据核验</p></div></div>${dataTable({ rows: tablePage.items, columns: [{ label: '数据表', value: (item) => `<code>${escapeHtml(item.key)}</code>`, html: true }, { label: '业务含义', key: 'key', value: (item) => tableLabel(item.key) }, { label: '记录数', key: 'value', align: 'right', value: (item) => formatNumber(item.value) }] })}${pagination(tablePage, { label: '原始统计数据分页', name: 'system-counts' })}</section></div>`;
    root.querySelector('#refresh-system').addEventListener('click', async () => { root.innerHTML = skeletonPage(4); await load(); });
    bindPagination(root, volumePage, ({ page, size }) => { volumePage = normalizePage(counts, { page, size }); renderPage(); }, 'system-volumes');
    bindPagination(root, tablePage, ({ page, size }) => { tablePage = normalizePage(counts, { page, size }); renderPage(); }, 'system-counts');
  }
  await load();
}

function flattenCounts(stats, prefix = '') {
  return Object.entries(stats || {}).flatMap(([key, value]) => {
    const path = prefix ? `${prefix}.${key}` : key;
    if (typeof value === 'number' || (typeof value === 'string' && /^\d+$/.test(value))) return [{ key: path, value: Number(value) }];
    if (value && typeof value === 'object' && !Array.isArray(value)) return flattenCounts(value, path);
    return [];
  });
}

function tableLabel(key) {
  const name = key.split('.').at(-1);
  return ({ orders: '业务订单', order: '业务订单', users: '平台用户', metrics: '语义指标', knowledge: '知识文档', chat_sessions: '问数会话', chat_messages: '问数消息', audit_logs: '审计日志', audits: '审计日志', reports: '分析报告', alert_rules: '告警规则', alert_events: '告警事件', models: '模型配置', dashboards: '可视化看板', sql_snippets: 'SQL 片段', daily_metric: '每日指标' })[name] || name;
}
