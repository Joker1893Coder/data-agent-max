import test from 'node:test';
import assert from 'node:assert/strict';
import {
  escapeHtml, formatCompactNumber, formatCurrency, formatDuration, formatNumber,
  formatPercent, parseTags, safeJson, toCSV, truncate,
} from '../../../main/resources/static/js/core/utils.js';

test('escapeHtml escapes markup-sensitive characters', () => {
  assert.equal(escapeHtml('<script a="1">Tom & \'Jerry\'</script>'), '&lt;script a=&quot;1&quot;&gt;Tom &amp; &#39;Jerry&#39;&lt;/script&gt;');
  assert.equal(escapeHtml(null), '');
});

test('number, currency, compact and percent formatting handle real values and blanks', () => {
  assert.equal(formatNumber(12345.678), '12,345.68');
  assert.equal(formatNumber(undefined), '—');
  assert.equal(formatNumber('not-a-number'), '—');
  assert.match(formatCurrency(123456), /12[,.]345|123,456/);
  assert.match(formatCompactNumber(12000), /1.2万|12K/);
  assert.equal(formatPercent(0.125, { signed: true }), '+12.5%');
  assert.equal(formatPercent(-0.08), '-8.0%');
  assert.equal(formatPercent(12.5, { alreadyPercent: true }), '12.5%');
});

test('duration and truncation remain human readable', () => {
  assert.equal(formatDuration(42), '42 秒');
  assert.equal(formatDuration(65), '1 分 5 秒');
  assert.equal(formatDuration(3661), '1 小时 1 分');
  assert.equal(formatDuration(-1), '—');
  assert.equal(truncate('营业收入分析', 5), '营业收入…');
  assert.equal(truncate('营收', 5), '营收');
});

test('CSV exports UTF-8 BOM, escaped cells, object rows and formula protection', () => {
  const csv = toCSV(['名称', '备注'], [
    ['华东', '含,逗号'],
    ['"重点"', '第一行\n第二行'],
    ['=SUM(A1:A2)', null],
  ]);
  assert.ok(csv.startsWith('\uFEFF名称,备注\r\n'));
  assert.ok(csv.includes('华东,"含,逗号"'));
  assert.ok(csv.includes('"""重点""","第一行\n第二行"'));
  assert.ok(csv.includes("'=SUM(A1:A2),"));
  assert.ok(csv.endsWith("'=SUM(A1:A2),"));
  assert.equal(toCSV(['a', 'b'], [{ a: 1, b: { c: 2 } }]), '\uFEFFa,b\r\n1,"{""c"":2}"');
  assert.equal(toCSV(['change', 'text'], [[-12.5, '-12.5']]), "\uFEFFchange,text\r\n-12.5,'-12.5");
});

test('tags and JSON parsing are defensive', () => {
  assert.deepEqual(parseTags('财务, 营收，月度,, '), ['财务', '营收', '月度']);
  assert.deepEqual(parseTags(['地区', ' 渠道 ']), ['地区', '渠道']);
  assert.deepEqual(safeJson('{"rows":[1]}'), { rows: [1] });
  assert.equal(safeJson('broken', null), null);
  assert.deepEqual(safeJson(null, {}), {});
});
