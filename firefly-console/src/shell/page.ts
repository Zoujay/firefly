// 页面约定：每个页面在 setup 里调用一次 usePage(() => ({ title, nav, crumbs, api?, wide? }))。
// 外壳据此渲染面包屑、document.title、导航树的高亮、#view 的 wide 类和接口标注面板（静态页 render() 里做的那些事）。
// 后注册的在上面：页面里渲染了 NotFoundView 时，它的“找不到页面”盖住页面自己的标题和面包屑，NotFoundView 消失后恢复。
// 静态页页面对象里的 watch 和 update 用 usePageRefresh 登记（见下面），顶栏按钮用 <PageActions>
import { computed, getCurrentInstance, onBeforeUnmount, shallowReactive, type ComputedRef, type VNode } from 'vue'
import { useRoute, useRouter, type LocationQuery } from 'vue-router'
import { navState, repaintInstant } from './nav'
import { renderTree } from './tree'

// 面包屑的一项：[文字, 链接]；没有链接的显示成普通文字，最后一项是当前页
export type Crumb = readonly [label: string, href?: string]
// 一个后端接口（静态页 api(m, path, svc, note) 的参数），ApiTag 组件和接口标注面板都用它
interface ApiRef {
  m: string
  path: string
  svc: 9998 | 9999
  note: string
}
export const apiRef = (m: string, path: string, svc: 9998 | 9999 = 9999, note = ''): ApiRef => ({ m, path, svc, note })
// 页面顶部的接口标注面板（静态页页面对象里的 api 字段）：uses 每项是 [接口, 说明]，missing 是还缺什么
export interface ApiAnnotation {
  level: 'yes' | 'partial' | 'no'
  title: string
  uses: ReadonlyArray<readonly [ApiRef, string]>
  missing: readonly string[]
}
interface PageMeta {
  title: string
  nav: string
  crumbs: readonly Crumb[]
  api?: ApiAnnotation | null
  wide?: boolean
}

interface MetaEntry {
  get: () => PageMeta
}
const stack = shallowReactive<MetaEntry[]>([])
// 当前生效的页面信息：最后注册、还没卸载的那一个。内容没变时沿用上一次的对象，
// 页面重新渲染、getter 返回了新的数组时，外壳不会跟着重新渲染
export const currentMeta: ComputedRef<PageMeta | null> = computed((prev?: PageMeta | null) => {
  const top = stack[stack.length - 1]
  const next = top ? top.get() : null
  return prev && next && JSON.stringify(prev) === JSON.stringify(next) ? prev : next
})

// 页面的顶栏按钮（静态页页面对象里的 actions）：页面在模板里写 <PageActions>…</PageActions>，外壳把最后登记的那一组渲染在 #top-actions 里。
// 不用 <Teleport>：页面还在骨架阶段（Suspense 等待中）时，Vue 要等页面出现才把 Teleport 的内容挂上去，而静态页是和面包屑一起马上换的。
// 每一次登记有自己的编号，外壳拿它做 key（见 PageActionsOutlet.ts）
type ActionsRender = () => VNode[]
interface ActionsEntry {
  id: number
  render: ActionsRender
}
let actionsSeq = 0
export const actionsStack = shallowReactive<ActionsEntry[]>([])
export function registerPageActions(render: ActionsRender): () => void {
  const entry: ActionsEntry = { id: ++actionsSeq, render }
  actionsStack.push(entry)
  return () => {
    const i = actionsStack.indexOf(entry)
    if (i >= 0) actionsStack.splice(i, 1)
  }
}

// 页面跟着数据变化刷新（静态页页面对象里的 watch 和 update）。页面在这些时刻刷新：
// - 页面的 usePoll（shell/poll.ts）读到的数据变了，或者一条正在运行的部署刚刚超过 timeoutSeconds（useOverdueRefresh）：
//   refreshPage()——先重画导航树，页面有 update 就调用 update，没有就按现在的数据原地重画整页（renderInstant）；
// - 确认重试之后（services/retry.ts 发出 emitBuildChange）：问当前页面 watch(执行编号)，得到 true 时页面有 reload 就马上
//   重新读一次（读到的变化照上一条刷新），没有 reload 就 refreshPage()；得到 false，或者页面没有登记，只重画导航树。
// 模板里读响应式数据的部分本来就会自己更新；update 和 rerender 里做的是静态页只在这些时刻才做的事
// （按这一刻的时间重算“几分钟前”、整块重新生成、计时重新开始等等）。
// 静态页里没有 watch 的页面（新建流水线、制品库的几个页面、上传制品）不登记、也不轮询。例：
//   usePageRefresh({ watch: () => true, update: draw, reload: poll.reload })                 // 流水线列表
//   usePageRefresh({ watch: (bid) => bid === b.id, reload: poll.reload, rerender: () => { … } })  // 执行状态：只看自己这次执行，没有 update
export interface PageRefresh {
  // 重试成功之后：这次执行和这个页面有关吗（概览、流水线列表、执行记录、触发流水线：() => true；执行状态：bid => bid === b.id）
  watch: (buildId: number) => boolean
  // 原地刷新页面里会变的那几部分。只在页面显示出来之后调用：骨架那 160 毫秒里的刷新只重画导航树、不调用它
  // （静态页那时 root 还是 null），页面出现时显示的是打开页面那一刻算好的内容
  update?: () => void
  // 没有 update 的页面被刷新时，静态页按现在的数据整页重新生成。Vue 不重新挂载页面：页面在这里重算打开时算好、
  // 之后不跟着数据变的内容（静态页重新执行页面函数的那部分），外壳做其余的事（见 renderInstant）
  rerender?: () => void
  // 马上重新读一次数据：页面里所有读流水线服务的 usePoll 一起 reload
  reload?: () => Promise<void>
}
const refreshStack: PageRefresh[] = []

// 组件已经卸载了吗：页面在 setup 顶层 await 首屏数据，导航会卸载还在等数据的页面，它的 setup 之后照样接着执行。
// 卸载后再登记的钩子永远不会执行，所以那时什么也不登记。Vue 卸载时马上停掉组件的 effect scope，isUnmounted 要等
// 这一轮渲染之后才设上，所以两样都看（scope 不在 Vue 公开的类型里，只按运行时的字段读）
export function instanceGone(): boolean {
  const inst = getCurrentInstance()
  if (!inst) return false
  const scope = (inst as unknown as { scope?: { active?: boolean } }).scope
  return inst.isUnmounted || (!!scope && scope.active === false)
}

// 在页面（或者页面里的组件）的 setup 里调用一次，离开页面时自动取消；和顶栏按钮一样，最后登记的那一个生效。
// 组件已经卸载时什么也不登记（否则这一项会一直留在栈上，盖住正在显示的页面登记的那一项）
export function usePageRefresh(r: PageRefresh): void {
  if (instanceGone()) return
  const entry: PageRefresh = { ...r }
  refreshStack.push(entry)
  onBeforeUnmount(() => {
    const i = refreshStack.indexOf(entry)
    if (i >= 0) refreshStack.splice(i, 1)
  })
}
const currentRefresh = (): PageRefresh | undefined => refreshStack[refreshStack.length - 1]

// 页面卸载时中止的信号：在 setup 的 await 之前取得，传给首屏的请求；离开页面后它们被取消，signal.aborted 也成了 true，
// 页面据此在 await 之后不再登记轮询、刷新钩子和监听
export function usePageSignal(): AbortSignal {
  const c = new AbortController()
  if (instanceGone()) c.abort()
  else onBeforeUnmount(() => c.abort())
  return c.signal
}

// 静态页的 render({ instant: true, keep: true, focus: false })：按现在的数据原地重画整页，不显示骨架。
// 外壳刷新没有 update 的页面时调用它，执行状态页点一个任务时也调用它。先让页面在 rerender 里重算自己的内容，
// 再重画导航树，最后是页面之外的效果（nav.ts 的 repaintInstant）：骨架还在显示时页面马上出现，不播放进场动画、
// 窗口不滚动、焦点不放到 h1 上；页面已经显示时窗口停在原来的位置，焦点在顶栏按钮、面包屑或 h1 上时丢掉
export function renderInstant(): void {
  const cur = currentRefresh()
  if (cur && cur.rerender) cur.rerender()
  renderTree()
  repaintInstant()
}

// 静态页的 refresh()
function refresh(cur: PageRefresh): void {
  renderTree()
  if (!cur.update) renderInstant()
  else if (navState.shown) cur.update()
}
// 数据变了（usePoll 读到了新的数据、一条部署刚刚超时）：刷新当前页面；没有页面登记时只重画导航树
export function refreshPage(): void {
  const cur = currentRefresh()
  if (cur) refresh(cur)
  else renderTree()
}
// 确认重试之后（services/retry.ts 在提示之后调用，和静态页 confirmRetry 的顺序一样）：当前页面看着这次执行时，
// 有 reload 就马上重新读（读到的变化由 usePoll 刷新页面），没有就按现在的数据刷新；不相关的页面只重画导航树
export function emitBuildChange(id: number, _cause: 'retry'): void {
  const cur = currentRefresh()
  if (!cur || !cur.watch(id)) { renderTree(); return }
  const reload = cur.reload
  if (reload) void Promise.resolve().then(reload).catch((e: unknown) => console.error(e))
  else refresh(cur)
}

// 静悄悄地改地址栏里的查询参数：外壳看到这个标记，就不显示骨架、不重新挂载页面、不滚动也不移动焦点
export const quietNav = { pending: false }

// 把路由的 query 换成 URLSearchParams，和静态页 parseHash().query 的用法一样（q.get('pipeline')）
export function toSearchParams(q: LocationQuery): URLSearchParams {
  const p = new URLSearchParams()
  for (const [k, v] of Object.entries(q)) {
    if (Array.isArray(v)) v.forEach((x) => p.append(k, x ?? ''))
    else p.append(k, v ?? '')
  }
  return p
}

// 当前地址里 ? 后面的参数（响应式）。可以在 usePage 之前调用，比如先按 ?pipeline= 找到流水线，再登记页面信息
export function useQuery(): ComputedRef<URLSearchParams> {
  const route = useRoute()
  return computed(() => toSearchParams(route.query))
}

type QueryInput = URLSearchParams | Record<string, string | number | null | undefined>
interface PageHandle {
  // 当前地址里 ? 后面的参数（响应式）；页面一般只在 setup 时读一次，和静态页一样
  query: ComputedRef<URLSearchParams>
  // 原地改自己的查询参数：不显示骨架、不重新挂载、不滚动。默认替换当前历史记录，push: true 时新增一条
  setQuery: (next: QueryInput, opts?: { push?: boolean }) => void
}

export function usePage(get: () => PageMeta): PageHandle {
  const entry: MetaEntry = { get }
  stack.push(entry)
  onBeforeUnmount(() => {
    const i = stack.indexOf(entry)
    if (i >= 0) stack.splice(i, 1)
  })
  const route = useRoute()
  const router = useRouter()
  const query = useQuery()
  function setQuery(next: QueryInput, opts: { push?: boolean } = {}): void {
    const params = next instanceof URLSearchParams ? next : new URLSearchParams(Object.entries(next).filter(([, v]) => v != null).map(([k, v]) => [k, String(v)]))
    const q: Record<string, string | string[]> = {}
    for (const [k, v] of params) {
      const old = q[k]
      q[k] = old === undefined ? v : Array.isArray(old) ? [...old, v] : [old, v]
    }
    quietNav.pending = true
    const to = { path: route.path, query: q }
    void (opts.push ? router.push(to) : router.replace(to)).finally(() => { quietNav.pending = false })
  }
  return { query, setQuery }
}
