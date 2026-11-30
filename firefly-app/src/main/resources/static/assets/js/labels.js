// Display names for backend enum values.

export const ORIGIN_LABELS = { GITHUB: 'GitHub', VOLCANO: '火山引擎' };
export const MODE_LABELS = { AUTOMATIC: '自动触发', MANUAL: '手动触发' };
export const MATCH_LABELS = { ACCURATE: '精确匹配', PREFIX: '前缀匹配' };
export const REGISTRATION_LABELS = { AUTO: '自动注册', MANUAL: '手动注册' };

export const MESSAGE_CATEGORIES = [
    ['PIPELINE', '流水线'],
    ['STAGE', '阶段'],
    ['JOB', '任务'],
    ['PLUGIN', '插件'],
];

export const INBOX_STATUSES = [
    ['FAILURE', '失败'],
    ['PROCESSING', '处理中'],
    ['ARCHIVED', '待处理'],
    ['SUCCESS', '成功'],
];

export const OUTBOX_STATUSES = [
    ['FAILED', '失败'],
    ['PUBLISHING', '发布中'],
    ['PENDING', '待发布'],
    ['SENT', '已发送'],
];

export const GITHUB_EVENTS = [
    { value: 'push', label: 'push', hint: '推送提交到分支' },
    { value: 'pull_request', label: 'pull_request', hint: 'Pull Request 的创建和更新' },
];

export const PULL_REQUEST_ACTIONS = [
    { value: 'opened', label: 'opened' },
    { value: 'reopened', label: 'reopened' },
    { value: 'synchronize', label: 'synchronize', hint: '有新的提交推送到 PR' },
    { value: 'ready_for_review', label: 'ready_for_review' },
    { value: 'closed', label: 'closed', hint: '关闭或合并 PR' },
];

export const DEFAULT_PULL_REQUEST_ACTIONS = ['opened', 'reopened', 'synchronize', 'ready_for_review'];

export function label(map, value) {
    return map[value] || value || '—';
}

export function categoryLabel(value) {
    return MESSAGE_CATEGORIES.find(([key]) => key === value)?.[1] || value;
}
