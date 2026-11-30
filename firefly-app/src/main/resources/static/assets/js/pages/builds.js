// Builds: run a pipeline by ID, retry a failed build and the builds started from this browser.

import { api, errorMessage } from '../api.js';
import {
    button,
    choiceGroup,
    emptyState,
    h,
    linkButton,
    pageHeader,
    randomUuid64,
    relativeDate,
    section,
    table,
    textField,
    toast,
    withBusy,
} from '../dom.js';
import { hrefFor } from '../router.js';
import { store } from '../store.js';
import { validateUuid } from './pipelines.js';

const RETRY_HINTS = {
    409: '只有处于失败状态、并且还有未完成阶段的构建才能重试。',
    404: '找不到这个构建。',
};

async function retryBuild(buildId) {
    try {
        const result = await api.builds.retry(buildId);
        store.rememberBuild({ buildId: result.pipelineBuildID, executionAttempt: result.executionAttempt });
        toast(`构建 #${result.pipelineBuildID} 已开始重试，这是第 ${result.executionAttempt} 轮执行`);
        return result;
    } catch (error) {
        toast(errorMessage(error, RETRY_HINTS), 'bad');
        return null;
    }
}

function runForm(onDone) {
    const state = { origin: 'VOLCANO', mode: 'MANUAL', match: 'ACCURATE' };
    const pipelineId = textField({ label: '流水线内部 ID', type: 'number', placeholder: '例如 12', hint: '在流水线详情页的“内部 ID”里可以看到。' });
    const uuid = textField({ label: '触发 UUID', value: randomUuid64(), mono: true, hint: '本次触发的 64 位业务 UUID。' });
    const problem = h('p', { class: 'hint', role: 'alert' });
    const submit = button('运行', null, { type: 'submit', variant: 'primary', iconName: 'play' });
    const form = h(
        'form',
        { class: 'panel panel-pad stack', novalidate: true },
        h('p', { class: 'muted' }, '从流水线详情页运行更方便，会自动带上下面这些参数。这里适合只知道内部 ID 的情况。'),
        h('div', { class: 'form-grid' }, pipelineId.field, h('div', { class: 'span-all' }, uuid.field)),
        h(
            'div',
            { class: 'form-grid' },
            choiceGroup({
                legend: '来源',
                name: 'run-origin',
                options: [
                    { value: 'VOLCANO', label: '火山引擎' },
                    { value: 'GITHUB', label: 'GitHub' },
                ],
                value: state.origin,
                onchange: (value) => {
                    state.origin = value;
                },
                hint: '必须和流水线配置的来源一致。',
            }),
            choiceGroup({
                legend: '触发方式',
                name: 'run-mode',
                options: [
                    { value: 'MANUAL', label: '手动触发' },
                    { value: 'AUTOMATIC', label: '自动触发' },
                ],
                value: state.mode,
                onchange: (value) => {
                    state.mode = value;
                },
            }),
            choiceGroup({
                legend: '分支匹配',
                name: 'run-match',
                options: [
                    { value: 'ACCURATE', label: '精确匹配' },
                    { value: 'PREFIX', label: '前缀匹配' },
                ],
                value: state.match,
                onchange: (value) => {
                    state.match = value;
                },
            }),
        ),
        problem,
        h('div', { class: 'actions' }, submit),
    );
    form.addEventListener('submit', async (event) => {
        event.preventDefault();
        const id = Number(pipelineId.input.value);
        const uuidValue = uuid.input.value.trim();
        problem.textContent = '';
        if (!Number.isInteger(id) || id <= 0) {
            pipelineId.input.setAttribute('aria-invalid', 'true');
            problem.textContent = '请填写正整数的流水线内部 ID。';
            return;
        }
        const uuidProblem = validateUuid(uuidValue);
        if (uuidProblem) {
            uuid.input.setAttribute('aria-invalid', 'true');
            problem.textContent = uuidProblem;
            return;
        }
        await withBusy(submit, '正在创建构建…', async () => {
            try {
                const buildId = await api.builds.trigger({
                    pipelineId: id,
                    uuid: uuidValue,
                    triggerModel: state.mode,
                    triggerMatch: state.match,
                    triggerOrigin: state.origin,
                });
                store.rememberBuild({ buildId, pipelineId: id, executionAttempt: 0 });
                toast(`已创建构建 #${buildId}，正在执行`);
                uuid.input.value = randomUuid64();
                onDone();
            } catch (error) {
                problem.textContent = errorMessage(error, {
                    400: '请求缺少必填字段或格式不对。',
                    500: '后端创建构建失败。请确认流水线 ID 存在，来源和流水线配置一致。',
                });
            }
        });
    });
    return form;
}

function retryForm(onDone) {
    const buildId = textField({ label: '构建 ID', type: 'number', placeholder: '例如 128' });
    const problem = h('p', { class: 'hint', role: 'alert' });
    const submit = button('重试', null, { type: 'submit', iconName: 'refresh' });
    const form = h(
        'form',
        { class: 'panel panel-pad', novalidate: true },
        h('div', { class: 'row' }, h('div', { class: 'grow' }, buildId.field), submit),
        problem,
    );
    form.addEventListener('submit', async (event) => {
        event.preventDefault();
        const id = Number(buildId.input.value);
        problem.textContent = '';
        if (!Number.isInteger(id) || id <= 0) {
            buildId.input.setAttribute('aria-invalid', 'true');
            problem.textContent = '请填写正整数的构建 ID。';
            return;
        }
        await withBusy(submit, '正在重试…', async () => {
            const result = await retryBuild(id);
            if (result) {
                buildId.input.value = '';
                onDone();
            }
        });
    });
    return form;
}

export default function builds(root) {
    document.title = '构建 | Firefly';
    const recent = h('div', {});

    const renderRecent = () => {
        const items = store.builds();
        if (!items.length) {
            recent.replaceChildren(emptyState({ title: '还没有记录', body: '在这里或流水线详情页运行的构建会出现在这个列表里。' }));
            return;
        }
        recent.replaceChildren(
            h(
                'div',
                { class: 'panel' },
                table(
                    [
                        { label: '构建', class: 'nowrap', render: (row) => h('strong', {}, `#${row.buildId}`) },
                        {
                            label: '流水线',
                            render: (row) =>
                                row.pipelineUuid
                                    ? h('a', { href: hrefFor('pipelines/view', { uuid: row.pipelineUuid }) }, row.pipelineName || row.pipelineUuid)
                                    : row.pipelineId
                                        ? `内部 ID ${row.pipelineId}`
                                        : '—',
                        },
                        { label: '执行轮次', class: 'num', render: (row) => String(row.executionAttempt ?? 0) },
                        { label: '最近操作', class: 'nowrap', render: (row) => relativeDate(row.savedAt) },
                        {
                            label: '',
                            class: 'num',
                            render: (row) => {
                                const retry = button('重试', null, { small: true });
                                retry.addEventListener('click', () =>
                                    withBusy(retry, '正在重试…', async () => {
                                        if (await retryBuild(row.buildId)) {
                                            renderRecent();
                                        }
                                    }),
                                );
                                const forget = button(
                                    '移除',
                                    () => {
                                        store.forgetBuild(row.buildId);
                                        renderRecent();
                                    },
                                    { variant: 'quiet', small: true },
                                );
                                return h('div', { class: 'actions' }, retry, forget);
                            },
                        },
                    ],
                    items,
                ),
            ),
        );
    };
    renderRecent();

    root.append(
        pageHeader({
            title: '构建',
            description: '运行流水线、重试失败的构建。后端目前没有构建状态查询接口，执行过程可以在“消息恢复”里查看流水线、阶段和任务消息。',
            actions: [linkButton('#/inbox?category=PIPELINE&status=PROCESSING', '查看流水线消息')],
        }),
        section({ title: '重试失败的构建', description: '在原构建上继续执行：已经成功的阶段和任务会跳过，从第一个没有完成的阶段开始。' }, retryForm(renderRecent)),
        section({ title: '最近的构建' }, recent),
        section({ title: '按内部 ID 运行流水线' }, runForm(renderRecent)),
    );
}
