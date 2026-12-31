import { escapeHtml, formatCompactNumber, formatNumber } from './utils.js?v=5.0.0';

export const CHART_COLORS = Object.freeze(['#5b6cff', '#16b8a6', '#f59e5b', '#8b5cf6', '#3b9eff', '#ec6a8a', '#94a3b8']);

export function chartColor(index, total = CHART_COLORS.length) {
  if (!Number.isInteger(index) || index < 0 || total <= 0) return CHART_COLORS[0];
  return CHART_COLORS[index % Math.max(1, Math.min(total, CHART_COLORS.length))];
}

export function normalizeSeries(rows, labelKey, valueKey) {
  return (rows || []).map((row) => ({
    label: String(row?.[labelKey] ?? '—'),
    value: Math.max(0, Number(row?.[valueKey]) || 0),
    raw: row,
  }));
}

function svgShell(content, title, className = '') {
  const id = `chart-${Math.random().toString(36).slice(2, 8)}`;
  return `<svg class="chart-svg ${className}" viewBox="0 0 720 300" role="img" aria-labelledby="${id}" preserveAspectRatio="xMidYMid meet"><title id="${id}">${escapeHtml(title)}</title>${content}</svg>`;
}

function emptyChart(title) {
  return svgShell('<text x="360" y="150" text-anchor="middle" class="chart-empty">暂无可绘制数据</text>', title);
}

export function lineChart(rows, { labelKey = 'month', valueKey = 'revenue', title = '趋势图', currency = false } = {}) {
  const series = normalizeSeries(rows, labelKey, valueKey);
  if (!series.length) return emptyChart(title);
  const width = 720; const height = 300;
  const pad = { left: 62, right: 24, top: 28, bottom: 52 };
  const innerW = width - pad.left - pad.right; const innerH = height - pad.top - pad.bottom;
  const max = Math.max(...series.map((item) => item.value), 1);
  const points = series.map((item, index) => ({
    ...item,
    x: pad.left + (series.length === 1 ? innerW / 2 : index * innerW / (series.length - 1)),
    y: pad.top + innerH - item.value / max * innerH,
  }));
  const line = points.map((point) => `${point.x.toFixed(1)},${point.y.toFixed(1)}`).join(' ');
  const area = `${pad.left},${pad.top + innerH} ${line} ${points.at(-1).x},${pad.top + innerH}`;
  const grid = Array.from({ length: 5 }, (_, index) => {
    const y = pad.top + index * innerH / 4;
    const value = max * (1 - index / 4);
    return `<line x1="${pad.left}" y1="${y}" x2="${width - pad.right}" y2="${y}" class="chart-grid"/><text x="${pad.left - 10}" y="${y + 4}" text-anchor="end" class="chart-axis">${escapeHtml(formatCompactNumber(value))}</text>`;
  }).join('');
  const labelStep = Math.max(1, Math.ceil(series.length / 8));
  const labels = points.map((point, index) => index % labelStep === 0 || index === points.length - 1
    ? `<text x="${point.x}" y="${height - 20}" text-anchor="middle" class="chart-axis">${escapeHtml(point.label)}</text>` : '').join('');
  const dots = points.map((point) => `<g><circle cx="${point.x}" cy="${point.y}" r="4" class="chart-point"><title>${escapeHtml(point.label)}：${escapeHtml(currency ? formatNumber(point.value) : formatNumber(point.value))}</title></circle></g>`).join('');
  return svgShell(`<defs><linearGradient id="area-fill" x1="0" y1="0" x2="0" y2="1"><stop offset="0%" stop-color="#5b6cff" stop-opacity=".28"/><stop offset="100%" stop-color="#5b6cff" stop-opacity=".01"/></linearGradient></defs>${grid}<polygon points="${area}" fill="url(#area-fill)"/><polyline points="${line}" class="chart-line"/>${dots}${labels}`, title, 'chart-line-svg');
}

export function barChart(rows, { labelKey = 'region', valueKey = 'revenue', title = '柱状图', horizontal = true } = {}) {
  const source = normalizeSeries(rows, labelKey, valueKey);
  if (!source.length) return emptyChart(title);
  const series = source.slice(0, 10);
  const max = Math.max(...series.map((item) => item.value), 1);
  if (horizontal) {
    const rowH = Math.min(44, 230 / series.length);
    const bars = series.map((item, index) => {
      const y = 25 + index * rowH;
      const width = Math.max(2, item.value / max * 430);
      return `<text x="100" y="${y + 15}" text-anchor="end" class="chart-label">${escapeHtml(item.label)}</text><rect x="118" y="${y}" width="${width}" height="22" rx="6" fill="${chartColor(index)}" class="chart-bar"><title>${escapeHtml(item.label)}：${escapeHtml(formatNumber(item.value))}</title></rect><text x="${Math.min(680, 126 + width)}" y="${y + 16}" class="chart-value">${escapeHtml(formatCompactNumber(item.value))}</text>`;
    }).join('');
    return svgShell(bars, title, 'chart-bar-svg');
  }
  const innerW = 620; const innerH = 205; const baseY = 245; const startX = 64;
  const slot = innerW / series.length; const barW = Math.min(56, slot * 0.62);
  const bars = series.map((item, index) => {
    const height = Math.max(2, item.value / max * innerH);
    const x = startX + index * slot + (slot - barW) / 2;
    return `<rect x="${x}" y="${baseY - height}" width="${barW}" height="${height}" rx="6" fill="${chartColor(index)}" class="chart-bar"><title>${escapeHtml(item.label)}：${escapeHtml(formatNumber(item.value))}</title></rect><text x="${x + barW / 2}" y="270" text-anchor="middle" class="chart-axis">${escapeHtml(item.label.slice(0, 9))}</text>`;
  }).join('');
  return svgShell(`<line x1="50" y1="${baseY}" x2="694" y2="${baseY}" class="chart-grid"/>${bars}`, title);
}

export function donutChart(rows, { labelKey = 'channel', valueKey = 'revenue', title = '占比图' } = {}) {
  const series = normalizeSeries(rows, labelKey, valueKey);
  const total = series.reduce((sum, item) => sum + item.value, 0);
  if (!series.length || total <= 0) return emptyChart(title);
  let offset = 0;
  const circumference = 2 * Math.PI * 72;
  const circles = series.map((item, index) => {
    const length = item.value / total * circumference;
    const circle = `<circle cx="175" cy="145" r="72" fill="none" stroke="${chartColor(index)}" stroke-width="30" stroke-dasharray="${length} ${circumference - length}" stroke-dashoffset="${-offset}" transform="rotate(-90 175 145)"><title>${escapeHtml(item.label)}：${escapeHtml(formatNumber(item.value))}（${(item.value / total * 100).toFixed(1)}%）</title></circle>`;
    offset += length;
    return circle;
  }).join('');
  const legend = series.slice(0, 7).map((item, index) => `<g transform="translate(350 ${48 + index * 32})"><rect width="10" height="10" rx="3" fill="${chartColor(index)}"/><text x="22" y="10" class="chart-label">${escapeHtml(item.label)}</text><text x="280" y="10" text-anchor="end" class="chart-value">${(item.value / total * 100).toFixed(1)}%</text></g>`).join('');
  return svgShell(`${circles}<text x="175" y="140" text-anchor="middle" class="chart-total">${escapeHtml(formatCompactNumber(total))}</text><text x="175" y="164" text-anchor="middle" class="chart-axis">总计</text>${legend}`, title, 'chart-donut-svg');
}

export function resultChart(result) {
  if (!result?.chart || !result?.columns || !result?.rows?.length) return '';
  const { chart, columns, rows } = result;
  const xIndex = Math.max(0, columns.indexOf(chart.x));
  const yIndex = Math.max(0, columns.indexOf(chart.y));
  const data = rows.map((row) => ({ label: row[xIndex], value: row[yIndex] }));
  const type = String(chart.type || '').toUpperCase();
  const options = { labelKey: 'label', valueKey: 'value', title: chart.title || '查询结果图表' };
  if (type.includes('PIE') || type.includes('DONUT')) return donutChart(data, options);
  if (type.includes('LINE') || type.includes('AREA')) return lineChart(data, options);
  return barChart(data, { ...options, horizontal: type.includes('HORIZONTAL') });
}
