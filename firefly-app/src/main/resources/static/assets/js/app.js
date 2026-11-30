// Firefly console: layout, hash router and the GitHub OAuth return flow.

import { api, errorMessage } from './api.js';
import { clear, confirmDialog, errorBox, h, icon, linkButton, loading, toast } from './dom.js';
import { parseHash } from './router.js';
import { store } from './store.js';
import overview from './pages/overview.js';
import { pipelineDetail, pipelineList } from './pages/pipelines.js';
import pipelineEditor from './pages/pipeline-editor.js';
import builds from './pages/builds.js';
import inbox from './pages/inbox.js';
import outbox from './pages/outbox.js';
import github from './pages/github.js';

const NAV = [
    { path: '', label: '概览', icon: 'home' },
    { path: 'pipelines', label: '流水线', icon: 'pipeline' },
    { path: 'builds', label: '构建', icon: 'play' },
    { path: 'inbox', label: '消息恢复', icon: 'inbox' },
    { path: 'outbox', label: 'Outbox 事件', icon: 'send' },
    { path: 'github', label: 'GitHub', icon: 'branch' },
];

const ROUTES = {
    '': overview,
    pipelines: pipelineList,
    'pipelines/new': pipelineEditor,
    'pipelines/view': pipelineDetail,
    builds,
    inbox,
    outbox,
    github,
};

const main = document.getElementById('main');
const sidebar = document.getElementById('sidebar');
const nav = document.getElementById('nav');
const menuToggle = document.getElementById('menu-toggle');

function renderNav(currentPath) {
    const section = currentPath.split('/')[0];
    clear(nav).append(
        ...NAV.map((item) =>
            h(
                'a',
                { href: `#/${item.path}`, 'aria-current': item.path === section ? 'page' : null },
                icon(item.icon),
                h('span', {}, item.label),
            ),
        ),
    );
}

async function render() {
    const { path, params } = parseHash();
    renderNav(path);
    closeMenu();
    const page = ROUTES[path];
    const container = h('div', { class: 'page' });
    clear(main).append(container);
    window.scrollTo(0, 0);
    if (!page) {
        document.title = '页面不存在 | Firefly';
        container.append(
            h('h1', {}, '页面不存在'),
            h('p', { class: 'lede', style: 'margin:8px 0 18px' }, '这个地址没有对应的页面。'),
            linkButton('#/', '回到概览'),
        );
        return;
    }
    try {
        await page(container, params);
    } catch (error) {
        console.error(error);
        container.append(errorBox(error, { title: '页面加载失败', retry: render }));
    }
}

function openMenu() {
    sidebar.classList.add('open');
    menuToggle.setAttribute('aria-expanded', 'true');
    nav.querySelector('a')?.focus();
}

function closeMenu() {
    sidebar.classList.remove('open');
    menuToggle?.setAttribute('aria-expanded', 'false');
}

function setupShell() {
    menuToggle.append(icon('menu', 20));
    menuToggle.addEventListener('click', () => (sidebar.classList.contains('open') ? closeMenu() : openMenu()));
    document.getElementById('scrim').addEventListener('click', closeMenu);
    document.addEventListener('keydown', (event) => {
        if (event.key === 'Escape' && sidebar.classList.contains('open')) {
            closeMenu();
            menuToggle.focus();
        }
    });
    document.getElementById('clear-local').addEventListener('click', async () => {
        const confirmed = await confirmDialog({
            title: '清除本地记录',
            description: '会删除本浏览器记住的流水线、构建和订阅列表，不影响后端数据。',
            confirmLabel: '清除',
            tone: 'danger',
        });
        if (confirmed) {
            store.clearAll();
            toast('已清除本地记录');
            render();
        }
    });
}

// GitHub sends the browser back with ?code=&state= when GITHUB_REDIRECT_URI points at the console.
async function completeOAuthIfReturning() {
    const query = new URLSearchParams(window.location.search);
    const code = query.get('code');
    const state = query.get('state');
    const error = query.get('error');
    if (!(code && state) && !error) {
        return false;
    }
    renderNav('github');
    const container = h('div', { class: 'page page-narrow' }, h('h1', {}, '正在完成 GitHub 授权'), loading('正在保存连接…'));
    clear(main).append(container);
    const cleanUrl = `${window.location.pathname}#/github`;
    try {
        const connection = await api.github.completeOAuth({ code, state, error });
        window.history.replaceState(null, '', cleanUrl);
        toast(`已连接 GitHub 账号 ${connection?.login || ''}`.trim());
        return false;
    } catch (failure) {
        // Drop the hash too, so the "back to GitHub" link below still triggers a navigation.
        window.history.replaceState(null, '', window.location.pathname);
        document.title = 'GitHub 授权未完成 | Firefly';
        clear(container).append(
            h('h1', {}, 'GitHub 授权没有完成'),
            h('p', { class: 'lede', style: 'margin:8px 0 20px' }, errorMessage(failure)),
            h(
                'div',
                { class: 'actions' },
                h('a', { class: 'btn btn-primary', href: api.github.authorizeUrl() }, '重新连接 GitHub'),
                linkButton('#/github', '返回 GitHub 页面'),
            ),
        );
        return true;
    }
}

async function start() {
    setupShell();
    const stayOnCallback = await completeOAuthIfReturning();
    window.addEventListener('hashchange', render);
    if (!stayOnCallback) {
        render();
    }
}

start();
