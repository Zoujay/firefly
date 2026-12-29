<script setup lang="ts">
// 触发页的正文（静态页 pageTrigger 的 bodyHtml 和 mount）：触发源、选择制品、请求预览和确认栏。
// 和静态页一样，选择制品、请求预览、确认栏三块只在页面自己重画它们时才变（选中、筛选、翻页、显示完整、确认触发），
// 模拟执行改了数据也不跟着变；只有 #tgx-sum 会自己刷新（见 TriggerLive）。
// 静态页用 innerHTML 重画这三块：里面的元素都是新的，焦点所在的元素没了，Tab 从容器开头接着走，滚动锚点也重新选。
// 这里在同样的时刻换 key 重新创建它们，焦点、Tab 顺序和滚动都和静态页一样（输入法组字时的筛选除外，见 onSearch）
import { nextTick, ref, shallowRef } from 'vue'
import ApiTag from '../../components/ApiTag.vue'
import Icon from '../../components/Icon.vue'
import { uuid64 } from '../../lib/ids'
import { repoById, selectableFor } from '../../mock/derived'
import { triggerBuild } from '../../mock/sim'
import type { Pipeline } from '../../mock/types'
import { copyText } from '../../services/copy'
import { toast } from '../../services/toast'
import { wait } from '../../services/wait'
import { TGX, tgxFrom, tgxWhyNot } from './state'
import TriggerArtifacts from './TriggerArtifacts.vue'
import TriggerBar from './TriggerBar.vue'
import TriggerLive from './TriggerLive.vue'
import TriggerPreview from './TriggerPreview.vue'
import TriggerSource from './TriggerSource.vue'
import { artStep, barView, pvBody, reqBody, type TgxState } from './view'

const props = defineProps<{ p: Pipeline; wantArt: string | null }>()
const p = props.p
const art = p.triggerOrigin === 'ARTIFACT'

// 制品必须明确选择；只有 ?pipeline=&artifact= 这种明确带过来的链接会预选，并说明它从哪来
const st: TgxState = { artifact: '', text: '', page: 1, size: 20, uuid: uuid64(), from: '', linkErr: null, busy: false }
const wantArt = props.wantArt
if (wantArt) {
  if (p.triggerOrigin !== 'ARTIFACT') st.linkErr = { kind: 'origin', name: p.name, art: wantArt }
  else if (repoById(p.originInfo.repositoryId)) {
    const items = selectableFor(p).items, idx = items.findIndex((a) => a.artifactName === wantArt)
    if (idx >= 0) {
      st.artifact = wantArt
      st.from = tgxFrom()
      st.page = Math.floor(idx / st.size) + 1
    } else st.linkErr = { kind: 'why', art: wantArt, why: tgxWhyNot(p, wantArt) }
  }
}
const ready = (): boolean => p.triggerOrigin !== 'ARTIFACT' || !!st.artifact

// 三块各自的内容：只在下面的处理函数里重算（静态页重画 #tgx-art-b、#tgx-pv-b、#tgx-bar 的时刻）；key 加一就整块重新创建
const artV = shallowRef(artStep(p, st))
const pvV = shallowRef(pvBody(p, st))
const barV = shallowRef(barView(p, st))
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
  artV.value = artStep(p, st)
  pvV.value = pvBody(p, st)
  barV.value = barView(p, st)
  redraw(['art', 'pv', 'bar'])
  if (focusRadio) {
    void nextTick(() => {
      const again = document.querySelector<HTMLInputElement>(`#tgx-art-b input[name="tp-art"][value="${CSS.escape(st.artifact)}"]`)
      if (again) again.focus()
    })
  }
}
// 点了页码、上一页或下一页（两头的上一页、下一页是禁用的，点不到）
function onPage(n: number): void {
  st.page = n
  drawArt(false)
}
// 筛选只重画制品列表这一块（不动请求预览和确认栏）：和静态页一样整块重新创建，再把焦点和光标放回新的输入框。
// 输入法组字时例外：重建输入框会打断组字（静态页里拼音字母会直接留在框里），这时保留原来的元素，只更新列表
function onSearch(e: Event): void {
  const inp = e.target as HTMLInputElement
  st.text = inp.value
  st.page = 1
  artV.value = artStep(p, st)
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
function onPick(e: Event): void {
  st.artifact = (e.target as HTMLInputElement).value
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
async function go(): Promise<void> {
  if (st.busy || !ready()) return
  st.busy = true
  barV.value = barView(p, st)
  redraw(['bar'])
  await wait(700)
  const b = triggerBuild(p, p.triggerOrigin === 'ARTIFACT' ? st.artifact : null)
  toast(`已创建执行 #${b.id}，正在排队`)
  location.hash = `#/builds/${b.id}`
}
</script>

<template>
  <div class="tgx-detail" id="tgx-detail">
    <section class="card tgx-card" aria-labelledby="tgx-s-t">
      <h2 class="tgx-sec-t" id="tgx-s-t">触发源<ApiTag m="GET" path="/pipeline?uuid={uuid}" /></h2>
      <p class="tgx-sec-s">每条流水线只有这一个触发源，手动触发时请求里的 <code>triggerOrigin</code> 也必须是它。任何流水线都可以手动触发，包括设置成自动触发的。</p>
      <TriggerSource :p="p" />
      <TriggerLive :p="p" />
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
