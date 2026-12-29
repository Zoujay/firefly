<script setup lang="ts">
// 制品库列表（静态页的 pageRepos）：每个库一张卡片，按创建时间从新到旧；下面是三种类型分别接受什么文件。
// 打开页面时读出全部制品库和每个库的制品数（只取一条：total 和最近上传的那一个），再从流水线服务的流水线列表里找出引用每个库的流水线
// （流水线服务是次要的数据源，最多等 4 秒，读不到时卡片上说明流水线服务没有响应）。
// 这一页没有 watch：卡片、数量和类型卡片是静态页 draw() 画的，只在页面出现和删除制品库之后按页面读到的数据重画，
// 之间别处新建的库、新上传的制品不显示，下次打开页面才看得到
import { onMounted, shallowRef } from 'vue'
import { deleteRepository, listAllRepositories, listArtifacts, type Artifact, type Repo, type RepoType } from '../api/artifact'
import { errorText } from '../api/errors'
import { ApiError, attempt, isNotFound, SECONDARY_TIMEOUT_MS } from '../api/http'
import { listAllPipelines, type PipelineSummary } from '../api/pipeline'
import ApiTag from '../components/ApiTag.vue'
import Icon from '../components/Icon.vue'
import NoApiTag from '../components/NoApiTag.vue'
import PageActions from '../components/PageActions.vue'
import ServiceErrorView from '../components/ServiceErrorView.vue'
import { esc } from '../lib/esc'
import { pipesFor } from '../lib/repos'
import { markRedrawnUnderModal } from '../services/modal'
import { toast } from '../services/toast'
import { apiRef, usePage, usePageSignal } from '../shell/page'
import { refreshTreeCounts, renderTree, setTreeCount } from '../shell/tree'
import RepoCard from './repositories/RepoCard.vue'
import TypeRuleCard from './repositories/TypeRuleCard.vue'
import { afterModalClose, confirmRepoDelete, explainRepoUndeletable } from './repositories/dialogs'

usePage(() => ({
  title: '制品库', nav: 'repositories', crumbs: [['制品库', '#/repositories'], ['制品库列表']],
  api: {
    level: 'yes', title: '制品库列表',
    uses: [
      [apiRef('GET', '/api/artifacts/repositories?page=&size=', 9998), '名称、类型、描述、bucket、状态、创建时间；每页 100 个，读出全部'],
      [apiRef('GET', '/api/artifacts/repositories/{id}/artifacts?size=1', 9998), '每行再读一次 total，得到制品数和最近上传；删除前也用它检查是不是空库'],
      [apiRef('DELETE', '/api/artifacts/repositories/{id}', 9998), '部分支持：只能删除空库，成功返回 204 无响应体，否则 409 ARTIFACT_REPOSITORY_NOT_EMPTY'],
      [apiRef('GET', '/api/pipelines?page=&size='), '每个库被哪些流水线引用：制品库来源、originInfo.repositoryId 是这个库的流水线'],
    ],
    missing: ['没有搜索、筛选和排序，顺序固定为创建时间倒序', '列表项里没有制品数、总大小和最近上传时间', '流水线列表不能按制品库筛选：要读出全部流水线，再按 originInfo.repositoryId 分到各个库', '没有接口说明三种类型的规则，只能写死在页面上', '没有 totalPages，要用 ceil(total/size) 计算', '删除时不检查哪些流水线还在引用它'],
  },
}))

const TYPES: RepoType[] = ['JAVA', 'GOLANG', 'PYTHON']
// 一个库，和读到的制品数 n、最近上传的那个制品 last
interface Row {
  r: Repo
  n: number
  last?: Artifact
}

const signal = usePageSignal()
// 一个库的制品数：只取一条，看 total。库在两次读取之间被删除了（404）时是 null，这个库不显示
async function countOf(r: Repo): Promise<Row | null> {
  try {
    const p = await listArtifacts(r.id, { size: 1 }, { signal })
    return { r, n: p.total, last: p.items[0] }
  } catch (e) {
    if (e instanceof ApiError && isNotFound(e, 'ARTIFACT_REPOSITORY_NOT_FOUND')) return null
    throw e
  }
}
async function load(): Promise<{ rows: Row[]; pipelines: PipelineSummary[] | null }> {
  // 流水线服务是次要的：和制品库服务同时开始读，最多等 4 秒，读不到只影响卡片上的“流水线”和删除确认里的那一行
  const pipelinesP = attempt(() => listAllPipelines({ signal, timeoutMs: SECONDARY_TIMEOUT_MS }))
  const repos = await listAllRepositories({ signal })
  const rows = (await Promise.all(repos.map(countOf))).filter((x): x is Row => x !== null)
  const pl = await pipelinesP
  return { rows, pipelines: pl.ok ? pl.value : null }
}
const res = await attempt(load)
const loadError = res.ok ? null : res.error
// 页面手里的数据（接口的顺序：按创建先后倒序）：删除之后从 rows 里去掉那个库，再按它重画
const rows: Row[] = res.ok ? res.value.rows : []
const pipelines = res.ok ? res.value.pipelines : null
// 引用这个库的流水线；流水线服务没有响应时是 null
const pipesOf = (x: Row) => (pipelines ? pipesFor(pipelines, x.r.id) : null)

// 静态页的 draw()：按这一刻的数据算出库的数量、每张卡片（card(r) 里的制品数、最近上传的制品、引用它的流水线）
// 和每种类型在用的库
function draw() {
  return {
    count: rows.length,
    cards: rows.map((x) => ({ r: x.r, n: x.n, last: x.last, pipes: pipesOf(x) })),
    types: TYPES.map((t) => ({ t, used: rows.filter((x) => x.r.type === t).map((x) => x.r) })),
  }
}
// 骨架期间在页面外生成 DOM 时先算一次；静态页在 mount() 里画，所以页面出现的那一刻再画一次（“今天 10:20”这类时间按那一刻算）
const view = shallowRef(draw())
if (res.ok && !signal.aborted) {
  setTreeCount('repositories', rows.length)
  onMounted(() => { view.value = draw() })
}

// 去掉一个库（删除成功，或者发现它已经被删除了）：静态页 splice 之后重画导航树、卡片和类型卡片
function drop(row: Row) {
  const i = rows.indexOf(row)
  // 已经去掉了（比如同一个确认被触发了两次）就什么也不做，绝不能按 -1 删掉别的库
  if (i < 0) return
  rows.splice(i, 1)
  void refreshTreeCounts()
  renderTree()
  // 对话框还开着时静态页整个重写了卡片和类型卡片：打开对话框前焦点所在的元素没了，关上后焦点回不到那里
  markRedrawnUnderModal('#rp-grid')
  markRedrawnUnderModal('#rp-types')
  view.value = draw()
}

// 确认之后（确认按钮转着圈）发出 DELETE：成功就去掉这张卡片；库已经不在了也去掉；库里有了制品（在点“删除”之后有人上传了）
// 就等确认对话框关上，按刚读到的制品数说明为什么不能删；其他错误只提示，卡片留着
async function remove(row: Row): Promise<void> {
  const d = await attempt(() => deleteRepository(row.r.id))
  if (d.ok) {
    drop(row)
    toast(`已删除制品库 ${esc(row.r.name)}`)
    return
  }
  const e = d.error
  if (isNotFound(e, 'ARTIFACT_REPOSITORY_NOT_FOUND')) {
    drop(row)
    toast('这个制品库已经被删除了。', 'info')
    return
  }
  if (e.code === 'ARTIFACT_REPOSITORY_NOT_EMPTY') {
    const p = await attempt(() => listArtifacts(row.r.id, { size: 1 }))
    if (p.ok && p.value.total > 0) {
      const n = p.value.total
      afterModalClose(() => { if (!signal.aborted) explainRepoUndeletable(row.r, n) })
      return
    }
  }
  toast(errorText(e), 'bad')
}

// “删除”和“不能删除”（静态页的 [data-del]、[data-why]）：点的时候先读一次这个库的制品数（只取一条，看 total），
// 大于 0 只说明为什么不能删，是 0 才打开输入名字的确认。“不能删除”读不到时按卡片上的数说明（制品不能删除，这个库一直不能删）。
// 读的时候再点不再响应
let checking = false
async function onCheck(id: string, why: boolean) {
  const row = rows.find((x) => x.r.id === id)
  if (!row || checking) return
  checking = true
  const p = await attempt(() => listArtifacts(id, { size: 1 }, { signal }))
  checking = false
  // 读的时候离开了页面
  if (signal.aborted) return
  if (!p.ok) {
    if (why) explainRepoUndeletable(row.r, row.n)
    else if (isNotFound(p.error, 'ARTIFACT_REPOSITORY_NOT_FOUND')) {
      drop(row)
      toast('这个制品库已经被删除了。', 'info')
    } else toast(errorText(p.error), 'bad')
    return
  }
  if (p.value.total > 0) explainRepoUndeletable(row.r, p.value.total)
  else confirmRepoDelete(row.r, pipesOf(row), () => remove(row))
}
</script>

<template>
  <ServiceErrorView v-if="loadError" :error="loadError" nav="repositories" :crumbs="[['制品库', '#/repositories'], ['读不到数据']]" />
  <template v-else>
    <PageActions>
      <a class="btn primary" href="#/repositories/new">
        <Icon name="plus" />
        <span class="lbl-t">新建制品库</span>
      </a>
    </PageActions>
    <header class="ph">
      <div class="ph-eyebrow">制品库</div>
      <h1 class="ph-title">制品库 <ApiTag m="GET" path="/api/artifacts/repositories" :svc="9998" /></h1>
      <p class="ph-lede">制品库把构建产物存进火山引擎 TOS。每个库只接受一种类型的文件，对象按 <span class="mono nowrap">bucket/库名/制品名</span> 存放。</p>
    </header>
    <div class="toolbar">
      <span class="t2" id="rp-count" style="font-size:13px">共 {{ view.count }} 个，按创建时间从新到旧</span>
      <span class="spacer"></span>
      <NoApiTag tip="列表接口没有搜索、筛选和排序参数，顺序固定为创建时间倒序" label="无搜索和排序" />
    </div>
    <div class="repo-grid" id="rp-grid">
      <template v-if="view.count">
        <RepoCard v-for="c in view.cards" :key="c.r.id" v-bind="c" @why="onCheck($event, true)" @del="onCheck($event, false)" />
      </template>
      <div v-else class="card empty" style="grid-column:1/-1">
        <div class="em-ico">
          <Icon name="repo" />
        </div>
        <h3>还没有制品库</h3>
        <p>先建一个制品库，再把构建产物传上来。</p>
        <div class="row">
          <a class="btn primary" href="#/repositories/new"><Icon name="plus" />新建制品库</a>
        </div>
      </div>
    </div>
    <p class="help" style="margin-top:18px">制品不能删除，所以只有从来没有上传过的空库才能删除；删除只去掉索引，不会动 bucket 里的对象。</p>
    <section class="sec">
      <div class="sec-head">
        <h2 class="sec-title">三种类型分别接受什么 <NoApiTag tip="没有接口说明各类型的规则；这些规则按 ArtifactNaming 写死在页面上" /></h2>
        <span class="sec-sub">类型在新建时选定，之后不能修改。制品名由文件名和版本推导：上传名-版本[.扩展名]。</span>
      </div>
      <div class="rx-types" id="rp-types">
        <TypeRuleCard v-for="x in view.types" :key="x.t" v-bind="x" />
      </div>
      <p class="help" style="margin-top:12px">三种类型都先检查版本和文件名：只能用字母、数字、点、下划线和短横线，以字母或数字开头，不能有连续两个点（<code>..</code>）；版本里提到 snapshot 就必须以大写的 <span class="nobr">-SNAPSHOT</span> 结尾。不合规则是 ARTIFACT_NAME_INVALID，扩展名不对是 ARTIFACT_FILE_TYPE_NOT_ALLOWED，这两类检查都在读请求体之前返回；GOLANG 的 ELF 检查要先读文件的前 4 个字节，同样在写入 TOS 之前拒绝。</p>
    </section>
  </template>
</template>
