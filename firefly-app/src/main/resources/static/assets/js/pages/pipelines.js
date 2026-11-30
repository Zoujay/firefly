// Pipeline lookup, recent list and the detail view with its stage map.

import { api, errorMessage } from '../api.js';
import {
    button,
    codeBlock,
    copyable,
    definitionList,
    emptyState,
    errorBox,
    formDialog,
    h,
    infoDialog,
    linkButton,
    loading,
    openDrawer,
    pageHeader,
    prettyJson,
    randomUuid64,
    relativeDate,
    section,
    shortId,
    statusTag,
    table,
    textField,
    toast,
    withBusy,
} from '../dom.js';
import { label, MATCH_LABELS, MODE_LABELS, ORIGIN_LABELS } from '../labels.js';
import { hrefFor, navigate } from '../router.js';
import { store } from '../store.js';

const UUID_LENGTH = 64;

export function validateUuid(value) {
    return value.length === UUID_LENGTH ? null : `UUID 必须正好 64 个字符，当前 ${value.length} 个`;
}

/** Asks for a trigger UUID, starts a build and remembers it. Resolves with the build ID or null. */
export async function runPipeline(pipeline) {
    const values = await formDialog({
        title: '运行流水线',
        description: `将为「${pipeline.name}」创建一次新的构建，并立即开始执行。`,
        fields: [
            {
                name: 'uuid',
                label: '触发 UUID',
                value: randomUuid64(),
                mono: true,
                required: true,
                hint: '本次触发的 64 位业务 UUID，默认随机生成。',
                validate: validateUuid,
            },
        ],
        confirmLabel: '运行',
    });
    if (!values) {
        return null;
    }
    try {
        const buildId = await api.builds.trigger({
            pipelineId: pipeline.id,
            uuid: values.uuid,
            triggerModel: pipeline.triggerMode,
            triggerMatch: pipeline.triggerMatch,
            triggerOrigin: pipeline.triggerOrigin,
        });
        store.rememberBuild({
            buildId,
            pipelineId: pipeline.id,
            pipelineName: pipeline.name,
            pipelineUuid: pipeline.uuid,
            executionAttempt: 0,
        });
        toast(`已创建构建 #${buildId}，正在执行`);
        return buildId;
    } catch (error) {
        toast(
            errorMessage(error, {
                500: '后端创建构建失败。GitHub 来源的流水线需要先有可用的订阅和触发配置。',
            }),
            'bad',
        );
        return null;
    }
}

export async function enableGitHubTrigger(pipelineId) {
    try {
        const result = await api.github.enableTrigger(pipelineId);
        await infoDialog({
            title: '已启用 GitHub 触发',
            description: '这条流水线会重新响应订阅仓库的 push 和 Pull Request 事件。',
            content: definitionList([
                ['流水线 ID', String(result.pipelineId)],
                ['订阅 ID', copyable(result.subscriptionId)],
                ['状态', result.enabled ? statusTag('ACTIVE') : statusTag('IGNORED')],
                ['停用原因', result.disabledReason || '—'],
            ]),
        });
        return result;
    } catch (error) {
        toast(errorMessage(error), 'bad');
        return null;
    }
}

export async function pipelineList(root) {
    document.title = '流水线 | Firefly';
    root.append(
        pageHeader({
            title: '流水线',
            description: '按 UUID 打开一条流水线，或新建一条。后端没有列表接口，下面只列出你在本浏览器中创建或打开过的流水线。',
            actions: [linkButton('#/pipelines/new', '新建流水线', { primary: true, iconName: 'plus' })],
        }),
    );

    const { field, input } = textField({
        label: '流水线 UUID',
        mono: true,
        placeholder: '64 位 UUID',
        counter: true,
        maxlength: 64,
    });
    const problem = h('p', { class: 'hint', role: 'alert' });
    const form = h(
        'form',
        { class: 'panel panel-pad' },
        h('div', { class: 'row' }, h('div', { class: 'grow' }, field), button('打开', null, { type: 'submit', iconName: 'search' })),
        problem,
    );
    form.addEventListener('submit', (event) => {
        event.preventDefault();
        const uuid = input.value.trim();
        const message = validateUuid(uuid);
        if (message) {
            input.setAttribute('aria-invalid', 'true');
            problem.textContent = message;
            return;
        }
        navigate('pipelines/view', { uuid });
    });
    root.append(form);

    const recent = h('div', {});
    const renderRecent = () => {
        const items = store.pipelines();
        recent.replaceChildren(
            items.length
                ? h(
                    'div',
                    { class: 'panel' },
                    table(
                        [
                            { label: '名称', render: (row) => h('a', { href: hrefFor('pipelines/view', { uuid: row.uuid }) }, row.name || '未命名') },
                            { label: '来源', render: (row) => label(ORIGIN_LABELS, row.triggerOrigin) },
                            { label: '触发', render: (row) => label(MODE_LABELS, row.triggerMode) },
                            { label: 'UUID', render: (row) => copyable(row.uuid, { short: true }) },
                            { label: '最近打开', class: 'nowrap', render: (row) => relativeDate(row.savedAt) },
                            {
                                label: '',
                                class: 'num',
                                render: (row) =>
                                    button(
                                        '移除',
                                        () => {
                                            store.forgetPipeline(row.uuid);
                                            renderRecent();
                                        },
                                        { variant: 'quiet', small: true },
                                    ),
                            },
                        ],
                        items,
                    ),
                )
                : emptyState({
                    title: '还没有记录',
                    body: '新建一条流水线，或在上面输入 UUID 打开已有的流水线。',
                }),
        );
    };
    renderRecent();
    root.append(section({ title: '最近的流水线' }, recent));
}

function jobNode(job) {
    const text = job.pluginRaw?.text;
    return h(
        'button',
        {
            type: 'button',
            class: 'job',
            onclick: () => {
                const drawer = openDrawer({ title: job.name, subtitle: `${job.pluginType} 插件任务` });
                drawer.setContent(
                    definitionList([
                        ['任务 ID', String(job.id ?? '—')],
                        ['UUID', copyable(job.uuid)],
                        ['插件类型', job.pluginType],
                        ['插件 ID', String(job.pluginID ?? '—')],
                        ['阶段 ID', String(job.stageID ?? '—')],
                    ]),
                    h('h3', { style: 'margin:22px 0 10px' }, '插件配置'),
                    codeBlock(prettyJson(job.pluginRaw)),
                );
            },
        },
        h('span', { class: 'job-name' }, job.name),
        h('span', { class: 'job-meta' }, text ? `${job.pluginType}：${text}` : job.pluginType),
    );
}

function stageMap(stages) {
    const ordered = [...(stages || [])].sort((a, b) => (a.stageOrder ?? 0) - (b.stageOrder ?? 0));
    if (!ordered.length) {
        return emptyState({ title: '没有阶段', body: '这条流水线还没有配置任何阶段。' });
    }
    return h(
        'div',
        {},
        h('p', { class: 'hint stage-legend' }, '阶段从上到下依次执行。同一阶段里的多条链同时执行，链内的任务按顺序执行。'),
        h(
            'ol',
            { class: 'stage-map' },
            ordered.map((stage, index) =>
                h(
                    'li',
                    { class: 'stage' },
                    h('div', { class: 'stage-index', 'aria-label': `第 ${index + 1} 阶段` }, String(index + 1)),
                    h(
                        'div',
                        { class: 'stage-body' },
                        h('div', { class: 'stage-head' }, h('h3', {}, stage.name), h('span', { class: 'faint small mono', title: stage.uuid }, shortId(stage.uuid))),
                        h(
                            'div',
                            { class: 'lanes' },
                            (stage.jobs || []).map((chain, chainIndex) =>
                                h(
                                    'div',
                                    { class: 'lane' },
                                    h('div', { class: 'lane-label' }, `链 ${chainIndex + 1}，${chain.length} 个任务`),
                                    chain.map(jobNode),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    );
}

export async function pipelineDetail(root, params) {
    const uuid = (params.get('uuid') || '').trim();
    if (!uuid) {
        navigate('pipelines');
        return;
    }
    document.title = '流水线 | Firefly';
    const status = loading('正在读取流水线…');
    root.append(status);

    let pipeline;
    try {
        pipeline = await api.pipelines.get(uuid);
    } catch (error) {
        status.replaceWith(errorBox(error, { title: '没有读取到流水线', retry: () => window.location.reload() }));
        return;
    }
    if (!pipeline) {
        status.replaceWith(
            emptyState({
                title: '没有找到这条流水线',
                body: `UUID ${shortId(uuid, 12, 6)} 不存在。请确认复制了完整的 64 位 UUID。`,
                actions: [linkButton('#/pipelines', '返回流水线')],
            }),
        );
        return;
    }
    store.rememberPipeline(pipeline);
    document.title = `${pipeline.name} | Firefly`;

    const runButton = button('运行一次', null, { variant: 'primary', iconName: 'play' });
    runButton.addEventListener('click', () => withBusy(runButton, '正在创建构建…', () => runPipeline(pipeline)));
    const actions = [runButton];
    if (pipeline.triggerOrigin === 'GITHUB') {
        const enableButton = button('启用 GitHub 触发', null, {});
        enableButton.addEventListener('click', () => withBusy(enableButton, '正在启用…', () => enableGitHubTrigger(pipeline.id)));
        actions.push(enableButton);
    }

    status.replaceWith(
        pageHeader({
            title: pipeline.name,
            description: `${label(MODE_LABELS, pipeline.triggerMode)}，来源：${label(ORIGIN_LABELS, pipeline.triggerOrigin)}。`,
            actions,
        }),
        h(
            'div',
            { class: 'panel panel-pad' },
            definitionList([
                ['内部 ID', String(pipeline.id)],
                ['UUID', copyable(pipeline.uuid)],
                ['来源', label(ORIGIN_LABELS, pipeline.triggerOrigin)],
                ['触发方式', label(MODE_LABELS, pipeline.triggerMode)],
                ['分支匹配', label(MATCH_LABELS, pipeline.triggerMatch)],
                pipeline.triggerOrigin === 'GITHUB' ? ['分支规则', pipeline.branchPattern ? h('span', { class: 'mono' }, pipeline.branchPattern) : '未设置'] : null,
            ]),
        ),
        section({ title: '阶段与任务' }, stageMap(pipeline.stageConfigs)),
        h('details', { class: 'disclosure' }, h('summary', {}, '查看接口返回的原始 JSON'), codeBlock(prettyJson(pipeline))),
    );
    if (pipeline.triggerOrigin === 'GITHUB') {
        root.append(
            h(
                'p',
                { class: 'note', style: 'margin-top:28px' },
                '删除订阅或断开 GitHub 连接后，这条流水线的 GitHub 触发会被停用。重新订阅仓库并确认订阅恢复正常后，用上方的“启用 GitHub 触发”重新打开。',
            ),
        );
    }
}
