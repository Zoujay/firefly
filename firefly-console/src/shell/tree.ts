// 导航树的模型（静态页“导航树”一节）：每个服务只放一个列表入口；新建、触发、执行记录、执行状态、上传等页面从列表页进入，
// 进入后树上高亮所属的列表
import { nextTick } from 'vue'
import type { IconName } from '../lib/icons'
import { store } from '../lib/store'
import { PIPELINES, REPOS } from '../mock/data'
import { markRedrawnUnderModal } from '../services/modal'
import { treeFade, ui } from './ui'

interface TreeLeaf {
  key: string
  label: string
  href: string
  icon?: IconName
}
interface TreeGroup {
  group: string
  label: string
  icon?: IconName
  count?: number
  // 分组名后面的“无接口”标注：[悬停说明, 文字]
  extra?: readonly [string, string]
  kids: TreeLeaf[]
}
type TreeNode = TreeLeaf | TreeGroup

export function treeModel(): TreeNode[] {
  return [
    { key: 'overview', label: '概览', icon: 'home', href: '#/' },
    { group: 'pipelines', label: '流水线', icon: 'pipeline', count: PIPELINES.length, extra: ['没有流水线列表接口：这个数是控制台自己记下的流水线条数', '无接口'], kids: [
      { key: 'pipelines', label: '流水线列表', href: '#/pipelines' },
    ] },
    { group: 'repositories', label: '制品库', icon: 'box', count: REPOS.length, kids: [
      { key: 'repositories', label: '制品库列表', href: '#/repositories' },
    ] },
  ]
}

// 子页面在树上没有自己的入口：新建流水线、触发、执行记录和执行状态归到“流水线列表”，新建制品库、库详情、制品详情和上传归到“制品库列表”
const TREE_SECTION: Record<string, string> = { overview: 'overview', pipelines: 'pipelines', 'pipeline-new': 'pipelines', 'pipeline-trigger': 'pipelines', builds: 'pipelines', 'build-status': 'pipelines', repositories: 'repositories', 'repository-new': 'repositories', upload: 'repositories' }
export const treeSection = (nav: string): string => TREE_SECTION[nav] || (/^repo-/.test(nav || '') ? 'repositories' : '')

// 上一次高亮的入口（静态页的 activeKey）：导航时外壳先对它、再对新页面做一次 markActive
let activeKey = ''
// 高亮的入口所在的分组收起着就展开它（静态页 markActive 的后半段；aria-current 由 ShellTree 按当前页面渲染）
export function markActive(nav: string): void {
  activeKey = nav
  const key = treeSection(nav)
  if (!key) return
  let changed = false
  for (const n of treeModel()) {
    if ('group' in n && n.kids.some((k) => k.key === key) && ui.tree[n.group] === false) { ui.tree[n.group] = true; changed = true }
  }
  if (changed) { store.set('firefly.tree', ui.tree); setTimeout(treeFade, 240) }
}
// 静态页的 renderTree()：在静态页调用它的地方调用（比如上传完成后；模拟执行、重试和部署超时之后由外壳调用，见 page.ts）。
// 树上的数字本来就是响应式的，这里补上静态页重写导航树时的副作用：当前页面所在的分组收起着就重新展开，再看一次放不放得下；
// 焦点在树里时静态页按 data-key / data-toggle 放回去（Vue 保留了元素，不用管），但对话框开着时，
// 打开对话框之前焦点所在的树节点已经换成了新的，关上对话框后焦点回不到树里
export function renderTree(): void {
  markActive(activeKey)
  markRedrawnUnderModal('#tree')
  void nextTick(treeFade)
}
