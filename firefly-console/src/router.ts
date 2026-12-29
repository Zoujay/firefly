// 路由（静态页“路由表与启动”一节的 ROUTES 和 render() 的前半段）：hash 地址，比如 #/pipelines、#/builds/1024、
// #/pipelines/trigger?pipeline=12；?theme=dark、?api=1 写在 # 前面。路径参数按 decodeURIComponent 解码，解不了时用原文
import { createRouter, createWebHashHistory, type RouteRecordRaw } from 'vue-router'
import ArtifactPage from './pages/ArtifactPage.vue'
import BuildListPage from './pages/BuildListPage.vue'
import BuildPage from './pages/BuildPage.vue'
import NotFoundPage from './pages/NotFoundPage.vue'
import OverviewPage from './pages/OverviewPage.vue'
import PipelineListPage from './pages/PipelineListPage.vue'
import PipelineNewPage from './pages/PipelineNewPage.vue'
import PipelineTriggerPage from './pages/PipelineTriggerPage.vue'
import RepositoryListPage from './pages/RepositoryListPage.vue'
import RepositoryNewPage from './pages/RepositoryNewPage.vue'
import RepositoryPage from './pages/RepositoryPage.vue'
import UploadPage from './pages/UploadPage.vue'
import { toast } from './services/toast'
import { kbxReset } from './shell/kbx'
import { beginNavigation, navState, settleNavigation } from './shell/nav'
import { quietNav, toSearchParams } from './shell/page'
import { ROUTEX, routexCanon } from './shell/routex'
import { openNav, setMenu } from './shell/ui'

const one = (v: string | string[] | undefined): string => (Array.isArray(v) ? v.join('/') : v ?? '')
const routes: RouteRecordRaw[] = [
  { path: '/', component: OverviewPage },
  { path: '/pipelines', component: PipelineListPage },
  { path: '/pipelines/new', component: PipelineNewPage },
  { path: '/pipelines/trigger', component: PipelineTriggerPage },
  { path: '/builds', component: BuildListPage },
  { path: '/builds/:id', component: BuildPage, props: (r) => ({ id: one(r.params.id) }) },
  { path: '/repositories', component: RepositoryListPage },
  { path: '/repositories/new', component: RepositoryNewPage },
  { path: '/repositories/:key', component: RepositoryPage, props: (r) => ({ repoKey: one(r.params.key) }) },
  { path: '/repositories/:key/artifacts/:name(.+)', component: ArtifactPage, props: (r) => ({ repoKey: one(r.params.key), name: one(r.params.name) }) },
  { path: '/upload', component: UploadPage },
  // 其余地址都是 404：显示的路径和静态页一样，是地址里 # 后面、? 前面的部分
  { path: '/:pathMatch(.*)', component: NotFoundPage, props: (r) => ({ path: r.path }) },
]

export const router = createRouter({
  history: createWebHashHistory(),
  routes,
  // 和静态页的正则一样：区分大小写，末尾不能多一个“/”（多了会先被规范掉）
  sensitive: true,
  strict: true,
})

router.beforeEach((to) => {
  // #pipelines、#builds/1024、#/pipelines/ 这类写法先换成规范的 #/…（替换历史记录）
  const canon = routexCanon('#' + to.fullPath)
  if (canon) {
    if (!navState.key) navState.initialRedirect = true
    const r = router.resolve(canon.slice(1))
    return { path: r.path, query: r.query, hash: r.hash, replace: true }
  }
  // 触发只针对某一条流水线：没带 ?pipeline= 的入口（概览、执行记录、g t）回到流水线列表，在列表里点那一条的“触发”；替换历史记录，不留这一步
  if (to.path === '/pipelines/trigger' && !toSearchParams(to.query).get('pipeline')) {
    if (!navState.key) navState.initialRedirect = true
    toast('在列表里点那条流水线的“触发”，就能触发它', 'info', 3200)
    return { path: '/pipelines', replace: true }
  }
  return true
})

router.afterEach((to, from, failure) => {
  const same = settleNavigation(!failure, !!to.redirectedFrom)
  if (failure) return
  const hash = '#' + to.fullPath
  // 页面原地改自己的查询参数：只记下新地址，不当成一次导航
  if (quietNav.pending && to.path === from.path) { ROUTEX.cur = hash; return }
  // 点了指向当前地址的链接：地址没变，静态页没有 hashchange，什么也不做（不收起菜单和抽屉，不重新挂载页面）
  if (same) return
  if (hash !== ROUTEX.cur) { ROUTEX.prev = ROUTEX.cur; ROUTEX.cur = hash; kbxReset() }
  // 地址变了：收起抽屉和“新建”菜单，重新挂载页面
  openNav(false)
  setMenu(false)
  beginNavigation()
})
