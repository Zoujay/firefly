<script setup lang="ts">
// 流水线列表（静态页的 pagePipelines）：按名称或编号搜索、按触发来源筛选；最近执行过的排在前面，还没执行过的排在最前。
// 数据是流水线服务的 GET /api/pipelines（读出全部）：打开页面时读一次，之后有执行在排队或运行时每 5 秒、否则每 15 秒再读；
// 制品库来源的那一行要显示库名，打开页面时读一次制品库列表（另一个服务，最多等 4 秒；读不到时显示 repositoryId 的前 8 位），
// 之后名单还没读到、或者轮询读到的流水线引用了名单里没有的库时，在那一次轮询里再读一次（见 fetchList）
import { onBeforeUpdate, onMounted, onUpdated, reactive, ref, shallowRef } from 'vue'
import { listAllRepositories, type Repo } from '../api/artifact'
import { SECONDARY_TIMEOUT_MS, attempt } from '../api/http'
import { listAllPipelines, type BuildStatus, type PipelineSummary } from '../api/pipeline'
import ApiTag from '../components/ApiTag.vue'
import Icon from '../components/Icon.vue'
import PageActions from '../components/PageActions.vue'
import PipelineOriginLine from '../components/PipelineOriginLine.vue'
import ServiceErrorView from '../components/ServiceErrorView.vue'
import StChip from '../components/StChip.vue'
import { buildLive } from '../lib/builds'
import { ORIGIN_ICON } from '../lib/constants'
import { fmtDay } from '../lib/format'
import { repoState, type RepoState } from '../lib/repos'
import { focusMemo, focusRestore, type FocusMemo } from '../shell/focusMemo'
import { apiRef, usePage, usePageRefresh, usePageSignal } from '../shell/page'
import { usePoll } from '../shell/poll'
import { setTreeCount } from '../shell/tree'

const { query } = usePage(() => ({
  title: '流水线', nav: 'pipelines', crumbs: [['流水线', '#/pipelines'], ['流水线列表']],
  api: {
    level: 'yes', title: '流水线列表',
    uses: [
      [apiRef('GET', '/api/pipelines?page=&size=100'), '全部流水线（每页 100 条读完）：来源、触发方式、阶段和任务数、最近一次执行；有执行在排队或运行时每 5 秒重新读一次，否则每 15 秒'],
      [apiRef('GET', '/api/artifacts/repositories?page=&size=100', 9998), '制品库来源的流水线显示库名：打开页面时读一次，名单没读到、或者轮询读到的流水线引用了名单里没有的库时再读一次；读不到时显示 repositoryId 的前 8 位'],
    ],
    missing: ['没有搜索和筛选参数：按名称、编号和来源筛选都在浏览器里做，所以要读出全部流水线', 'pipeline_config 表没有时间列，流水线没有创建时间，所以列表里不显示也不能按时间排序', '流水线不能修改或删除'],
  },
}))

// 筛选条件只在这个页面里：链接里的 ?origin= 在打开页面时读一次
const st = reactive({ text: '', origin: (query.value.get('origin') || 'ALL').toUpperCase() })

// 制品库名单（另一个服务，次要的数据）：names 是 id → 名字，pids 是读这份名单时已经有的流水线。
// 这些流水线引用的库不在名单里，说明那个库已经删除了；名单读完之后才出现的流水线（比如别处新建的）引用的库不在名单里时，
// 可能是之后新建的库，重新读到名单之前按“不知道”显示（显示 repositoryId 的前 8 位），不说它已经删除
interface RepoNames {
  names: ReadonlyMap<string, string>
  pids: ReadonlySet<number>
}
// 页面的数据：全部流水线和制品库名单（名单没读到时是 null）
interface ListData {
  pipelines: PipelineSummary[]
  repos: RepoNames | null
}
const repoNames = (repos: readonly Repo[], pipelines: readonly PipelineSummary[]): RepoNames =>
  ({ names: new Map(repos.map((x) => [x.id, x.name])), pids: new Set(pipelines.map((p) => p.id)) })
// 名单说明不了这条流水线引用的库：名单还没读到，或者流水线是名单读完之后才出现的、它的库又不在名单里
const unexplained = (repos: RepoNames | null, p: PipelineSummary): boolean =>
  p.triggerOrigin === 'ARTIFACT' && (!repos || (!repos.names.has(p.originInfo.repositoryId) && !repos.pids.has(p.id)))

// 首屏的数据：流水线读不到时显示“暂时读不到数据”；制品库列表是次要的，读不到时只是不显示库名
const signal = usePageSignal()
const [pr, rr] = await Promise.all([
  attempt(() => listAllPipelines({ signal })),
  attempt(() => listAllRepositories({ signal, timeoutMs: SECONDARY_TIMEOUT_MS })),
])
const loadError = pr.ok ? null : pr.error
// 最近一次读到的数据（轮询读到变化时换掉，到下一次 draw() 才显示出来）
const data = shallowRef<ListData>({ pipelines: pr.ok ? pr.value : [], repos: pr.ok && rr.ok ? repoNames(rr.value, pr.value) : null })
if (pr.ok) setTreeCount('pipelines', pr.value.length)

// 轮询的一次读取：全部流水线；名单说明不了其中某条流水线引用的库时，再读一次制品库列表（次要的数据，最多等 4 秒）。
// 读不到时沿用手上的名单（说明不了的那几条按“不知道”显示），下一次轮询再试；流水线服务读不到时整次读取失败（轮询提示一次）
async function fetchList(s: AbortSignal): Promise<ListData> {
  const pipelines = await listAllPipelines({ signal: s })
  const held = data.value.repos
  if (!pipelines.some((p) => unexplained(held, p))) return { pipelines, repos: held }
  const r = await attempt(() => listAllRepositories({ signal: s, timeoutMs: SECONDARY_TIMEOUT_MS }))
  return { pipelines, repos: r.ok ? repoNames(r.value, pipelines) : held }
}

// 来源筛选按钮；每种来源有几条在打开页面时数一次，之后不变
const origins = ([['ALL', '全部'], ['ARTIFACT', '制品库'], ['GITHUB', 'GitHub'], ['VOLCANO', '旧版']] as const)
  .map(([k, label]) => ({ k, label, n: k === 'ALL' ? data.value.pipelines.length : data.value.pipelines.filter((p) => p.triggerOrigin === k).length }))

interface Row {
  p: PipelineSummary
  lb: { id: number; status: BuildStatus; day: string } | null
  jobs: number
  dj: number
  repo: RepoState
}
// 静态页的 list()：按这一刻的数据和筛选条件算出要显示的行。最近执行过的排在前面（排序键是最近一次执行的编号），
// 还没执行过的按 1e9 + 流水线编号，排在最前；最近一次执行的状态、编号和时间，以及制品库现在怎么样，也在这一刻取下来。
// total 是全部流水线的条数：一条都没有时显示“还没有流水线”，有但筛不出来时显示“没有找到匹配的流水线”
function list(): { rows: Row[]; total: number } {
  const { pipelines: all, repos } = data.value
  const f = st.text.trim().toLowerCase().replace(/^#/, '')
  const key = (p: PipelineSummary): number => p.latestBuild?.id ?? 1e9 + p.id
  const rows = all.filter((p) => (st.origin === 'ALL' || p.triggerOrigin === st.origin) && (!f || p.name.toLowerCase().includes(f) || String(p.id) === f))
    .sort((a, b) => key(b) - key(a))
    .map((p): Row => {
      const lb = p.latestBuild
      return {
        p, lb: lb ? { id: lb.id, status: lb.status, day: fmtDay(lb.createdAt) } : null, jobs: p.jobCount, dj: p.deployJobCount,
        repo: p.triggerOrigin === 'ARTIFACT' && !unexplained(repos, p) ? repoState(repos ? repos.names : null, p.originInfo.repositoryId) : 'unknown',
      }
    })
  return { rows, total: all.length }
}
// 静态页的 draw()：打开页面（mount）、输入搜索词、点来源按钮、清除筛选，以及外壳刷新页面时（轮询读到了变化；watch: () => true、
// update: redraw），按这一刻的数据重算列表，用 innerHTML 重新生成 #pl-list 的内容、重写 #pl-count 的文字；两次 draw() 之间数据变了也不显示。
// draws 数一数重画了几次，模板拿它当这两处的 key，让 Vue 在同样的时机整块重新生成：行里的元素都是新的（运行中标签的脉冲从头开始，
// 选中的文字没了，对话框关上后焦点回不到列表里原来的元素），焦点在列表里时按位置和属性放回去（静态页的 focusMemo / focusRestore）
const snap = shallowRef(list())
const draws = ref(0)
function draw(): void {
  snap.value = list()
  draws.value += 1
}

// 和静态页的 input 事件一样，每输入一个字（包括输入法组字的过程中）都重新筛选，所以不用 v-model
function onSearch(e: Event): void {
  st.text = (e.target as HTMLInputElement).value
  draw()
}
function pickOrigin(k: string): void {
  st.origin = k
  draw()
}
function clearFilters(): void {
  st.text = ''
  st.origin = 'ALL'
  draw()
}

const listBox = ref<HTMLElement | null>(null)
// 下面这些只在读到了、页面也还在（读的时候没有离开）时登记
if (pr.ok && !signal.aborted) {
  onMounted(draw)
  const poll = usePoll<ListData>({
    service: 'pipeline', initial: data.value, fetch: fetchList,
    interval: (d) => (d.pipelines.some((p) => !!p.latestBuild && buildLive(p.latestBuild)) ? 5000 : 15000),
    // 名单是 Map 和 Set，签名里换成数组（JSON.stringify 会把它们写成 {}）：名单读到了、或者说明得了新的流水线时也重画
    sig: (d) => JSON.stringify([d.pipelines, d.repos && [...d.repos.names], d.repos && [...d.repos.pids]]),
    apply: (d) => {
      data.value = d
      setTreeCount('pipelines', d.pipelines.length)
    },
  })
  // 任何一次执行变化都按现在的数据重画列表（静态页的 watch: () => true、update: redraw）；确认重试之后马上重新读
  usePageRefresh({ watch: () => true, update: draw, reload: poll.reload })
  let memo: FocusMemo | null = null
  onBeforeUpdate(() => {
    memo = focusMemo(listBox.value)
  })
  onUpdated(() => {
    focusRestore(listBox.value, memo)
    memo = null
  })
}
</script>

<template>
  <ServiceErrorView v-if="loadError" :error="loadError" nav="pipelines" :crumbs="[['流水线', '#/pipelines'], ['读不到数据']]" />
  <template v-else>
    <PageActions>
      <a class="btn primary" href="#/pipelines/new">
        <Icon name="plus" />
        <span class="lbl-t">新建流水线</span>
      </a>
    </PageActions>
    <header class="ph">
      <div class="ph-eyebrow">流水线</div>
      <h1 class="ph-title">流水线 <ApiTag m="GET" path="/api/pipelines" note="每页 100 条读出全部；搜索和来源筛选在浏览器里做" /></h1>
      <p class="ph-lede">每条流水线由按顺序执行的阶段组成，同一阶段里的任务链并行运行。来自制品库的流水线，每次运行前由你挑选要部署的制品。</p>
    </header>
    <div class="toolbar">
      <label class="inp-wrap">
        <Icon name="search" />
        <input
          class="inp"
          id="pl-q"
          type="search"
          placeholder="按名称或编号搜索"
          aria-label="按名称或编号搜索流水线"
          autocomplete="off"
          :value="st.text"
          @input="onSearch"
        >
      </label>
      <div class="seg" role="group" aria-label="按触发来源筛选">
        <button
          v-for="o in origins"
          :key="o.k"
          type="button"
          :data-origin="o.k"
          :aria-pressed="st.origin === o.k"
          @click="pickOrigin(o.k)"
        >{{ o.label }}<span class="cnt">{{ o.n }}</span></button>
      </div>
      <span :key="'count-' + draws" class="count" id="pl-count">共 {{ snap.rows.length }} 条</span>
    </div>
    <div ref="listBox" id="pl-list">
      <div v-if="!snap.total" :key="'none-' + draws" class="card empty">
        <div class="em-ico">
          <Icon name="pipeline" />
        </div>
        <h3>还没有流水线</h3>
        <p>先新建一条流水线，建好之后就能在这里触发它。</p>
        <div class="row">
          <a class="btn primary" href="#/pipelines/new"><Icon name="plus" />新建流水线</a>
        </div>
      </div>
      <div v-else-if="!snap.rows.length" :key="'empty-' + draws" class="card empty">
        <div class="em-ico">
          <Icon name="search" />
        </div>
        <h3>没有找到匹配的流水线</h3>
        <p>换个关键词，或者清除筛选条件再看看。</p>
        <div class="row">
          <button type="button" class="btn" data-act="clear" @click="clearFilters">清除筛选</button>
          <a class="btn primary" href="#/pipelines/new"><Icon name="plus" />新建流水线</a>
        </div>
      </div>
      <div v-else :key="'list-' + draws" class="list">
        <div v-for="{ p, lb, jobs, dj, repo } in snap.rows" :key="p.id" class="li pl-row" :data-kbd-row="'pl-' + p.id">
          <span :class="'pl-ico o-' + p.triggerOrigin">
            <Icon :name="ORIGIN_ICON[p.triggerOrigin]" />
          </span>
          <div style="min-width:0">
            <div class="li-title">
              <a class="pl-name" :href="`#/builds?pipeline=${p.id}`" data-kbd-open>{{ p.name }}</a>
              <span class="id">#{{ p.id }}</span>
              <span v-if="p.triggerOrigin === 'VOLCANO'" class="pill legacy">旧版来源</span>
              <span class="pill">{{ p.triggerMode === 'AUTOMATIC' ? '自动' : '手动' }}</span>
            </div>
            <div class="li-line">
              <PipelineOriginLine :p="p" :repo="repo" />
            </div>
            <div class="li-line faint">{{ p.stageCount }} 个阶段 · {{ jobs }} 个任务{{ dj ? ` · 其中 ${dj} 个部署任务` : '' }}</div>
          </div>
          <div class="pl-last">
            <template v-if="lb">
              <div class="row" style="gap:8px">
                <StChip :s="lb.status" />
                <a class="id" :href="`#/builds/${lb.id}`">#{{ lb.id }}</a>
              </div>
              <div class="li-line">{{ lb.day }}</div>
            </template>
            <span v-else class="t2" style="font-size:13px">还没有执行过</span>
          </div>
          <div class="pl-acts">
            <a class="btn sm" :href="`#/pipelines/trigger?pipeline=${p.id}`"><Icon name="play" />触发</a>
            <a class="btn sm ghost" :href="`#/builds?pipeline=${p.id}`">执行记录</a>
          </div>
        </div>
      </div>
    </div>
    <p class="help" style="margin-top:16px">流水线创建后不能修改或删除；需要调整时，新建一条就好。</p>
  </template>
</template>
