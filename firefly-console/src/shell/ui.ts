// 外壳的界面状态（静态页的 UI 对象）和改变它们的动作：主题、接口标注、导航树的展开状态、抽屉、“新建”菜单
import { nextTick, reactive } from 'vue'
import { store } from '../lib/store'

type Theme = 'light' | 'dark'
const QS = new URLSearchParams(location.search)

export const ui = reactive({
  // 主题由 index.html 里的早期脚本先定下来（?theme= 优先，其次 firefly.theme）
  theme: (document.documentElement.dataset.theme === 'dark' ? 'dark' : 'light') as Theme,
  // 接口标注：?api=1 打开、?api=0 关闭（都不保存），否则用上次保存的 firefly.api
  api: QS.get('api') === '1' ? true : QS.get('api') === '0' ? false : store.get('firefly.api', false),
  // 导航树各分组是否展开，保存在 firefly.tree
  tree: Object.assign({ pipelines: true, repositories: true }, store.get<Record<string, boolean>>('firefly.tree', {})) as Record<string, boolean>,
  // 860px 以下侧边栏是抽屉：是否打开
  navOpen: false,
  // “新建”菜单是否打开
  menuOpen: false,
  // 顶栏在页面滚动后加一条底线
  scrolled: false,
  // 导航树放不下时底部渐隐
  treeMore: false,
})

export function setTheme(t: Theme): void {
  ui.theme = t
  document.documentElement.dataset.theme = t
  store.set('firefly.theme', t)
}
export function setApi(on: boolean, persist = true): void {
  ui.api = on
  document.body.classList.toggle('api-on', on)
  if (persist) store.set('firefly.api', on)
}

// 导航树放不下时加上底部渐隐（t-more），滚到底就去掉；macOS 默认隐藏滚动条，没有它看不出下面还有入口
export function treeFade(): void {
  const n = document.getElementById('tree')
  if (n) ui.treeMore = n.scrollHeight - n.scrollTop - n.clientHeight > 2
}
export function toggleGroup(name: string): void {
  if (!(name in ui.tree)) return
  ui.tree[name] = ui.tree[name] === false
  store.set('firefly.tree', ui.tree)
  // 展开和收起有 0.2 秒的动画，结束后再看一次放不放得下
  setTimeout(treeFade, 240)
}

// 抽屉：打开时主区不可操作（inert），关闭时可以把焦点还给菜单按钮
export function openNav(open: boolean, opts: { focus?: boolean; returnFocus?: boolean } = {}): void {
  const was = document.body.classList.contains('nav-open')
  const drawer = matchMedia('(max-width: 859px)').matches
  ui.navOpen = open
  document.body.classList.toggle('nav-open', open)
  const mainWrap = document.querySelector<HTMLElement>('.main-wrap')
  if (mainWrap) mainWrap.inert = open && drawer
  if (open && opts.focus !== false) {
    setTimeout(() => { const a = document.querySelector<HTMLElement>('#tree [aria-current]') || document.querySelector<HTMLElement>('#tree .t-item'); if (a) a.focus() }, 60)
  }
  if (!open && was && opts.returnFocus && drawer) document.getElementById('menu-btn')?.focus()
}

// “新建”菜单：打开时焦点放到第一项，用 Esc 关闭时焦点回到按钮
export function setMenu(open: boolean, focusBtn?: boolean): void {
  ui.menuOpen = open
  if (open) void nextTick(() => { const f = document.querySelector<HTMLElement>('#new-menu .menu-item'); if (f) f.focus() })
  else if (focusBtn) document.getElementById('new-btn')?.focus()
}
