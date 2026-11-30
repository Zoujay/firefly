// Outbox recovery: events written in business transactions and published to Kafka afterwards.

import { api, errorMessage, normalizePage } from '../api.js';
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
    loading,
    openDrawer,
    pageHeader,
    pager,
    prettyJson,
    segmented,
    shortId,
    statusTag,
    table,
    textField,
    toast,
    withBusy,
} from '../dom.js';
import { OUTBOX_STATUSES } from '../labels.js';
import { hrefFor } from '../router.js';

const PAGE_SIZE = 20;
const STATUS_KEYS = OUTBOX_STATUSES.map(([key]) => key);

const STATUS_EXPLAINED = {
    FAILED: '发送到 Kafka 时出错。下游收不到这条消息，对应的流水线会停住，需要重新发布。',
    PUBLISHING: '正在发送。长时间不变通常是进程在发送途中中断：先到 Kafka 确认消息是否已经发出，再决定是否重置。',
    PENDING: '已随业务事务写入，等待发送。事务提交后通常会立即发送。',
    SENT: 'Kafka 已确认收到，不能再次发布。',
};

function details(record) {
    return [
        definitionList([
            ['状态', statusTag(record.publishStatus)],
            ['事件 ID', String(record.id)],
            ['消息 UUID', copyable(record.messageUUID)],
            ['主题', record.topic],
            ['消息 Key', record.messageKey ? copyable(record.messageKey) : '—'],
            ['消息类型', record.messageType ? h('span', { class: 'mono' }, record.messageType) : '—'],
            ['创建时间', formatTime(record.createdAt)],
            ['发布次数', String(record.publishAttempt ?? 0)],
            ['发布者 ID', record.publisherID ? copyable(record.publisherID) : '—'],
            ['开始发布', formatTime(record.publishingStartedAt)],
            ['发布结束', formatTime(record.publishingFinishedAt)],
        ]),
        h('p', { class: 'note', style: 'margin-top:18px' }, STATUS_EXPLAINED[record.publishStatus] || ''),
        record.lastError ? [h('h3', { style: 'margin:22px 0 10px' }, '最近的错误'), codeBlock(record.lastError)] : null,
        h('h3', { style: 'margin:22px 0 10px' }, '消息内容'),
        codeBlock(prettyJson(record.payload)),
    ];
}

function openEvent(record, onChanged) {
    const drawer = openDrawer({ title: `Outbox 事件 #${record.id}`, subtitle: record.topic });

    const show = (current) => {
        drawer.setContent(details(current));
        const actions = [];
        if (current.publishStatus === 'PENDING' || current.publishStatus === 'FAILED') {
            const publish = button('重新发布', null, { variant: 'primary' });
            publish.addEventListener('click', async () => {
                const confirmed = await confirmDialog({
                    title: '重新发布这条事件？',
                    description: '会立即把这条消息发送到 Kafka。',
                    confirmLabel: '重新发布',
                });
                if (!confirmed) {
                    return;
                }
                await withBusy(publish, '正在发布…', async () => {
                    try {
                        const updated = await api.outbox.publish(current.id);
                        toast(updated.publishStatus === 'SENT' ? '已发布' : `发布结果：${updated.publishStatus}`, updated.publishStatus === 'SENT' ? 'ok' : 'bad');
                        show(updated);
                        onChanged();
                    } catch (error) {
                        toast(errorMessage(error, { 409: '事件状态已经变化，不能发布。请刷新后再看。', 404: '找不到这条事件。' }), 'bad');
                    }
                });
            });
            actions.push(publish);
        }
        if (current.publishStatus === 'PUBLISHING') {
            const reset = button('重置为失败', null, { variant: 'danger' });
            reset.addEventListener('click', async () => {
                const values = await formDialog({
                    title: '把这条事件重置为失败？',
                    description: '请先确认 Kafka 里没有这条消息，否则重新发布会让下游收到两次。',
                    tone: 'danger',
                    confirmLabel: '重置为失败',
                    fields: [
                        {
                            name: 'publisherID',
                            label: '当前发布者 ID',
                            value: current.publisherID || '',
                            mono: true,
                            required: true,
                            hint: '必须与记录里的发布者一致。',
                        },
                        { name: 'reason', label: '原因', value: 'MANUAL_RESET' },
                    ],
                });
                if (!values) {
                    return;
                }
                await withBusy(reset, '正在重置…', async () => {
                    try {
                        const updated = await api.outbox.resetPublishing(current.id, values.publisherID, values.reason || 'MANUAL_RESET');
                        toast('已重置为失败，现在可以重新发布');
                        show(updated);
                        onChanged();
                    } catch (error) {
                        toast(errorMessage(error, { 409: '事件已经不在发布中，或发布者 ID 不一致。' }), 'bad');
                    }
                });
            });
            actions.push(reset);
        }
        drawer.setActions(actions);
    };

    show(record);
}

export default async function outbox(root, params) {
    const status = STATUS_KEYS.includes(params.get('status')) ? params.get('status') : 'FAILED';
    const page = Math.max(0, Number.parseInt(params.get('page') || '0', 10) || 0);
    document.title = 'Outbox 事件 | Firefly';

    const lookup = textField({ label: '按事件 ID 查找', type: 'number', placeholder: '例如 42' });
    const lookupProblem = h('p', { class: 'hint', role: 'alert' });
    const lookupButton = button('查找', null, { type: 'submit', iconName: 'search' });
    const lookupForm = h(
        'form',
        { style: 'margin-bottom:22px', novalidate: true },
        h('div', { class: 'row' }, h('div', { class: 'grow' }, lookup.field), lookupButton),
        lookupProblem,
    );

    const listArea = h('div', {}, loading());

    const load = async () => {
        try {
            const data = normalizePage(await api.outbox.list(status, { page, size: PAGE_SIZE }));
            if (!data.items.length) {
                listArea.replaceChildren(
                    emptyState({
                        title: status === 'FAILED' ? '没有发布失败的事件' : '没有这类事件',
                        body: `当前没有“${OUTBOX_STATUSES.find(([key]) => key === status)[1]}”的 Outbox 事件。`,
                    }),
                );
                return;
            }
            listArea.replaceChildren(
                h(
                    'div',
                    { class: 'panel' },
                    table(
                        [
                            { label: 'ID', class: 'num', render: (row) => String(row.id) },
                            { label: '主题', class: 'nowrap', render: (row) => row.topic },
                            { label: '消息 UUID', render: (row) => h('span', { class: 'mono', title: row.messageUUID }, shortId(row.messageUUID)) },
                            { label: '状态', render: (row) => statusTag(row.publishStatus) },
                            { label: '次数', class: 'num', render: (row) => String(row.publishAttempt ?? 0) },
                            { label: '创建时间', class: 'nowrap', render: (row) => formatTime(row.createdAt) },
                            { label: '最近的错误', class: 'truncate', render: (row) => (row.lastError ? h('span', { title: row.lastError }, row.lastError) : h('span', { class: 'faint' }, '—')) },
                        ],
                        data.items,
                        {
                            onRowClick: (row) => openEvent(row, load),
                            rowLabel: (row) => `查看事件 ${row.id}`,
                        },
                    ),
                    pager(data, (target) => hrefFor('outbox', { status, page: target })),
                ),
            );
        } catch (error) {
            listArea.replaceChildren(errorBox(error, { retry: load }));
        }
    };

    lookupForm.addEventListener('submit', async (event) => {
        event.preventDefault();
        const id = Number(lookup.input.value);
        lookupProblem.textContent = '';
        if (!Number.isInteger(id) || id <= 0) {
            lookup.input.setAttribute('aria-invalid', 'true');
            lookupProblem.textContent = '请填写正整数的事件 ID。';
            return;
        }
        await withBusy(lookupButton, '正在查找…', async () => {
            try {
                openEvent(await api.outbox.get(id), load);
            } catch (error) {
                lookupProblem.textContent = errorMessage(error, { 404: '没有这个 ID 的 Outbox 事件。' });
            }
        });
    });

    root.append(
        pageHeader({
            title: 'Outbox 事件',
            description: '业务事务里写入的待发消息，提交后发送到 Kafka。系统不会后台重发，失败的事件需要在这里人工发布。',
        }),
        h('div', { class: 'filters' }, segmented(OUTBOX_STATUSES, status, (value) => hrefFor('outbox', { status: value }), '发布状态')),
        lookupForm,
        h('p', { class: 'hint', style: 'margin-bottom:12px' }, STATUS_EXPLAINED[status]),
        listArea,
    );
    await load();
}
