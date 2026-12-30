import { escapeHtml, formatDate, initials, toCSV } from './utils.js?v=4.0.0';
import { icon } from './icons.js?v=4.0.0';

export function pageHeader(title, description, actions = '', eyebrow = '') {
  return `<div class="page-header"><div>${eyebrow ? `<div class="eyebrow">${escapeHtml(eyebrow)}</div>` : ''}<h1>${escapeHtml(title)}</h1><p>${escapeHtml(description)}</p></div>${actions ? `<div class="page-actions">${actions}</div>` : ''}</div>`;
}

export function statCard({ label, value, iconName = 'metric', trend, hint = '', tone = 'indigo' }) {
  const numericTrend = Number(trend);
  const trendHtml = trend !== undefined && trend !== null && Number.isFinite(numericTrend)
    ? `<span class="stat-trend ${numericTrend >= 0 ? 'positive' : 'negative'}">${numericTrend >= 0 ? '↑' : '↓'} ${Math.abs(numericTrend * (Math.abs(numericTrend) <= 1 ? 100 : 1)).toFixed(1)}%</span>` : '';
  return `<article class="stat-card"><div class="stat-card__top"><span class="stat-icon stat-icon--${tone}">${icon(iconName, 21)}</span>${trendHtml}</div><div class="stat-value">${escapeHtml(value)}</div><div class="stat-label">${escapeHtml(label)}</div>${hint ? `<div class="stat-hint">${escapeHtml(hint)}</div>` : ''}</article>`;
}

export function badge(value, tone) {
  const text = String(value ?? '—');
  const inferred = tone || (['成功', '正常', '启用', '已完成', 'SUCCESS', 'UP', 'COMPLETED', 'ENABLED', 'true'].includes(text) ? 'success'
    : ['失败', '错误', '禁用', 'FAILED', 'DOWN', 'DISABLED', 'false'].includes(text) ? 'danger'
      : ['进行中', '待审核', '警告', 'RUNNING', 'PENDING', 'WARNING'].includes(text) ? 'warning' : 'neutral');
  return `<span class="badge badge--${inferred}"><span class="badge-dot"></span>${escapeHtml(text)}</span>`;
}

export function skeletonPage(cards = 4) {
  return `<div class="page-skeleton" role="status" aria-label="正在加载"><div class="skeleton skeleton-title"></div><div class="skeleton skeleton-subtitle"></div><div class="stat-grid">${Array.from({ length: cards }, () => '<div class="skeleton skeleton-card"></div>').join('')}</div><div class="skeleton skeleton-panel"></div></div>`;
}

export function emptyState(title = '暂无数据', description = '当前没有可展示的内容', action = '') {
  return `<div class="empty-state"><div class="empty-illustration">${icon('database', 34)}</div><h3>${escapeHtml(title)}</h3><p>${escapeHtml(description)}</p>${action}</div>`;
}

export function errorState(error, retryId = 'retry-page') {
  return `<div class="error-state" role="alert"><div class="error-state__icon">${icon('error', 28)}</div><h3>内容加载失败</h3><p>${escapeHtml(error?.message || '请稍后重试')}</p>${error?.traceId ? `<code>追踪 ID：${escapeHtml(error.traceId)}</code>` : ''}<button class="btn btn--secondary" id="${retryId}">${icon('refresh', 16)}重新加载</button></div>`;
}

export function bindRetry(root, error, retry) {
  root.innerHTML = errorState(error);
  root.querySelector('#retry-page')?.addEventListener('click', retry, { once: true });
}

export function dataTable({ columns, rows, empty = '暂无数据', caption = '', compact = false }) {
  if (!rows?.length) return emptyState(empty, '调整筛选条件或稍后再试');
  return `<div class="table-scroll"><table class="data-table ${compact ? 'data-table--compact' : ''}">${caption ? `<caption>${escapeHtml(caption)}</caption>` : ''}<thead><tr>${columns.map((column) => `<th scope="col" class="${column.align ? `text-${column.align}` : ''}">${escapeHtml(column.label)}</th>`).join('')}</tr></thead><tbody>${rows.map((row, rowIndex) => `<tr>${columns.map((column) => {
    const value = typeof column.value === 'function' ? column.value(row, rowIndex) : row?.[column.key];
    return `<td class="${column.align ? `text-${column.align}` : ''} ${column.nowrap ? 'nowrap' : ''}">${column.html ? (value ?? '') : escapeHtml(value ?? '—')}</td>`;
  }).join('')}</tr>`).join('')}</tbody></table></div>`;
}

export function resultTable(result, maxRows = 100) {
  const columns = result?.columns || [];
  const rows = result?.rows || [];
  if (!columns.length || !rows.length) return emptyState('查询未返回记录', '可以调整问题或 SQL 后重新查询');
  return `<div class="table-scroll result-table"><table class="data-table data-table--compact"><caption class="sr-only">查询结果，共 ${rows.length} 行</caption><thead><tr><th scope="col" class="row-number">#</th>${columns.map((column) => `<th scope="col">${escapeHtml(column)}</th>`).join('')}</tr></thead><tbody>${rows.slice(0, maxRows).map((row, index) => `<tr><td class="row-number">${index + 1}</td>${columns.map((_, cellIndex) => `<td>${escapeHtml(row[cellIndex] ?? 'NULL')}</td>`).join('')}</tr>`).join('')}</tbody></table></div>${rows.length > maxRows ? `<p class="table-note">仅预览前 ${maxRows} 行，共 ${rows.length} 行；下载 CSV 查看完整结果。</p>` : ''}`;
}

export function toast(message, type = 'success', duration = 3600) {
  const region = document.querySelector('#toast-region');
  if (!region) return;
  const item = document.createElement('div');
  item.className = `toast toast--${type}`;
  item.setAttribute('role', type === 'danger' ? 'alert' : 'status');
  item.innerHTML = `<span class="toast__icon">${icon(type === 'success' ? 'check' : type === 'danger' ? 'error' : 'info', 19)}</span><span class="toast__message">${escapeHtml(message)}</span><button class="icon-btn toast__close" aria-label="关闭通知">${icon('close', 16)}</button>`;
  region.append(item);
  requestAnimationFrame(() => item.classList.add('is-visible'));
  const remove = () => { item.classList.remove('is-visible'); setTimeout(() => item.remove(), 180); };
  const timer = setTimeout(remove, duration);
  item.querySelector('button').addEventListener('click', () => { clearTimeout(timer); remove(); });
}

export function openModal({ title, description = '', content, submitText = '保存', size = '', onSubmit, danger = false }) {
  const host = document.querySelector('#modal-root');
  const dialog = document.createElement('dialog');
  dialog.className = `modal ${size ? `modal--${size}` : ''}`;
  dialog.setAttribute('aria-labelledby', 'modal-title');
  dialog.innerHTML = `<form method="dialog" class="modal__form"><div class="modal__header"><div><h2 id="modal-title">${escapeHtml(title)}</h2>${description ? `<p>${escapeHtml(description)}</p>` : ''}</div><button type="button" class="icon-btn" data-close aria-label="关闭对话框">${icon('close', 20)}</button></div><div class="modal__body">${content}</div><div class="modal__footer"><button type="button" class="btn btn--ghost" data-close>取消</button>${onSubmit ? `<button type="submit" class="btn ${danger ? 'btn--danger' : 'btn--primary'}" data-submit>${escapeHtml(submitText)}</button>` : ''}</div></form>`;
  host.append(dialog);
  const close = () => { dialog.close(); dialog.remove(); };
  dialog.querySelectorAll('[data-close]').forEach((button) => button.addEventListener('click', close));
  dialog.addEventListener('click', (event) => {
    if (event.target === dialog) {
      const rect = dialog.getBoundingClientRect();
      if (event.clientX < rect.left || event.clientX > rect.right || event.clientY < rect.top || event.clientY > rect.bottom) close();
    }
  });
  dialog.addEventListener('cancel', (event) => { event.preventDefault(); close(); });
  if (onSubmit) {
    dialog.querySelector('form').addEventListener('submit', async (event) => {
      event.preventDefault();
      const form = event.currentTarget;
      if (!form.reportValidity()) return;
      const button = form.querySelector('[data-submit]');
      button.disabled = true;
      const original = button.innerHTML;
      button.innerHTML = '<span class="spinner"></span>处理中';
      try { await onSubmit(new FormData(form), form, close); }
      catch (error) { toast(error.message || '操作失败', 'danger', 6000); }
      finally { if (dialog.isConnected) { button.disabled = false; button.innerHTML = original; } }
    });
  } else {
    dialog.querySelector('form').addEventListener('submit', (event) => event.preventDefault());
  }
  dialog.showModal();
  requestAnimationFrame(() => (dialog.querySelector('.modal__body input:not([type="hidden"]), .modal__body textarea, .modal__body select') || dialog.querySelector('[data-close]'))?.focus());
  return { dialog, form: dialog.querySelector('form'), close };
}

export function confirmDialog({ title = '确认操作', message, confirmText = '确认', danger = false }) {
  return new Promise((resolve) => {
    let settled = false;
    const modal = openModal({
      title,
      content: `<div class="confirm-message">${icon(danger ? 'alert' : 'info', 24)}<p>${escapeHtml(message)}</p></div>`,
      submitText: confirmText,
      danger,
      onSubmit: async (_data, _form, close) => { settled = true; close(); resolve(true); },
    });
    modal.dialog.addEventListener('close', () => { if (!settled) resolve(false); }, { once: true });
  });
}

export function field(name, label, { type = 'text', value = '', required = false, placeholder = '', options, help = '', rows = 4, min, max, step, autocomplete } = {}) {
  const attrs = `${required ? 'required' : ''} ${min !== undefined ? `min="${min}"` : ''} ${max !== undefined ? `max="${max}"` : ''} ${step !== undefined ? `step="${step}"` : ''} ${autocomplete ? `autocomplete="${autocomplete}"` : ''}`;
  let control;
  if (options) {
    control = `<select id="field-${name}" name="${name}" ${attrs}>${options.map((option) => {
      const item = typeof option === 'object' ? option : { value: option, label: option };
      return `<option value="${escapeHtml(item.value)}" ${String(item.value) === String(value) ? 'selected' : ''}>${escapeHtml(item.label)}</option>`;
    }).join('')}</select>`;
  } else if (type === 'textarea') {
    control = `<textarea id="field-${name}" name="${name}" rows="${rows}" placeholder="${escapeHtml(placeholder)}" ${attrs}>${escapeHtml(value)}</textarea>`;
  } else {
    control = `<input id="field-${name}" name="${name}" type="${type}" value="${escapeHtml(value)}" placeholder="${escapeHtml(placeholder)}" ${attrs}>`;
  }
  return `<label class="form-field" for="field-${name}"><span class="form-label">${escapeHtml(label)}${required ? '<span class="required" aria-hidden="true">*</span>' : ''}</span>${control}${help ? `<small>${escapeHtml(help)}</small>` : ''}</label>`;
}

export function checkbox(name, label, checked = false, help = '') {
  return `<label class="checkbox-field"><input type="checkbox" name="${name}" ${checked ? 'checked' : ''}><span><strong>${escapeHtml(label)}</strong>${help ? `<small>${escapeHtml(help)}</small>` : ''}</span></label>`;
}

export function formValues(data, form) {
  const values = Object.fromEntries(data.entries());
  form.querySelectorAll('input[type="checkbox"][name]').forEach((input) => { values[input.name] = input.checked; });
  return values;
}

export function downloadCSV(columns, rows, filename = 'query-result.csv') {
  const blob = new Blob([toCSV(columns, rows)], { type: 'text/csv;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url; link.download = filename; link.hidden = true;
  document.body.append(link); link.click(); link.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

export async function copyText(text) {
  try { await navigator.clipboard.writeText(text); toast('已复制到剪贴板'); }
  catch (_) { toast('浏览器未允许复制，请手动选择文本', 'warning'); }
}

export function userAvatar(user, size = '') {
  return `<span class="avatar ${size ? `avatar--${size}` : ''}" aria-hidden="true">${escapeHtml(initials(user?.displayName || user?.username))}</span>`;
}

export function timeCell(value) {
  return `<span class="text-secondary nowrap">${escapeHtml(formatDate(value))}</span>`;
}
