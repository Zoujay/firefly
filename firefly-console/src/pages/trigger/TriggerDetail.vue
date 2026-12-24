<script setup lang="ts">
// 触发页的正文（静态页 pageTrigger 的 bodyHtml 和 mount）：触发源、选择制品、请求预览和确认栏。
// 和静态页一样，选择制品、请求预览、确认栏三块只在页面自己重画它们时才变（选中、筛选、翻页、显示完整、确认触发），
// 轮询读到了新的数据也不跟着变；只有 #tgx-sum 会自己刷新（见 TriggerLive）。
// 静态页用 innerHTML 重画这三块：里面的元素都是新的，焦点所在的元素没了，Tab 从容器开头接着走，滚动锚点也重新选。
// 这里在同样的时刻换 key 重新创建它们，焦点、Tab 顺序和滚动都和静态页一样（输入法组字时的筛选除外，见 onSearch）
import { nextTick, onBeforeUnmount, ref, shallowRef } from 'vue'
import { errorText } from '../../api/errors'
import { attempt } from '../../api/http'
import { triggerPipeline } from '../../api/pipeline'
import ApiTag from '../../components/ApiTag.vue'
import Icon from '../../components/Icon.vue'
import { uuid64 } from '../../lib/ids'
import { copyText } from '../../services/copy'
import { toast } from '../../services/toast'
import type { TgxData, TgxLive } from './data'
import { TGX, tgxFrom } from './state'
import TriggerArtifacts from './TriggerArtifacts.vue'
import TriggerBar from './TriggerBar.vue'
import TriggerLive from './TriggerLive.vue'
import TriggerPreview from './TriggerPreview.vue'
import TriggerSource from './TriggerSource.vue'
import { artStep, barView, pvBody, reqBody, type TgxState } from './view'

// d 是打开页面时读到的数据；live 返回页面最近一次轮询读到的最近一次执行和部署锁；reload 让页面马上重新读一次
const props = defineProps<{ d: TgxData; wantArt: string | null; live: () => TgxLive; reload: () => Promise<void> }>()
const p = props.d.p
const sel = props.d.sel
const art = p.triggerOrigin === 'ARTIFACT'

// 制品必须明确选择；只有 ?pipeline=&artifact= 这种明确带过来的链接会预选，并说明它从哪来
const st: TgxState = { artifact: '', text: '', page: 1, size: 20, uuid: uuid64(), from: '', linkErr: null, busy: false }
const wantArt = props.wantArt
if (wantArt) {
  if (p.triggerOrigin !== 'ARTIFACT') st.linkErr = { kind: 'origin', name: p.name, art: wantArt }
  else if (sel && sel.kind === 'list') {
    const idx = sel.page.items.findIndex((a) => a.artifactName === wantArt)
    if (idx >= 0) {
      st.artifact = wantArt
      st.from = tgxFrom()
      st.page = Math.floor(idx / st.size) + 1
    } else st.linkErr = { kind: 'why', art: wantArt, why: props.d.why }
  }
}
const ready = (): boolean => p.triggerOrigin !== 'ARTIFACT' || !!st.artifact

// 三块各自的内容：只在下面的处理函数里重算（静态页重画 #tgx-art-b、#tgx-pv-b、#tgx-bar 的时刻）；key 加一就整块重新创建
const artV = shallowRef(artStep(p, sel, st))
const pvV = shallowRef(pvBody(p, st))
const barV = shallowRef(barView(p, st, props.live()))
const keys = ref({ art: 0, pv: 0, bar: 0 })
type Part = keyof typeof keys.value
const PART_ID: Record<Part, string> = { art: 'tgx-art-b', pv: 'tgx-pv-b', bar: 'tgx-bar' }

// 整块重新创建这几部分（静态页的 innerHTML / outerHTML）。焦点在要换掉的部分里时先让它离开：Vue 是一个一个移走旧节点的，
// 焦点所在的节点被移走时浏览器会在移了一半的文档上重新排版，滚动位置被夹到更小的值，而静态页一次换掉整块没有这个问题。
// 先 blur 的结果和静态页一样：焦点落到 body 上，Tab 从这块的开头接着走
function redraw(parts: Part[]): void {
  const ae = document.activeElement
  if (ae instanceof HTMLElement && parts.some((k) => document.getElementById(PART_ID[k])?.contains(ae))) ae.blur()
  const next = { ...keys.value }
  for (const k of parts) next[k] += 1
  keys.value = next
}
// 选中、翻页之后重画制品列表、请求预览和确认栏；选中之后把焦点放到新的、选中的单选框上（翻页时焦点和静态页一样落到 body 上）
function drawArt(focusRadio: boolean): void {
  artV.value = artStep(p, sel, st)
  pvV.value = pvBody(p, st)
  barV.value = barView(p, st, props.live())
  redraw(['art', 'pv', 'bar'])
  if (focusRadio) {
    void nextTick(() => {
      const again = document.querySelector<HTMLInputElement>(`#tgx-art-b input[name="tp-art"][value="${CSS.escape(st.artifact)}"]`)
      if (again) again.focus()
    })
  }
}
// 点了页码、上一页或下一页（两头的上一页、下一页是禁用的，点不到）。正在触发时不翻页（见 onPick）
function onPage(n: number): void {
  if (st.busy) return
  st.page = n
  drawArt(false)
}
// 筛选只重画制品列表这一块（不动请求预览和确认栏）：和静态页一样整块重新创建，再把焦点和光标放回新的输入框。
// 输入法组字时例外：重建输入框会打断组字（静态页里拼音字母会直接留在框里），这时保留原来的元素，只更新列表
function onSearch(e: Event): void {
  const inp = e.target as HTMLInputElement
  st.text = inp.value
  st.page = 1
  artV.value = artStep(p, sel, st)
  if ((e as InputEvent).isComposing) return
  const pos = inp.selectionStart
  redraw(['art'])
  void nextTick(() => {
    const q2 = document.querySelector<HTMLInputElement>('#tp-q')
    if (q2) {
      q2.focus()
      q2.setSelectionRange(pos, pos)
    }
  })
}
// 选中一个制品。正在触发时不能换：请求已经按原来选的制品发出去了，新建的执行也用它。把勾选放回原来那个（它不在这一页时
// 一个都不勾），确认栏和请求预览也就一直说发出去的那个。用 j/k 加回车选（程序里的 click()）时也一样
function onPick(e: Event): void {
  const t = e.target as HTMLInputElement
  if (st.busy) {
    const was = document.querySelector<HTMLInputElement>(`#tgx-art-b input[name="tp-art"][value="${CSS.escape(st.artifact)}"]`)
    if (was) was.checked = true
    else t.checked = false
    return
  }
  st.artifact = t.value
  st.from = ''
  st.linkErr = null
  drawArt(true)
}
function onFull(): void {
  TGX.full = !TGX.full
  pvV.value = pvBody(p, st)
  redraw(['pv'])
  void nextTick(() => {
    const again = document.querySelector<HTMLElement>('#tgx-pv-b [data-act="tgx-full"]')
    if (again) again.focus()
  })
}
function onCopy(): void {
  void copyText(JSON.stringify(reqBody(p, st), null, 2)).then((ok) => toast(ok ? '请求体已复制（完整的 JSON）' : '复制失败，请手动选择文本', ok ? 'ok' : 'bad'))
}
// details 的 toggle 不冒泡（静态页用捕获阶段监听）：记住请求预览是否展开
function onToggle(e: Event): void {
  TGX.pvOpen = (e.target as HTMLDetailsElement).open
}
// 离开页面之后不再跳转：触发请求还没回来时用户已经去了别的页面，不把他拉回来（提示照样显示）
let left = false
onBeforeUnmount(() => { left = true })
// 确认触发：POST /manual_trigger/pipeline，响应体是新执行的编号，提示之后跳到它的执行状态页。
// 失败时确认栏恢复成可以再点的样子（选中的制品不变），用 errorText 说明原因；焦点原来在确认栏里时放回确认按钮上
async function go(): Promise<void> {
  if (st.busy || !ready()) return
  const ae = document.activeElement
  const fromBar = ae instanceof HTMLElement && !!document.getElementById(PART_ID.bar)?.contains(ae)
  st.busy = true
  barV.value = barView(p, st, props.live())
  redraw(['bar'])
  const r = await attempt(() => triggerPipeline(reqBody(p, st)))
  if (r.ok) {
    toast(`已创建执行 #${r.value}，正在排队`)
    if (!left) location.hash = `#/builds/${r.value}`
    return
  }
  st.busy = false
  barV.value = barView(p, st, props.live())
  redraw(['bar'])
  toast(errorText(r.error), 'bad', 6000)
  if (fromBar && !left) {
    void nextTick(() => {
      const again = document.querySelector<HTMLElement>('#tgx-bar [data-act="tgx-go"]')
      if (again) again.focus()
    })
  }
}
</script>

<template>
  <div class="tgx-detail" id="tgx-detail">
    <section class="card tgx-card" aria-labelledby="tgx-s-t">
      <h2 class="tgx-sec-t" id="tgx-s-t">触发源<ApiTag m="GET" path="/api/pipelines/{pipelineId}" /></h2>
      <p class="tgx-sec-s">每条流水线只有这一个触发源，手动触发时请求里的 <code>triggerOrigin</code> 也必须是它。任何流水线都可以手动触发，包括设置成自动触发的。</p>
      <TriggerSource :p="p" :sel="sel" />
      <TriggerLive :p="p" :live="live" :reload="reload" />
    </section>
    <section class="card tgx-card" aria-labelledby="tgx-a-t">
      <h2 class="tgx-sec-t" id="tgx-a-t">{{ art ? '选择这次要部署的制品' : '这次运行需要的输入' }}<ApiTag v-if="art" m="GET" path="/api/pipelines/{pipelineId}/selectable-artifacts" /></h2>
      <p class="tgx-sec-s">{{ art ? '只发送制品名，仓库、大小和 SHA-256 都不能由页面指定。必须明确选一个，页面不会默认选中。' : '这条流水线不从制品库取制品，直接确认就行。' }}</p>
      <div id="tgx-art-b">
        <TriggerArtifacts :key="keys.art" :v="artV" @search="onSearch" @pick="onPick" @page="onPage" />
      </div>
    </section>
    <details class="card tgx-pv" id="tgx-pv" :open="TGX.pvOpen" @toggle="onToggle">
      <summary>
        <Icon name="chevR" />
        <span class="card-title">请求预览</span>
        <span class="mono t2" style="font-size:12px">POST /manual_trigger/pipeline</span>
      </summary>
      <div class="tgx-pv-body" id="tgx-pv-b">
        <TriggerPreview :key="keys.pv" :v="pvV" @full="onFull" @copy="onCopy" />
      </div>
    </details>
    <TriggerBar :key="keys.bar" :v="barV" @go="go" />
  </div>
</template>
