import test from 'node:test';
import assert from 'node:assert/strict';
import { normalizePage, pageWindow, pagination } from '../../../main/resources/static/js/core/pagination.js';

test('legacy arrays are sliced locally with accurate totals', () => {
  const values = Array.from({ length: 23 }, (_, id) => ({ id }));
  const result = normalizePage(values, { page: 3, size: 10 });
  assert.deepEqual(result.items.map((item) => item.id), [20, 21, 22]);
  assert.equal(result.total, 23);
  assert.equal(result.totalPages, 3);
  assert.equal(result.server, false);
  assert.equal(normalizePage(values, { page: 99, size: 20 }).page, 2);
});

test('PageResponse items and counts are preserved without slicing twice', () => {
  const result = normalizePage({ items: [{ id: 11 }, { id: 12 }], page: 2, size: 2, total: 5, totalPages: 3 });
  assert.deepEqual(result.items.map((item) => item.id), [11, 12]);
  assert.equal(result.page, 2);
  assert.equal(result.totalPages, 3);
  assert.equal(result.server, true);
});

test('page windows include boundaries and accessible page metadata', () => {
  assert.deepEqual(pageWindow(5, 10), [1, 'ellipsis-start', 3, 4, 5, 6, 7, 'ellipsis-end', 10]);
  assert.deepEqual(pageWindow(1, 3), [1, 2, 3]);
  const html = pagination({ items: [], page: 2, size: 20, total: 100, totalPages: 5 }, { label: '用户分页' });
  assert.match(html, /aria-label="用户分页"/);
  assert.match(html, /aria-current="page"/);
  assert.match(html, /上一页/);
  assert.match(html, /下一页/);
  assert.match(html, /每页显示条数/);
  assert.match(html, /共 100 条/);
});
