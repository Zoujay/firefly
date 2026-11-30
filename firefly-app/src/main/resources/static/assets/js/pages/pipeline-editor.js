// Pipeline editor: basics, trigger origin and the stage / chain / job structure.

import { api, errorMessage } from '../api.js';
import { choiceGroup, codeBlock, h, icon, pageHeader, randomUuid64, textArea, textField, toast, withBusy } from '../dom.js';
import { DEFAULT_PULL_REQUEST_ACTIONS, GITHUB_EVENTS, PULL_REQUEST_ACTIONS } from '../labels.js';
import { navigate } from '../router.js';
import { store } from '../store.js';

const NAME_MIN = 10;
const NAME_MAX = 64;
const UUID_LENGTH = 64;

let nextKey = 1;
const newKey = () => nextKey++;

function newJob() {
    return { key: newKey(), uuid: randomUuid64(), name: '', text: '' };
}

function newChain() {
    return { key: newKey(), jobs: [newJob()] };
}

function newStage() {
    return { key: newKey(), uuid: randomUuid64(), name: '', chains: [newChain()] };
}

function nameProblem(value, subject) {
    const length = value.trim().length;
    if (length < NAME_MIN || length > NAME_MAX) {
        return `${subject}需要 ${NAME_MIN} 到 ${NAME_MAX} 个字符，当前 ${length} 个`;
    }
    return null;
}

function iconButton(name, labelText, onclick, { disabled = false } = {}) {
    return h('button', { type: 'button', class: 'icon-btn', title: labelText, 'aria-label': labelText, onclick, disabled }, icon(name, 16));
}

export default function pipelineEditor(root) {
    document.title = '新建流水线 | Firefly';

    const state = {
        uuid: randomUuid64(),
        name: '',
        triggerOrigin: 'VOLCANO',
        triggerModel: 'MANUAL',
        triggerMatch: 'ACCURATE',
        branchPattern: '',
        volcano: { ak: '', sk: '' },
        github: {
            subscriptionId: '',
            events: ['push', 'pull_request'],
            pullRequestActions: [...DEFAULT_PULL_REQUEST_ACTIONS],
            ignoreDeletePush: true,
        },
        stages: [newStage()],
    };
    const refs = new Map();
    let afterStructureChange = () => {};

    // Basics

    const nameField = textField({
        label: '流水线名称',
        value: state.name,
        placeholder: '例如 checkout-service-deploy',
        hint: `${NAME_MIN} 到 ${NAME_MAX} 个字符。`,
        counter: true,
        maxlength: NAME_MAX,
        oninput: (value) => {
            state.name = value;
        },
    });
    refs.set('name', nameField.input);

    const uuidField = textField({
        label: 'UUID',
        value: state.uuid,
        mono: true,
        hint: '用来查找这条流水线，必须正好 64 个字符。',
        maxlength: UUID_LENGTH,
        oninput: (value) => {
            state.uuid = value;
        },
    });
    refs.set('uuid', uuidField.input);
    const regenerate = h(
        'button',
        {
            type: 'button',
            class: 'btn',
            onclick: () => {
                state.uuid = randomUuid64();
                uuidField.input.value = state.uuid;
                uuidField.input.removeAttribute('aria-invalid');
            },
        },
        icon('refresh', 16),
        '重新生成',
    );
    const uuidRow = h('div', { class: 'uuid-row' });
    uuidField.input.replaceWith(uuidRow);
    uuidRow.append(uuidField.input, regenerate);

    const basics = h(
        'section',
        { class: 'panel editor-section' },
        h('h2', {}, '基本信息'),
        h('p', { class: 'hint' }, '名称会显示在构建和消息里，UUID 默认已随机生成。'),
        h('div', { class: 'form-grid' }, nameField.field, h('div', { class: 'span-all' }, uuidField.field)),
    );

    // Trigger

    const originArea = h('div', { class: 'stack', style: 'margin-top:20px' });

    const renderOrigin = () => {
        refs.delete('ak');
        refs.delete('sk');
        refs.delete('subscription');
        refs.delete('branch');
        refs.delete('events');
        refs.delete('actions');
        if (state.triggerOrigin === 'VOLCANO') {
            const ak = textField({
                label: 'Access Key（AK）',
                value: state.volcano.ak,
                mono: true,
                oninput: (value) => {
                    state.volcano.ak = value;
                },
            });
            const sk = textField({
                label: 'Secret Key（SK）',
                value: state.volcano.sk,
                type: 'password',
                mono: true,
                autocomplete: 'new-password',
                oninput: (value) => {
                    state.volcano.sk = value;
                },
            });
            refs.set('ak', ak.input);
            refs.set('sk', sk.input);
            originArea.replaceChildren(
                h('div', { class: 'form-grid' }, ak.field, sk.field),
                h('p', { class: 'note' }, '目前后端会把 AK/SK 原样保存到数据库，请使用权限最小的子账号密钥。'),
            );
            afterStructureChange();
            return;
        }

        const automatic = state.triggerModel === 'AUTOMATIC';
        const branch = textField({
            label: automatic ? '分支规则' : '分支规则（可选）',
            value: state.branchPattern,
            mono: true,
            placeholder: '例如 main 或 release/',
            maxlength: 512,
            hint: automatic ? '自动触发必填。按上面选择的匹配方式比对事件里的分支名。' : '手动触发时不会用到，可以留空。',
            oninput: (value) => {
                state.branchPattern = value;
            },
        });
        refs.set('branch', branch.input);

        const known = store.subscriptions().filter((item) => item.status !== 'DELETED');
        const listId = 'known-subscriptions';
        const subscription = textField({
            label: '仓库订阅 ID',
            value: state.github.subscriptionId,
            mono: true,
            list: listId,
            placeholder: known.length ? '选择或粘贴订阅 ID' : '在 GitHub 页面订阅仓库后得到',
            hint: '订阅必须处于正常状态。在 GitHub 页面订阅仓库后，这里会自动列出。',
            oninput: (value) => {
                state.github.subscriptionId = value.trim();
            },
        });
        refs.set('subscription', subscription.input);
        const datalist = h(
            'datalist',
            { id: listId },
            known.map((item) => h('option', { value: item.subscriptionId }, item.fullName || item.subscriptionId)),
        );

        const events = choiceGroup({
            legend: '触发事件',
            name: 'events',
            multiple: true,
            options: GITHUB_EVENTS,
            value: state.github.events,
            onchange: (values) => {
                state.github.events = values;
                renderOrigin();
            },
        });
        refs.set('events', events.querySelector('input'));

        let actions = null;
        if (state.github.events.includes('pull_request')) {
            actions = choiceGroup({
                legend: 'Pull Request 动作',
                name: 'pr-actions',
                multiple: true,
                options: PULL_REQUEST_ACTIONS,
                value: state.github.pullRequestActions,
                onchange: (values) => {
                    state.github.pullRequestActions = values;
                },
            });
            refs.set('actions', actions.querySelector('input'));
        }

        const ignoreDelete = h('input', { type: 'checkbox', checked: state.github.ignoreDeletePush });
        ignoreDelete.addEventListener('change', () => {
            state.github.ignoreDeletePush = ignoreDelete.checked;
        });

        originArea.replaceChildren(
            h('div', { class: 'form-grid' }, branch.field, subscription.field),
            datalist,
            events,
            actions,
            h('label', { class: 'check' }, ignoreDelete, '忽略删除分支产生的 push'),
        );
        afterStructureChange();
    };

    const triggerChoices = h(
        'div',
        { class: 'stack' },
        choiceGroup({
            legend: '来源',
            name: 'origin',
            wide: true,
            options: [
                { value: 'VOLCANO', label: '火山引擎', hint: '用 AK/SK 连接火山引擎，适合手动部署。' },
                { value: 'GITHUB', label: 'GitHub', hint: '由已订阅仓库的 push 或 Pull Request 触发。' },
            ],
            value: state.triggerOrigin,
            onchange: (value) => {
                state.triggerOrigin = value;
                renderOrigin();
            },
        }),
        h(
            'div',
            { class: 'form-grid' },
            choiceGroup({
                legend: '触发方式',
                name: 'mode',
                options: [
                    { value: 'MANUAL', label: '手动触发' },
                    { value: 'AUTOMATIC', label: '自动触发' },
                ],
                value: state.triggerModel,
                onchange: (value) => {
                    state.triggerModel = value;
                    if (state.triggerOrigin === 'GITHUB') {
                        renderOrigin();
                    }
                },
            }),
            choiceGroup({
                legend: '分支匹配',
                name: 'match',
                options: [
                    { value: 'ACCURATE', label: '精确匹配' },
                    { value: 'PREFIX', label: '前缀匹配' },
                ],
                value: state.triggerMatch,
                onchange: (value) => {
                    state.triggerMatch = value;
                },
            }),
        ),
    );
    renderOrigin();

    const trigger = h(
        'section',
        { class: 'panel editor-section' },
        h('h2', {}, '触发'),
        h('p', { class: 'hint' }, '选择这条流水线由谁触发、怎么触发。'),
        triggerChoices,
        originArea,
    );

    // Stages

    const stageList = h('div', {});

    const renderStages = () => {
        for (const key of [...refs.keys()]) {
            if (key.startsWith('stage:') || key.startsWith('job:')) {
                refs.delete(key);
            }
        }
        stageList.replaceChildren(...state.stages.map((stage, index) => stageEditor(stage, index)));
        afterStructureChange();
    };

    const move = (list, index, offset) => {
        const target = index + offset;
        [list[index], list[target]] = [list[target], list[index]];
        renderStages();
    };

    const jobEditor = (chain, job, jobIndex) => {
        const name = textField({
            label: '任务名称',
            value: job.name,
            placeholder: '例如 package-artifact',
            counter: true,
            maxlength: NAME_MAX,
            oninput: (value) => {
                job.name = value;
            },
        });
        refs.set(`job:${job.key}`, name.input);
        const text = textArea({
            label: 'TEXT 插件内容',
            value: job.text,
            rows: 2,
            placeholder: '执行时输出的文本',
            oninput: (value) => {
                job.text = value;
            },
        });
        return h(
            'div',
            { class: 'job-editor' },
            h(
                'div',
                { class: 'job-editor-head' },
                h('span', {}, `任务 ${jobIndex + 1}`),
                chain.jobs.length > 1
                    ? iconButton('trash', '删除这个任务', () => {
                        chain.jobs.splice(jobIndex, 1);
                        renderStages();
                    })
                    : null,
            ),
            name.field,
            text.field,
        );
    };

    const chainEditor = (stage, chain, chainIndex) =>
        h(
            'div',
            { class: 'chain-editor' },
            h(
                'div',
                { class: 'chain-editor-head' },
                h('span', {}, `链 ${chainIndex + 1}`),
                stage.chains.length > 1
                    ? iconButton('trash', '删除这条链', () => {
                        stage.chains.splice(chainIndex, 1);
                        renderStages();
                    })
                    : null,
            ),
            chain.jobs.map((job, jobIndex) => jobEditor(chain, job, jobIndex)),
            h(
                'button',
                {
                    type: 'button',
                    class: 'btn btn-quiet btn-small',
                    onclick: () => {
                        chain.jobs.push(newJob());
                        renderStages();
                        refs.get(`job:${chain.jobs.at(-1).key}`)?.focus();
                    },
                },
                icon('plus', 15),
                '添加后续任务',
            ),
        );

    const stageEditor = (stage, index) => {
        const name = textField({
            label: `第 ${index + 1} 阶段名称`,
            value: stage.name,
            placeholder: '例如 build-and-test',
            counter: true,
            maxlength: NAME_MAX,
            oninput: (value) => {
                stage.name = value;
            },
        });
        refs.set(`stage:${stage.key}`, name.input);
        const total = state.stages.length;
        return h(
            'div',
            { class: 'stage-editor' },
            h(
                'div',
                { class: 'stage-editor-head' },
                h('div', { class: 'stage-index', 'aria-hidden': 'true' }, String(index + 1)),
                h('div', {}, name.field, h('p', { class: 'hint mono', style: 'margin-top:4px', title: stage.uuid }, `UUID ${stage.uuid.slice(0, 12)}…`)),
                h(
                    'div',
                    { class: 'actions', style: 'margin-top:24px' },
                    iconButton('up', '上移', () => move(state.stages, index, -1), { disabled: index === 0 }),
                    iconButton('down', '下移', () => move(state.stages, index, 1), { disabled: index === total - 1 }),
                    iconButton(
                        'trash',
                        '删除这个阶段',
                        () => {
                            state.stages.splice(index, 1);
                            renderStages();
                        },
                        { disabled: total === 1 },
                    ),
                ),
            ),
            h('div', { class: 'chain-editors' }, stage.chains.map((chain, chainIndex) => chainEditor(stage, chain, chainIndex))),
            h(
                'div',
                { class: 'stage-tools' },
                h(
                    'button',
                    {
                        type: 'button',
                        class: 'btn btn-small',
                        onclick: () => {
                            stage.chains.push(newChain());
                            renderStages();
                        },
                    },
                    icon('plus', 15),
                    '添加并行链',
                ),
            ),
        );
    };

    renderStages();

    const stages = h(
        'section',
        { class: 'panel editor-section' },
        h('h2', {}, '阶段与任务'),
        h('p', { class: 'hint' }, '阶段按顺序执行。同一阶段可以有多条并行的链，链内的任务依次执行。当前只支持 TEXT 插件。'),
        stageList,
        h(
            'button',
            {
                type: 'button',
                class: 'btn',
                style: 'margin-top:8px',
                onclick: () => {
                    state.stages.push(newStage());
                    renderStages();
                    refs.get(`stage:${state.stages.at(-1).key}`)?.focus();
                },
            },
            icon('plus', 16),
            '添加阶段',
        ),
    );

    // Request, validation and submit

    const buildRequest = ({ maskSecrets = false } = {}) => {
        const github = state.github;
        const originInfo =
            state.triggerOrigin === 'GITHUB'
                ? {
                    subscriptionId: github.subscriptionId.trim(),
                    events: github.events,
                    pullRequestActions: github.events.includes('pull_request') ? github.pullRequestActions : undefined,
                    ignoreDeletePush: github.ignoreDeletePush,
                }
                : { ak: state.volcano.ak.trim(), sk: maskSecrets && state.volcano.sk ? '••••••' : state.volcano.sk.trim() };
        return {
            uuid: state.uuid.trim(),
            name: state.name.trim(),
            triggerModel: state.triggerModel,
            triggerMatch: state.triggerMatch,
            triggerOrigin: state.triggerOrigin,
            branchPattern: state.triggerOrigin === 'GITHUB' ? state.branchPattern.trim() : undefined,
            originInfo,
            stageConfigs: state.stages.map((stage) => ({
                uuid: stage.uuid,
                name: stage.name.trim(),
                jobConfigs: stage.chains.map((chain) =>
                    chain.jobs.map((job) => ({
                        uuid: job.uuid,
                        name: job.name.trim(),
                        pluginType: 'TEXT',
                        pluginRaw: { text: job.text },
                    })),
                ),
            })),
        };
    };

    const validate = () => {
        const problems = [];
        const add = (ref, message) => {
            if (message) {
                problems.push({ ref, message });
            }
        };
        add('name', nameProblem(state.name, '流水线名称'));
        if (state.uuid.trim().length !== UUID_LENGTH) {
            add('uuid', `UUID 必须正好 ${UUID_LENGTH} 个字符，当前 ${state.uuid.trim().length} 个`);
        }
        if (state.triggerOrigin === 'VOLCANO') {
            if (!state.volcano.ak.trim()) {
                add('ak', '请填写火山引擎 AK');
            }
            if (!state.volcano.sk.trim()) {
                add('sk', '请填写火山引擎 SK');
            }
        } else {
            if (state.triggerModel === 'AUTOMATIC' && !state.branchPattern.trim()) {
                add('branch', '自动触发的 GitHub 流水线必须填写分支规则');
            }
            if (!state.github.subscriptionId.trim()) {
                add('subscription', '请填写仓库订阅 ID');
            }
            if (!state.github.events.length) {
                add('events', '至少选择一个触发事件');
            }
            if (state.github.events.includes('pull_request') && !state.github.pullRequestActions.length) {
                add('actions', '选择了 pull_request 事件时，至少选择一个 Pull Request 动作');
            }
        }
        state.stages.forEach((stage, index) => {
            add(`stage:${stage.key}`, nameProblem(stage.name, `第 ${index + 1} 阶段的名称`));
            stage.chains.forEach((chain, chainIndex) => {
                chain.jobs.forEach((job, jobIndex) => {
                    add(`job:${job.key}`, nameProblem(job.name, `第 ${index + 1} 阶段链 ${chainIndex + 1} 的任务 ${jobIndex + 1} 名称`));
                });
            });
        });
        return problems;
    };

    const preview = codeBlock('');
    const previewDetails = h('details', { class: 'disclosure' }, h('summary', {}, '预览将要提交的 JSON'), preview);
    previewDetails.addEventListener('toggle', () => {
        if (previewDetails.open) {
            preview.firstChild.textContent = JSON.stringify(buildRequest({ maskSecrets: true }), null, 2);
        }
    });

    const errorList = h('ul', { class: 'form-errors', role: 'alert' });
    const errorBlock = h('div', { class: 'editor-errors', hidden: true }, errorList);
    const barStatus = h('span', { class: 'hint', 'aria-live': 'polite' });
    const createButton = h('button', { type: 'submit', class: 'btn btn-primary' }, '创建流水线');
    const cancel = h('a', { class: 'btn btn-quiet', href: '#/pipelines' }, '取消');
    let attempted = false;

    const showErrors = (messages) => {
        errorList.replaceChildren(...messages.map((message) => h('li', {}, message)));
        errorBlock.hidden = messages.length === 0;
        barStatus.textContent = messages.length ? `还有 ${messages.length} 处需要修改，见上方列表。` : '';
    };

    // After the first submit, keep the list in step with the form so fixed items disappear.
    const markProblems = (problems) => {
        for (const input of refs.values()) {
            input.removeAttribute('aria-invalid');
        }
        for (const problem of problems) {
            refs.get(problem.ref)?.setAttribute('aria-invalid', 'true');
        }
        showErrors(problems.map((problem) => problem.message));
    };
    const refreshErrors = () => {
        if (attempted) {
            markProblems(validate());
        }
    };
    afterStructureChange = refreshErrors;

    const form = h(
        'form',
        { novalidate: true },
        basics,
        trigger,
        stages,
        previewDetails,
        errorBlock,
        h('div', { class: 'submit-bar' }, barStatus, h('div', { class: 'actions' }, cancel, createButton)),
    );
    form.addEventListener('input', refreshErrors);
    form.addEventListener('change', refreshErrors);

    form.addEventListener('submit', async (event) => {
        event.preventDefault();
        attempted = true;
        const problems = validate();
        markProblems(problems);
        if (problems.length) {
            refs.get(problems[0].ref)?.focus();
            return;
        }
        await withBusy(createButton, '正在创建…', async () => {
            const body = buildRequest();
            try {
                await api.pipelines.create(body);
                store.rememberPipeline({ ...body, triggerMode: body.triggerModel });
                toast('已创建流水线');
                navigate('pipelines/view', { uuid: body.uuid });
            } catch (error) {
                showErrors([
                    errorMessage(error, {
                        400: '后端拒绝了这个配置，请检查必填项和字段长度。',
                        500: '后端创建失败。常见原因：这个 UUID 已经被使用，或 GitHub 订阅不是正常状态。',
                    }),
                ]);
            }
        });
    });

    root.append(
        pageHeader({
            title: '新建流水线',
            description: '填写基本信息、触发方式和要执行的阶段。创建后可以在详情页直接运行。',
        }),
        form,
    );
}
