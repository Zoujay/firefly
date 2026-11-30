// HTTP client for the Firefly backend. Paths are relative so the console works behind a path prefix.

export class ApiError extends Error {
    constructor(status, message, code, body) {
        super(message);
        this.name = 'ApiError';
        this.status = status;
        this.code = code;
        this.body = body;
    }
}

// Chinese explanations for the error codes the GitHub integration returns.
const CODE_MESSAGES = {
    GITHUB_OAUTH_DENIED: '你在 GitHub 上取消了授权。',
    GITHUB_OAUTH_STATE_INVALID: '授权链接已过期或已经用过，请重新连接 GitHub。',
    GITHUB_OAUTH_CALLBACK_INVALID: 'GitHub 返回的授权参数不完整，请重新连接 GitHub。',
    GITHUB_OAUTH_SCOPE_INSUFFICIENT: '授权时没有给足所需权限，请重新连接并同意全部权限。',
    GITHUB_OAUTH_NOT_CONFIGURED: '后端还没有配置 GitHub OAuth App（GITHUB_CLIENT_ID 等环境变量）。',
    GITHUB_ENCRYPTION_NOT_CONFIGURED: '后端还没有配置加密密钥 GITHUB_ENCRYPTION_KEY。',
    GITHUB_CONNECTION_ALREADY_EXISTS: '已经连接了另一个 GitHub 账号，先断开它再连接新的账号。',
    GITHUB_CONNECTION_NOT_FOUND: '找不到可用的 GitHub 连接，请先连接 GitHub。',
    GITHUB_CONNECTION_NOT_ACTIVE: 'GitHub 连接不是正常状态，请重新授权。',
    GITHUB_TOKEN_REQUIRED: 'GitHub 连接缺少可用的令牌，请重新授权。',
    GITHUB_DISCONNECT_INCOMPLETE: '部分 Webhook 没有删除成功，连接仍处于断开中。稍后再试一次断开。',
    GITHUB_REPOSITORY_INVALID: '仓库名称不合法。',
    GITHUB_SUBSCRIPTION_NOT_FOUND: '找不到这个订阅。',
    GITHUB_SUBSCRIPTION_NOT_ACTIVE: '订阅不是正常状态。请先在仓库列表里重新订阅，等它变为正常后再操作。',
    GITHUB_SUBSCRIPTION_DELETING: '订阅还在删除中，请先再删除一次，完成后再重新订阅。',
    GITHUB_SUBSCRIPTION_CONFLICT: '订阅在操作过程中被其他请求修改了，请刷新后再试。',
    GITHUB_MANUAL_WEBHOOK_DELETE_REQUIRED: '已禁用相关流水线触发。这个订阅是手动注册的，还需要你到 GitHub 仓库设置里删除对应的 Webhook。',
    GITHUB_WEBHOOK_URL_INVALID: '后端配置的 Webhook 回调地址无效（GITHUB_WEBHOOK_CALLBACK_URL）。',
    GITHUB_WEBHOOK_NOT_CONFIGURED: '后端还没有配置 Webhook 回调地址（GITHUB_WEBHOOK_CALLBACK_URL）。',
    GITHUB_WEBHOOK_EVENTS_INVALID: '只支持 push 和 pull_request 事件。',
    GITHUB_WEBHOOK_NOT_BOUND: '这个订阅还没有绑定 Webhook。',
    GITHUB_TRIGGER_NOT_FOUND: '这条流水线没有 GitHub 触发配置。',
    GITHUB_DELIVERY_NOT_FOUND: '找不到这条投递记录。',
    GITHUB_UPSTREAM_ERROR: '调用 GitHub 失败，请稍后再试。',
};

function describe(status, body) {
    if (body && typeof body === 'object') {
        if (body.code && CODE_MESSAGES[body.code]) {
            return CODE_MESSAGES[body.code];
        }
        if (body.message) {
            return body.code ? `${body.message}（${body.code}）` : body.message;
        }
        if (body.error) {
            return `请求被拒绝：HTTP ${status} ${body.error}`;
        }
    }
    if (typeof body === 'string' && body.trim() && body.length < 400 && !body.trimStart().startsWith('<')) {
        return body.trim();
    }
    return `请求失败：HTTP ${status}`;
}

/** Picks a message for an error, preferring a call-specific hint for the HTTP status. */
export function errorMessage(error, hints = {}) {
    if (error instanceof ApiError) {
        if (error.code && CODE_MESSAGES[error.code]) {
            return CODE_MESSAGES[error.code];
        }
        if (hints[error.status]) {
            return hints[error.status];
        }
    }
    return error?.message || String(error);
}

function buildUrl(path, query) {
    const url = new URL(path, document.baseURI);
    for (const [key, value] of Object.entries(query || {})) {
        if (value !== undefined && value !== null && value !== '') {
            url.searchParams.set(key, value);
        }
    }
    return url;
}

async function request(method, path, { query, body } = {}) {
    const headers = { Accept: 'application/json' };
    if (body !== undefined) {
        headers['Content-Type'] = 'application/json';
    }
    let response;
    try {
        response = await fetch(buildUrl(path, query), {
            method,
            headers,
            body: body === undefined ? undefined : JSON.stringify(body),
            credentials: 'same-origin',
        });
    } catch {
        throw new ApiError(0, '无法连接到 Firefly 服务，请确认后端已经启动。');
    }
    const text = await response.text();
    let data = null;
    if (text) {
        try {
            data = JSON.parse(text);
        } catch {
            data = text;
        }
    }
    if (!response.ok) {
        throw new ApiError(response.status, describe(response.status, data), data?.code, data);
    }
    return data;
}

const segment = encodeURIComponent;

/** Accepts both Spring Data page formats (direct PageImpl and the VIA_DTO shape). */
export function normalizePage(data) {
    const meta = data?.page || data || {};
    return {
        items: data?.content || [],
        number: meta.number ?? 0,
        size: meta.size ?? 0,
        totalElements: meta.totalElements ?? (data?.content || []).length,
        totalPages: meta.totalPages ?? 1,
    };
}

export const api = {
    pipelines: {
        create: (body) => request('POST', 'create/pipeline', { body }),
        get: (uuid) => request('GET', 'pipeline', { query: { uuid } }),
    },
    builds: {
        trigger: (body) => request('POST', 'manual_trigger/pipeline', { body }),
        retry: (buildId) => request('POST', `pipeline-builds/${segment(buildId)}/retry`),
    },
    inbox: {
        list: (category, status, { page = 0, size = 20, sort = 'receivedAt,desc' } = {}) =>
            request('GET', `admin/kafka-messages/${segment(category)}`, { query: { status, page, size, sort } }),
        get: (category, uuid) => request('GET', `admin/kafka-messages/${segment(category)}/${segment(uuid)}`),
        retry: (category, uuid) => request('POST', `admin/kafka-messages/${segment(category)}/${segment(uuid)}/retry`),
        resetProcessing: (category, uuid, processorID, reason) =>
            request('POST', `admin/kafka-messages/${segment(category)}/${segment(uuid)}/reset-processing`, {
                query: { processorID, reason },
            }),
    },
    outbox: {
        list: (status, { page = 0, size = 20, sort = 'createdAt,desc' } = {}) =>
            request('GET', 'admin/outbox-events', { query: { status, page, size, sort } }),
        get: (id) => request('GET', `admin/outbox-events/${segment(id)}`),
        publish: (id) => request('POST', `admin/outbox-events/${segment(id)}/publish`),
        resetPublishing: (id, publisherID, reason) =>
            request('POST', `admin/outbox-events/${segment(id)}/reset-publishing`, { query: { publisherID, reason } }),
    },
    github: {
        authorizeUrl: () => buildUrl('api/github/oauth/authorize').toString(),
        completeOAuth: ({ code, state, error }) => request('GET', 'api/github/oauth/callback', { query: { code, state, error } }),
        connections: () => request('GET', 'api/github/connections'),
        disconnect: (connectionId) => request('DELETE', `api/github/connections/${segment(connectionId)}`),
        repositories: (connectionId) => request('GET', `api/github/connections/${segment(connectionId)}/repositories`),
        subscribe: (connectionId, owner, repository, body) =>
            request('PUT', `api/github/connections/${segment(connectionId)}/repositories/${segment(owner)}/${segment(repository)}/subscription`, {
                body,
            }),
        deleteSubscription: (subscriptionId) => request('DELETE', `api/github/subscriptions/${segment(subscriptionId)}`),
        ping: (subscriptionId) => request('POST', `api/github/subscriptions/${segment(subscriptionId)}/ping`),
        delivery: (deliveryId) => request('GET', `api/github/deliveries/${segment(deliveryId)}`),
        retryDelivery: (deliveryId) => request('POST', `api/github/deliveries/${segment(deliveryId)}/retry`),
        enableTrigger: (pipelineId) => request('POST', `api/github/pipelines/${segment(pipelineId)}/trigger/enable`),
    },
};
