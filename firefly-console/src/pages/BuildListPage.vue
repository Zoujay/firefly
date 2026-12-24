<script setup lang="ts">
// 执行记录（静态页的 pageBuilds）：按状态和流水线筛选、每页 10 条；点一行（或者按 j / k 选中后按空格）在旁边看这次执行的摘要。
// 链接里的 ?status=、?pipeline=、?page=、?peek= 只在打开页面时读一次，之后的筛选只在页面里，不改地址栏。
// 数据来自流水线服务：这一页的执行和各状态的计数（GET /pipeline-builds）、流水线下拉框（GET /api/pipelines，打开时读一次）、
// 摘要面板（GET /pipeline-builds/{id}）；SNAPSHOT 快照有没有被覆盖另外问制品库服务（见 builds/data.ts）。
// 列表和摘要面板各有一个轮询。筛选、翻页都通过列表的轮询重新读，并中止还没回来的那一次，所以旧的响应不会盖住新的筛选
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, shallowRef } from 'vue'
import { errorText } from '../api/errors'
import { attempt, isNotFound } from '../api/http'
import { listAllPipelines, type BuildDetail, type BuildSummary } from '../api/pipeline'
import ApiTag from '../components/ApiTag.vue'
import Icon from '../components/Icon.vue'
import PageActions from '../components/PageActions.vue'
import Pager from '../components/Pager.vue'
import SelWrap from '../components/SelWrap.vue'
import ServiceErrorView from '../components/ServiceErrorView.vue'
import { buildDurationSec, buildJobsOf, buildLive, currentRecord, runSince } from '../lib/builds'
import { ST_ZH } from '../lib/constants'
import { fmtDay, fmtDur, nowMs } from '../lib/format'
import { recOverdue } from '../lib/rec'
import { toast } from '../services/toast'
import { KBX, kbxVisible } from '../shell/kbx'
import { apiRef, usePage, usePageRefresh, usePageSignal, type ApiAnnotation } from '../shell/page'
import { useOverdueRefresh, usePoll, type Poll } from '../shell/poll'
import BuildPeek from './builds/BuildPeek.vue'
import BuildRowCells from './builds/BuildRowCells.vue'
import { SIZE, STATUSES, createArtifactCache, emptyList, fetchList, fetchPeek, listKey, readLink, type ListData, type ListState } from './builds/data'

// 接口标注（Shift A）：这个页面调用的接口，以及后端还做不到的
const API: ApiAnnotation = {
  level: 'yes', title: '执行记录',
  uses: [
    [apiRef('GET', '/pipeline-builds?pipelineId=&status=&page=&size=10'), '这一页的执行（新的在前）、总数和各状态的计数（statusCounts，不受状态筛选影响）；开始时间和耗时来自 createdAt、startedAt、finishedAt'],
    [apiRef('GET', '/api/pipelines'), '流水线下拉框（打开页面时读一次，按编号从小到大）和顶栏“触发流水线”的链接'],
    [apiRef('GET', '/pipeline-builds/{id}'), '摘要面板：状态、轮次、时间、触发信息、每个阶段和任务这一轮的状态、部署记录'],
    [apiRef('GET', '/api/artifacts/repositories/{repositoryId}/artifacts/{artifactName}', 9998), 'SNAPSHOT 对比：冻结的快照和制品库里现在的那一份比较 sha256 和大小'],
    [apiRef('POST', '/pipeline-builds/{pipelineBuildID}/retry'), '摘要面板里的“重试”和键盘的 r：确认之前先读一次这次执行，只有失败的能重试'],
  ],
  missing: [
    '没有推送：有执行还没结束时列表每 3 秒轮询一次，否则每 15 秒；摘要面板里没结束的执行每 3 秒轮询一次',
    '执行的接口不说 SNAPSHOT 快照有没有被覆盖：这一页和摘要面板里的每个 SNAPSHOT 制品要另外问一次制品库服务（结果留 60 秒）',
    'github_trigger 没有保存 PR 编号，PR 触发的执行只显示“PR → 目标分支”',
    '重试会覆盖上一轮阶段和任务的状态：摘要面板里的阶段进度只有当前这一轮，只有部署记录保留每一轮',
    'v6 之前的旧执行没有开始和结束时间，耗时显示“—”；旧版 VOLCANO 来源的旧执行连触发时间也没有',
  ],
}
const { query } = usePage(() => ({ title: '执行记录', nav: 'builds', crumbs: [['流水线', '#/pipelines'], ['执行记录']], api: API }))

// 筛选状态；peek 是摘要面板里的执行，链接里带 ?peek=<编号> 时一打开就显示它的摘要
const link = readLink(query.value)
const st = reactive<ListState>({ status: link.status, pipeline: link.pipeline, page: link.page, peek: null })
const cache = createArtifactCache()
const signal = usePageSignal()
// 首屏：流水线（下拉框）和这一页的执行一起读，读不到时整页换成“暂时读不到数据”；
// 链接里带着的摘要另外读，读不到时不显示摘要
const want = link.peek
const [r, pr] = await Promise.all([
  attempt(() => Promise.all([listAllPipelines({ signal }), fetchList(st, cache, signal)])),
  want === null ? null : attempt(() => fetchPeek(want, cache, signal)),
])
const loadError = r.ok ? null : r.error
const pipes = r.ok ? r.value[0] : []
// 列表轮询最近一次放进来的数据，以及摘要面板里的执行：只在轮询读到了不一样的数据（随后刷新页面）、打开或收起面板时换
const list = shallowRef<ListData>(r.ok ? r.value[1] : emptyList(listKey(st)))
const peek = shallowRef<BuildDetail | null>(null)
if (pr && pr.ok) {
  st.peek = want
  peek.value = pr.value
} else if (pr && !pr.ok && r.ok && !signal.aborted && pr.error.kind !== 'abort' && !isNotFound(pr.error)) {
  // 没有这次执行（404）时和静态页一样不显示摘要；其他原因（比如服务没有响应）另外说一声
  toast(errorText(pr.error), 'bad')
}

// 流水线下拉框只在打开页面时生成一次（和静态页的流水线列表一样按编号从小到大）：选项和一开始选中的那一项（selected 属性）
// 之后都不变，选中的值由用户改（'^selected' 就是 :selected.attr：写成 selected 属性而不是 DOM 属性，和静态页拼出来的 <option selected> 一样）
const pipeOpts = pipes.slice().sort((a, b) => a.id - b.id)
  .map((p) => ({ id: p.id, name: p.name, attrs: (String(p.id) === st.pipeline ? { '^selected': '' } : {}) as Record<string, string> }))
const pipeSel = ref<HTMLSelectElement | null>(null)

// 顶栏的“触发流水线”跟着流水线筛选走：选了某条流水线就直接去触发它，没选就回到流水线列表挑一条
const trigHref = computed(() => `#/pipelines/trigger${st.pipeline && pipes.some((p) => p.id === Number(st.pipeline)) ? `?pipeline=${encodeURIComponent(st.pipeline)}` : ''}`)

// 列表显示的内容（静态页 draw 里算的）：状态的计数（“全部”是各状态之和）、这一页的执行、总数、页数和页码
const view = computed(() => {
  const d = list.value
  const c = d.page.statusCounts
  const counts: Record<string, number> = { ALL: c.RUNNING + c.PENDING + c.SUCCESS + c.FAILURE, ...c }
  return { counts, items: d.page.items, total: d.page.total, pages: Math.max(1, Math.ceil(d.page.total / SIZE)), page: d.pageNo, drift: new Set(d.drift) }
})

// 摘要面板：内容区够宽时放在列表右边，窄的时候盖在页面上
const peekEl = ref<HTMLElement | null>(null)
const listEl = ref<HTMLElement | null>(null)
const pb = computed(() => (st.peek ? peek.value : null))
// 从关着到打开时滑入；面板已经开着、只是换一次执行时不再播放
const anim = ref(false)
// 面板的 aria-label：一打开过就是那次执行的摘要，收起后也不改回去
const peekLabel = ref(st.peek ? `执行 #${st.peek} 的摘要` : '执行摘要')

// 静态页的 draw()（打开页面，以及外壳刷新页面时：轮询读到了不一样的数据，包括筛选、翻页之后读到的）和 drawPeek()
// 用 innerHTML 重画，换掉的元素连同焦点、悬停、滚动锚点一起没了。Vue 在同样的时机重新生成同样的几块（key），其余的交给数据更新：
// - 分页条和空状态：每次都重新生成（draws 数一数重画了几次）；
// - 行：这一页的执行编号变了时整批重新生成（listKeyShown），行的 aria-label 这时按当时的状态生成，之后状态变了也不改（labels）；
//   编号没变时只重新生成内容变了的那几行的内容（rowKeys）；
// - 摘要面板：内容变了时整个重新生成（peekKey）。
// “内容变了”看的是静态页拼出来的 HTML 里会变的那几项（签名，没结束的耗时按这一刻算）
const draws = ref(0)
const listKeyShown = ref('')
const labels = shallowRef(new Map<number, string>())
const rowKeys = reactive(new Map<number, string>())
const peekKey = ref('')
// 摘要面板里的“SNAPSHOT 已被重新上传”：画面板时按缓存里制品库现在的那一份算好
const peekDrift = ref(false)
// 耗时那一格的文字：没结束的按这一刻算，结束了的是这一轮的用时，没有时间时是“—”
function durText(b: BuildSummary): string {
  if (buildLive(b)) {
    const s = runSince(b)
    return s ? fmtDur((nowMs() - Date.parse(s)) / 1000) : '—'
  }
  const d = buildDurationSec(b)
  return d == null ? '—' : fmtDur(d)
}
// 一行里随数据和时间变的内容（静态页的 rowInner）：状态、轮次、快照是否被覆盖、耗时、开始时间（“今天”“昨天”会变）
const rowSig = (b: BuildSummary, drift: boolean): string => `${b.status} ${b.executionAttempt} ${drift} ${durText(b)} ${fmtDay(b.createdAt)}`
// 摘要面板里随数据和时间变的内容（静态页的 buildPeekHtml）：行里的那几项，加上各阶段的状态、各任务的状态和轮次，
// 以及部署任务这一轮的记录显示出来的字段（阶段、结果、跳过的阶段、实例、错误码、退出码、超时、是否已经超时）
function peekSig(b: BuildDetail, drift: boolean): string {
  const jobs = buildJobsOf(b)
  return `${b.id} ${rowSig(b, drift)} ${JSON.stringify([
    b.stages.map((s) => s.status),
    jobs.map((j) => [j.jobBuildId, j.status, j.executionAttempt]),
    jobs.filter((j) => j.pluginType === 'VOLCANO_DEPLOY').map((j) => currentRecord(b, j))
      .map((x) => (x ? [x.jobBuildId, x.executionAttempt, x.phase, x.result, x.invocationName == null, !x.invocationId, x.instanceId, x.errorCode, x.exitCode, x.timeoutSeconds, recOverdue(x)] : null)),
  ])}`
}
// 要重新生成的这一块（box）里有焦点时，和静态页的 focusMemo / focusRestore 一样，生成之后放回新的同一个元素：
// 面板里按 data-fk，行按 data-bid，行里的链接按 href（新内容里没有就留在 body 上，比如空状态里的“清除筛选”）。
// 先让焦点离开（Vue 逐个移除旧元素，焦点所在的元素没了时浏览器会在半途重新排版）。
// 对话框开着时焦点在对话框里，什么也不做：打开对话框之前的那个元素没了，关上后焦点落在 body 上，和静态页一样
function keepFocus(box: Element | null | undefined): void {
  const ae = document.activeElement
  if (!box || !(ae instanceof HTMLElement) || ae === box || !box.contains(ae)) return
  const sel = ae.dataset.fk ? `[data-fk="${ae.dataset.fk}"]` : ae.dataset.bid ? `.bx-row[data-bid="${ae.dataset.bid}"]` : ae.matches('a[href]') ? `a[href="${ae.getAttribute('href')}"]` : ''
  ae.blur()
  if (!sel) return
  void nextTick(() => {
    const el = box.querySelector<HTMLElement>(sel)
    if (el && document.activeElement === document.body && kbxVisible(el)) el.focus({ preventScroll: true })
  })
}
function draw(): void {
  draws.value += 1
  const { items, drift } = view.value
  if (!items.length) { listKeyShown.value = ''; return }
  const ids = items.map((b) => b.id).join(',')
  if (ids !== listKeyShown.value) {
    keepFocus(listEl.value)
    listKeyShown.value = ids
    labels.value = new Map(items.map((b) => [b.id, `执行 #${b.id}，${b.pipelineName}，${ST_ZH[b.status]}。按空格看摘要，回车打开执行状态`]))
    rowKeys.clear()
    for (const b of items) rowKeys.set(b.id, rowSig(b, drift.has(b.id)))
    return
  }
  for (const b of items) {
    const s = rowSig(b, drift.has(b.id))
    if (rowKeys.get(b.id) === s) continue
    keepFocus(listEl.value?.querySelector(`.bx-row[data-bid="${b.id}"]`))
    rowKeys.set(b.id, s)
  }
}
function drawPeek(): void {
  const b = pb.value
  const drift = b ? cache.drifted(b.artifact) : false
  const s = b ? peekSig(b, drift) : ''
  if (s === peekKey.value) return
  keepFocus(peekEl.value)
  peekKey.value = s
  peekDrift.value = drift
}

// 两个轮询（读到的数据和上一次不一样时放进来，随后外壳刷新页面，见 shell/poll.ts）。读不到首屏数据、或者读的时候已经离开了页面时不登记
let listPoll: Poll<ListData> | null = null
let peekPoll: Poll<BuildDetail | null> | null = null
// 页面在重试之后自己发起的重新读取（列表和摘要面板一起读）还没结束
let reloading = 0
function applyList(d: ListData): void {
  // 只认按现在的筛选条件读到的（筛选一变 reload() 已经中止了之前的请求，这里再防一次）
  if (d.key !== listKey(st)) return
  list.value = d
  // 要看的页超过了最后一页时，停在实际显示的那一页（静态页在 draw 里改 st.page）
  st.page = d.pageNo
  // 面板里的执行已经有了结论、面板不再按时间读：列表里它的状态或轮次变了（比如在别处被重试了）时，马上重新读一次面板
  const p = pb.value
  if (!reloading && p && !buildLive(p) && peekPoll) {
    const it = d.page.items.find((x) => x.id === p.id)
    if (it && (it.status !== p.status || it.executionAttempt !== p.executionAttempt)) void peekPoll.reload()
  }
}
function applyPeek(d: BuildDetail | null): void {
  if (d ? d.id === st.peek : st.peek === null) peek.value = d
}
if (r.ok && !signal.aborted) {
  const lp = usePoll<ListData>({
    service: 'pipeline',
    initial: list.value,
    fetch: (s) => fetchList(st, cache, s),
    // 有执行还没有结论（这一页里，或者按这条流水线算的计数里）时每 3 秒，否则每 15 秒
    interval: (d) => (d.page.items.some(buildLive) || d.page.statusCounts.RUNNING + d.page.statusCounts.PENDING > 0 ? 3000 : 15000),
    apply: applyList,
  })
  const pp = usePoll<BuildDetail | null>({
    service: 'pipeline',
    initial: peek.value,
    fetch: (s) => (st.peek ? fetchPeek(st.peek, cache, s) : Promise.resolve(null)),
    // 面板里的执行还没有结论时每 3 秒，有了结论就不再按时间读
    interval: (d) => (d && buildLive(d) ? 3000 : 0),
    // 签名带上 SNAPSHOT 对比的结果：执行没变、制品被重新上传了时面板也要重画
    sig: (d) => (d ? `${JSON.stringify(d)} ${cache.drifted(d.artifact)}` : ''),
    apply: applyPeek,
  })
  listPoll = lp
  peekPoll = pp
  // 任何一次执行变化都刷新（静态页的 watch: () => true）：轮询读到了不一样的数据、确认重试之后、
  // 摘要面板里的一条部署刚刚超过 timeoutSeconds 时，外壳调用 update（静态页的 update: draw + drawPeek）。
  // 确认重试之后外壳先调用 reload：列表和面板马上一起重新读，重试过的执行立刻显示成运行中，面板回到每 3 秒读一次
  usePageRefresh({
    watch: () => true,
    update: () => { draw(); if (st.peek) drawPeek() },
    reload: async () => {
      reloading += 1
      try {
        await Promise.all([lp.reload(), pp.reload()])
      } finally {
        reloading -= 1
      }
    },
  })
  useOverdueRefresh(() => (pb.value ? pb.value.deployments : []))
  onMounted(mount)
  onBeforeUnmount(unmount)
}

// 筛选和翻页：改筛选条件后马上重新读（中止还没回来的那一次），读到之后外壳刷新页面，列表才换成新的
function setStatus(k: string): void {
  st.status = k
  st.page = 1
  void listPoll?.reload()
}
function goPage(n: number): void {
  st.page = n
  void listPoll?.reload()
  window.scrollTo(0, 0)
}
function clearFilters(): void {
  st.status = 'ALL'
  st.pipeline = ''
  st.page = 1
  if (pipeSel.value) pipeSel.value.value = ''
  void listPoll?.reload()
}
function onPipe(e: Event): void {
  st.pipeline = (e.target as HTMLSelectElement).value
  st.page = 1
  void listPoll?.reload()
}

// 打开、收起摘要面板（静态页的 openPeek、closePeek）。打开前先读这次执行，读到了才打开或换过去（只认最后一次点的）；
// 读不到时提示原因，面板保持原样
const isOverlay = (): boolean => { const h = peekEl.value; return !!h && !h.hidden && getComputedStyle(h).position === 'fixed' }
let peekSeq = 0
// 正在为打开面板读的那一次（peekSeq 的值，0 表示没有）：这时按 Esc 和面板已经开着一样，取消这一次打开
let opening = 0
async function openPeek(id: number): Promise<void> {
  const n = ++peekSeq
  opening = n
  const res = await attempt(() => fetchPeek(id, cache, signal))
  if (opening === n) opening = 0
  if (n !== peekSeq || signal.aborted) return
  if (!res.ok) {
    if (res.error.kind !== 'abort') toast(errorText(res.error), 'bad')
    return
  }
  anim.value = !st.peek
  st.peek = id
  peekLabel.value = `执行 #${id} 的摘要`
  peek.value = res.value
  // 面板的轮询从这次执行重新开始：还在读上一次执行的请求中止掉，它的响应不会落到新的面板里
  if (peekPoll) peekPoll.restart(res.value)
  drawPeek()
  await nextTick()
  // 面板盖在页面上时把焦点放进面板：放在“打开执行状态”上，回车就打开这次执行（和页面上的提示一致），Esc 收起
  if (isOverlay()) { const c = peekEl.value && peekEl.value.querySelector<HTMLElement>('[data-fk="open"]'); if (c) c.focus({ preventScroll: true }) }
}
function closePeek(restore = true): void {
  // 还在读的打开不再算数
  peekSeq += 1
  opening = 0
  const id = st.peek
  st.peek = null
  peek.value = null
  if (peekPoll) peekPoll.restart(null)
  drawPeek()
  if (restore && id) { const row = listEl.value && listEl.value.querySelector<HTMLElement>(`.bx-row[data-bid="${id}"]`); if (row) row.focus({ preventScroll: true }) }
}
const togglePeek = (id: number): void => { if (st.peek === id) closePeek(false); else void openPeek(id) }

// 点一行（不是行里的链接或按钮）：打开或收起这一行的摘要
function onRowClick(e: MouseEvent, id: number): void {
  if (e.target instanceof Element && e.target.closest('a,button')) return
  togglePeek(id)
}
// 焦点在行上时：空格打开或收起摘要，回车打开执行状态
function onRowKey(e: KeyboardEvent, id: number): void {
  if (e.target !== e.currentTarget || e.metaKey || e.ctrlKey || e.altKey) return
  if (e.key === ' ') { e.preventDefault(); togglePeek(id) }
  else if (e.key === 'Enter') { e.preventDefault(); location.hash = `#/builds/${id}` }
}
// 面板打开时，用 Tab 把焦点移到别的行，面板跟着换（鼠标点击交给上面的 click 处理，免得先打开又被收起）
function onRowFocus(e: FocusEvent, id: number): void {
  const t = e.target
  if (t !== e.currentTarget || !(t instanceof HTMLElement)) return
  if (st.peek && t.matches(':focus-visible') && id !== st.peek) void openPeek(id)
}

let mo: MutationObserver | null = null
// Esc 收起面板（还在为打开面板读数据时，取消这一次打开）；在捕获阶段先看一眼：菜单、抽屉、对话框开着，或者正在输入框里时，让给它们自己处理
function onKey(e: KeyboardEvent): void {
  // 摘要面板盖在页面上（有遮罩）时像对话框一样：Tab 只在面板里循环，不会跑到遮罩后面的控件上
  if (e.key === 'Tab' && st.peek && isOverlay() && !document.querySelector('dialog[open]')) {
    const host = peekEl.value as HTMLElement
    const fs = Array.from(host.querySelectorAll<HTMLElement>('a[href],button:not([disabled]),[tabindex]:not([tabindex="-1"])')).filter(kbxVisible)
    if (!fs.length) return
    const first = fs[0], last = fs[fs.length - 1], ae = document.activeElement
    if (!host.contains(ae)) { e.preventDefault(); (e.shiftKey ? last : first).focus() }
    else if (!e.shiftKey && ae === last) { e.preventDefault(); first.focus() }
    else if (e.shiftKey && ae === first) { e.preventDefault(); last.focus() }
    return
  }
  // 焦点在面板里的链接上时，空格和行上一样是“收起摘要”（链接本身不用空格）
  if (e.key === ' ' && st.peek && isOverlay() && e.target instanceof Element && e.target.matches('#bx-peek a[href]')) { e.preventDefault(); closePeek(); return }
  if (e.key !== 'Escape' || (!st.peek && !opening)) return
  const t = e.target
  // g 组合键还在等第二个键时，这一下 Esc 先交给外壳取消它
  if (KBX.g || document.querySelector('dialog[open]') || document.body.classList.contains('nav-open') || document.querySelector('#new-menu.open')) return
  if (t instanceof Element && t.closest('input,textarea,select,[contenteditable="true"]')) return
  closePeek()
  // 这一下 Esc 只收起面板；j / k 选中的行留着，再按一次 Esc 才取消
  e.stopPropagation()
}

function mount(): void {
  // 静态页的 mount() 先画一遍：列表（行的 aria-label 这时生成）和链接里带着的摘要
  draw()
  if (st.peek) drawPeek()
  // 面板打开时，j / k 把选中框移到别的行，面板跟着换。选中框由外壳的键盘处理加在行上（类名或属性），
  // 这里只认“选中的行变了”：外壳把选中框重新加回同一行时不算，免得盖掉鼠标刚点开的那一次
  const own = new Set(['li', 'clickable', 'bx-row', 'bx-on'])
  const marked = (el: Element): boolean => [...el.classList].some((c) => !own.has(c)) || el.getAttribute('aria-selected') === 'true' || el.getAttribute('aria-current') === 'true' || [...el.attributes].some((a) => a.name.startsWith('data-kbd') && a.name !== 'data-kbd-row' && a.name !== 'data-kbd-peek')
  let lastSel: number | null = null
  const box = listEl.value as HTMLElement
  mo = new MutationObserver(() => {
    const sel = Array.from(box.querySelectorAll<HTMLElement>('.bx-row')).find(marked)
    const bid = sel ? Number(sel.dataset.bid) : null
    if (bid === lastSel) return
    lastSel = bid
    if (st.peek && bid && bid !== st.peek) void openPeek(bid)
  })
  mo.observe(box, { subtree: true, attributes: true })
  document.addEventListener('keydown', onKey, true)
}
function unmount(): void {
  if (mo) mo.disconnect()
  document.removeEventListener('keydown', onKey, true)
}
</script>

<template>
  <template v-if="!loadError">
    <PageActions>
      <a class="btn primary" data-trig :href="trigHref">
        <Icon name="play" />
        <span class="lbl-t">触发流水线</span>
      </a>
    </PageActions>
    <header class="ph">
      <div class="ph-eyebrow">流水线</div>
      <h1 class="ph-title">执行记录 <ApiTag m="GET" path="/pipeline-builds" /></h1>
      <p class="ph-lede">每触发一次就会多一条执行。失败的执行可以原地重试，编号保持不变，轮次加一。</p>
    </header>
    <div class="toolbar">
      <div class="seg" role="group" aria-label="按状态筛选">
        <button
          v-for="[k, v] in STATUSES"
          :key="k"
          type="button"
          :data-status="k"
          :aria-pressed="st.status === k"
          @click="setStatus(k)"
        >{{ v }}<span class="cnt">{{ view.counts[k] }}</span></button>
      </div>
      <SelWrap>
        <select id="b-pipe" ref="pipeSel" class="sel" aria-label="按流水线筛选" @change="onPipe">
          <option value="">全部流水线</option>
          <option v-for="o in pipeOpts" :key="o.id" :value="o.id" v-bind="o.attrs">{{ o.name }}</option>
        </select>
      </SelWrap>
      <span class="count" id="b-count">共 {{ view.total }} 次</span>
      <ApiTag m="GET" path="/pipeline-builds?pipelineId=&status=&page=&size=10" note="statusCounts 是各状态的计数（不受状态筛选影响）；开始时间和耗时来自 createdAt、startedAt、finishedAt" />
    </div>
    <div :class="['bx-wrap', { 'bx-peeking': !!pb }]" id="bx-wrap">
      <div class="bx-col">
        <div ref="listEl" id="b-list">
          <div v-if="!view.items.length" :key="'empty-' + draws" class="card empty">
            <div class="em-ico">
              <Icon name="history" />
            </div>
            <h3>这里还没有执行</h3>
            <p>换一个状态或流水线看看，或者现在就触发一次。</p>
            <div class="row">
              <button type="button" class="btn" data-act="clear" @click="clearFilters">清除筛选</button>
              <a class="btn primary" :href="`#/pipelines/trigger${st.pipeline ? '?pipeline=' + st.pipeline : ''}`"><Icon name="play" />触发流水线</a>
            </div>
          </div>
          <div v-else :key="listKeyShown" class="list bx-list">
            <div class="bx-head" aria-hidden="true">
              <span>状态</span>
              <span>执行与轮次</span>
              <span>触发与制品</span>
              <span class="bx-when">开始 · 耗时</span>
            </div>
            <div
              v-for="b in view.items"
              :key="b.id"
              :class="['li clickable bx-row', { 'bx-on': st.peek === b.id }]"
              :data-bid="b.id"
              :data-kbd-row="'b-' + b.id"
              data-kbd-peek
              tabindex="0"
              :aria-label="labels.get(b.id)"
              @click="onRowClick($event, b.id)"
              @keydown="onRowKey($event, b.id)"
              @focusin="onRowFocus($event, b.id)"
            >
              <BuildRowCells :key="rowKeys.get(b.id)" :b="b" :drift="view.drift.has(b.id)" />
            </div>
          </div>
        </div>
        <div id="b-pager">
          <Pager
            v-if="view.items.length"
            :key="'pager-' + draws"
            :page="view.page"
            :pages="view.pages"
            :total="view.total"
            :size="SIZE"
            @go="goPage"
          />
        </div>
        <p class="help bx-hint" :hidden="!view.items.length">点一行（或者按 j / k 选中后按空格）在旁边看这次执行的摘要，再点一次或按 Esc 收起；摘要开着时按 j / k 换一行，回车打开完整的执行状态。</p>
      </div>
      <aside ref="peekEl" :class="['bx-peek', { 'bx-anim': anim }]" id="bx-peek" :hidden="!pb" :aria-label="peekLabel">
        <BuildPeek v-if="pb" :key="peekKey" :b="pb" :drift="peekDrift" @close="closePeek()" />
      </aside>
    </div>
    <div :class="['bx-scrim', { 'bx-anim': anim }]" id="bx-scrim" :hidden="!pb" @click="closePeek()"></div>
  </template>
  <ServiceErrorView v-else :error="loadError" nav="builds" :crumbs="[['流水线', '#/pipelines'], ['执行记录']]" />
</template>
