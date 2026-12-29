<script setup lang="ts">
// 执行记录（静态页的 pageBuilds）：按状态和流水线筛选、每页 10 条；点一行（或者按 j / k 选中后按空格）在旁边看这次执行的摘要。
// 链接里的 ?status=、?pipeline=、?page=、?peek= 只在打开页面时读一次，之后的筛选只在页面里，不改地址栏
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import Icon from '../components/Icon.vue'
import NoApiTag from '../components/NoApiTag.vue'
import PageActions from '../components/PageActions.vue'
import Pager from '../components/Pager.vue'
import SelWrap from '../components/SelWrap.vue'
import { fmtDur } from '../lib/format'
import { ST_ZH } from '../mock/constants'
import { PIPELINES } from '../mock/data'
import { buildById, buildLive, pipelineById, snapshotDrift, sortedBuilds } from '../mock/derived'
import { recOverdue } from '../mock/rec'
import { buildDuration } from '../mock/trigger'
import type { Build } from '../mock/types'
import { KBX, kbxVisible } from '../shell/kbx'
import { apiRef, usePage, usePageRefresh } from '../shell/page'
import BuildPeek from './builds/BuildPeek.vue'
import BuildRowCells from './builds/BuildRowCells.vue'

const { query } = usePage(() => ({
  title: '执行记录', nav: 'builds', crumbs: [['流水线', '#/pipelines'], ['执行记录']],
  api: { level: 'no', title: '执行记录', uses: [[apiRef('POST', '/manual_trigger/pipeline'), '只返回新执行的编号，控制台只能自己记下来'], [apiRef('GET', '/pipeline-builds/{id}/deployments'), '摘要面板里部署任务的阶段、结果和错误码，只限含部署任务的执行']], missing: ['没有列出执行的接口，IPipelineBuildDao 也没有列表查询', 'pipeline_build 表没有时间列，只有 id、pipeline_id、pipeline_status、execution_attempt', '摘要面板里的阶段进度读不到：没有接口返回 stage_build 和 job_build 的状态', '触发时间和制品快照在 artifact_trigger 里，GitHub 的分支和提交在 github_trigger 里，都没有接口', '可以新增 GET /pipelines/{pipelineId}/builds，返回编号、状态、executionAttempt、触发时间和制品'] },
}))

// peek：摘要面板里的执行；链接里带 ?peek=<编号> 时一打开就显示它的摘要
const q = query.value
const SIZE = 10
const st = reactive<{ status: string; pipeline: string; page: number; peek: number | null }>({
  status: (q.get('status') || 'ALL').toUpperCase(), pipeline: q.get('pipeline') || '', page: Math.max(1, Number(q.get('page')) || 1), peek: buildById(q.get('peek')) ? Number(q.get('peek')) : null,
})
const statuses = [['ALL', '全部'], ['RUNNING', '运行中'], ['FAILURE', '失败'], ['SUCCESS', '成功'], ['PENDING', '等待']] as const
// 流水线下拉框只在打开页面时生成一次：选项和一开始选中的那一项（selected 属性）之后都不变，选中的值由用户改
// （'^selected' 就是 :selected.attr：写成 selected 属性而不是 DOM 属性，和静态页拼出来的 <option selected> 一样）
const pipeOpts = PIPELINES.map((p) => ({ id: p.id, name: p.name, attrs: (String(p.id) === st.pipeline ? { '^selected': '' } : {}) as Record<string, string> }))
const pipeSel = ref<HTMLSelectElement | null>(null)

// 顶栏的“触发流水线”跟着流水线筛选走：选了某条流水线就直接去触发它，没选就回到流水线列表挑一条
const trigHref = computed(() => `#/pipelines/trigger${st.pipeline && pipelineById(st.pipeline) ? `?pipeline=${encodeURIComponent(st.pipeline)}` : ''}`)

// 列表跟着筛选条件和模拟执行变化（静态页 draw 里算的）：状态的计数、筛出来的执行、页数和这一页的行
const view = computed(() => {
  const base = sortedBuilds().filter((b) => !st.pipeline || String(b.pipelineId) === st.pipeline)
  const counts: Record<string, number> = {}
  for (const [k] of statuses) counts[k] = k === 'ALL' ? base.length : base.filter((x) => x.status === k).length
  const items = base.filter((b) => st.status === 'ALL' || b.status === st.status)
  const pages = Math.max(1, Math.ceil(items.length / SIZE))
  const page = Math.min(st.page, pages)
  return { counts, items, pages, page, slice: items.slice((page - 1) * SIZE, page * SIZE) }
})
// 列表变短时页码跟着收回到最后一页，之后列表再变长也停在那里（静态页在 draw 里改 st.page）
watch(() => view.value.page, (n) => { st.page = n }, { immediate: true })

// 摘要面板：内容区够宽时放在列表右边，窄的时候盖在页面上
const peekEl = ref<HTMLElement | null>(null)
const listEl = ref<HTMLElement | null>(null)
const pb = computed(() => (st.peek ? buildById(st.peek) : undefined))
// 从关着到打开时滑入；面板已经开着、只是换一次执行时不再播放
const anim = ref(false)
// 面板的 aria-label：一打开过就是那次执行的摘要，收起后也不改回去
const peekLabel = ref(st.peek ? `执行 #${st.peek} 的摘要` : '执行摘要')

// 静态页的 draw()（打开页面、点状态、换流水线、翻页、清除筛选，以及外壳刷新页面时）和 drawPeek() 用 innerHTML 重画，
// 换掉的元素连同焦点、悬停、滚动锚点一起没了。Vue 在同样的时机重新生成同样的几块（key），其余的交给数据更新：
// - 分页条和空状态：每次都重新生成（draws 数一数重画了几次）；
// - 行：这一页的执行编号变了时整批重新生成（listKey），行的 aria-label 这时按当时的状态生成，之后状态变了也不改（labels）；
//   编号没变时只重新生成内容变了的那几行的内容（rowKeys）；
// - 摘要面板：内容变了时整个重新生成（peekKey）。
// “内容变了”看的是静态页拼出来的 HTML 里会变的那几项（签名，运行中的耗时按这一刻算）
const draws = ref(0)
const listKey = ref('')
const labels = shallowRef(new Map<number, string>())
const rowKeys = reactive(new Map<number, string>())
const peekKey = ref('')
// 一行里随数据和时间变的内容（静态页的 rowInner）：状态、轮次、快照是否被覆盖、耗时
const rowSig = (b: Build): string => `${b.status} ${b.executionAttempt} ${!!snapshotDrift(b)} ${buildLive(b) ? buildDuration(b) : fmtDur(b.durationSec ?? 0)}`
// 摘要面板里随数据和时间变的内容（静态页的 buildPeekHtml）：行里的那几项，加上各任务的状态，
// 以及这一轮各条部署记录显示出来的字段（阶段、结果、跳过的阶段、实例、错误码、退出码、是否已经超时）
const peekSig = (b: Build): string => `${b.id} ${rowSig(b)} ${JSON.stringify([
  Object.values(b.jobs).map((j) => j.status),
  b.deployments.filter((r) => r.executionAttempt === b.jobs[r.jobName].executionAttempt)
    .map((r) => [r.phase, r.result, r.invocationName == null, !r.invocationId, r.instanceId, r.errorCode, r.exitCode, recOverdue(b, r)]),
])}`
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
  const { items, slice } = view.value
  if (!items.length) { listKey.value = ''; return }
  const ids = slice.map((b) => b.id).join(',')
  if (ids !== listKey.value) {
    keepFocus(listEl.value)
    listKey.value = ids
    labels.value = new Map(slice.map((b) => [b.id, `执行 #${b.id}，${pipelineById(b.pipelineId)?.name}，${ST_ZH[b.status]}。按空格看摘要，回车打开执行状态`]))
    rowKeys.clear()
    for (const b of slice) rowKeys.set(b.id, rowSig(b))
    return
  }
  for (const b of slice) {
    const s = rowSig(b)
    if (rowKeys.get(b.id) === s) continue
    keepFocus(listEl.value?.querySelector(`.bx-row[data-bid="${b.id}"]`))
    rowKeys.set(b.id, s)
  }
}
function drawPeek(): void {
  const s = pb.value ? peekSig(pb.value) : ''
  if (s === peekKey.value) return
  keepFocus(peekEl.value)
  peekKey.value = s
}
// 任何一次执行变化都刷新（静态页的 watch: () => true）：模拟执行每走一步、确认重试之后、部署刚刚超过 timeoutSeconds 时，
// 外壳调用 update（静态页的 update: draw + drawPeek）
usePageRefresh({ watch: () => true, update: () => { draw(); if (st.peek) drawPeek() } })

function setStatus(k: string): void {
  st.status = k
  st.page = 1
  draw()
}
function goPage(n: number): void {
  st.page = n
  draw()
  window.scrollTo(0, 0)
}
function clearFilters(): void {
  st.status = 'ALL'
  st.pipeline = ''
  st.page = 1
  if (pipeSel.value) pipeSel.value.value = ''
  draw()
}
function onPipe(e: Event): void {
  st.pipeline = (e.target as HTMLSelectElement).value
  st.page = 1
  draw()
}

// 打开、收起摘要面板（静态页的 openPeek、closePeek）
const isOverlay = (): boolean => { const h = peekEl.value; return !!h && !h.hidden && getComputedStyle(h).position === 'fixed' }
async function openPeek(id: number): Promise<void> {
  anim.value = !st.peek
  st.peek = id
  peekLabel.value = `执行 #${id} 的摘要`
  drawPeek()
  await nextTick()
  // 面板盖在页面上时把焦点放进面板：放在“打开执行状态”上，回车就打开这次执行（和页面上的提示一致），Esc 收起
  if (isOverlay()) { const c = peekEl.value && peekEl.value.querySelector<HTMLElement>('[data-fk="open"]'); if (c) c.focus({ preventScroll: true }) }
}
function closePeek(restore = true): void {
  const id = st.peek
  st.peek = null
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
// Esc 收起面板；在捕获阶段先看一眼：菜单、抽屉、对话框开着，或者正在输入框里时，让给它们自己处理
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
  if (e.key !== 'Escape' || !st.peek) return
  const t = e.target
  // g 组合键还在等第二个键时，这一下 Esc 先交给外壳取消它
  if (KBX.g || document.querySelector('dialog[open]') || document.body.classList.contains('nav-open') || document.querySelector('#new-menu.open')) return
  if (t instanceof Element && t.closest('input,textarea,select,[contenteditable="true"]')) return
  closePeek()
  // 这一下 Esc 只收起面板；j / k 选中的行留着，再按一次 Esc 才取消
  e.stopPropagation()
}

onMounted(() => {
  // 静态页的 mount() 先画一遍：行的 aria-label 按这一刻的状态生成（骨架那 160 毫秒里执行的状态可能已经变了）
  draw()
  if (st.peek) drawPeek()
  // 面板打开时，j / k 把选中框移到别的行，面板跟着换。选中框由外壳的键盘处理加在行上（类名或属性），
  // 这里只认“选中的行变了”：外壳把选中框重新加回同一行时不算，免得盖掉鼠标刚点开的那一次
  const own = new Set(['li', 'clickable', 'bx-row', 'bx-on'])
  const marked = (el: Element): boolean => [...el.classList].some((c) => !own.has(c)) || el.getAttribute('aria-selected') === 'true' || el.getAttribute('aria-current') === 'true' || [...el.attributes].some((a) => a.name.startsWith('data-kbd') && a.name !== 'data-kbd-row' && a.name !== 'data-kbd-peek')
  let lastSel: number | null = null
  const list = listEl.value as HTMLElement
  mo = new MutationObserver(() => {
    const sel = Array.from(list.querySelectorAll<HTMLElement>('.bx-row')).find(marked)
    const bid = sel ? Number(sel.dataset.bid) : null
    if (bid === lastSel) return
    lastSel = bid
    if (st.peek && bid && bid !== st.peek) void openPeek(bid)
  })
  mo.observe(list, { subtree: true, attributes: true })
  document.addEventListener('keydown', onKey, true)
})
onBeforeUnmount(() => {
  if (mo) mo.disconnect()
  document.removeEventListener('keydown', onKey, true)
})
</script>

<template>
  <PageActions>
    <a class="btn primary" data-trig :href="trigHref">
      <Icon name="play" />
      <span class="lbl-t">触发流水线</span>
    </a>
  </PageActions>
  <header class="ph">
    <div class="ph-eyebrow">流水线</div>
    <h1 class="ph-title">执行记录 <NoApiTag tip="没有列出执行的接口，pipeline_build 也没有时间列" /></h1>
    <p class="ph-lede">每触发一次就会多一条执行。失败的执行可以原地重试，编号保持不变，轮次加一。</p>
  </header>
  <div class="toolbar">
    <div class="seg" role="group" aria-label="按状态筛选">
      <button
        v-for="[k, v] in statuses"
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
    <span class="count" id="b-count">共 {{ view.items.length }} 次</span>
    <NoApiTag tip="pipeline_build 表没有时间列；触发时间只存在 artifact_trigger 和 github_trigger 里，没有接口返回" label="开始时间和耗时无接口" />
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
        <div v-else :key="listKey" class="list bx-list">
          <div class="bx-head" aria-hidden="true">
            <span>状态</span>
            <span>执行与轮次</span>
            <span>触发与制品</span>
            <span class="bx-when">开始 · 耗时</span>
          </div>
          <div
            v-for="b in view.slice"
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
            <BuildRowCells :key="rowKeys.get(b.id)" :b="b" />
          </div>
        </div>
      </div>
      <div id="b-pager">
        <Pager
          v-if="view.items.length"
          :key="'pager-' + draws"
          :page="view.page"
          :pages="view.pages"
          :total="view.items.length"
          :size="SIZE"
          @go="goPage"
        />
      </div>
      <p class="help bx-hint" :hidden="!view.items.length">点一行（或者按 j / k 选中后按空格）在旁边看这次执行的摘要，再点一次或按 Esc 收起；摘要开着时按 j / k 换一行，回车打开完整的执行状态。</p>
    </div>
    <aside ref="peekEl" :class="['bx-peek', { 'bx-anim': anim }]" id="bx-peek" :hidden="!pb" :aria-label="peekLabel">
      <BuildPeek v-if="pb" :key="peekKey" :b="pb" @close="closePeek()" />
    </aside>
  </div>
  <div :class="['bx-scrim', { 'bx-anim': anim }]" id="bx-scrim" :hidden="!pb" @click="closePeek()"></div>
</template>
