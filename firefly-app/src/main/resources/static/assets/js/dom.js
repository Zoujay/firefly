// DOM helpers shared by every page. Text always goes through text nodes, never innerHTML.

const SVG_NS = 'http://www.w3.org/2000/svg';
const PROPERTY_KEYS = new Set(['value', 'checked', 'selected', 'disabled', 'indeterminate']);

export function h(tag, props, ...children) {
    const element = document.createElement(tag);
    applyProps(element, props);
    append(element, children);
    return element;
}

function applyProps(element, props) {
    if (!props) {
        return;
    }
    for (const [key, value] of Object.entries(props)) {
        if (value === undefined || value === null || value === false) {
            continue;
        }
        if (key === 'class') {
            element.className = value;
        } else if (key.startsWith('on') && typeof value === 'function') {
            element.addEventListener(key.slice(2), value);
        } else if (PROPERTY_KEYS.has(key)) {
            element[key] = value;
        } else {
            element.setAttribute(key, value === true ? '' : String(value));
        }
    }
}

export function append(parent, children) {
    for (const child of [children].flat(Infinity)) {
        if (child === null || child === undefined || child === false) {
            continue;
        }
        parent.append(child instanceof Node ? child : document.createTextNode(String(child)));
    }
    return parent;
}

export function clear(element) {
    element.replaceChildren();
    return element;
}

const ICONS = {
    home: ['M4 10.5 12 4l8 6.5', 'M6 9v10h12V9', 'M10 19v-5h4v5'],
    pipeline: ['M3.5 12h3', 'M17.5 12h3', 'M10.5 12h3', 'M6.5 9.5h4v5h-4z', 'M13.5 9.5h4v5h-4z'],
    play: ['M8 5.5v13l10-6.5z'],
    inbox: ['M4 13l2.5-7h11L20 13', 'M4 13v5h16v-5', 'M4 13h4.5l1 2h5l1-2H20'],
    send: ['M4 12 20 4l-5 16-3.5-6.5z', 'M11.5 13.5 20 4'],
    branch: [
        'M7 4v11',
        'M7 15a2.5 2.5 0 1 0 0 5 2.5 2.5 0 1 0 0-5',
        'M17 4.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 1 0 0-5',
        'M17 9.5c0 4-4.5 4-9 6',
    ],
    copy: ['M9 9h10v10H9z', 'M5 15V5h10'],
    close: ['M6 6l12 12', 'M18 6 6 18'],
    menu: ['M4 7h16', 'M4 12h16', 'M4 17h16'],
    refresh: ['M19 12a7 7 0 1 1-2.05-4.95', 'M19 4.5v3.5h-3.5'],
    plus: ['M12 5v14', 'M5 12h14'],
    trash: ['M5 7h14', 'M10 7V5h4v2', 'M7 7l1 12h8l1-12'],
    up: ['M12 18V6', 'M6.5 11.5 12 6l5.5 5.5'],
    down: ['M12 6v12', 'M6.5 12.5 12 18l5.5-5.5'],
    external: ['M14 5h5v5', 'M19 5l-8 8', 'M17 14v5H5V7h5'],
    search: ['M10.5 4a6.5 6.5 0 1 0 0 13 6.5 6.5 0 1 0 0-13', 'M15.5 15.5 20 20'],
};

export function icon(name, size = 18) {
    const svg = document.createElementNS(SVG_NS, 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('width', String(size));
    svg.setAttribute('height', String(size));
    svg.setAttribute('fill', 'none');
    svg.setAttribute('stroke', 'currentColor');
    svg.setAttribute('stroke-width', '1.6');
    svg.setAttribute('stroke-linecap', 'round');
    svg.setAttribute('stroke-linejoin', 'round');
    svg.setAttribute('aria-hidden', 'true');
    for (const d of ICONS[name] || []) {
        const path = document.createElementNS(SVG_NS, 'path');
        path.setAttribute('d', d);
        svg.append(path);
    }
    return svg;
}

// Formatting

export function formatTime(value) {
    if (!value) {
        return '—';
    }
    const text = String(value);
    if (text.startsWith('1970-01-01')) {
        return '—';
    }
    return text.replace('T', ' ').slice(0, 19);
}

export function shortId(value, head = 8, tail = 4) {
    if (value === null || value === undefined || value === '') {
        return '—';
    }
    const text = String(value);
    return text.length <= head + tail + 1 ? text : `${text.slice(0, head)}…${text.slice(-tail)}`;
}

export function prettyJson(value) {
    if (value === null || value === undefined || value === '') {
        return '';
    }
    if (typeof value === 'string') {
        try {
            return JSON.stringify(JSON.parse(value), null, 2);
        } catch {
            return value;
        }
    }
    return JSON.stringify(value, null, 2);
}

export function randomUuid64() {
    const bytes = new Uint8Array(32);
    crypto.getRandomValues(bytes);
    return Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');
}

export function relativeDate(iso) {
    if (!iso) {
        return '';
    }
    const date = new Date(iso);
    if (Number.isNaN(date.getTime())) {
        return '';
    }
    const minutes = Math.round((Date.now() - date.getTime()) / 60000);
    if (minutes < 1) {
        return '刚刚';
    }
    if (minutes < 60) {
        return `${minutes} 分钟前`;
    }
    const hours = Math.round(minutes / 60);
    if (hours < 24) {
        return `${hours} 小时前`;
    }
    const days = Math.round(hours / 24);
    if (days < 30) {
        return `${days} 天前`;
    }
    return date.toLocaleDateString('zh-CN');
}

// Status tags

const TONES = {
    SUCCESS: 'ok',
    SENT: 'ok',
    ACTIVE: 'ok',
    FAILURE: 'bad',
    FAILED: 'bad',
    DEAD: 'bad',
    REJECTED: 'bad',
    ERROR: 'bad',
    REVOKED: 'bad',
    PROCESSING: 'info',
    PUBLISHING: 'info',
    RUNNING: 'info',
    PROVISIONING: 'info',
    RECEIVED: 'info',
    RETRYABLE: 'warn',
    PENDING: 'warn',
    ARCHIVED: 'warn',
    REAUTH_REQUIRED: 'warn',
    DELETING: 'warn',
    DISCONNECTING: 'warn',
    ORPHANED: 'warn',
    IGNORED: 'muted',
    DELETED: 'muted',
};

const STATUS_LABELS = {
    SUCCESS: '成功',
    SENT: '已发送',
    ACTIVE: '正常',
    FAILURE: '失败',
    FAILED: '失败',
    DEAD: '已放弃',
    REJECTED: '已拒绝',
    ERROR: '出错',
    REVOKED: '已撤销',
    PROCESSING: '处理中',
    PUBLISHING: '发布中',
    RUNNING: '运行中',
    PROVISIONING: '创建中',
    RECEIVED: '已接收',
    RETRYABLE: '等待重试',
    PENDING: '等待中',
    ARCHIVED: '待处理',
    REAUTH_REQUIRED: '需要重新授权',
    DELETING: '删除中',
    DISCONNECTING: '断开中',
    ORPHANED: '已脱离连接',
    IGNORED: '已忽略',
    DELETED: '已删除',
};

export function statusLabel(status) {
    return STATUS_LABELS[status] || status || '未知';
}

export function statusTag(status) {
    return h(
        'span',
        { class: `tag tag-${TONES[status] || 'muted'}`, title: status || '' },
        h('span', { class: 'tag-dot', 'aria-hidden': 'true' }),
        statusLabel(status),
    );
}

// Feedback

export function toast(message, tone = 'ok') {
    const root = document.getElementById('toasts');
    if (!root) {
        return;
    }
    const item = h('div', { class: `toast toast-${tone}`, role: tone === 'bad' ? 'alert' : 'status' }, message);
    root.append(item);
    window.setTimeout(
        () => {
            item.classList.add('leaving');
            window.setTimeout(() => item.remove(), 220);
        },
        tone === 'bad' ? 8000 : 4000,
    );
}

export async function copyText(text) {
    try {
        await navigator.clipboard.writeText(text);
    } catch {
        const area = h('textarea', { class: 'visually-hidden', readonly: true });
        area.value = text;
        document.body.append(area);
        area.select();
        document.execCommand('copy');
        area.remove();
    }
    toast('已复制');
}

export function copyButton(text, label = '复制') {
    return h(
        'button',
        {
            type: 'button',
            class: 'icon-btn copy-btn',
            title: label,
            'aria-label': label,
            onclick: (event) => {
                event.stopPropagation();
                copyText(text);
            },
        },
        icon('copy', 15),
    );
}

export function copyable(text, { short = false } = {}) {
    if (text === null || text === undefined || text === '') {
        return h('span', { class: 'faint' }, '—');
    }
    const value = String(text);
    return h(
        'span',
        { class: 'copyable' },
        h('span', { class: 'mono', title: value }, short ? shortId(value) : value),
        copyButton(value),
    );
}

// Layout pieces

export function pageHeader({ title, description, actions = [] }) {
    return h(
        'header',
        { class: 'page-header' },
        h('div', {}, h('h1', {}, title), description ? h('p', { class: 'lede' }, description) : null),
        actions.length ? h('div', { class: 'actions' }, actions) : null,
    );
}

export function section({ title, description, actions = [] }, ...content) {
    return h(
        'section',
        { class: 'section' },
        h(
            'div',
            { class: 'section-head' },
            h('div', { class: 'section-title' }, h('h2', {}, title), actions.length ? h('div', { class: 'actions' }, actions) : null),
            description ? h('p', {}, description) : null,
        ),
        content,
    );
}

export function definitionList(rows) {
    const list = h('dl', { class: 'kv' });
    for (const row of rows) {
        if (!row) {
            continue;
        }
        const [label, value] = row;
        list.append(h('dt', {}, label), h('dd', {}, value === null || value === undefined || value === '' ? '—' : value));
    }
    return list;
}

export function codeBlock(text) {
    return h('pre', { class: 'code' }, h('code', {}, text || '（空）'));
}

export function emptyState({ title, body, actions = [] }) {
    return h(
        'div',
        { class: 'panel empty' },
        h('h3', {}, title),
        body ? h('p', {}, body) : null,
        actions.length ? h('div', { class: 'actions' }, actions) : null,
    );
}

export function loading(text = '正在加载…') {
    return h('p', { class: 'loading', role: 'status' }, text);
}

export function errorBox(error, { title = '没有加载成功', retry } = {}) {
    return h(
        'div',
        { class: 'error-box', role: 'alert' },
        h('h3', {}, title),
        h('p', {}, error?.message || String(error)),
        retry
            ? h(
                'div',
                { class: 'actions' },
                h('button', { type: 'button', class: 'btn btn-small', onclick: retry }, icon('refresh', 15), '重新加载'),
            )
            : null,
    );
}

export function linkButton(href, label, { primary = false, iconName, small = false } = {}) {
    const classes = ['btn'];
    if (primary) {
        classes.push('btn-primary');
    }
    if (small) {
        classes.push('btn-small');
    }
    return h('a', { class: classes.join(' '), href }, iconName ? icon(iconName, 16) : null, label);
}

export function button(label, onclick, { variant, iconName, small = false, type = 'button', disabled = false } = {}) {
    const classes = ['btn'];
    if (variant) {
        classes.push(`btn-${variant}`);
    }
    if (small) {
        classes.push('btn-small');
    }
    return h('button', { type, class: classes.join(' '), onclick, disabled }, iconName ? icon(iconName, 16) : null, label);
}

// Runs an async action while the button shows a busy label, so double clicks do nothing.
export async function withBusy(buttonElement, busyLabel, action) {
    if (!buttonElement) {
        return action();
    }
    const original = Array.from(buttonElement.childNodes);
    buttonElement.disabled = true;
    buttonElement.replaceChildren(busyLabel);
    try {
        return await action();
    } finally {
        buttonElement.disabled = false;
        buttonElement.replaceChildren(...original);
    }
}

export function segmented(options, current, hrefFor, label) {
    return h(
        'div',
        { class: 'segmented', role: 'group', 'aria-label': label },
        options.map(([value, text]) =>
            h('a', { href: hrefFor(value), 'aria-current': value === current ? 'true' : null }, text),
        ),
    );
}

export function table(columns, rows, { onRowClick, rowLabel } = {}) {
    const head = h('thead', {}, h('tr', {}, columns.map((column) => h('th', { class: column.class || '', scope: 'col' }, column.label))));
    const body = h('tbody');
    for (const row of rows) {
        const tr = h('tr', {
            class: onRowClick ? 'clickable' : '',
            tabindex: onRowClick ? '0' : null,
            'aria-label': onRowClick && rowLabel ? rowLabel(row) : null,
        });
        if (onRowClick) {
            tr.addEventListener('click', () => onRowClick(row));
            tr.addEventListener('keydown', (event) => {
                if (event.key === 'Enter' && event.target === tr) {
                    // Without this the same Enter press activates the drawer's close button once it gets focus.
                    event.preventDefault();
                    onRowClick(row);
                }
            });
        }
        for (const column of columns) {
            tr.append(h('td', { class: column.class || '' }, column.render(row)));
        }
        body.append(tr);
    }
    return h('div', { class: 'table-wrap' }, h('table', { class: 'table' }, head, body));
}

export function pager(page, hrefFor) {
    const { number, totalPages, totalElements } = page;
    const pages = Math.max(totalPages, 1);
    const previous = number > 0 ? hrefFor(number - 1) : null;
    const next = number + 1 < totalPages ? hrefFor(number + 1) : null;
    return h(
        'div',
        { class: 'pager' },
        h('span', {}, `共 ${totalElements} 条，第 ${number + 1} / ${pages} 页`),
        h(
            'div',
            { class: 'actions' },
            previous ? linkButton(previous, '上一页', { small: true }) : h('span', { class: 'btn btn-small', 'aria-disabled': 'true' }, '上一页'),
            next ? linkButton(next, '下一页', { small: true }) : h('span', { class: 'btn btn-small', 'aria-disabled': 'true' }, '下一页'),
        ),
    );
}

// Form controls

export function textField({ label, value = '', hint, mono = false, type = 'text', placeholder, maxlength, counter = false, oninput, required = false, id, autocomplete = 'off', list }) {
    const inputId = id || `field-${Math.random().toString(36).slice(2, 9)}`;
    const input = h('input', {
        id: inputId,
        class: `input${mono ? ' mono' : ''}`,
        type,
        value,
        placeholder,
        maxlength,
        required,
        autocomplete,
        spellcheck: 'false',
        list,
    });
    const count = counter ? h('span', { class: 'counter', 'aria-hidden': 'true' }) : null;
    const updateCount = () => {
        if (count) {
            count.textContent = `${input.value.length}${maxlength ? ` / ${maxlength}` : ''}`;
        }
    };
    updateCount();
    input.addEventListener('input', () => {
        input.removeAttribute('aria-invalid');
        updateCount();
        oninput?.(input.value);
    });
    const foot = hint || count ? h('div', { class: 'field-foot' }, hint ? h('span', { class: 'hint' }, hint) : h('span'), count) : null;
    const field = h('div', { class: 'field' }, h('label', { for: inputId }, label), input, foot);
    return { field, input };
}

export function textArea({ label, value = '', hint, mono = false, rows = 3, oninput, placeholder }) {
    const inputId = `field-${Math.random().toString(36).slice(2, 9)}`;
    const area = h('textarea', { id: inputId, class: `textarea${mono ? ' mono' : ''}`, rows, placeholder, spellcheck: 'false' });
    area.value = value;
    area.addEventListener('input', () => {
        area.removeAttribute('aria-invalid');
        oninput?.(area.value);
    });
    const field = h('div', { class: 'field' }, h('label', { for: inputId }, label), area, hint ? h('span', { class: 'hint' }, hint) : null);
    return { field, input: area };
}

export function choiceGroup({ legend, name, options, value, onchange, multiple = false, wide = false, hint }) {
    const selected = new Set(multiple ? value : [value]);
    const group = h('fieldset', {}, h('legend', {}, legend));
    const list = h('div', { class: `choices${wide ? ' wide' : ''}` });
    for (const option of options) {
        const input = h('input', {
            type: multiple ? 'checkbox' : 'radio',
            name,
            value: option.value,
            checked: selected.has(option.value),
        });
        input.addEventListener('change', () => {
            if (multiple) {
                const values = Array.from(list.querySelectorAll('input:checked'), (item) => item.value);
                onchange?.(values);
            } else if (input.checked) {
                onchange?.(option.value);
            }
        });
        list.append(
            h(
                'label',
                { class: 'choice' },
                input,
                h('span', { class: 'choice-text' }, h('span', {}, option.label), option.hint ? h('span', { class: 'hint' }, option.hint) : null),
            ),
        );
    }
    group.append(list);
    if (hint) {
        group.append(h('p', { class: 'hint', style: 'margin-top:6px' }, hint));
    }
    return group;
}

// Dialogs

/**
 * Opens a modal form and resolves with the entered values, or null when it is cancelled.
 * Each field is {name, label, type, value, hint, mono, required, options, validate}.
 */
export function formDialog({ title, description, fields = [], confirmLabel = '确定', cancelLabel = '取消', tone = 'primary', content }) {
    return new Promise((resolve) => {
        let settled = false;
        const getters = {};
        const form = h('form', { class: 'dialog-form', novalidate: true });
        form.append(h('h2', {}, title));
        if (description) {
            form.append(h('p', {}, description));
        }
        if (content) {
            form.append(content);
        }
        for (const spec of fields) {
            if (spec.type === 'radio' || spec.type === 'checkboxes') {
                let current = spec.value;
                form.append(
                    choiceGroup({
                        legend: spec.label,
                        name: spec.name,
                        options: spec.options,
                        value: spec.value,
                        multiple: spec.type === 'checkboxes',
                        wide: true,
                        hint: spec.hint,
                        onchange: (next) => {
                            current = next;
                        },
                    }),
                );
                getters[spec.name] = () => current;
            } else if (spec.type === 'textarea') {
                const { field, input } = textArea({ label: spec.label, value: spec.value || '', hint: spec.hint, mono: spec.mono });
                form.append(field);
                getters[spec.name] = () => input.value;
                getters[`${spec.name}:input`] = () => input;
            } else {
                const { field, input } = textField({
                    label: spec.label,
                    value: spec.value || '',
                    hint: spec.hint,
                    mono: spec.mono,
                    type: spec.type || 'text',
                    required: spec.required,
                    placeholder: spec.placeholder,
                });
                form.append(field);
                getters[spec.name] = () => input.value.trim();
                getters[`${spec.name}:input`] = () => input;
            }
        }
        const errors = h('ul', { class: 'form-errors', hidden: true, role: 'alert' });
        form.append(errors);
        const confirm = h('button', { type: 'submit', class: `btn btn-${tone}` }, confirmLabel);
        const cancel = h('button', { type: 'button', class: 'btn btn-quiet' }, cancelLabel);
        form.append(h('div', { class: 'dialog-actions' }, cancel, confirm));
        const dialog = h('dialog', { class: 'dialog', 'aria-label': title }, form);

        const finish = (value) => {
            if (settled) {
                return;
            }
            settled = true;
            resolve(value);
            dialog.close();
        };
        cancel.addEventListener('click', () => finish(null));
        dialog.addEventListener('close', () => {
            dialog.remove();
            if (!settled) {
                settled = true;
                resolve(null);
            }
        });
        form.addEventListener('submit', (event) => {
            event.preventDefault();
            const values = {};
            const problems = [];
            for (const spec of fields) {
                const value = getters[spec.name]();
                values[spec.name] = value;
                let problem = null;
                if (spec.required && (value === '' || (Array.isArray(value) && value.length === 0))) {
                    problem = `请填写${spec.label}`;
                } else if (spec.validate) {
                    problem = spec.validate(value);
                }
                if (problem) {
                    problems.push(problem);
                    getters[`${spec.name}:input`]?.().setAttribute('aria-invalid', 'true');
                }
            }
            if (problems.length) {
                errors.replaceChildren(...problems.map((problem) => h('li', {}, problem)));
                errors.hidden = false;
                return;
            }
            finish(values);
        });
        document.body.append(dialog);
        dialog.showModal();
        const firstInput = form.querySelector('input, textarea');
        (firstInput || confirm).focus();
    });
}

export async function confirmDialog({ title, description, confirmLabel = '确定', tone = 'primary', content }) {
    const result = await formDialog({ title, description, confirmLabel, tone, content });
    return result !== null;
}

export function infoDialog({ title, description, content, closeLabel = '完成' }) {
    return new Promise((resolve) => {
        const close = h('button', { type: 'button', class: 'btn btn-primary' }, closeLabel);
        const dialog = h(
            'dialog',
            { class: 'dialog', 'aria-label': title },
            h(
                'div',
                { class: 'dialog-form' },
                h('h2', {}, title),
                description ? h('p', {}, description) : null,
                content,
                h('div', { class: 'dialog-actions' }, close),
            ),
        );
        close.addEventListener('click', () => dialog.close());
        dialog.addEventListener('close', () => {
            dialog.remove();
            resolve();
        });
        document.body.append(dialog);
        dialog.showModal();
        close.focus();
    });
}

/** A side panel for record details. Returns setters so callers can refresh it in place. */
export function openDrawer({ title, subtitle }) {
    const titleNode = h('h2', {}, title);
    const subtitleNode = h('p', { class: 'muted small' }, subtitle || '');
    const body = h('div', { class: 'drawer-body' });
    const foot = h('div', { class: 'drawer-foot' });
    const closeButton = h('button', { type: 'button', class: 'icon-btn', 'aria-label': '关闭' }, icon('close'));
    const dialog = h(
        'dialog',
        { class: 'drawer', 'aria-label': title },
        h('div', { class: 'drawer-head' }, h('div', {}, titleNode, subtitleNode), closeButton),
        body,
        foot,
    );
    const closeDrawer = () => dialog.close();
    closeButton.addEventListener('click', closeDrawer);
    dialog.addEventListener('click', (event) => {
        if (event.target === dialog) {
            closeDrawer();
        }
    });
    dialog.addEventListener('close', () => dialog.remove());
    window.addEventListener('hashchange', closeDrawer, { once: true });
    document.body.append(dialog);
    dialog.showModal();
    closeButton.focus();
    return {
        setContent: (...nodes) => body.replaceChildren(...[nodes].flat(Infinity).filter(Boolean)),
        setActions: (...nodes) => foot.replaceChildren(...[nodes].flat(Infinity).filter(Boolean)),
        setSubtitle: (text) => {
            subtitleNode.textContent = text;
        },
        close: closeDrawer,
    };
}
