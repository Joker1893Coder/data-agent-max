export class ApiError extends Error {
  constructor(message, { status = 0, code = 'NETWORK_ERROR', traceId = '', details = null } = {}) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
    this.traceId = traceId;
    this.details = details;
  }
}

export class ApiClient {
  constructor({ baseUrl = '/api', onUnauthorized = () => {}, timeout = 60000 } = {}) {
    this.baseUrl = baseUrl;
    this.csrfToken = '';
    this.onUnauthorized = onUnauthorized;
    this.timeout = timeout;
  }

  setCsrf(token) { this.csrfToken = token || ''; }

  async request(path, { method = 'GET', body, query, headers = {}, signal, timeout = this.timeout, raw = false } = {}) {
    const url = new URL(`${this.baseUrl}${path}`, window.location.origin);
    Object.entries(query || {}).forEach(([key, value]) => {
      if (value !== undefined && value !== null && value !== '') url.searchParams.set(key, value);
    });
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(new Error('请求超时，请稍后重试')), timeout);
    const abort = () => controller.abort(signal.reason);
    signal?.addEventListener('abort', abort, { once: true });
    const upperMethod = method.toUpperCase();
    try {
      const response = await fetch(url, {
        method: upperMethod,
        credentials: 'same-origin',
        headers: {
          Accept: raw ? '*/*' : 'application/json',
          ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
          ...(!['GET', 'HEAD', 'OPTIONS'].includes(upperMethod) && this.csrfToken ? { 'X-CSRF-Token': this.csrfToken } : {}),
          ...headers,
        },
        body: body !== undefined ? JSON.stringify(body) : undefined,
        signal: controller.signal,
      });
      if (response.status === 401) {
        this.setCsrf('');
        this.onUnauthorized();
        throw new ApiError('登录状态已失效，请重新登录', { status: 401, code: 'UNAUTHORIZED' });
      }
      if (raw) {
        if (!response.ok) {
          let message = `请求失败（${response.status}）`;
          try {
            const payload = await response.json();
            message = payload?.error?.message || message;
          } catch (_) { /* non-JSON error response */ }
          throw new ApiError(message, { status: response.status });
        }
        return response;
      }
      let payload;
      try { payload = await response.json(); } catch (_) {
        throw new ApiError('服务返回了无法解析的响应', { status: response.status, code: 'INVALID_RESPONSE' });
      }
      if (!response.ok || payload?.success === false) {
        const error = payload?.error || {};
        throw new ApiError(error.message || `请求失败（${response.status}）`, {
          status: response.status, code: error.code || 'API_ERROR', traceId: error.traceId || '', details: payload,
        });
      }
      return payload?.data !== undefined ? payload.data : payload;
    } catch (error) {
      if (error instanceof ApiError) throw error;
      if (controller.signal.aborted) throw new ApiError(controller.signal.reason?.message || '请求已取消', { code: 'ABORTED' });
      throw new ApiError(error.message || '网络连接失败，请检查服务状态', { code: 'NETWORK_ERROR', details: error });
    } finally {
      clearTimeout(timer);
      signal?.removeEventListener('abort', abort);
    }
  }

  get(path, query, options = {}) { return this.request(path, { ...options, query }); }
  post(path, body, options = {}) { return this.request(path, { ...options, method: 'POST', body }); }
  put(path, body, options = {}) { return this.request(path, { ...options, method: 'PUT', body }); }
  delete(path, options = {}) { return this.request(path, { ...options, method: 'DELETE' }); }

  async download(path, filename) {
    const response = await this.request(path, { raw: true, timeout: 120000 });
    const blob = await response.blob();
    const disposition = response.headers.get('content-disposition') || '';
    const utf8Name = disposition.match(/filename\*=UTF-8''([^;]+)/i)?.[1];
    const plainName = disposition.match(/filename="?([^";]+)"?/i)?.[1];
    const resolvedName = utf8Name ? decodeURIComponent(utf8Name) : (plainName || filename);
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url; link.download = resolvedName; link.hidden = true;
    document.body.append(link); link.click(); link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
    return resolvedName;
  }
}
