import { badge, bindRetry, checkbox, confirmDialog, dataTable, field, formValues, openModal, pageHeader, skeletonPage, toast, userAvatar } from '../core/components.js?v=4.0.0';
import { icon } from '../core/icons.js?v=4.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=4.0.0';
import { can } from '../core/permissions.js?v=4.0.0';
import { escapeHtml, formatDate, ROLE_LABELS } from '../core/utils.js?v=4.0.0';

export async function renderUsers(ctx) {
  const { root, api, state } = ctx;
  let users = [];
  let allUsers = [];
  let pageInfo = normalizePage([], { size: 20 });
  const creatable = can(state, 'users.create');
  const editable = can(state, 'users.edit');
  const deletable = can(state, 'users.delete');
  root.innerHTML = skeletonPage(3);

  async function load() {
    try { allUsers = await api.get('/users'); pageInfo = normalizePage(allUsers, pageInfo); users = pageInfo.items; render(); }
    catch (error) { bindRetry(root, error, load); }
  }

  function render() {
    root.innerHTML = `${pageHeader('用户权限', '管理平台账户、角色与区域数据范围，权限变更由服务端强制执行。', creatable ? `<button class="btn btn--primary" id="create-user">${icon('plus', 16)}新建用户</button>` : '', 'IDENTITY & ACCESS')}
      <section class="panel"><div class="panel__header"><div><h2>平台用户</h2><p>共 ${pageInfo.total} 个账户 · 角色与区域范围由服务端权限约束</p></div></div>${dataTable({
      rows: users,
      columns: [
        { label: '用户', value: (user) => `<div class="cluster">${userAvatar(user)}<div><div class="primary-cell">${escapeHtml(user.displayName || user.username)}</div><div class="text-muted">@${escapeHtml(user.username)}${String(user.id) === String(state.user.id) ? '（当前用户）' : ''}</div></div></div>`, html: true },
        { label: '角色', value: (user) => badge(ROLE_LABELS[user.role] || user.role, user.role === 'ADMIN' ? 'brand' : 'neutral'), html: true },
        { label: '区域数据范围', value: (user) => `<code>${escapeHtml(user.regionScope === '*' ? '全部区域（*）' : user.regionScope || '—')}</code>`, html: true },
        { label: '状态', value: (user) => badge(user.enabled === false ? '禁用' : '启用', user.enabled === false ? 'danger' : 'success'), html: true },
        { label: '创建时间', value: (user) => formatDate(user.createdAt) },
        { label: '操作', align: 'right', value: (user) => editable || deletable ? `<div class="actions">${editable ? `<button class="btn btn--ghost btn--sm" data-edit-user="${escapeHtml(user.id)}">${icon('edit', 14)}编辑</button>` : ''}${deletable ? `<button class="btn btn--danger-ghost btn--sm" data-delete-user="${escapeHtml(user.id)}" ${String(user.id) === String(state.user.id) ? 'disabled title="不能删除当前登录用户"' : ''}>${icon('trash', 14)}禁用</button>` : ''}</div>` : '—', html: true },
      ],
    })}${pagination(pageInfo, { label: '平台用户分页' })}</section>`;
    bindPagination(root, pageInfo, ({ page, size }) => { pageInfo = normalizePage(allUsers, { page, size }); users = pageInfo.items; render(); });
    root.querySelector('#create-user')?.addEventListener('click', () => openEditor());
  }

  function openEditor(user = null) {
    openModal({
      title: user ? '编辑用户' : '新建用户', description: '区域范围使用逗号分隔，* 表示可访问全部区域。', submitText: user ? '保存修改' : '创建用户',
      content: `<div class="form-grid">${field('username', '登录用户名', { value: user?.username, required: true, autocomplete: 'off', help: user ? '用户名创建后不可修改' : '用于登录的唯一账户名' })}${field('displayName', '显示名称', { value: user?.displayName, required: true, placeholder: '真实姓名或团队名称' })}${field('password', user ? '重置密码（可选）' : '初始密码', { type: 'password', required: !user, autocomplete: 'new-password', placeholder: user ? '留空则保持原密码' : '至少 8 位，建议包含字母数字与符号' })}${field('role', '角色', { value: user?.role || 'VIEWER', options: Object.entries(ROLE_LABELS).map(([value, label]) => ({ value, label })), required: true })}<div class="span-2">${field('regionScope', '区域数据范围', { value: user?.regionScope || '*', required: true, placeholder: '* 或 华东, 华南', help: '非 * 范围会在生成 SQL 时添加强制区域条件' })}</div><div class="span-2">${checkbox('enabled', '允许登录', user?.enabled !== false, '禁用后该账户无法继续访问平台')}</div></div>`,
      onSubmit: async (data, form, close) => {
        const values = formValues(data, form);
        if (user) {
          delete values.username;
          if (!values.password) delete values.password;
          await api.put(`/users/${encodeURIComponent(user.id)}`, values);
        } else await api.post('/users', values);
        close(); toast(user ? '用户信息已更新' : '用户已创建'); await load();
      },
    });
    if (user) {
      const input = document.querySelector('#field-username');
      input.disabled = true; input.required = false;
    }
  }

  root.addEventListener('click', async (event) => {
    const edit = event.target.closest('[data-edit-user]');
    if (edit) { openEditor(users.find((item) => String(item.id) === edit.dataset.editUser)); return; }
    const remove = event.target.closest('[data-delete-user]');
    if (remove && !remove.disabled) {
      const user = users.find((item) => String(item.id) === remove.dataset.deleteUser);
      if (!await confirmDialog({ title: '禁用用户', message: `确定禁用账户“${user?.displayName || user?.username}”吗？会话将立即失效，历史资产与审计记录会保留。`, confirmText: '禁用', danger: true })) return;
      try { await api.delete(`/users/${encodeURIComponent(user.id)}`); toast('用户已禁用，历史资产已保留'); await load(); }
      catch (error) { toast(error.message, 'danger'); }
    }
  });
  await load();
}
