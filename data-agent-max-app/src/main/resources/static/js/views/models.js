import { badge, bindRetry, checkbox, confirmDialog, emptyState, field, formValues, openModal, pageHeader, skeletonPage, toast } from '../core/components.js?v=4.0.0';
import { icon } from '../core/icons.js?v=4.0.0';
import { bindPagination, normalizePage, pagination } from '../core/pagination.js?v=4.0.0';
import { can } from '../core/permissions.js?v=4.0.0';
import { escapeHtml } from '../core/utils.js?v=4.0.0';

export const MODEL_PRESETS = Object.freeze([
  { provider: 'DeepSeek', model: 'deepseek-chat', baseUrl: 'https://api.deepseek.com/v1', protocol: 'OPENAI', description: '深度推理与代码能力' },
  { provider: 'Kimi', model: 'kimi-k2.5', baseUrl: 'https://api.moonshot.cn/v1', protocol: 'OPENAI', description: 'Moonshot OpenAI 兼容接口' },
  { provider: 'Kimi Coding', model: 'k3-pro', baseUrl: 'https://api.kimi.com/coding/', protocol: 'ANTHROPIC', description: 'Kimi Anthropic 协议' },
  { provider: 'MiniMax', model: 'MiniMax-M2.5', baseUrl: 'https://api.minimaxi.com/v1', protocol: 'OPENAI', description: '高效通用语言模型' },
  { provider: 'MiniMax Anthropic', model: 'MiniMax-M4', baseUrl: 'https://api.minimaxi.com/anthropic', protocol: 'ANTHROPIC', description: 'MiniMax Anthropic 协议' },
  { provider: 'Qwen', model: 'qwen-plus', baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1', protocol: 'OPENAI', description: '通义千问企业模型' },
  { provider: 'OpenAI', model: 'gpt-4.1', baseUrl: 'https://api.openai.com/v1', protocol: 'OPENAI', description: 'OpenAI 兼容接口' },
]);

export function modelProtocolHelp(protocol = 'OPENAI') {
  return String(protocol).toUpperCase() === 'ANTHROPIC'
    ? 'POST <Base URL>/v1/messages（地址已以 /messages 结尾时不重复追加）· x-api-key · anthropic-version: 2023-06-01'
    : 'POST <Base URL>/chat/completions · Authorization: Bearer · 读取 choices[0].message.content';
}

export async function renderModels(ctx) {
  const { root, api, state } = ctx;
  let models = [];
  let allModels = [];
  let pageInfo = normalizePage([], { size: 10 });
  const creatable = can(state, 'models.create');
  const editable = can(state, 'models.edit');
  const testable = can(state, 'models.test');
  const activatable = can(state, 'models.activate');
  const deletable = can(state, 'models.delete');
  root.innerHTML = skeletonPage(3);

  async function load() {
    try { allModels = await api.get('/models'); pageInfo = normalizePage(allModels, pageInfo); models = pageInfo.items; render(); }
    catch (error) { bindRetry(root, error, load); }
  }

  function matchPreset(preset) {
    return allModels.find((model) => String(model.provider).toLowerCase() === preset.provider.toLowerCase());
  }

  function render() {
    root.innerHTML = `${pageHeader('模型中心', '配置 OpenAI / Anthropic 协议、默认路由与可用性。API Key 仅写入服务端，绝不在界面回显。', creatable ? `<button class="btn btn--primary" id="create-model">${icon('plus', 16)}添加模型</button>` : '', 'MODEL GOVERNANCE')}
      <div class="preset-strip" aria-label="模型供应商预设">${MODEL_PRESETS.map((preset) => { const configured = matchPreset(preset); const unavailable = configured ? !editable : !creatable; return `<button class="preset-chip" data-preset="${preset.provider}" ${unavailable ? 'disabled title="当前权限策略未允许此操作"' : ''}><span class="provider-logo" data-provider="${preset.provider}">${preset.provider.slice(0, 1)}</span><span><strong>${preset.provider}</strong><span>${configured ? '已配置 · 点击管理' : '未配置 · 点击添加'}</span></span></button>`; }).join('')}</div>
      ${models.length ? `<div class="model-grid">${models.map((model) => renderModel(model)).join('')}</div>${pagination(pageInfo, { label: '模型配置分页' })}` : emptyState('尚未配置模型', '从上方供应商预设开始，或添加自定义兼容模型')}`;
    bindPagination(root, pageInfo, ({ page, size }) => { pageInfo = normalizePage(allModels, { page, size }); models = pageInfo.items; render(); });
    root.querySelector('#create-model')?.addEventListener('click', () => openEditor());
    root.querySelectorAll('[data-preset]').forEach((button) => button.addEventListener('click', () => {
      const preset = MODEL_PRESETS.find((item) => item.provider === button.dataset.preset);
      openEditor(matchPreset(preset), preset);
    }));
  }

  function renderModel(model) {
    const isDefault = model.isDefault ?? model.default;
    return `<article class="model-card ${isDefault ? 'is-default' : ''}"><div class="card-top"><span class="provider-logo" data-provider="${escapeHtml(model.provider)}">${escapeHtml(String(model.provider || 'M').slice(0, 1))}</span><div class="card-top__title"><h3>${escapeHtml(model.name)}</h3><span>${escapeHtml(model.provider)}</span></div>${isDefault ? badge('默认模型', 'brand') : badge(model.enabled === false ? '禁用' : '启用', model.enabled === false ? 'neutral' : 'success')}</div><div class="model-details"><div class="model-detail"><span>模型标识</span><strong title="${escapeHtml(model.model)}">${escapeHtml(model.model)}</strong></div><div class="model-detail"><span>协议 / 最大 Token</span><strong>${escapeHtml(model.protocol || 'OPENAI')} · ${escapeHtml(model.maxTokens ?? '默认')}</strong></div><div class="model-detail"><span>API Key</span><strong>${model.configured ? '已安全配置' : '尚未配置'}</strong></div><div class="model-detail"><span>超时时间</span><strong>${escapeHtml(model.timeoutSeconds ?? '—')} 秒</strong></div><div class="model-detail span-2"><span>服务地址</span><strong title="${escapeHtml(model.baseUrl)}">${escapeHtml(model.baseUrl || '—')}</strong></div></div><div class="card-actions">${testable ? `<button class="btn btn--ghost btn--sm" data-test-model="${escapeHtml(model.id)}">${icon('play', 14)}测试</button>` : ''}${editable ? `<button class="btn btn--ghost btn--sm" data-edit-model="${escapeHtml(model.id)}">${icon('key', 14)}配置</button>` : ''}${activatable && !isDefault ? `<button class="btn btn--secondary btn--sm" data-activate-model="${escapeHtml(model.id)}">设为默认</button>` : ''}<span class="spacer"></span>${deletable ? `<button class="icon-btn" data-delete-model="${escapeHtml(model.id)}" aria-label="删除 ${escapeHtml(model.name)}">${icon('trash', 15)}</button>` : ''}</div><div data-model-test-result="${escapeHtml(model.id)}" aria-live="polite"></div></article>`;
  }

  function openEditor(model = null, preset = null) {
    const modal = openModal({
      title: model ? `配置 ${model.name}` : `添加${preset?.provider || ''}模型`,
      description: model ? 'API Key 留空将保留服务端现有密钥，不会加载或回显。' : '支持 OpenAI 与 Anthropic 协议，密钥仅用于服务端加密配置。',
      size: 'lg', submitText: model ? '保存配置' : '添加模型',
      content: `<div class="form-grid">${field('name', '显示名称', { value: model?.name || preset?.provider, required: true, placeholder: '例如：DeepSeek 生产模型' })}${field('provider', '供应商', { value: model?.provider || preset?.provider, required: true, placeholder: 'DeepSeek / Qwen / 自定义' })}${field('model', '模型标识', { value: model?.model || preset?.model, required: true, placeholder: 'deepseek-chat' })}${field('protocol', '调用协议', { options: [{ value: 'OPENAI', label: 'OpenAI · chat/completions' }, { value: 'ANTHROPIC', label: 'Anthropic · messages' }], value: model?.protocol || preset?.protocol || 'OPENAI', required: true })}<div class="span-2">${field('baseUrl', 'API Base URL', { type: 'url', value: model?.baseUrl || preset?.baseUrl, required: true, placeholder: 'https://api.example.com/v1' })}</div><div class="span-2 protocol-hint" id="model-protocol-hint" role="status">${icon('info', 15)}<span>${escapeHtml(modelProtocolHelp(model?.protocol || preset?.protocol))}</span></div><div class="span-2">${field('apiKey', model ? '更新 API Key（可选）' : 'API Key', { type: 'password', required: !model, autocomplete: 'new-password', placeholder: model ? '留空则保留现有 Key' : '输入供应商 API Key', help: '保存后不再回显，也不会写入浏览器存储或日志' })}</div>${field('temperature', '生成温度', { type: 'number', value: model?.temperature ?? 0.1, min: 0, max: 2, step: '0.1', required: true, help: '数据分析建议使用较低温度' })}${field('maxTokens', '最大输出 Token（max_tokens）', { type: 'number', value: model?.maxTokens ?? 4096, min: 1, max: 200000, step: 1, required: true })}${field('timeoutSeconds', '超时时间（秒）', { type: 'number', value: model?.timeoutSeconds ?? 60, min: 1, max: 300, required: true })}<div>${checkbox('enabled', '启用模型', model?.enabled !== false)}${checkbox('isDefault', '设为默认模型', Boolean(model?.isDefault ?? model?.default))}</div></div>`,
      onSubmit: async (data, form, close) => {
        const values = formValues(data, form);
        values.timeoutSeconds = Number(values.timeoutSeconds);
        values.temperature = Number(values.temperature);
        values.maxTokens = Number(values.maxTokens);
        if (!values.apiKey) delete values.apiKey;
        if (model) await api.put(`/models/${encodeURIComponent(model.id)}`, values);
        else await api.post('/models', values);
        close(); toast(model ? '模型配置已更新' : '模型已添加'); await load();
      },
    });
    const protocolInput = modal.dialog.querySelector('#field-protocol');
    protocolInput.addEventListener('change', () => {
      modal.dialog.querySelector('#model-protocol-hint span').textContent = modelProtocolHelp(protocolInput.value);
    });
  }

  root.addEventListener('click', async (event) => {
    const edit = event.target.closest('[data-edit-model]');
    if (edit) { openEditor(models.find((item) => String(item.id) === edit.dataset.editModel)); return; }
    const activate = event.target.closest('[data-activate-model]');
    if (activate) {
      activate.disabled = true;
      try { await api.post(`/models/${encodeURIComponent(activate.dataset.activateModel)}/activate`, {}); toast('默认模型已切换'); await load(); }
      catch (error) { toast(error.message, 'danger'); activate.disabled = false; }
      return;
    }
    const test = event.target.closest('[data-test-model]');
    if (test) {
      const id = test.dataset.testModel;
      const result = root.querySelector(`[data-model-test-result="${CSS.escape(id)}"]`);
      test.disabled = true; test.innerHTML = '<span class="spinner"></span>测试中';
      try {
        const response = await api.post(`/models/${encodeURIComponent(id)}/test`, {}, { timeout: 90000 });
        result.innerHTML = `<div class="health-strip mt-16 ${response.success === false ? 'text-danger' : 'text-success'}">${icon(response.success === false ? 'error' : 'check', 16)}${escapeHtml(response.message || '连接测试完成')}${response.latencyMs !== undefined ? ` · ${escapeHtml(response.latencyMs)} ms` : ''}</div>`;
      } catch (error) { result.innerHTML = `<div class="health-strip mt-16 text-danger">${escapeHtml(error.message)}</div>`; }
      finally { test.disabled = false; test.innerHTML = `${icon('play', 14)}测试`; }
      return;
    }
    const remove = event.target.closest('[data-delete-model]');
    if (remove) {
      const model = models.find((item) => String(item.id) === remove.dataset.deleteModel);
      if (!await confirmDialog({ title: '删除模型', message: `确定删除“${model?.name}”吗？默认模型可能无法删除。`, confirmText: '删除', danger: true })) return;
      try { await api.delete(`/models/${encodeURIComponent(model.id)}`); toast('模型已删除'); await load(); }
      catch (error) { toast(error.message, 'danger'); }
    }
  });
  await load();
}
