// GitHub: OAuth connection, repository subscriptions, webhook deliveries and pipeline triggers.

import { api, errorMessage } from '../api.js';
import {
    button,
    codeBlock,
    confirmDialog,
    copyable,
    definitionList,
    emptyState,
    errorBox,
    formatTime,
    formDialog,
    h,
    icon,
    infoDialog,
    loading,
    pageHeader,
    relativeDate,
    section,
    statusTag,
    table,
    textField,
    toast,
    withBusy,
} from '../dom.js';
import { GITHUB_EVENTS, label, ORIGIN_LABELS, REGISTRATION_LABELS } from '../labels.js';
import { hrefFor } from '../router.js';
import { store } from '../store.js';
import { enableGitHubTrigger } from './pipelines.js';

const TABS = [
    ['connections', '连接与仓库'],
    ['subscriptions', '订阅'],
    ['deliveries', '投递记录'],
    ['triggers', '流水线触发'],
];

function tabs(current) {
    return h(
        'nav',
        { class: 'tabs', 'aria-label': 'GitHub 功能' },
        TABS.map(([key, text]) => h('a', { href: hrefFor('github', { tab: key }), 'aria-current': key === current ? 'page' : null }, text)),
    );
}

function connectButton(text = '连接 GitHub') {
    return h('a', { class: 'btn btn-primary', href: api.github.authorizeUrl() }, text);
}

// Subscribing

async function subscribe(connectionId, repository, existing) {
    const [owner, name] = repository.fullName.split('/');
    const values = await formDialog({
        title: existing ? `更新 ${repository.fullName} 的订阅` : `订阅 ${repository.fullName}`,
        description: '订阅后，这个仓库的事件会投递给 Firefly，再按各条流水线的分支规则决定是否触发。',
        confirmLabel: existing ? '更新订阅' : '订阅',
        fields: [
            {
                name: 'registrationMode',
                label: 'Webhook 注册方式',
                type: 'radio',
                value: existing?.registrationMode || 'AUTO',
                options: [
                    { value: 'AUTO', label: '自动注册', hint: 'Firefly 用这个连接的令牌在仓库里创建并维护 Webhook。' },
                    { value: 'MANUAL', label: '手动注册', hint: '返回回调地址和 Secret，由你在仓库设置里添加 Webhook。Secret 只显示一次。' },
                ],
            },
            {
                name: 'events',
                label: '订阅的事件',
                type: 'checkboxes',
                value: existing?.events?.length ? existing.events : GITHUB_EVENTS.map((event) => event.value),
                options: GITHUB_EVENTS,
                required: true,
            },
        ],
    });
    if (!values) {
        return null;
    }
    try {
        const result = await api.github.subscribe(connectionId, owner, name, {
            registrationMode: values.registrationMode,
            events: values.events,
        });
        store.rememberSubscription({
            ...result,
            fullName: result.fullName || repository.fullName,
            connectionId,
            owner,
            repository: name,
        });
        await showSubscriptionResult(result);
        return result;
    } catch (error) {
        toast(errorMessage(error), 'bad');
        return null;
    }
}

function showSubscriptionResult(result) {
    const manual = result.registrationMode === 'MANUAL';
    const content = h(
        'div',
        { class: 'stack' },
        manual && result.secret ? h('p', { class: 'note note-warn' }, '请现在复制 Secret。它只返回这一次，关闭后无法再次查看。') : null,
        definitionList([
            ['仓库', result.fullName],
            ['状态', statusTag(result.status)],
            ['订阅 ID', copyable(result.subscriptionId)],
            ['注册方式', label(REGISTRATION_LABELS, result.registrationMode)],
            ['Webhook ID', result.webhookId ? String(result.webhookId) : '尚未绑定'],
            ['事件', (result.events || []).join(', ')],
            manual && result.payloadUrl ? ['回调地址', copyable(result.payloadUrl)] : null,
            manual && result.secret ? ['Secret', copyable(result.secret)] : null,
        ]),
        manual
            ? h('p', { class: 'hint' }, '在仓库 Settings → Webhooks 中添加：Payload URL 填回调地址，Content type 选 application/json，Secret 填上面的值，事件选 push 和 Pull requests。GitHub 发出第一个 ping 后订阅会变为正常。')
            : null,
        result.status === 'PROVISIONING' && !manual ? h('p', { class: 'hint' }, 'Webhook 已提交，收到 GitHub 的 ping 后会变为正常。') : null,
    );
    return infoDialog({ title: '订阅已保存', content });
}

// Tabs

async function connectionsTab(root, params) {
    const area = h('div', {}, loading('正在读取 GitHub 连接…'));
    root.append(area);
    let connections;
    try {
        connections = (await api.github.connections()) || [];
    } catch (error) {
        area.replaceChildren(errorBox(error, { retry: () => window.location.reload() }));
        return;
    }
    if (!connections.length) {
        area.replaceChildren(
            emptyState({
                title: '还没有连接 GitHub',
                body: '连接时会跳转到 GitHub 授权页面。授权完成后，就可以在这里订阅仓库。',
                actions: [connectButton()],
            }),
        );
        return;
    }

    const usable = connections.filter((connection) => connection.status === 'ACTIVE');
    const selectedId = params.get('connection') || usable[0]?.connectionId;

    const connectionRows = h(
        'ul',
        { class: 'plain-list' },
        connections.map((connection) => {
            const actions = [];
            if (connection.status === 'ACTIVE' && connection.connectionId !== selectedId) {
                actions.push(h('a', { class: 'btn btn-small', href: hrefFor('github', { tab: 'connections', connection: connection.connectionId }) }, '查看仓库'));
            }
            if (connection.status === 'REAUTH_REQUIRED' || connection.status === 'REVOKED') {
                actions.push(h('a', { class: 'btn btn-small', href: api.github.authorizeUrl() }, '重新授权'));
            }
            if (connection.status !== 'REVOKED') {
                const disconnect = button('断开', null, { variant: 'danger', small: true });
                disconnect.addEventListener('click', async () => {
                    const confirmed = await confirmDialog({
                        title: `断开 ${connection.login}？`,
                        description: '这个连接下的仓库订阅会失效，Firefly 自动注册的 Webhook 会被删除，相关流水线的 GitHub 触发会停用。之后需要重新授权、重新订阅，再逐条启用触发。',
                        confirmLabel: '断开连接',
                        tone: 'danger',
                    });
                    if (!confirmed) {
                        return;
                    }
                    await withBusy(disconnect, '正在断开…', async () => {
                        try {
                            await api.github.disconnect(connection.connectionId);
                            for (const item of store.subscriptions()) {
                                if (item.connectionId === connection.connectionId && item.status !== 'DELETED') {
                                    store.updateSubscription(item.subscriptionId, { status: 'ORPHANED' });
                                }
                            }
                            toast(`已断开 ${connection.login}`);
                            root.replaceChildren();
                            await connectionsTab(root, new URLSearchParams({ tab: 'connections' }));
                        } catch (error) {
                            toast(errorMessage(error), 'bad');
                        }
                    });
                });
                actions.push(disconnect);
            }
            return h(
                'li',
                {},
                h(
                    'span',
                    { class: 'conn-meta' },
                    h('span', {}, h('strong', {}, connection.login), ' ', statusTag(connection.status)),
                    h('span', { class: 'hint' }, `权限：${(connection.scopes || []).join(', ') || '—'}`),
                    h('span', { class: 'hint' }, '连接 ID ', copyable(connection.connectionId)),
                ),
                h('span', { class: 'actions' }, actions),
            );
        }),
    );

    area.replaceChildren(
        section({ title: '连接', actions: usable.length ? [] : [connectButton('重新连接 GitHub')] }, connectionRows),
    );

    if (!selectedId) {
        area.append(section({ title: '仓库' }, h('p', { class: 'muted' }, '没有正常状态的连接，重新授权后才能读取仓库。')));
        return;
    }

    const repoArea = h('div', {}, loading('正在读取仓库…'));
    const filter = textField({ label: '筛选仓库', placeholder: '输入仓库名称' });
    area.append(
        section(
            { title: '仓库', description: '列出这个 GitHub 账号能看到的仓库。每个仓库只能有一个订阅，多条流水线可以共用。' },
            h('div', { style: 'max-width:360px;margin-bottom:14px' }, filter.field),
            repoArea,
        ),
    );

    let repositories;
    try {
        repositories = (await api.github.repositories(selectedId)) || [];
    } catch (error) {
        repoArea.replaceChildren(errorBox(error, { title: '没有读取到仓库' }));
        return;
    }

    const renderRepos = () => {
        const keyword = filter.input.value.trim().toLowerCase();
        const shown = repositories.filter((repo) => !keyword || repo.full_name.toLowerCase().includes(keyword));
        if (!shown.length) {
            repoArea.replaceChildren(emptyState({ title: '没有匹配的仓库', body: keyword ? '换个关键词试试。' : '这个账号还看不到任何仓库。' }));
            return;
        }
        repoArea.replaceChildren(
            h(
                'div',
                { class: 'panel' },
                table(
                    [
                        {
                            label: '仓库',
                            render: (repo) =>
                                h(
                                    'a',
                                    { href: repo.html_url, target: '_blank', rel: 'noopener noreferrer' },
                                    repo.full_name,
                                    ' ',
                                    icon('external', 13),
                                ),
                        },
                        { label: '可见性', render: (repo) => (repo.private ? '私有' : '公开') },
                        { label: '默认分支', render: (repo) => h('span', { class: 'mono' }, repo.default_branch || '—') },
                        {
                            label: '订阅',
                            render: (repo) => {
                                const known = store.subscriptionFor(repo.full_name);
                                return known ? statusTag(known.status) : h('span', { class: 'faint' }, '未订阅');
                            },
                        },
                        {
                            label: '',
                            class: 'num',
                            render: (repo) => {
                                const known = store.subscriptionFor(repo.full_name);
                                const action = button(known && known.status !== 'DELETED' ? '更新订阅' : '订阅', null, { small: true });
                                action.addEventListener('click', () =>
                                    withBusy(action, '正在保存…', async () => {
                                        if (await subscribe(selectedId, { fullName: repo.full_name }, known && known.status !== 'DELETED' ? known : null)) {
                                            renderRepos();
                                        }
                                    }),
                                );
                                return action;
                            },
                        },
                    ],
                    shown,
                ),
            ),
        );
    };
    filter.input.addEventListener('input', renderRepos);
    renderRepos();
}

function subscriptionsTab(root) {
    const area = h('div', {});
    root.append(area);

    const ping = async (subscriptionId, trigger) =>
        withBusy(trigger, '正在发送…', async () => {
            try {
                await api.github.ping(subscriptionId);
                toast('已请求 GitHub 发送 ping。收到后订阅会更新状态，投递也会出现在 GitHub 的 Recent Deliveries 里。');
            } catch (error) {
                toast(errorMessage(error), 'bad');
            }
        });

    const remove = async (subscriptionId, fullName, trigger) => {
        const confirmed = await confirmDialog({
            title: `删除${fullName ? ` ${fullName} 的` : '这个'}订阅？`,
            description: '自动注册的 Webhook 会从 GitHub 删除，使用这个订阅的流水线会停用 GitHub 触发。之后可以在仓库列表里重新订阅。',
            confirmLabel: '删除订阅',
            tone: 'danger',
        });
        if (!confirmed) {
            return;
        }
        await withBusy(trigger, '正在删除…', async () => {
            try {
                await api.github.deleteSubscription(subscriptionId);
                store.updateSubscription(subscriptionId, { status: 'DELETED', webhookId: null });
                toast('已删除订阅');
                render();
            } catch (error) {
                if (error.code === 'GITHUB_MANUAL_WEBHOOK_DELETE_REQUIRED') {
                    store.updateSubscription(subscriptionId, { status: 'DELETED' });
                    render();
                }
                toast(errorMessage(error), 'bad');
            }
        });
    };

    const byId = textField({ label: '订阅 ID', mono: true, placeholder: '粘贴订阅 ID' });
    const pingById = button('发送 ping', null, { small: true });
    const deleteById = button('删除订阅', null, { variant: 'danger', small: true });
    const requireId = () => {
        const value = byId.input.value.trim();
        if (!value) {
            byId.input.setAttribute('aria-invalid', 'true');
            byId.input.focus();
        }
        return value;
    };
    pingById.addEventListener('click', () => {
        const value = requireId();
        if (value) {
            ping(value, pingById);
        }
    });
    deleteById.addEventListener('click', () => {
        const value = requireId();
        if (value) {
            remove(value, null, deleteById);
        }
    });

    function render() {
        const items = store.subscriptions();
        const list = items.length
            ? h(
                'div',
                { class: 'panel' },
                table(
                    [
                        { label: '仓库', render: (row) => row.fullName || '—' },
                        { label: '状态', render: (row) => statusTag(row.status) },
                        { label: '注册方式', render: (row) => label(REGISTRATION_LABELS, row.registrationMode) },
                        { label: '订阅 ID', render: (row) => copyable(row.subscriptionId, { short: true }) },
                        { label: 'Webhook', class: 'num', render: (row) => (row.webhookId ? String(row.webhookId) : '—') },
                        { label: '最近更新', class: 'nowrap', render: (row) => relativeDate(row.savedAt) },
                        {
                            label: '',
                            class: 'num',
                            render: (row) => {
                                const actions = [];
                                if (row.status !== 'DELETED') {
                                    const pingButton = button('Ping', null, { small: true });
                                    pingButton.addEventListener('click', () => ping(row.subscriptionId, pingButton));
                                    const deleteButton = button('删除', null, { small: true, variant: 'danger' });
                                    deleteButton.addEventListener('click', () => remove(row.subscriptionId, row.fullName, deleteButton));
                                    actions.push(pingButton, deleteButton);
                                } else if (row.connectionId) {
                                    actions.push(h('a', { class: 'btn btn-small', href: hrefFor('github', { tab: 'connections', connection: row.connectionId }) }, '重新订阅'));
                                }
                                actions.push(
                                    button(
                                        '移除记录',
                                        () => {
                                            store.forgetSubscription(row.subscriptionId);
                                            render();
                                        },
                                        { variant: 'quiet', small: true },
                                    ),
                                );
                                return h('div', { class: 'actions' }, actions);
                            },
                        },
                    ],
                    items,
                ),
            )
            : emptyState({ title: '还没有记录', body: '在“连接与仓库”里订阅仓库后，订阅会记在这里。也可以用下面的订阅 ID 直接操作。' });

        area.replaceChildren(
            section(
                {
                    title: '已知订阅',
                    description: '后端没有订阅列表接口，这里是本浏览器订阅过的仓库，状态为最近一次操作时的结果。',
                },
                list,
            ),
            section(
                { title: '按订阅 ID 操作', description: '用于在别处创建的订阅。' },
                h('div', { class: 'panel panel-pad' }, h('div', { class: 'row' }, h('div', { class: 'grow' }, byId.field), pingById, deleteById)),
            ),
        );
    }
    render();
}

function deliveriesTab(root, params) {
    const lookup = textField({
        label: 'Delivery ID',
        mono: true,
        value: params.get('delivery') || '',
        placeholder: '例如 72d3162e-cc78-11e3-81ab-4c9367dc0958',
        hint: '在 GitHub 仓库 Settings → Webhooks → Recent Deliveries 里可以找到，也就是请求头 X-GitHub-Delivery 的值。',
    });
    const submit = button('查找', null, { type: 'submit', iconName: 'search' });
    const result = h('div', {});
    const form = h('form', { class: 'panel panel-pad', novalidate: true }, h('div', { class: 'row' }, h('div', { class: 'grow' }, lookup.field), submit));

    const show = async (deliveryId) => {
        result.replaceChildren(loading('正在读取投递记录…'));
        let delivery;
        try {
            delivery = await api.github.delivery(deliveryId);
        } catch (error) {
            result.replaceChildren(errorBox(error, { title: '没有找到投递记录' }));
            return;
        }
        const retry = button('重新处理', null, { variant: 'primary', iconName: 'refresh' });
        retry.addEventListener('click', async () => {
            const confirmed = await confirmDialog({
                title: '重新处理这次投递？',
                description: '会把处理次数清零并立即重新处理。只有“等待重试”或“已放弃”的投递可以重新处理。',
                confirmLabel: '重新处理',
            });
            if (!confirmed) {
                return;
            }
            await withBusy(retry, '正在处理…', async () => {
                try {
                    await api.github.retryDelivery(delivery.deliveryId);
                    toast('已重新处理');
                    show(delivery.deliveryId);
                } catch (error) {
                    toast(errorMessage(error, { 500: '这次投递当前的状态不能重新处理。' }), 'bad');
                }
            });
        });
        const retryable = delivery.status === 'RETRYABLE' || delivery.status === 'DEAD';
        result.replaceChildren(
            section(
                { title: `投递 ${delivery.deliveryId.slice(0, 8)}…`, actions: retryable ? [retry] : [] },
                h(
                    'div',
                    { class: 'panel panel-pad' },
                    definitionList([
                        ['状态', statusTag(delivery.status)],
                        ['Delivery ID', copyable(delivery.deliveryId)],
                        ['事件', delivery.eventType],
                        ['仓库 ID', delivery.repositoryId ? String(delivery.repositoryId) : '—'],
                        ['处理次数', String(delivery.processingAttempt ?? 0)],
                        ['接收时间', formatTime(delivery.receivedAt)],
                        ['处理结束', formatTime(delivery.processingFinishedAt)],
                    ]),
                    delivery.lastError ? [h('h3', { style: 'margin:20px 0 10px' }, '最近的错误'), codeBlock(delivery.lastError)] : null,
                ),
            ),
        );
    };

    form.addEventListener('submit', (event) => {
        event.preventDefault();
        const value = lookup.input.value.trim();
        if (!value) {
            lookup.input.setAttribute('aria-invalid', 'true');
            return;
        }
        show(value);
    });

    root.append(
        section(
            {
                title: '查找投递记录',
                description: 'GitHub 每次调用 Webhook 都是一次投递。处理失败的投递会按配置自动重试，用完次数后变为“已放弃”，可以在这里重新处理。',
            },
            form,
        ),
        result,
    );
    if (lookup.input.value) {
        show(lookup.input.value.trim());
    }
}

function triggersTab(root) {
    const pipelineId = textField({ label: '流水线内部 ID', type: 'number', placeholder: '例如 12' });
    const submit = button('启用 GitHub 触发', null, { type: 'submit', variant: 'primary' });
    const form = h('form', { class: 'panel panel-pad', novalidate: true }, h('div', { class: 'row' }, h('div', { class: 'grow' }, pipelineId.field), submit));
    form.addEventListener('submit', async (event) => {
        event.preventDefault();
        const id = Number(pipelineId.input.value);
        if (!Number.isInteger(id) || id <= 0) {
            pipelineId.input.setAttribute('aria-invalid', 'true');
            return;
        }
        await withBusy(submit, '正在启用…', () => enableGitHubTrigger(id));
    });

    const known = store.pipelines().filter((item) => item.triggerOrigin === 'GITHUB' && item.id);
    root.append(
        section(
            {
                title: '重新启用流水线触发',
                description: '删除订阅或断开连接后，相关流水线的 GitHub 触发会停用，重新订阅也不会自动恢复。确认订阅恢复正常后，在这里逐条启用。',
            },
            form,
        ),
        section(
            { title: '最近打开的 GitHub 流水线' },
            known.length
                ? h(
                    'div',
                    { class: 'panel' },
                    table(
                        [
                            { label: '名称', render: (row) => h('a', { href: hrefFor('pipelines/view', { uuid: row.uuid }) }, row.name) },
                            { label: '内部 ID', class: 'num', render: (row) => String(row.id) },
                            { label: '来源', render: (row) => label(ORIGIN_LABELS, row.triggerOrigin) },
                            {
                                label: '',
                                class: 'num',
                                render: (row) => {
                                    const enable = button('启用触发', null, { small: true });
                                    enable.addEventListener('click', () => withBusy(enable, '正在启用…', () => enableGitHubTrigger(row.id)));
                                    return enable;
                                },
                            },
                        ],
                        known,
                    ),
                )
                : h('p', { class: 'muted' }, '打开过的 GitHub 流水线会列在这里。'),
        ),
    );
}

export default async function github(root, params) {
    const tab = TABS.some(([key]) => key === params.get('tab')) ? params.get('tab') : 'connections';
    document.title = 'GitHub | Firefly';
    root.append(
        pageHeader({
            title: 'GitHub',
            description: '连接 GitHub 账号、订阅仓库，让 push 和 Pull Request 按分支规则触发流水线。',
        }),
        tabs(tab),
    );
    const body = h('div', { class: 'tab-body' });
    root.append(body);
    if (tab === 'subscriptions') {
        subscriptionsTab(body);
    } else if (tab === 'deliveries') {
        deliveriesTab(body, params);
    } else if (tab === 'triggers') {
        triggersTab(body);
    } else {
        await connectionsTab(body, params);
    }
}
