// Inbox recovery: Kafka messages stored before processing, with manual retry and reset.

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
import { categoryLabel, INBOX_STATUSES, MESSAGE_CATEGORIES } from '../labels.js';
import { hrefFor } from '../router.js';

const PAGE_SIZE = 20;
const CATEGORY_KEYS = MESSAGE_CATEGORIES.map(([key]) => key);
const STATUS_KEYS = INBOX_STATUSES.map(([key]) => key);

const STATUS_EXPLAINED = {
    FAILURE: '处理时出错并已回滚。确认原因已经排除后可以重试。',
    PROCESSING: '已被某个处理者领取。正常情况下很快结束；如果长时间不变，多半是进程中断后遗留的，需要先重置为失败。',
    ARCHIVED: '已从 Kafka 收到并落库，还没有开始处理。可以手动触发处理。',
    SUCCESS: '已处理成功，不能再次处理。',
};

function details(record) {
    return [
        definitionList([
            ['状态', statusTag(record.processingStatus)],
            ['分类', categoryLabel(record.category)],
            ['消息 UUID', copyable(record.messageUUID)],
            ['主题', record.topic],
            ['分区与偏移', `分区 ${record.kafkaPartition ?? '—'}，偏移 ${record.kafkaOffset ?? '—'}`],
            ['消息 Key', record.messageKey ? copyable(record.messageKey) : '—'],
            ['接收时间', formatTime(record.receivedAt)],
            ['处理次数', String(record.processingAttempt ?? 0)],
            ['处理者 ID', record.processorID ? copyable(record.processorID) : '—'],
            ['开始处理', formatTime(record.processingStartedAt)],
            ['处理结束', formatTime(record.processingFinishedAt)],
        ]),
        h('p', { class: 'note', style: 'margin-top:18px' }, STATUS_EXPLAINED[record.processingStatus] || ''),
        record.lastError ? [h('h3', { style: 'margin:22px 0 10px' }, '最近的错误'), codeBlock(record.lastError)] : null,
        h('h3', { style: 'margin:22px 0 10px' }, '消息内容'),
        codeBlock(prettyJson(record.payload)),
    ];
}

async function openMessage(category, record, onChanged) {
    const drawer = openDrawer({ title: `${categoryLabel(category)}消息`, subtitle: record.messageUUID });

    const show = (current) => {
        drawer.setContent(details(current));
        const actions = [];
        if (current.processingStatus === 'FAILURE' || current.processingStatus === 'ARCHIVED') {
            const retry = button('重试处理', null, { variant: 'primary' });
            retry.addEventListener('click', async () => {
                const confirmed = await confirmDialog({
                    title: '重试这条消息？',
                    description: '会立即在当前服务里重新执行这条消息对应的业务处理。',
                    confirmLabel: '重试处理',
                });
                if (!confirmed) {
                    return;
                }
                await withBusy(retry, '正在处理…', async () => {
                    try {
                        const updated = await api.inbox.retry(category, current.messageUUID);
                        toast(
                            updated.processingStatus === 'SUCCESS' ? '已重新处理，结果：成功' : `已重新处理，结果：${updated.processingStatus}`,
                            updated.processingStatus === 'SUCCESS' ? 'ok' : 'bad',
                        );
                        show(updated);
                        onChanged();
                    } catch (error) {
                        toast(errorMessage(error, { 409: '消息状态已经变化，不能重试。请刷新后再看。', 404: '找不到这条消息。' }), 'bad');
                    }
                });
            });
            actions.push(retry);
        }
        if (current.processingStatus === 'PROCESSING') {
            const reset = button('重置为失败', null, { variant: 'danger' });
            reset.addEventListener('click', async () => {
                const values = await formDialog({
                    title: '把这条消息重置为失败？',
                    description: '只在确认原处理进程已经不在运行时操作。重置后可以再手动重试。',
                    tone: 'danger',
                    confirmLabel: '重置为失败',
                    fields: [
                        {
                            name: 'processorID',
                            label: '当前处理者 ID',
                            value: current.processorID || '',
                            mono: true,
                            required: true,
                            hint: '必须与记录里的处理者一致，防止误重置仍在运行的处理。',
                        },
                        { name: 'reason', label: '原因', value: 'MANUAL_RESET' },
                    ],
                });
                if (!values) {
                    return;
                }
                await withBusy(reset, '正在重置…', async () => {
                    try {
                        const updated = await api.inbox.resetProcessing(category, current.messageUUID, values.processorID, values.reason || 'MANUAL_RESET');
                        toast('已重置为失败，现在可以重试');
                        show(updated);
                        onChanged();
                    } catch (error) {
                        toast(errorMessage(error, { 409: '消息已经不在处理中，或处理者 ID 不一致。' }), 'bad');
                    }
                });
            });
            actions.push(reset);
        }
        drawer.setActions(actions);
    };

    show(record);
}

export default async function inbox(root, params) {
    const category = CATEGORY_KEYS.includes(params.get('category')) ? params.get('category') : 'PIPELINE';
    const status = STATUS_KEYS.includes(params.get('status')) ? params.get('status') : 'FAILURE';
    const page = Math.max(0, Number.parseInt(params.get('page') || '0', 10) || 0);
    document.title = '消息恢复 | Firefly';

    const lookup = textField({ label: '按消息 UUID 查找', mono: true, placeholder: `在${categoryLabel(category)}消息中查找` });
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
            const data = normalizePage(await api.inbox.list(category, status, { page, size: PAGE_SIZE }));
            if (!data.items.length) {
                listArea.replaceChildren(
                    emptyState({
                        title: status === 'FAILURE' ? '没有失败的消息' : '没有这类消息',
                        body: `${categoryLabel(category)}消息中当前没有“${INBOX_STATUSES.find(([key]) => key === status)[1]}”的记录。`,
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
                            { label: '消息 UUID', render: (row) => h('span', { class: 'mono', title: row.messageUUID }, shortId(row.messageUUID)) },
                            { label: '状态', render: (row) => statusTag(row.processingStatus) },
                            { label: '分区 / 偏移', class: 'nowrap', render: (row) => `${row.kafkaPartition ?? '—'} / ${row.kafkaOffset ?? '—'}` },
                            { label: '次数', class: 'num', render: (row) => String(row.processingAttempt ?? 0) },
                            { label: '接收时间', class: 'nowrap', render: (row) => formatTime(row.receivedAt) },
                            { label: '最近的错误', class: 'truncate', render: (row) => (row.lastError ? h('span', { title: row.lastError }, row.lastError) : h('span', { class: 'faint' }, '—')) },
                        ],
                        data.items,
                        {
                            onRowClick: (row) => openMessage(category, row, load),
                            rowLabel: (row) => `查看消息 ${row.messageUUID}`,
                        },
                    ),
                    pager(data, (target) => hrefFor('inbox', { category, status, page: target })),
                ),
            );
        } catch (error) {
            listArea.replaceChildren(errorBox(error, { retry: load }));
        }
    };

    lookupForm.addEventListener('submit', async (event) => {
        event.preventDefault();
        const uuid = lookup.input.value.trim();
        lookupProblem.textContent = '';
        if (!uuid) {
            lookup.input.setAttribute('aria-invalid', 'true');
            return;
        }
        await withBusy(lookupButton, '正在查找…', async () => {
            try {
                const record = await api.inbox.get(category, uuid);
                openMessage(category, record, load);
            } catch (error) {
                lookupProblem.textContent = errorMessage(error, { 404: `${categoryLabel(category)}消息里没有这个 UUID。` });
            }
        });
    });

    root.append(
        pageHeader({
            title: '消息恢复',
            description: '每条 Kafka 消息都会先落库再处理。系统不会自动重试失败的消息，需要在这里人工处理。',
        }),
        h(
            'div',
            { class: 'filters' },
            segmented(MESSAGE_CATEGORIES, category, (value) => hrefFor('inbox', { category: value, status }), '消息分类'),
            segmented(INBOX_STATUSES, status, (value) => hrefFor('inbox', { category, status: value }), '处理状态'),
        ),
        lookupForm,
        h('p', { class: 'hint', style: 'margin-bottom:12px' }, STATUS_EXPLAINED[status]),
        listArea,
    );
    await load();
}
