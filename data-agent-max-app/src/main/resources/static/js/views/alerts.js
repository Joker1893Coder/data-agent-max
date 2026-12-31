import { badge, bindRetry, checkbox, dataTable, emptyState, field, formValues, openModal, pageHeader, skeletonPage, toast } from '../core/components.js?v=5.0.0';
import { icon } from '../core/icons.js?v=5.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=5.0.0';
import { can } from '../core/permissions.js?v=5.0.0';
import { escapeHtml, formatDate, formatNumber } from '../core/utils.js?v=5.0.0';

export async function renderAlerts(ctx) {
  const { root, api, state } = ctx;
  let data = { rules: [], events: [] };
  let metrics = [];
  let rulePage = normalizePage([], { size: 10 });
  let eventPage = normalizePage([], { size: 10 });
  const creatable = can(state, 'alerts.create');
  const evaluable = can(state, 'alerts.evaluate');
  root.innerHTML = skeletonPage(3);

  async function load() {
    try {
      [data, metrics] = await Promise.all([api.get('/alerts'), api.get('/metrics')]);
      rulePage = normalizePage(data.rules || [], rulePage);
      eventPage = normalizePage(data.events || [], eventPage);
      render();
    } catch (error) { bindRetry(root, error, load); }
  }

  function render() {
    const rules = data.rules || [];
    const events = data.events || [];
    root.innerHTML = `${pageHeader('告警中心', '配置关键指标阈值，持续跟踪触发事件与通知渠道。', `<div class="cluster">${evaluable ? `<button class="btn btn--secondary" id="evaluate-alerts">${icon('play', 16)}立即评估</button>` : ''}${creatable ? `<button class="btn btn--primary" id="create-alert">${icon('plus', 16)}新建规则</button>` : ''}</div>`, 'MONITORING & ALERTS')}
      <div class="alert-summary"><div class="alert-summary__item"><div class="stat-icon">${icon('alert', 20)}</div><div><strong>${rules.length}</strong><span>告警规则</span></div></div><div class="alert-summary__item"><div class="stat-icon stat-icon--teal">${icon('check', 20)}</div><div><strong>${rules.filter((rule) => rule.enabled !== false).length}</strong><span>已启用规则</span></div></div><div class="alert-summary__item"><div class="stat-icon stat-icon--orange">${icon('audit', 20)}</div><div><strong>${events.length}</strong><span>历史触发事件</span></div></div></div>
      <div class="content-grid"><section class="panel col-7"><div class="panel__header"><div><h2>告警规则</h2><p>基于最新 daily_metric 数据评估</p></div></div>${renderRules()}${pagination(rulePage, { label: '告警规则分页', name: 'alert-rules' })}</section><section class="panel col-5"><div class="panel__header"><div><h2>触发事件</h2><p>最近保存的告警记录</p></div></div>${renderEvents()}</section></div>`;
    root.querySelector('#create-alert')?.addEventListener('click', openEditor);
    bindPagination(root, rulePage, ({ page, size }) => { rulePage = normalizePage(data.rules || [], { page, size }); render(); }, 'alert-rules');
    bindPagination(root, eventPage, ({ page, size }) => { eventPage = normalizePage(data.events || [], { page, size }); render(); }, 'alert-events');
    root.querySelector('#evaluate-alerts')?.addEventListener('click', async (event) => {
      const button = event.currentTarget; button.disabled = true; button.innerHTML = '<span class="spinner"></span>评估中';
      try { await api.post('/alerts/evaluate', {}); toast('所有启用规则已完成评估'); await load(); }
      catch (error) { toast(error.message, 'danger'); }
      finally { if (button.isConnected) { button.disabled = false; button.innerHTML = `${icon('play', 16)}立即评估`; } }
    });
  }

  function renderRules() {
    return dataTable({
      rows: rulePage.items, empty: '暂无告警规则',
      columns: [
        { label: '规则名称', value: (rule) => `<div class="primary-cell">${escapeHtml(rule.name)}</div><code>${escapeHtml(rule.metricCode)}</code>`, html: true },
        { label: '触发条件', value: (rule) => `${escapeHtml(rule.operator)} ${escapeHtml(formatNumber(rule.thresholdValue))}`, html: true },
        { label: '通知渠道', value: (rule) => badge(rule.channel, 'brand'), html: true },
        { label: '状态', value: (rule) => badge(rule.enabled === false ? '禁用' : '启用', rule.enabled === false ? 'neutral' : 'success'), html: true },
      ],
    });
  }

  function renderEvents() {
    if (!eventPage.total) return emptyState('暂无触发事件', '规则评估后产生的告警会记录在这里');
    return `<div class="panel__body"><div class="audit-list">${eventPage.items.map((event) => `<article class="audit-item"><div class="audit-item__icon">${icon('alert', 16)}</div><div class="audit-item__body"><strong>${escapeHtml(event.ruleName || event.name || event.metricCode || '指标告警')}</strong><span>${escapeHtml(event.message || `${event.metricCode || ''} ${event.operator || ''} ${event.thresholdValue ?? ''}`)}</span><div class="cluster">${badge(event.status || 'TRIGGERED', 'warning')}<span>${escapeHtml(formatDate(event.createdAt || event.triggeredAt))}</span></div></div></article>`).join('')}</div>${pagination(eventPage, { label: '告警事件分页', name: 'alert-events' })}</div>`;
  }

  function openEditor() {
    openModal({
      title: '新建告警规则', description: '每次评估会使用最新日期的指标数据。', submitText: '创建规则',
      content: `<div class="form-stack">${field('name', '规则名称', { required: true, placeholder: '例如：日营收异常下降' })}${field('metricCode', '监控指标', { required: true, options: metrics.map((metric) => ({ value: metric.code, label: `${metric.name}（${metric.code}）` })) })}<div class="form-grid">${field('operator', '比较运算符', { options: ['>', '>=', '<', '<=', '='], value: '<', required: true })}${field('thresholdValue', '阈值', { type: 'number', step: 'any', required: true, placeholder: '0' })}</div>${field('channel', '通知渠道', { options: [{ value: 'IN_APP', label: '系统内通知' }, { value: 'EMAIL', label: '电子邮件（预留元数据）' }, { value: 'WEBHOOK', label: 'Webhook（预留元数据）' }], value: 'IN_APP', required: true, help: '当前版本将评估结果写入站内事件；外部通知需配置独立通知 Worker' })}${checkbox('enabled', '立即启用', true, '启用后会在下次评估时检查此规则')}</div>`,
      onSubmit: async (formData, form, close) => {
        const values = formValues(formData, form);
        values.thresholdValue = Number(values.thresholdValue);
        await api.post('/alerts/rules', values);
        close(); toast('告警规则已创建'); await load();
      },
    });
  }
  await load();
}
