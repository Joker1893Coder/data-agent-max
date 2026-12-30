import { escapeHtml } from './utils.js?v=4.0.0';

export const PAGE_SIZES = Object.freeze([10, 20, 50]);

function positiveInteger(value, fallback) {
  const number = Number(value);
  return Number.isFinite(number) && number > 0 ? Math.floor(number) : fallback;
}

function itemsFrom(payload, keys) {
  if (Array.isArray(payload)) return payload;
  if (Array.isArray(payload?.items)) return payload.items;
  for (const key of keys) if (Array.isArray(payload?.[key])) return payload[key];
  return [];
}

/**
 * Normalize both PageResponse and legacy list payloads. Server responses keep
 * their items; arrays and legacy wrappers are sliced locally for the same UX.
 */
export function normalizePage(payload, { page = 1, size = 10, keys = [] } = {}) {
  const requestedSize = positiveInteger(size, 10);
  const requestedPage = positiveInteger(page, 1);
  const source = itemsFrom(payload, Array.isArray(keys) ? keys : [keys]);
  const server = !Array.isArray(payload) && Array.isArray(payload?.items)
    && ['page', 'size', 'total', 'totalPages'].some((key) => Object.hasOwn(payload, key));
  const pageSize = server ? positiveInteger(payload.size, requestedSize) : requestedSize;
  const total = server
    ? Math.max(source.length, Math.max(0, Number(payload.total) || 0))
    : source.length;
  const totalPages = Math.max(1, Math.ceil(total / pageSize));
  const currentPage = Math.min(server ? positiveInteger(payload.page, requestedPage) : requestedPage, totalPages);
  const items = server ? source : source.slice((currentPage - 1) * pageSize, currentPage * pageSize);
  return { items, page: currentPage, size: pageSize, total, totalPages, server };
}

export function pageWindow(page, totalPages, visible = 7) {
  const last = Math.max(1, positiveInteger(totalPages, 1));
  const current = Math.min(Math.max(1, positiveInteger(page, 1)), last);
  if (last <= visible) return Array.from({ length: last }, (_, index) => index + 1);
  const innerCount = Math.max(1, visible - 2);
  let start = Math.max(2, current - Math.floor(innerCount / 2));
  let end = Math.min(last - 1, start + innerCount - 1);
  start = Math.max(2, end - innerCount + 1);
  const pages = [1];
  if (start > 2) pages.push('ellipsis-start');
  for (let value = start; value <= end; value += 1) pages.push(value);
  if (end < last - 1) pages.push('ellipsis-end');
  pages.push(last);
  return pages;
}

export function pagination(info, { label = '列表分页', name = 'list', pageSizes = PAGE_SIZES } = {}) {
  const state = normalizePage(info || [], info || {});
  const sizes = [...new Set([...pageSizes, state.size])].sort((a, b) => a - b);
  const pages = pageWindow(state.page, state.totalPages);
  const first = state.total ? (state.page - 1) * state.size + 1 : 0;
  const last = Math.min(state.page * state.size, state.total);
  return `<nav class="pagination" data-pagination-nav="${escapeHtml(name)}" aria-label="${escapeHtml(label)}">
    <div class="pagination__summary" aria-live="polite"><strong>共 ${state.total} 条</strong><span>第 ${first}–${last} 条 · ${state.page}/${state.totalPages} 页</span></div>
    <div class="pagination__controls">
      <button type="button" class="pagination__button" data-page="previous" aria-label="上一页" ${state.page <= 1 ? 'disabled' : ''}>‹<span>上一页</span></button>
      <div class="pagination__pages">${pages.map((value) => typeof value !== 'number'
    ? '<span class="pagination__ellipsis" aria-hidden="true">…</span>'
    : `<button type="button" class="pagination__button pagination__number ${value === state.page ? 'is-active' : ''}" data-page="${value}" aria-label="第 ${value} 页" ${value === state.page ? 'aria-current="page"' : ''}>${value}</button>`).join('')}</div>
      <button type="button" class="pagination__button" data-page="next" aria-label="下一页" ${state.page >= state.totalPages ? 'disabled' : ''}><span>下一页</span>›</button>
    </div>
    <label class="pagination__size"><span>每页</span><select data-page-size aria-label="每页显示条数">${sizes.map((size) => `<option value="${size}" ${size === state.size ? 'selected' : ''}>${size} 条</option>`).join('')}</select></label>
  </nav>`;
}

/** Bind one named pagination instance. Callback receives {page,size}. */
export function bindPagination(root, info, onChange, name = 'list') {
  const nav = root.querySelector(`[data-pagination-nav="${CSS.escape(name)}"]`);
  if (!nav) return;
  const change = (page, size = info.size) => {
    const nextPage = Math.min(Math.max(1, Number(page) || 1), Math.max(1, info.totalPages));
    if (nextPage === info.page && Number(size) === info.size) return;
    const result = onChange({ page: nextPage, size: Number(size) || info.size });
    Promise.resolve(result).then(() => {
      root.querySelector(`[data-pagination-nav="${CSS.escape(name)}"] [data-page="${nextPage}"]`)?.focus();
    }).catch(() => { /* the view owns error rendering */ });
  };
  nav.addEventListener('click', (event) => {
    const button = event.target.closest('[data-page]');
    if (!button || button.disabled) return;
    const value = button.dataset.page;
    change(value === 'previous' ? info.page - 1 : value === 'next' ? info.page + 1 : Number(value));
  });
  nav.querySelector('[data-page-size]')?.addEventListener('change', (event) => change(1, event.target.value));
  nav.addEventListener('keydown', (event) => {
    if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key) || event.target.matches('select')) return;
    event.preventDefault();
    if (event.key === 'Home') change(1);
    else if (event.key === 'End') change(info.totalPages);
    else change(info.page + (event.key === 'ArrowRight' ? 1 : -1));
  });
}
