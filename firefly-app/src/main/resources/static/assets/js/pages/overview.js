// Overview: what needs attention right now, the GitHub connection and recent local history.

import { api, normalizePage } from '../api.js';
import { emptyState, h, linkButton, relativeDate, section, statusTag } from '../dom.js';
import { categoryLabel, label, MESSAGE_CATEGORIES, ORIGIN_LABELS } from '../labels.js';
import { hrefFor } from '../router.js';
import { store } from '../store.js';

const SEVERITY = ['bad', 'warn', 'info'];

function greeting(date = new Date()) {
    const hour = date.getHours();
    if (hour >= 5 && hour < 11) {
        return '早上好';
    }
    if (hour >= 11 && hour < 13) {
        return '中午好';
    }
    if (hour >= 13 && hour < 18) {
        return '下午好';
    }
    return '晚上好';
}

async function countInbox(category, status) {
    return normalizePage(await api.inbox.list(category, status, { page: 0, size: 1 })).totalElements;
}

async function countOutbox(status) {
    return normalizePage(await api.outbox.list(status, { page: 0, size: 1 })).totalElements;
}

function buildChecks() {
    const checks = [];
    for (const [category] of MESSAGE_CATEGORIES) {
        const name = categoryLabel(category);
        checks.push({
            run: () => countInbox(category, 'FAILURE'),
            item: (count) => ({
                tone: 'bad',
                text: `${name}消息有 ${count} 条处理失败`,
                hint: '修复原因后需要人工重试，系统不会自动重试。',
                href: hrefFor('inbox', { category, status: 'FAILURE' }),
                action: '去重试',
            }),
        });
        checks.push({
            run: () => countInbox(category, 'PROCESSING'),
            item: (count) => ({
                tone: 'info',
                text: `${name}消息有 ${count} 条正在处理`,
                hint: '如果长时间没有变化，可能是进程中断后遗留的记录，需要先重置为失败再重试。',
                href: hrefFor('inbox', { category, status: 'PROCESSING' }),
                action: '查看',
            }),
        });
    }
    checks.push(
        {
            run: () => countOutbox('FAILED'),
            item: (count) => ({
                tone: 'bad',
                text: `有 ${count} 条 Outbox 事件发布失败`,
                hint: '下游消息没有发出去，对应的流水线会停住，需要人工重新发布。',
                href: hrefFor('outbox', { status: 'FAILED' }),
                action: '去发布',
            }),
        },
        {
            run: () => countOutbox('PENDING'),
            item: (count) => ({
                tone: 'warn',
                text: `有 ${count} 条 Outbox 事件等待发布`,
                hint: '事务提交后通常会立即发布；一直停在这里说明发布没有被执行。',
                href: hrefFor('outbox', { status: 'PENDING' }),
                action: '查看',
            }),
        },
        {
            run: () => countOutbox('PUBLISHING'),
            item: (count) => ({
                tone: 'info',
                text: `有 ${count} 条 Outbox 事件正在发布`,
                hint: '长时间没有变化时，先确认 Kafka 是否已收到，再重置后重新发布。',
                href: hrefFor('outbox', { status: 'PUBLISHING' }),
                action: '查看',
            }),
        },
    );
    return checks;
}

function attentionRow(item) {
    return h(
        'li',
        {},
        h('span', { class: `signal signal-${item.tone}`, 'aria-hidden': 'true' }),
        h('span', { class: 'attention-text' }, item.text, h('span', { class: 'hint' }, item.hint)),
        item.href
            ? linkButton(item.href, item.action, { small: true })
            : h('button', { type: 'button', class: 'btn btn-small', onclick: () => window.location.reload() }, item.action),
    );
}

function githubSummary(connectionsResult) {
    if (connectionsResult.status === 'rejected') {
        return h('p', { class: 'muted' }, `无法读取 GitHub 连接：${connectionsResult.reason.message}`);
    }
    const connections = connectionsResult.value || [];
    if (!connections.length) {
        return emptyState({
            title: '还没有连接 GitHub',
            body: '连接后可以订阅仓库，让 push 和 Pull Request 自动触发流水线。',
            actions: [h('a', { class: 'btn btn-primary', href: api.github.authorizeUrl() }, '连接 GitHub')],
        });
    }
    return h(
        'ul',
        { class: 'plain-list' },
        connections.map((connection) =>
            h(
                'li',
                {},
                h('span', {}, h('strong', {}, connection.login), ' ', h('span', { class: 'faint small' }, (connection.scopes || []).join(', '))),
                statusTag(connection.status),
            ),
        ),
    );
}

function recentPipelines() {
    const items = store.pipelines().slice(0, 5);
    if (!items.length) {
        return emptyState({
            title: '还没有记录',
            body: '在这里创建或打开的流水线会出现在这个列表里。',
            actions: [linkButton('#/pipelines/new', '新建流水线', { primary: true, small: true }), linkButton('#/pipelines', '按 UUID 查找', { small: true })],
        });
    }
    return h(
        'ul',
        { class: 'plain-list' },
        items.map((item) =>
            h(
                'li',
                {},
                h('a', { href: hrefFor('pipelines/view', { uuid: item.uuid }) }, item.name || item.uuid),
                h('span', { class: 'faint small' }, `${label(ORIGIN_LABELS, item.triggerOrigin)}，${relativeDate(item.savedAt)}`),
            ),
        ),
    );
}

function recentBuilds() {
    const items = store.builds().slice(0, 5);
    if (!items.length) {
        return h('p', { class: 'muted' }, '还没有在这里运行过构建。');
    }
    return h(
        'ul',
        { class: 'plain-list' },
        items.map((item) =>
            h(
                'li',
                {},
                h('span', {}, `构建 #${item.buildId}`, item.pipelineName ? h('span', { class: 'muted' }, `，${item.pipelineName}`) : null),
                h('span', { class: 'faint small' }, relativeDate(item.savedAt)),
            ),
        ),
    );
}

export default async function overview(root) {
    document.title = '概览 | Firefly';
    const lede = h('p', { class: 'lede' }, '正在检查消息处理和发布状态…');
    const attention = h('ul', { class: 'attention', hidden: true });
    const githubBody = h('div', {}, h('p', { class: 'loading' }, '正在读取…'));

    root.append(
        h('header', { class: 'overview-head' }, h('h1', { class: 'greeting' }, greeting()), lede),
        attention,
        h(
            'div',
            { class: 'split' },
            section({ title: '最近的流水线', actions: [linkButton('#/pipelines/new', '新建', { small: true, iconName: 'plus' })] }, recentPipelines()),
            section({ title: '最近的构建', actions: [linkButton('#/builds', '全部', { small: true })] }, recentBuilds()),
        ),
        section({ title: 'GitHub', actions: [linkButton('#/github', '管理', { small: true })] }, githubBody),
    );

    const checks = buildChecks();
    const [connections, ...counts] = await Promise.allSettled([api.github.connections(), ...checks.map((check) => check.run())]);

    githubBody.replaceChildren(githubSummary(connections));

    const failed = counts.filter((result) => result.status === 'rejected');
    const items = counts
        .map((result, index) => (result.status === 'fulfilled' && result.value > 0 ? checks[index].item(result.value) : null))
        .filter(Boolean)
        .sort((a, b) => SEVERITY.indexOf(a.tone) - SEVERITY.indexOf(b.tone));

    if (failed.length === counts.length) {
        lede.textContent = `无法读取消息状态：${failed[0].reason.message}`;
        return;
    }
    const urgent = items.filter((item) => item.tone === 'bad').length;
    if (urgent) {
        lede.textContent = `有 ${urgent} 项需要人工处理。`;
    } else if (items.length) {
        lede.textContent = '没有失败的消息，有一些记录还在处理或等待发布。';
    } else {
        lede.textContent = '没有需要人工处理的消息，Outbox 也没有积压。';
    }
    if (failed.length) {
        items.push({
            tone: 'warn',
            text: `有 ${failed.length} 项状态没有读取成功`,
            hint: failed[0].reason.message,
            action: '刷新',
        });
    }
    if (items.length) {
        attention.replaceChildren(...items.map(attentionRow));
        attention.hidden = false;
    }
}
