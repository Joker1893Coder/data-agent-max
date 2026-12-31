import { resultChart } from '../core/charts.js?v=5.0.0';
import { badge, copyText, emptyState, pageHeader, resultTable, toast } from '../core/components.js?v=5.0.0';
import { icon } from '../core/icons.js?v=5.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=5.0.0';
import { can } from '../core/permissions.js?v=5.0.0';
import { escapeHtml, formatDate, formatNumber, safeJson } from '../core/utils.js?v=5.0.0';

const SUGGESTIONS = Object.freeze([
  '各地区的营业收入和订单量表现如何？',
  '最近十二个月的营收趋势是什么？',
  '不同销售渠道的营收占比是多少？',
  '客单价最高的地区有哪些？',
]);

export async function renderChat(ctx) {
  const { root, api, state } = ctx;
  let sessions = [];
  let allSessions = [];
  let sessionPage = normalizePage([], { size: 10 });
  let models = [];
  let currentSessionId = null;
  let messages = [];
  let asking = false;
  const executable = can(state, 'chat.execute');
  const creatable = can(state, 'chat.create');
  const feedbackable = can(state, 'chat.feedback');
  const exportable = can(state, 'chat.export');

  root.innerHTML = `${pageHeader('智能问数', '使用自然语言探索业务数据，查看可解释的生成步骤、SQL 与查询结果。', '', 'CONVERSATIONAL ANALYTICS')}
    <div class="chat-layout">
      <aside class="session-panel" aria-label="问数会话"><div class="session-panel__header">${creatable ? `<button class="btn btn--secondary w-full" id="new-session">${icon('plus', 16)}新建对话</button>` : ''}</div><div class="session-list" id="session-list"><div class="empty-state"><span class="spinner"></span><p>加载会话…</p></div></div></aside>
      <section class="chat-panel" aria-label="智能问数工作区"><div class="chat-toolbar"><strong class="spacer">分析工作台</strong><label class="sr-only" for="chat-model">选择模型</label><select id="chat-model" aria-label="选择模型"><option value="">默认模型</option></select><label class="checkbox-field" title="需要模型支持人工审核流程"><input type="checkbox" id="human-review"><span><strong>人工审核</strong></span></label></div>
        <div class="chat-messages" id="chat-messages" aria-live="polite"></div>
        <div class="chat-composer"><form class="composer-box" id="chat-form"><label class="sr-only" for="chat-question">输入数据问题</label><textarea id="chat-question" rows="1" maxlength="2000" required placeholder="${executable ? '输入你想了解的业务问题，例如：各地区本月营收如何？' : '当前权限策略未授予问数执行权限'}" ${executable ? '' : 'disabled'}></textarea>${executable ? `<button class="btn btn--primary" id="ask-button" type="submit" aria-label="发送问题">${icon('send', 19)}</button>` : ''}</form><div class="composer-hint">Enter 发送 · Shift + Enter 换行 · AI 生成结果请结合业务语境核验</div></div>
      </section>
    </div>`;

  const messagesEl = root.querySelector('#chat-messages');
  const sessionsEl = root.querySelector('#session-list');
  const questionEl = root.querySelector('#chat-question');
  const formEl = root.querySelector('#chat-form');
  const modelEl = root.querySelector('#chat-model');

  function renderWelcome() {
    messagesEl.innerHTML = `<div class="chat-welcome"><div class="chat-welcome__icon">${icon('chat', 30)}</div><h2>今天想探索什么数据？</h2><p>我会理解你的业务问题，生成安全 SQL 并返回可验证的分析结果。</p><div class="suggestions">${SUGGESTIONS.map((question) => `<button class="suggestion" data-question="${escapeHtml(question)}">${icon('metric', 19)}<span>${escapeHtml(question)}</span></button>`).join('')}</div></div>`;
    messagesEl.querySelectorAll('[data-question]').forEach((button) => button.addEventListener('click', () => {
      questionEl.value = button.dataset.question;
      formEl.requestSubmit();
    }));
  }

  function renderSessions() {
    if (!sessions.length) {
      sessionsEl.innerHTML = '<div class="empty-state"><p>暂无历史会话</p><small>提出第一个问题后会自动保存</small></div>';
      return;
    }
    sessionsEl.innerHTML = `${sessions.map((session) => `<button class="session-item ${String(session.id) === String(currentSessionId) ? 'is-active' : ''}" data-session-id="${escapeHtml(session.id)}"><strong>${escapeHtml(session.title || '未命名对话')}</strong><span>${escapeHtml(formatDate(session.updatedAt || session.createdAt))}</span></button>`).join('')}${pagination(sessionPage, { label: '问数会话分页', name: 'chat-sessions' })}`;
    bindPagination(root, sessionPage, ({ page, size }) => { sessionPage = normalizePage(allSessions, { page, size }); sessions = sessionPage.items; renderSessions(); }, 'chat-sessions');
  }

  function normalizeHistory(items) {
    return (items || []).flatMap((item) => {
      const role = String(item.role || item.messageType || '').toLowerCase();
      const result = safeJson(item.resultJson || item.result, item) || item;
      if (role.includes('user') || item.question && !item.answer && !item.sql) return [{ ...item, kind: 'user', text: item.content || item.question }];
      return [{ ...result, ...item, ...((result.columns || result.rows) ? { columns: result.columns, rows: result.rows } : {}), kind: 'assistant', text: item.answer || item.content || result.answer }];
    });
  }

  function renderMessages() {
    if (!messages.length && !asking) { renderWelcome(); return; }
    messagesEl.innerHTML = `${messages.map((message) => message.kind === 'user' ? renderUserMessage(message) : renderAssistantMessage(message)).join('')}${asking ? `<div class="chat-loading" role="status"><span class="spinner"></span><div><strong>正在分析你的问题</strong><div class="text-muted">理解语义、生成 SQL 并执行查询，请稍候…</div></div></div>` : ''}`;
    messagesEl.scrollTop = messagesEl.scrollHeight;
  }

  function renderUserMessage(message) {
    return `<article class="message message--user"><div class="message__content">${escapeHtml(message.text || message.question || '')}</div></article>`;
  }

  function renderAssistantMessage(message) {
    const traceId = message.traceId;
    const steps = message.steps || [];
    const chartMarkup = resultChart(message);
    return `<article class="message"><div class="message__avatar">${icon('model', 18)}</div><div class="message__content">
      <div class="message__answer">${escapeHtml(message.text || message.answer || '查询已完成。')}</div>
      <div class="message__meta">${message.model?.name ? `<span>${icon('model', 12)} ${escapeHtml(message.model.name)}</span>` : ''}${message.executionMs !== undefined ? `<span>耗时 ${formatNumber(message.executionMs)} ms</span>` : ''}${message.confidence !== undefined ? `<span>置信度 ${formatNumber(Number(message.confidence) * 100)}%</span>` : ''}${message.requiresReview ? badge('需要人工审核', 'warning') : ''}</div>
      ${steps.length ? `<details class="steps"><summary>查看分析步骤轨迹（${steps.length}）</summary><div class="step-list">${steps.map((step) => `<div class="step"><span class="step__dot"></span><div class="step__content"><strong>${escapeHtml(step.name || step.status)} <span class="text-muted">${step.durationMs !== undefined ? `${formatNumber(step.durationMs)} ms` : ''}</span></strong><span>${escapeHtml(step.detail || step.status || '')}</span></div></div>`).join('')}</div></details>` : ''}
      ${message.sql ? `<details class="sql-details"><summary>查看生成的 SQL</summary><pre>${escapeHtml(message.sql)}</pre><div class="sql-details__actions"><button class="icon-btn" data-copy-sql="${escapeHtml(message.sql)}" aria-label="复制 SQL">${icon('copy', 16)}</button></div></details>` : ''}
      ${message.columns?.length ? `<div class="message__result"><div class="query-meta"><span>${formatNumber(message.rowCount ?? message.rows?.length)} 行结果</span>${message.totalRows !== undefined ? `<span>总计 ${formatNumber(message.totalRows)} 行</span>` : ''}</div>${resultTable(message)}${chartMarkup ? `<div class="chart-container mt-16">${chartMarkup}</div>` : ''}</div>` : ''}
      <div class="message__actions">${feedbackable && (message.id || message.messageId) ? `<button class="icon-btn ${Number(message.feedback) === 1 ? 'is-active' : ''}" data-feedback="1" data-message-id="${escapeHtml(message.messageId || message.id)}" aria-label="有用">${icon('like', 16)}</button><button class="icon-btn ${Number(message.feedback) === -1 ? 'is-active' : ''}" data-feedback="-1" data-message-id="${escapeHtml(message.messageId || message.id)}" aria-label="需改进">${icon('dislike', 16)}</button>` : ''}${exportable && traceId ? `<button class="btn btn--ghost btn--sm" data-export-trace="${escapeHtml(traceId)}">${icon('download', 14)}下载 CSV</button>` : ''}</div>
    </div></article>`;
  }

  async function selectSession(id) {
    currentSessionId = id;
    messages = [];
    renderSessions();
    messagesEl.innerHTML = '<div class="chat-loading"><span class="spinner"></span>正在加载会话消息…</div>';
    try {
      const history = await api.get(`/chat/sessions/${encodeURIComponent(id)}/messages`);
      messages = normalizeHistory(history);
      renderMessages();
    } catch (error) {
      messagesEl.innerHTML = emptyState('会话加载失败', error.message);
    }
  }

  async function ask(question) {
    if (!executable || asking || !question.trim()) return;
    asking = true;
    messages.push({ kind: 'user', text: question.trim() });
    questionEl.value = '';
    root.querySelector('#ask-button').disabled = true;
    renderMessages();
    try {
      const result = await api.post('/chat/ask', {
        question: question.trim(), sessionId: currentSessionId || undefined,
        modelId: modelEl.value || undefined, execute: true,
        humanReview: root.querySelector('#human-review').checked,
      }, { timeout: 180000 });
      currentSessionId = result.sessionId || currentSessionId;
      messages.push({ ...result, kind: 'assistant', text: result.answer });
      if (!sessions.some((item) => String(item.id) === String(currentSessionId))) {
        try { allSessions = await api.get('/chat/sessions'); sessionPage = normalizePage(allSessions, sessionPage); sessions = sessionPage.items; } catch (_) { /* retain successful result */ }
      }
      renderSessions();
    } catch (error) {
      messages.push({ kind: 'assistant', text: `分析失败：${error.message}${error.traceId ? `\n追踪 ID：${error.traceId}` : ''}` });
      toast(error.message, 'danger', 6000);
    } finally {
      asking = false;
      root.querySelector('#ask-button').disabled = false;
      renderMessages();
      questionEl.focus();
    }
  }

  formEl.addEventListener('submit', (event) => { event.preventDefault(); ask(questionEl.value); });
  questionEl.addEventListener('keydown', (event) => {
    if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) { event.preventDefault(); formEl.requestSubmit(); }
  });
  root.querySelector('#new-session')?.addEventListener('click', async () => {
    try {
      const session = await api.post('/chat/sessions', { title: '新对话' });
      allSessions.unshift(session); sessionPage = normalizePage(allSessions, { ...sessionPage, page: 1 }); sessions = sessionPage.items; currentSessionId = session.id; messages = [];
      renderSessions(); renderWelcome(); questionEl.focus();
    } catch (error) { toast(error.message, 'danger'); }
  });
  sessionsEl.addEventListener('click', (event) => {
    const button = event.target.closest('[data-session-id]');
    if (button && !asking) selectSession(button.dataset.sessionId);
  });
  messagesEl.addEventListener('click', async (event) => {
    const copy = event.target.closest('[data-copy-sql]');
    if (copy) { copyText(copy.dataset.copySql); return; }
    const feedback = event.target.closest('[data-feedback]');
    if (feedback) {
      try {
        await api.post(`/chat/messages/${encodeURIComponent(feedback.dataset.messageId)}/feedback`, { feedback: Number(feedback.dataset.feedback) });
        const message = messages.find((item) => String(item.messageId || item.id) === feedback.dataset.messageId);
        if (message) message.feedback = Number(feedback.dataset.feedback);
        renderMessages(); toast('感谢你的反馈');
      } catch (error) { toast(error.message, 'danger'); }
      return;
    }
    const exportButton = event.target.closest('[data-export-trace]');
    if (exportButton) {
      exportButton.disabled = true;
      try { await api.download(`/export/query/${encodeURIComponent(exportButton.dataset.exportTrace)}.csv`, 'query-result.csv'); toast('CSV 已开始下载'); }
      catch (error) { toast(error.message, 'danger'); }
      finally { exportButton.disabled = false; }
    }
  });

  renderWelcome();
  try {
    [allSessions, models] = await Promise.all([api.get('/chat/sessions'), api.get('/models')]);
    sessionPage = normalizePage(allSessions, sessionPage); sessions = sessionPage.items;
    modelEl.innerHTML = `<option value="">默认模型</option>${models.map((model) => `<option value="${escapeHtml(model.id)}">${escapeHtml(model.name)} · ${escapeHtml(model.provider)}</option>`).join('')}`;
    renderSessions();
  } catch (error) {
    sessionsEl.innerHTML = emptyState('会话暂不可用', error.message);
    toast(error.message, 'warning');
  }
}
