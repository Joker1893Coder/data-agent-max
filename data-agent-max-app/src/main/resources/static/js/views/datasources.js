import { badge, bindRetry, confirmDialog, emptyState, field, openModal, pageHeader, skeletonPage, toast } from '../core/components.js?v=4.0.0';
import { icon } from '../core/icons.js?v=4.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=4.0.0';
import { can } from '../core/permissions.js?v=4.0.0';
import { escapeHtml } from '../core/utils.js?v=4.0.0';

export function datasourceProtocol(dbType = 'H2') {
  if (String(dbType).toUpperCase() === 'HIVE') return {
    placeholder: 'jdbc:hive2://host:10000/database',
    hint: 'HiveServer2 协议 · 默认端口 10000 · 适用于 CDH6 / Hive 元数据同步与连接测试',
  };
  const type = String(dbType || 'H2').toUpperCase();
  return {
    placeholder: ({ MYSQL: 'jdbc:mysql://localhost:3306/database?useSSL=true', POSTGRESQL: 'jdbc:postgresql://localhost:5432/database', H2: 'jdbc:h2:file:./data/max' })[type] || 'jdbc:driver://host:port/database',
    hint: `${type} JDBC 协议 · 密码仅提交服务端加密保存，不在列表或测试结果中回显`,
  };
}

export async function renderDatasources(ctx) {
  const { root, api, state } = ctx;
  let sources = [];
  let allSources = [];
  let pageInfo = normalizePage([], { size: 10 });
  const creatable = can(state, 'datasources.create');
  const testable = can(state, 'datasources.test');
  const deletable = can(state, 'datasources.delete');
  root.innerHTML = skeletonPage(3);

  async function load() {
    try { allSources = await api.get('/datasources'); pageInfo = normalizePage(allSources, pageInfo); sources = pageInfo.items; render(); }
    catch (error) { bindRetry(root, error, load); }
  }

  function render() {
    root.innerHTML = `${pageHeader('数据源', '管理 H2、MySQL、PostgreSQL 与 CDH6 / Hive 连接，密码等敏感信息不会由接口回显。', creatable ? `<button class="btn btn--primary" id="create-datasource">${icon('plus', 16)}添加数据源</button>` : '', 'DATA CONNECTIONS')}
      ${sources.length ? `<div class="datasource-grid">${sources.map((source) => `<article class="datasource-card"><div class="card-top"><div class="card-top__icon">${icon(source.dbType === 'HIVE' ? 'hive' : 'database', 20)}</div><div class="card-top__title"><h3>${escapeHtml(source.name)}</h3><span>${escapeHtml(source.dbType || 'DATABASE')}</span></div>${source.builtIn || source.builtin || source.protected ? badge('内置', 'brand') : badge(source.enabled === false ? '禁用' : '已配置', source.enabled === false ? 'neutral' : 'success')}</div><dl class="definition-list"><div class="span-2"><dt>JDBC 地址</dt><dd title="${escapeHtml(source.jdbcUrl)}">${escapeHtml(source.jdbcUrl || '—')}</dd></div><div><dt>用户名</dt><dd>${escapeHtml(source.username || '—')}</dd></div><div><dt>认证信息</dt><dd>••••••••</dd></div></dl><div class="card-actions">${testable ? `<button class="btn btn--ghost btn--sm" data-test-datasource="${escapeHtml(source.id)}">${icon('play', 14)}测试连接</button>` : ''}<span class="spacer"></span>${deletable && !(source.builtIn || source.builtin || source.protected) ? `<button class="btn btn--danger-ghost btn--sm" data-delete-datasource="${escapeHtml(source.id)}">${icon('trash', 14)}删除</button>` : ''}</div><div data-test-result="${escapeHtml(source.id)}" aria-live="polite"></div></article>`).join('')}</div>${pagination(pageInfo, { label: '数据源分页' })}` : emptyState('暂无数据源', creatable ? '添加数据库连接后开始分析' : '当前尚未配置可访问的数据源', creatable ? `<button class="btn btn--primary" id="empty-create-datasource">${icon('plus', 16)}添加数据源</button>` : '')}`;
    bindPagination(root, pageInfo, ({ page, size }) => { pageInfo = normalizePage(allSources, { page, size }); sources = pageInfo.items; render(); });
    root.querySelector('#create-datasource')?.addEventListener('click', openEditor);
    root.querySelector('#empty-create-datasource')?.addEventListener('click', openEditor);
  }

  function openEditor() {
    const initialProtocol = datasourceProtocol('H2');
    const modal = openModal({
      title: '添加数据源', description: '连接凭据仅用于服务端连接，不会在前端列表中回显。', size: 'lg', submitText: '保存数据源',
      content: `<div class="form-grid">${field('name', '数据源名称', { required: true, placeholder: '例如：CDH6 数仓' })}${field('dbType', '数据库类型', { options: ['H2', 'MYSQL', 'POSTGRESQL', 'HIVE'], required: true })}<div class="span-2">${field('jdbcUrl', 'JDBC 连接地址', { required: true, placeholder: initialProtocol.placeholder, help: '连接测试由服务端真实 JDBC 驱动执行；未连接集群不代表已完成 CDH 实机验证' })}</div><div class="span-2 protocol-hint" id="datasource-protocol-hint" role="status">${icon('info', 15)}<span>${escapeHtml(initialProtocol.hint)}</span></div>${field('username', '用户名', { required: true, autocomplete: 'off' })}${field('password', '密码', { type: 'password', required: true, autocomplete: 'new-password' })}</div>`,
      onSubmit: async (data, _form, close) => {
        await api.post('/datasources', Object.fromEntries(data.entries()));
        close(); toast('数据源已保存'); await load();
      },
    });
    const typeInput = modal.dialog.querySelector('#field-dbType');
    const urlInput = modal.dialog.querySelector('#field-jdbcUrl');
    const hint = modal.dialog.querySelector('#datasource-protocol-hint span');
    typeInput.addEventListener('change', () => {
      const protocol = datasourceProtocol(typeInput.value);
      urlInput.placeholder = protocol.placeholder;
      hint.textContent = protocol.hint;
      if (typeInput.value === 'HIVE' && !urlInput.value.trim()) urlInput.value = protocol.placeholder;
    });
  }

  root.addEventListener('click', async (event) => {
    const test = event.target.closest('[data-test-datasource]');
    if (test) {
      const id = test.dataset.testDatasource;
      const result = root.querySelector(`[data-test-result="${CSS.escape(id)}"]`);
      test.disabled = true; test.innerHTML = '<span class="spinner"></span>测试中';
      result.innerHTML = '<div class="health-strip mt-16"><span class="spinner"></span>正在验证连接…</div>';
      try {
        const response = await api.post(`/datasources/${encodeURIComponent(id)}/test`, {}, { timeout: 45000 });
        result.innerHTML = `<div class="health-strip mt-16 ${response.success === false ? 'text-danger' : 'text-success'}">${icon(response.success === false ? 'error' : 'check', 16)}${escapeHtml(response.message || (response.success === false ? '连接失败' : '连接成功'))}${response.latencyMs !== undefined ? ` · ${escapeHtml(response.latencyMs)} ms` : ''}</div>`;
      } catch (error) { result.innerHTML = `<div class="health-strip mt-16 text-danger">${icon('error', 16)}${escapeHtml(error.message)}</div>`; }
      finally { test.disabled = false; test.innerHTML = `${icon('play', 14)}测试连接`; }
      return;
    }
    const remove = event.target.closest('[data-delete-datasource]');
    if (remove) {
      const source = sources.find((item) => String(item.id) === remove.dataset.deleteDatasource);
      if (!await confirmDialog({ title: '删除数据源', message: `确定删除“${source?.name}”吗？内置数据源受保护。`, confirmText: '删除', danger: true })) return;
      try { await api.delete(`/datasources/${encodeURIComponent(source.id)}`); toast('数据源已删除'); await load(); }
      catch (error) { toast(error.message, 'danger'); }
    }
  });
  await load();
}
