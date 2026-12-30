import test from 'node:test';
import assert from 'node:assert/strict';
import {
  CHART_COLORS, barChart, chartColor, donutChart, lineChart, normalizeSeries, resultChart,
} from '../../../main/resources/static/js/core/charts.js';

test('chart colors wrap safely and reject invalid indices', () => {
  assert.equal(chartColor(0), CHART_COLORS[0]);
  assert.equal(chartColor(CHART_COLORS.length), CHART_COLORS[0]);
  assert.equal(chartColor(2), CHART_COLORS[2]);
  assert.equal(chartColor(-1), CHART_COLORS[0]);
  assert.equal(chartColor(1.5), CHART_COLORS[0]);
});

test('series normalization coerces numbers and clamps negative chart values', () => {
  const rows = normalizeSeries([
    { month: '一月', revenue: '120.5' },
    { month: '二月', revenue: -8 },
    { month: null, revenue: 'bad' },
  ], 'month', 'revenue');
  assert.deepEqual(rows.map(({ label, value }) => ({ label, value })), [
    { label: '一月', value: 120.5 }, { label: '二月', value: 0 }, { label: '—', value: 0 },
  ]);
});

test('line and bar charts are accessible SVG and escape labels', () => {
  const rows = [{ month: '<一月>', revenue: 100 }, { month: '二月', revenue: 180 }];
  const line = lineChart(rows);
  assert.match(line, /^<svg[^>]+role="img"/);
  assert.match(line, /<title[^>]*>趋势图<\/title>/);
  assert.match(line, /&lt;一月&gt;/);
  assert.doesNotMatch(line, /<一月>/);
  assert.match(line, /<polyline/);
  const bar = barChart([{ region: '华东', revenue: 100 }]);
  assert.match(bar, /<rect[^>]+class="chart-bar"/);
  assert.match(bar, /华东/);
});

test('donut chart produces proportional legend and all charts handle empty data', () => {
  const donut = donutChart([{ channel: '线上', revenue: 75 }, { channel: '门店', revenue: 25 }]);
  assert.match(donut, /75.0%/);
  assert.match(donut, /25.0%/);
  assert.match(lineChart([]), /暂无可绘制数据/);
  assert.match(donutChart([{ channel: '空', revenue: 0 }]), /暂无可绘制数据/);
});

test('query result chart maps server x/y columns to supported chart types', () => {
  const result = {
    columns: ['地区', '收入'],
    rows: [['华东', 100], ['华南', 50]],
    chart: { type: 'PIE', x: '地区', y: '收入', title: '地区收入' },
  };
  assert.match(resultChart(result), /地区收入/);
  assert.match(resultChart(result), /66.7%/);
  assert.match(resultChart({ ...result, chart: { ...result.chart, type: 'LINE' } }), /<polyline/);
  assert.equal(resultChart({ ...result, rows: [] }), '');
});
