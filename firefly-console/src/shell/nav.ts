// 一次导航的显示过程（静态页 render() 的后半段）：外壳先换面包屑、标题和导航树，内容区显示 160 毫秒的骨架，
// 然后页面带着进场动画出现、窗口滚回顶部、标题 h1 获得焦点。第一次打开时没有动画（.page.still），焦点也不动。
// 页面原地重画（静态页的 render({ instant: true, keep: true, focus: false })，见 repaintInstant）时不显示骨架
import { defineComponent, nextTick, reactive } from 'vue'
import { markRedrawnUnderModal } from '../services/modal'

export const navState = reactive({
  // 每次真正的导航加一：外壳用它做页面的 key，页面因此重新挂载（原地改查询参数时不变）
  key: 0,
  // 这次显示的页面不播放进场动画
  still: true,
  // 页面出现后把焦点放到 h1 上
  focus: false,
  // 已经显示过页面了
  painted: false,
  // 骨架已经换成了这次导航的页面；每次导航开始时回到 false
  shown: false,
  // 页面原地重画的次数：顶栏的面包屑和页面按钮拿它做 key（面包屑还带上 key），导航和重画时整个重新生成
  // （静态页每次 render() 都重写 #crumbs 和 #top-actions）
  redraws: 0,
  // 第一次打开时地址先被规范化或者转走了（比如 #pipelines、没带 ?pipeline= 的 #/pipelines/trigger）：
  // 静态页这时是在随后的 hashchange 里重画的，h1 照常获得焦点
  initialRedirect: false,
})

// 静态页只在 hashchange（地址里 # 后面的部分真的变了）时重画。点一个指向当前地址的链接（比如在流水线列表上点面包屑里的“流水线”）时，
// 浏览器不发 hashchange、只发 popstate，而路由对 popstate 也会走一遍导航。这里记下 popstate 那一刻地址栏里原样的 hash，
// 和上一次导航结束时的比较，一样就说明地址没变，外壳什么也不做。
// 这个模块要在路由（createWebHashHistory）之前执行，监听器才会排在路由的前面：路由会马上把 #pipelines 这类写法改写成 #/pipelines
let popHash: string | null = null
let lastHash: string | null = null
window.addEventListener('popstate', () => { popHash = location.hash })
// 每次导航结束时调用（成功与否都要调用）：返回 true 表示这是一次地址没变的 popstate 导航
export function settleNavigation(ok: boolean, redirected: boolean): boolean {
  const same = ok && popHash !== null && popHash === lastHash && !redirected
  popHash = null
  if (ok) lastHash = location.hash
  return same
}

// 页面出现时窗口滚到的位置：平时是顶部；骨架期间页面被原地重画过时，是重画那一刻的位置
let revealY: number | null = null

export function beginNavigation(): void {
  navState.still = !navState.painted
  navState.focus = navState.key > 0 || navState.initialRedirect
  navState.shown = false
  revealY = null
  navState.key += 1
}

// 骨架提前结束的办法：PageDelay 还在等的时候，调用它就马上结束等待
let endDelay: (() => void) | null = null
// 放在页面后面的“等 160 毫秒”：外壳用 <Suspense> 包住页面，它没等完之前显示骨架；
// 页面的 setup 立刻执行（标题和面包屑马上更新），onMounted 在骨架换成页面之后才执行，和静态页的 mount() 一样
export const PageDelay = defineComponent({
  name: 'PageDelay',
  async setup() {
    await new Promise<void>((resolve) => {
      const done = (): void => {
        clearTimeout(timer)
        if (endDelay === done) endDelay = null
        resolve()
      }
      const timer = setTimeout(done, 160)
      endDelay = done
    })
    return () => null
  },
})

// 骨架换成页面之后（App.vue）：记下页面已经出现，返回窗口要滚到的位置
export function revealed(): number {
  const y = revealY ?? 0
  revealY = null
  navState.painted = true
  navState.shown = true
  return y
}

// 静态页 render({ instant: true, keep: true, focus: false }) 在页面之外的效果（整个过程见 page.ts 的 renderInstant）：
// 新的页面不播放进场动画（.page.still），面包屑和页面按钮重新生成（焦点在上面就丢了），窗口停在原来的位置；
// 对话框开着时，关上后焦点回不到页面和顶栏里原来的元素（静态页里它们都换成了新的）。
// - 骨架还在显示：页面马上出现，焦点不放到 h1 上；
// - 页面已经显示：标题 h1 也是新的，没有外壳加的 tabindex，焦点在它上面就丢了（静态页按位置放回去也放不上）；
//   窗口滚回重画前的位置（静态页重画后 scrollTo(0, y)，内容变高变矮时不像浏览器那样跟着内容挪）
export function repaintInstant(): void {
  const y = window.scrollY
  const ae = document.activeElement
  if (ae instanceof HTMLElement && ae.closest('#top-actions, #crumbs')) ae.blur()
  navState.redraws += 1
  navState.still = true
  markRedrawnUnderModal('#view, #top-actions, #crumbs')
  if (!navState.shown) {
    navState.focus = false
    revealY = y
    if (endDelay) endDelay()
    return
  }
  const h1 = document.querySelector<HTMLElement>('#view h1')
  if (h1) {
    if (document.activeElement === h1) h1.blur()
    h1.removeAttribute('tabindex')
  }
  void nextTick(() => window.scrollTo(0, y))
}
