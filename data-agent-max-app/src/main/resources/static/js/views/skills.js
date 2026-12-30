import { badge, bindRetry, checkbox, confirmDialog, dataTable, emptyState, field, formValues, openModal, pageHeader, skeletonPage, toast } from '../core/components.js?v=4.0.0';
import { icon } from '../core/icons.js?v=4.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=4.0.0';
import { can } from '../core/permissions.js?v=4.0.0';
import { escapeHtml, formatDate } from '../core/utils.js?v=4.0.0';
import { jsonDetails, notificationOutcome, parseDefinition, statusBadge } from './v4-common.js?v=4.0.0';

export async function renderSkills(ctx) {
  const { root, api, state } = ctx;
  let tab = 'skills';
  let pages = { skills: normalizePage([], { size: 10 }), runs: normalizePage([], { size: 10 }), approvals: normalizePage([], { size: 10 }), notifications: normalizePage([], { size: 10 }) };
  let selectedSkill = null;
  root.innerHTML = skeletonPage(4);

  async function load() {
    try {
      if (tab === 'skills') {
        const payload = await api.get('/skills', { page: pages.skills.page, size: pages.skills.size });
        pages.skills = normalizePage(payload, { ...pages.skills, keys: ['skills'] });
        selectedSkill = pages.skills.items.find((item) => String(item.id) === String(selectedSkill?.id)) || pages.skills.items[0] || null;
        if (selectedSkill) await loadRuns(false); else pages.runs = normalizePage([], pages.runs);
      } else if (tab === 'approvals') {
        const payload = await api.get('/skills/approvals', { page: pages.approvals.page, size: pages.approvals.size });
        pages.approvals = normalizePage(payload, { ...pages.approvals, keys: ['approvals'] });
      } else {
        const payload = await api.get('/skills/notifications', { page: pages.notifications.page, size: pages.notifications.size });
        pages.notifications = normalizePage(payload, { ...pages.notifications, keys: ['notifications', 'channels'] });
      }
      render();
    } catch (error) { bindRetry(root, error, load); }
  }

  async function loadRuns(redraw = true) {
    if (!selectedSkill) return;
    const payload = await api.get(`/skills/${encodeURIComponent(selectedSkill.id)}/runs`, { page: pages.runs.page, size: pages.runs.size });
    pages.runs = normalizePage(payload, { ...pages.runs, keys: ['runs'] });
    if (redraw) render();
  }

  function render() {
    root.innerHTML = `${pageHeader('技能自动化中心', '管理查询、分析与报告技能的生命周期、持久化调度、人工审批和真实通知渠道。', tab === 'skills' && can(state, 'skills.create') ? `<button class="btn btn--primary" id="create-skill">${icon('plus', 16)}新建技能</button>` : tab === 'notifications' && can(state, 'skills.create') ? `<button class="btn btn--primary" id="create-notification">${icon('plus', 16)}新建通知渠道</button>` : '', 'CONTROLLED AUTOMATION · APPROVAL FIRST')}
      <div class="notice">${icon('permission', 17)}<span>发布需授权审批，编辑后回到草稿；手动运行始终创建新 run。外部通知只在已配置 HTTPS 端点时发送，EMAIL 使用 HTTP 网关而非直连 SMTP。</span></div>
      <div class="tabs governance-tabs" role="tablist" aria-label="技能自动化"><button class="tab ${tab === 'skills' ? 'is-active' : ''}" data-skill-tab="skills">${icon('model', 16)}技能与调度</button>${can(state, 'skills.manage') ? `<button class="tab ${tab === 'approvals' ? 'is-active' : ''}" data-skill-tab="approvals">${icon('permission', 16)}发布审批</button>` : ''}<button class="tab ${tab === 'notifications' ? 'is-active' : ''}" data-skill-tab="notifications">${icon('alert', 16)}通知渠道</button></div>
      <div id="skills-workspace">${tab === 'skills' ? renderSkillsTab() : tab === 'approvals' ? renderApprovals() : renderNotifications()}</div>`;
    root.querySelector('#create-skill')?.addEventListener('click', () => openSkillEditor());
    root.querySelector('#create-notification')?.addEventListener('click', openChannelEditor);
    for (const name of ['skills', 'runs', 'approvals', 'notifications']) bindPagination(root, pages[name], async ({ page, size }) => {
      pages[name] = { ...pages[name], page, size };
      if (name === 'runs') await loadRuns(); else await load();
    }, `skill-${name}`);
  }

  function renderSkillsTab() {
    return `<div class="v4-split v4-split--wide"><section class="panel v4-master"><div class="panel__header"><div><h2>技能生命周期</h2><p>草稿 → 审批 → 发布 → 调度</p></div><button class="icon-btn" id="refresh-skills" aria-label="刷新技能">${icon('refresh', 17)}</button></div>${pages.skills.items.length ? dataTable({ rows: pages.skills.items, columns: [
      { label: '技能', value: (skill) => `<button class="table-name-link" data-select-skill="${escapeHtml(skill.id)}"><strong>${escapeHtml(skill.name)}</strong><code>${escapeHtml(skill.code)}</code></button>`, html: true },
      { label: '类型 / 业务域', value: (skill) => `${badge(skill.skillType, 'brand')}<span class="cell-subtitle">${escapeHtml(skill.domainCode || 'GLOBAL')}</span>`, html: true },
      { label: '生命周期', value: (skill) => `<div class="cluster">${skill.published ? badge('已发布', 'success') : statusBadge(skill.publicationStatus || 'DRAFT')}${badge(skill.enabled ? '调度启用' : '调度停用', skill.enabled ? 'success' : 'warning')}</div>`, html: true },
      { label: '调度', value: (skill) => `<span>每 ${escapeHtml(skill.intervalSeconds ?? 3600)} 秒</span><span class="cell-subtitle">下次 ${escapeHtml(formatDate(skill.nextRunAt))}</span>`, html: true },
      { label: '操作', align: 'right', value: (skill) => `<div class="actions">${can(state, 'skills.execute') ? `<button class="btn btn--ghost btn--sm" data-run-skill="${escapeHtml(skill.id)}">${icon('play', 13)}运行</button>` : ''}${can(state, 'skills.edit') && !skill.published && skill.publicationStatus !== 'PENDING' ? `<button class="btn btn--secondary btn--sm" data-publish-skill="${escapeHtml(skill.id)}">${icon('permission', 13)}发布</button>` : ''}${can(state, 'skills.edit') ? `<button class="btn btn--ghost btn--sm" data-edit-skill="${escapeHtml(skill.id)}">${icon('edit', 13)}</button>` : ''}${can(state, 'skills.delete') ? `<button class="btn btn--danger-ghost btn--sm" data-delete-skill="${escapeHtml(skill.id)}">${icon('trash', 13)}</button>` : ''}</div>`, html: true },
    ] }) : emptyState('暂无技能', can(state, 'skills.create') ? '创建查询、分析或报告技能，再提交发布审批' : '当前没有可访问技能')}${pagination(pages.skills, { label: '技能分页', name: 'skill-skills' })}</section><section class="panel"><div class="panel__header"><div><h2>运行记录</h2><p>${selectedSkill ? escapeHtml(selectedSkill.name) : '选择技能查看 runs'}</p></div>${selectedSkill ? badge(`每 ${selectedSkill.intervalSeconds || 3600} 秒`, 'neutral') : ''}</div><div class="panel__body">${renderRuns()}</div></section></div>`;
  }

  function renderRuns() {
    if (!selectedSkill) return emptyState('未选择技能', '从左侧技能列表选择一项');
    if (!pages.runs.items.length) return `${emptyState('暂无运行记录', '手动运行或调度执行后，状态、证据与安全错误会持久化在这里')}${pagination(pages.runs, { label: '技能 runs 分页', name: 'skill-runs' })}`;
    return `<div class="v4-run-list">${pages.runs.items.map((run) => `<article><div class="v4-section-title"><div><strong>RUN #${escapeHtml(run.id)}</strong><span>${escapeHtml(run.triggerType || 'MANUAL')} · ${escapeHtml(formatDate(run.startedAt))}</span></div>${statusBadge(run.status)}</div><p>${escapeHtml(run.summary || run.errorMessage || '尚无运行摘要')}</p>${run.errorMessage ? `<p class="v4-safe-error">${escapeHtml(run.errorMessage)}</p>` : ''}<small>触发用户 ${escapeHtml(run.triggerUserId || '调度器')} · 完成 ${escapeHtml(formatDate(run.finishedAt))}</small>${run.status === 'FAILED' && can(state, 'skills.execute') ? `<button class="btn btn--ghost btn--sm mt-16" data-rerun-skill-run="${escapeHtml(run.id)}">${icon('refresh', 13)}失败重跑（创建新 run）</button>` : ''}${jsonDetails(run.evidence, '运行证据')}</article>`).join('')}</div>${pagination(pages.runs, { label: '技能 runs 分页', name: 'skill-runs' })}`;
  }

  function renderApprovals() {
    return `<section class="panel"><div class="panel__header"><div><h2>发布审批</h2><p>只有授权审批人可决定；审批后再次编辑会回到草稿</p></div>${badge('ADMIN / 授权审批人', 'warning')}</div>${pages.approvals.items.length ? dataTable({ rows: pages.approvals.items, columns: [
      { label: '审批单', value: (item) => `<strong>#${escapeHtml(item.id)}</strong><span class="cell-subtitle">技能 ${escapeHtml(item.skillName || item.skillId)}</span>`, html: true },
      { label: '申请人', value: (item) => escapeHtml(item.requestedByName || item.requestedBy || '—'), html: true },
      { label: '状态', value: (item) => statusBadge(item.status), html: true },
      { label: '申请时间', value: (item) => escapeHtml(formatDate(item.createdAt)), html: true },
      { label: '审批意见', value: (item) => escapeHtml(item.reason || '—'), html: true },
      { label: '操作', align: 'right', value: (item) => item.status === 'PENDING' ? `<div class="actions"><button class="btn btn--secondary btn--sm" data-approval="approve" data-approval-id="${escapeHtml(item.id)}">${icon('check', 13)}批准</button><button class="btn btn--danger-ghost btn--sm" data-approval="reject" data-approval-id="${escapeHtml(item.id)}">${icon('close', 13)}驳回</button></div>` : `<span class="text-muted">${escapeHtml(formatDate(item.decidedAt))}</span>`, html: true },
    ] }) : emptyState('暂无审批单', '技能发布申请将在这里等待授权审批')}${pagination(pages.approvals, { label: '技能审批分页', name: 'skill-approvals' })}</section>`;
  }

  function renderNotifications() {
    return `<section class="panel"><div class="panel__header"><div><h2>通知渠道与测试</h2><p>密钥只写不读；测试响应不得泄露 endpoint 凭据</p></div></div>${pages.notifications.items.length ? dataTable({ rows: pages.notifications.items, columns: [
      { label: '渠道', value: (item) => `<strong>${escapeHtml(item.name)}</strong><span class="cell-subtitle">${escapeHtml(item.channelType)}</span>`, html: true },
      { label: '配置', value: (item) => badge(item.endpointConfigured === false || item.configured === false || item.enabled === false ? '未启用 / 待配置' : '已保存配置', item.endpointConfigured === false || item.configured === false || item.enabled === false ? 'warning' : 'success'), html: true },
      { label: '协议边界', value: (item) => `<span>${item.channelType === 'EMAIL_GATEWAY' ? 'EMAIL HTTP Gateway · 非 SMTP' : 'HTTPS Webhook · 超时与状态记录'}</span>`, html: true },
      { label: '密钥', value: () => '<span class="text-muted">•••••••• · 永不回显</span>', html: true },
      { label: '测试', align: 'right', value: (item) => can(state, 'skills.test') ? `<div class="actions"><button class="btn btn--ghost btn--sm" data-test-channel="${escapeHtml(item.id)}" data-dry-run="true">DRY-RUN</button><button class="btn btn--secondary btn--sm" data-test-channel="${escapeHtml(item.id)}" data-dry-run="false">${icon('send', 13)}真实测试</button></div>` : '<span class="text-muted">无测试权限</span>', html: true },
    ] }) : emptyState('暂无通知渠道', can(state, 'skills.create') ? '配置钉钉、飞书、企微 HTTPS Webhook 或 EMAIL HTTP 网关' : '当前没有可访问通知渠道')}${pagination(pages.notifications, { label: '通知渠道分页', name: 'skill-notifications' })}</section>`;
  }

  function openSkillEditor(skill = null) {
    const definition = skill?.definition || skill?.definitionJson || { question: '本月销售额为什么下降？请按区域和渠道拆解并给出可验证证据。', limit: 100 };
    openModal({
      title: skill ? '编辑技能（保存后回到草稿）' : '新建自动化技能', description: '定义只包含受控查询 / 分析 / 报告参数，不接受任意自主 SQL。', size: 'lg', submitText: skill ? '保存并回到草稿' : '创建技能',
      content: `<div class="form-grid">${field('code', '技能编码', { value: skill?.code, required: true, placeholder: 'weekly_sales_analysis' })}${field('name', '技能名称', { value: skill?.name, required: true })}${field('skillType', '技能类型', { options: ['QUERY', 'ANALYSIS', 'REPORT'], value: skill?.skillType || 'ANALYSIS', required: true })}${field('domainCode', '业务域', { value: skill?.domainCode || 'GLOBAL', required: true })}${field('intervalSeconds', '调度间隔（秒）', { type: 'number', value: skill?.intervalSeconds || 3600, min: 60, max: 604800, required: true, help: '服务端使用有界轮询与持久化 nextRunAt' })}<div>${checkbox('enabled', '发布后启用调度', skill?.enabled === true, '未发布技能不会由调度器执行')}</div><div class="span-2">${field('definitionJson', '技能定义 JSON', { type: 'textarea', rows: 10, value: JSON.stringify(definition, null, 2), required: true, help: '必须包含自然语言 question，例如 {"question":"本月销售为何下降？","limit":100,"notificationChannelIds":[1,2]}；notificationChannelIds 可选，绝不接收 SQL' })}</div></div>`,
      onSubmit: async (data, form, close) => {
        const values = formValues(data, form); values.intervalSeconds = Number(values.intervalSeconds); values.definition = parseDefinition(values.definitionJson); delete values.definitionJson;
        if (!String(values.definition.question || '').trim()) throw new Error('技能定义必须包含非空 question 自然语言问题，且不能提交 SQL');
        if (skill) await api.put(`/skills/${encodeURIComponent(skill.id)}`, values); else await api.post('/skills', values);
        close(); toast(skill ? '技能已保存并回到草稿，需重新审批' : '技能草稿已创建'); await load();
      },
    });
  }

  function openChannelEditor() {
    openModal({
      title: '新建通知渠道', description: '真实投递需要可用 HTTPS 配置；EMAIL 仅接受已配置的 HTTP 网关。', size: 'lg', submitText: '保存渠道',
      content: `<div class="form-stack">${field('name', '渠道名称', { required: true, placeholder: '经营分析通知群' })}${field('channelType', '渠道类型', { options: [{ value: 'DINGTALK', label: '钉钉 HTTPS Webhook' }, { value: 'FEISHU', label: '飞书 HTTPS Webhook' }, { value: 'WECOM', label: '企业微信 HTTPS Webhook' }, { value: 'EMAIL_GATEWAY', label: 'EMAIL HTTP Gateway（非 SMTP）' }], required: true })}${field('endpointUrl', 'HTTPS 端点 / 网关 URL', { type: 'url', placeholder: 'https://…', help: '可留空；未配置时测试返回 CONFIG_REQUIRED，不发起请求，也不显示成功' })}${field('secret', '密钥（可选，只写不读）', { type: 'password', autocomplete: 'new-password', placeholder: '保存后永不回显' })}${checkbox('enabled', '启用此渠道', true)}</div>`,
      onSubmit: async (data, form, close) => { const values = formValues(data, form); await api.post('/skills/notifications', values); close(); toast('通知渠道配置已保存；尚未进行外部投递'); await load(); },
    });
  }

  async function testChannel(id, dryRun) {
    const channel = pages.notifications.items.find((item) => String(item.id) === String(id));
    if (!dryRun && !await confirmDialog({ title: '确认真实外部通知测试', message: `将向“${channel?.name}”的已配置端点发起真实 HTTPS 请求。CONFIG_REQUIRED 或 dryRun 均不代表已投递，是否继续？`, confirmText: '确认发送测试', danger: true })) return;
    try {
      const payload = await api.post(`/skills/notifications/${encodeURIComponent(id)}/test`, { dryRun }, { timeout: 60000 });
      const outcome = notificationOutcome(payload);
      toast(outcome.message, outcome.kind === 'delivered' ? 'success' : outcome.kind === 'unconfirmed' ? 'danger' : 'warning', 7000);
    } catch (error) {
      const outcome = notificationOutcome({ status: error.code, message: error.message, dryRun });
      toast(outcome.message, 'danger', 7000);
    }
  }

  root.addEventListener('click', async (event) => {
    const tabButton = event.target.closest('[data-skill-tab]');
    if (tabButton) { tab = tabButton.dataset.skillTab; root.innerHTML = skeletonPage(3); await load(); return; }
    if (event.target.closest('#refresh-skills')) { await load(); return; }
    const select = event.target.closest('[data-select-skill]');
    if (select) { selectedSkill = pages.skills.items.find((item) => String(item.id) === select.dataset.selectSkill); pages.runs.page = 1; render(); try { await loadRuns(); } catch (error) { toast(error.message, 'danger'); } return; }
    const run = event.target.closest('[data-run-skill]');
    if (run) {
      run.disabled = true;
      try { const result = await api.post(`/skills/${encodeURIComponent(run.dataset.runSkill)}/run`, {}, { timeout: 240000 }); toast(result.status === 'FAILED' ? '运行失败，请查看安全错误' : '手动运行已创建新记录', result.status === 'FAILED' ? 'danger' : 'success'); await load(); }
      catch (error) { toast(error.message, 'danger'); run.disabled = false; }
      return;
    }
    const rerun = event.target.closest('[data-rerun-skill-run]');
    if (rerun) {
      rerun.disabled = true;
      try { const result = await api.post(`/skills/runs/${encodeURIComponent(rerun.dataset.rerunSkillRun)}/rerun`, {}, { timeout: 240000 }); toast(result.status === 'FAILED' ? '重跑失败，新 run 已保留安全错误' : '失败重跑已创建新 run', result.status === 'FAILED' ? 'danger' : 'success'); await loadRuns(); }
      catch (error) { toast(error.message, 'danger'); rerun.disabled = false; }
      return;
    }
    const publish = event.target.closest('[data-publish-skill]');
    if (publish) {
      const skill = pages.skills.items.find((item) => String(item.id) === publish.dataset.publishSkill);
      if (!await confirmDialog({ title: '确认提交发布', message: `将提交“${skill?.name}”发布审批。审批通过前不会启用自动调度；高风险发布必须保留确认记录。`, confirmText: '提交发布审批' })) return;
      try {
        const approval = await api.post(`/skills/${encodeURIComponent(skill.id)}/publish`, {});
        if (approval?.status === 'APPROVED') toast('发布审批已批准，技能状态已刷新');
        else if (approval?.status === 'PENDING') toast('发布申请已提交，等待授权审批', 'warning');
        else toast('发布请求已处理，技能与审批状态已刷新', 'info');
        await load();
      }
      catch (error) { toast(error.message, 'danger'); }
      return;
    }
    const edit = event.target.closest('[data-edit-skill]');
    if (edit) { openSkillEditor(pages.skills.items.find((item) => String(item.id) === edit.dataset.editSkill)); return; }
    const remove = event.target.closest('[data-delete-skill]');
    if (remove) {
      const skill = pages.skills.items.find((item) => String(item.id) === remove.dataset.deleteSkill);
      if (!await confirmDialog({ title: '删除技能', message: `确定删除“${skill?.name}”吗？历史 runs 和审批证据的处理以服务端约束为准。`, confirmText: '删除技能', danger: true })) return;
      try { await api.delete(`/skills/${encodeURIComponent(skill.id)}`); selectedSkill = null; toast('技能已删除'); await load(); } catch (error) { toast(error.message, 'danger'); }
      return;
    }
    const approval = event.target.closest('[data-approval]');
    if (approval) {
      const action = approval.dataset.approval;
      openModal({ title: action === 'approve' ? '批准发布' : '驳回发布', description: '审批决定会持久化记录，只有授权审批人可提交。', submitText: action === 'approve' ? '确认批准' : '确认驳回', danger: action === 'reject', content: field('reason', '审批意见', { type: 'textarea', rows: 5, required: action === 'reject', placeholder: action === 'approve' ? '说明批准范围与注意事项（可选）' : '请说明驳回原因' }), onSubmit: async (data, _form, close) => { await api.post(`/skills/approvals/${encodeURIComponent(approval.dataset.approvalId)}/${action}`, Object.fromEntries(data.entries())); close(); toast(action === 'approve' ? '审批已批准' : '审批已驳回'); await load(); } });
      return;
    }
    const test = event.target.closest('[data-test-channel]');
    if (test) await testChannel(test.dataset.testChannel, test.dataset.dryRun === 'true');
  });
  await load();
}
