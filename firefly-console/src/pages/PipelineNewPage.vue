<script setup lang="ts">
// 新建流水线（静态页的 pagePipelineNew）：先挑一个模板，再按需要修改；旁边实时画出阶段和任务链的结构，并生成发给后端的请求，
// 规则清单按后端的规则检查。和静态页一样没有 watch：页面不随模拟执行刷新。
// 静态页用 innerHTML 重画的几块（模板卡片、触发源、阶段与任务、上传名按钮，以及 sync() 每次都重画的结构预览、规则清单、
// 请求 JSON 和提交说明）在这里换一个 key 整块重新创建，焦点、动画和元素里的滚动位置都和静态页一样。一般换的是容器元素本身：
// Vue 逐个移走旧节点时，如果焦点在里面，Chrome 会在移到一半时排版、把窗口滚动位置夹到变矮的页面里，一次换掉整个容器就和
// innerHTML 一样不会。请求 JSON 和提交说明只换里面的内容：<pre> 要保留自己的滚动位置，提交说明是一直都在的 aria-live 区域。
// 静态页原地更新的（错误、计数、aria-invalid、按钮状态、分区导航）直接跟着数据走；输入框的值只在创建时写进去（见
// pipeline-new/html.ts），页面要改值时像静态页一样直接设 .value；单选框和复选框的勾选按那一块创建时的表单副本画（Vue 改
// 这些属性时会连同 HTML 属性一起改，静态页不会）
import { computed, nextTick, onBeforeUnmount, onMounted, provide, reactive, ref, shallowRef } from 'vue'
import ApiTag from '../components/ApiTag.vue'
import Icon from '../components/Icon.vue'
import JsonHtml from '../components/JsonHtml.vue'
import NoApiTag from '../components/NoApiTag.vue'
import PageActions from '../components/PageActions.vue'
import { esc } from '../lib/esc'
import { bytesOf, fmtSize } from '../lib/format'
import { uuid64 } from '../lib/ids'
import { clen } from '../lib/validate'
import { CORS_NOTE } from '../mock/constants'
import { mkPipeline, PIPELINES } from '../mock/data'
import { findRepo } from '../mock/derived'
import type { PipelineDef, PluginType, StageDef, TriggerMatch, TriggerMode, TriggerOrigin } from '../mock/types'
import { copyText } from '../services/copy'
import { openModal } from '../services/modal'
import { toast } from '../services/toast'
import { wait } from '../services/wait'
import { apiRef, usePage } from '../shell/page'
import { renderTree } from '../shell/tree'
import CountSpan from './pipeline-new/CountSpan.vue'
import { PNX_CTX, type LinkNote, type PnxGen, type Synced } from './pipeline-new/ctx'
import { vInitAttr } from './pipeline-new/html'
import {
  DEFAULT_SCRIPT, getField, jobAt, PNX, PNX_TPL, pnxBlankForm, pnxJob, pnxNewDraft, pnxRules, pnxStage, pnxTplMeta, PR_ACTIONS, requestBody, secOf,
  setField, structMeta, TPL_IDS, validate, type Errors, type PnxForm, type TplId,
} from './pipeline-new/pnx'
import RuleList from './pipeline-new/RuleList.vue'
import StageList from './pipeline-new/StageList.vue'
import StructList from './pipeline-new/StructList.vue'
import TplCards from './pipeline-new/TplCards.vue'
import TriggerFields from './pipeline-new/TriggerFields.vue'

const { query } = usePage(() => ({
  title: '新建流水线', nav: 'pipeline-new', crumbs: [['流水线', '#/pipelines'], ['新建流水线']], wide: true,
  api: { level: 'yes', title: '新建流水线', uses: [[apiRef('POST', '/create/pipeline'), '创建，响应体是 uuid 原文'], [apiRef('GET', '/pipeline?uuid={uuid}'), '创建后读回数字 id'], [apiRef('GET', '/api/artifacts/repositories', 9998), '选择制品库（另一个服务）']], missing: ['打包后的服务只返回 Spring 默认错误体，没有字段级错误，所以校验和规则清单都在浏览器里做', '没有接口给出脚本字节上限、超时范围、允许的实例和 selectable-limit，只能写死', '没有列出 ECS 实例和 GitHub 订阅的接口；模板里的订阅 ID 是控制台记住的', '没有模板和草稿接口：模板写在页面里，草稿只存在内存里', '流水线创建后不能修改或删除', CORS_NOTE] },
}))

// 草稿放在 PNX.draft 里：离开页面再回来，表单、碰过的字段和预览设置都还在
const D = PNX.draft || (PNX.draft = pnxNewDraft())
const F: PnxForm = D.F, touched = D.touched
D.visits += 1
const resumed = ref(D.visits > 1 && D.dirty)
// 从制品库过来：#/pipelines/new?repository=<key> 预选“制品库”触发源和这个库（链接在打开页面时读一次）
let linkNote: LinkNote | null = null
const rk = query.value.get('repository')
if (rk) {
  const repo = findRepo(rk)
  if (repo) {
    if (!D.dirty) { F.artifact.repositoryId = repo.id; PNX_TPL.artifact.apply(F); D.tpl = 'artifact' }
    else {
      F.triggerOrigin = 'ARTIFACT'; F.triggerModel = 'MANUAL'; F.triggerMatch = 'ACCURATE'
      if (F.artifact.repositoryId !== repo.id) { F.artifact.repositoryId = repo.id; F.artifact.uploadName = '' }
    }
    linkNote = { found: true, name: repo.name, type: repo.type }
  } else linkNote = { found: false, key: rk }
}
// 模板卡片上的结构说明：打开页面时算一次
const TPL_META = Object.fromEntries(TPL_IDS.map((id) => [id, pnxTplMeta(id)])) as Record<TplId, string>

// 各块重画的次数（见 ctx.ts）；synced 是最近一次 sync 的结果
const gen = reactive<PnxGen>({ tpls: 0, trig: 0, stages: 0, chips: 0, sync: 0 })
const computeSync = (): Synced => { const E = validate(F); return { E, body: requestBody(F), rules: pnxRules(F, E) } }
const synced = shallowRef<Synced>(computeSync())
// 静态页的 sync()：重新校验，重画结构预览、规则清单、请求预览和提交说明（错误、计数和分区导航跟着 synced 更新）
function sync(): Errors {
  synced.value = computeSync()
  gen.sync += 1
  return synced.value.E
}
const errOf = (k: string): string => { const msg = synced.value.E[k]; return msg && (D.showAll || touched.has(k) || k.endsWith('.type')) ? msg : '' }
const inv = (k: string): 'true' | undefined => (errOf(k) ? 'true' : undefined)
function countOf(k: string): { text: string; over: boolean } {
  const v = getField(F, k) || ''
  if (k.endsWith('deployScript')) { const n = bytesOf(v.replace(/\r\n/g, '\n')); return { text: `${n} / 2048 字节`, over: n > 2048 } }
  const max = k === 'branchPattern' ? 512 : 64, n = clen(v)
  return { text: `${n} / ${max}`, over: n > max || (k.endsWith('name') && n > 0 && n < 10) }
}
provide(PNX_CTX, { D, F, synced, gen, linkNote, errOf, inv, countOf })

// 分区导航：点一下滚到对应分区，滚动时高亮当前分区；不做分步拦截，仍是一张表单
const NAV = [['1', '基本信息'], ['2', '触发源'], ['3', '阶段与任务'], ['4', '确认']] as const
const navCur = ref('1')
const navSt = computed(() => {
  const cnt: Record<string, number> = { 1: 0, 2: 0, 3: 0, 4: 0 }
  Object.keys(synced.value.E).forEach((k) => { cnt[secOf(k)] += 1; cnt[4] += 1 })
  return Object.fromEntries(NAV.map(([n]) => {
    const c = cnt[n]
    return [n, { c, cls: !c ? 'ok' : D.showAll ? 'bad' : 'todo', title: !c ? '这一部分符合规则' : `还有 ${c} 处需要修改` }]
  })) as Record<string, { c: number; cls: string; title: string }>
})
const sMeta = computed(() => structMeta(F))
const pvSize = computed(() => fmtSize(bytesOf(JSON.stringify(synced.value.body, null, 2))))
// 提交说明：静态页每次 sync 都重写它的 innerHTML。模板里套一层只有一项、key 是 gen.sync 的 v-for，每次 sync 都重新创建
// 里面的内容，外面的 <p>（aria-live 区域）一直保留
const summary = computed(() => {
  const n = Object.keys(synced.value.E).length
  const jobs = F.stages.reduce((x, s) => x + s.chains.flat().length, 0)
  const rules = synced.value.rules, pass = rules.filter((r) => !r.bad.length).length
  return { n, text: `${F.stages.length} 个阶段、${jobs} 个任务，规则 ${pass} / ${rules.length} 条满足。流水线创建后不能修改或删除，提交前再看一眼请求预览。` }
})

const headEl = ref<HTMLElement | null>(null)
const navEl = ref<HTMLElement | null>(null)
const railEl = ref<HTMLElement | null>(null)
// 静态页的 root：外壳渲染的 div.page（挂载后才有）
let root: HTMLElement | null = null
const $ = <T extends Element = HTMLElement>(sel: string): T | null => (root ? root.querySelector<T>(sel) : null)
// 名称和 uuid 输入框的初始值（静态页拼 HTML 时写的 value）；套用模板、清空草稿、重新生成、点上传名时像静态页一样直接改输入框的 .value
const name0 = F.name, uuid0 = F.uuid
const setValue = (sel: string, v: string) => { const el = $<HTMLInputElement>(sel); if (el) el.value = v }
let submitting = false
const busy = ref(false)

// 表单上的输入：写回草稿，换了制品库时重画上传名按钮
function onInput(e: Event) {
  const t = e.target as HTMLInputElement, k = t.dataset.f
  if (!k) return
  setField(F, k, t.value)
  D.dirty = true
  if (k === 'artifact.repositoryId') gen.chips += 1
  sync()
}
// 离开一个字段时记下“碰过”，它的错误从此显示出来
function onFocusOut(e: FocusEvent) {
  const t = e.target as HTMLElement, k = t.dataset && t.dataset.f
  if (k && !touched.has(k)) { touched.add(k); sync() }
}
// 单选框和复选框：重画触发源或阶段这一块之后，把焦点放回刚才操作的那个单选框或复选框，方向键和空格可以接着用
async function onChange(e: Event) {
  const t = e.target as HTMLInputElement
  let again = ''
  if (t.matches('[data-origin-f]')) {
    F.triggerOrigin = t.value as TriggerOrigin
    if (t.value === 'ARTIFACT') { F.triggerModel = 'MANUAL'; F.triggerMatch = 'ACCURATE' } else { F.triggerModel = 'AUTOMATIC'; if (!F.branchPattern) F.branchPattern = 'main' }
    gen.trig += 1; gen.stages += 1; again = `input[name="f-origin"][value="${t.value}"]`
  } else if (t.matches('[data-model]')) { F.triggerModel = t.value as TriggerMode; if (t.value === 'MANUAL') F.triggerMatch = 'ACCURATE'; gen.trig += 1; again = `input[name="f-model"][value="${t.value}"]` }
  else if (t.matches('[data-match]')) { F.triggerMatch = t.value as TriggerMatch; gen.trig += 1; again = `input[name="f-match"][value="${t.value}"]` }
  else if (t.matches('[data-ev]')) {
    const ev = F.github.events, name = t.dataset.ev || ''
    if (t.checked) ev.push(name); else ev.splice(ev.indexOf(name), 1)
    ev.sort((a, b) => (a === 'push' ? -1 : b === 'push' ? 1 : 0))
    gen.trig += 1; again = `[data-ev="${name}"]`
  } else if (t.matches('[data-pra]')) {
    const pa = F.github.pullRequestActions, name = t.dataset.pra || ''
    if (t.checked) pa.push(name); else pa.splice(pa.indexOf(name), 1)
    pa.sort((a, b) => PR_ACTIONS.indexOf(a) - PR_ACTIONS.indexOf(b))
  } else if (t.matches('[data-ignore]')) F.github.ignoreDeletePush = t.checked
  else if (t.matches('[data-pt]')) {
    const j = jobAt(F, t.dataset.pt || '')
    j.pluginType = t.value as PluginType
    if (t.value === 'VOLCANO_DEPLOY' && !j.deploy.deployScript) j.deploy.deployScript = DEFAULT_SCRIPT
    gen.stages += 1; again = `[data-pt="${t.dataset.pt}"][value="${t.value}"]`
  } else return
  D.dirty = true
  sync()
  if (again) { await nextTick(); $(again)?.focus() }
}
// 在单行输入框里按回车不提交：流水线创建后不能修改或删除，只能点“创建流水线”按钮提交
function onFormKeydown(e: KeyboardEvent) {
  const t = e.target as HTMLInputElement
  if (e.key === 'Enter' && t.tagName === 'INPUT' && !/^(submit|button|reset|image)$/i.test(t.type)) e.preventDefault()
}

const move = <T,>(arr: T[], i: number, d: number) => { const t = arr[i]; arr[i] = arr[i + d]; arr[i + d] = t }
function applyTpl(id: string) {
  const t = PNX_TPL[id as TplId]
  if (!t) return
  const go = () => {
    t.apply(F)
    D.tpl = id as TplId; D.dirty = false; D.showAll = false; touched.clear()
    setValue('#f-name', F.name)
    gen.trig += 1; gen.stages += 1; gen.tpls += 1
    sync()
    toast(`已套用模板「${t.title}」，之后每一项都能改`, 'info', 2400)
  }
  if (D.dirty) openModal({ title: `套用「${esc(t.title)}」会替换当前的草稿`, body: '<p>名称、触发源、阶段和任务都会换成模板里的内容，现在填的内容不会保留。</p>', confirm: '替换草稿', onConfirm: async () => go() })
  else go()
}
function resetDraft() {
  const go = () => {
    Object.assign(F, pnxBlankForm())
    D.tpl = null; D.dirty = false; D.showAll = false; touched.clear()
    setValue('#f-name', ''); setValue('#f-uuid', F.uuid)
    resumed.value = false
    gen.trig += 1; gen.stages += 1; gen.tpls += 1
    sync()
    toast('草稿已清空，可以从头填，也可以再套一个模板', 'info', 2400)
  }
  if (D.dirty) openModal({ title: '清空这份草稿？', body: '<p>名称、触发源、阶段和任务都会清空，现在填的内容不会保留。</p>', confirm: '清空草稿', danger: true, onConfirm: async () => go() })
  else go()
}
function goSec(n: string) {
  const sec = $(`[data-pnx-sec="${n}"]`)
  if (!sec) return
  sec.scrollIntoView({ behavior: 'smooth', block: 'start' })
  const h = sec.querySelector<HTMLElement>('.fs-title')
  if (h) { h.setAttribute('tabindex', '-1'); h.focus({ preventScroll: true }) }
  navCur.value = n
}
let spyRaf = 0
function spy() {
  spyRaf = 0
  if (!root || !root.isConnected) return
  const nav = navEl.value
  // 判定线要低于分区滚动后停下的位置（scroll-margin-top 132px），点分区导航后才会高亮被点的那一项
  const line = Math.max(150, (nav ? nav.getBoundingClientRect().bottom : 110) + 48)
  let cur = '1'
  root.querySelectorAll<HTMLElement>('[data-pnx-sec]').forEach((s) => { if (s.getBoundingClientRect().top <= line) cur = s.dataset.pnxSec || cur })
  if (innerHeight + scrollY >= document.documentElement.scrollHeight - 4) cur = '4'
  navCur.value = cur
}
const onScroll = () => { if (!spyRaf) spyRaf = requestAnimationFrame(spy) }
// 规则清单里“去修改”：标记为碰过，让错误显示出来，再滚到那个字段
async function focusKey(k: string) {
  touched.add(k)
  sync()
  await nextTick()
  let el: HTMLElement | null = k === 'uuid' ? $('#f-uuid') : $(`[data-f="${CSS.escape(k)}"]`)
  if (!el) {
    const er = $(`[data-err="${CSS.escape(k)}"]`)
    const box = er && er.closest<HTMLElement>('.field, .job, .stage-card')
    el = box && (box.querySelector<HTMLElement>('input:not(:disabled), textarea, select') || box)
  }
  if (!el) return
  el.scrollIntoView({ behavior: 'smooth', block: 'center' })
  el.focus({ preventScroll: true })
}
async function onAct(b: HTMLElement) {
  const a = b.dataset.act, si = Number(b.dataset.si), ci = Number(b.dataset.ci), ji = Number(b.dataset.ji)
  const s = F.stages[si], chain = s && s.chains[ci]
  let focusSel = ''
  if (a === 'stage-add') { F.stages.push(pnxStage()); focusSel = `#f-s${F.stages.length - 1}` }
  else if (a === 'stage-del') F.stages.splice(si, 1)
  else if (a === 'stage-up') move(F.stages, si, -1)
  else if (a === 'stage-down') move(F.stages, si, 1)
  else if (a === 'chain-add') { s.chains.push([pnxJob()]); focusSel = `#f-j${si}-${s.chains.length - 1}-0-name` }
  else if (a === 'chain-del') s.chains.splice(ci, 1)
  else if (a === 'job-add') { chain.push(pnxJob()); focusSel = `#f-j${si}-${ci}-${chain.length - 1}-name` }
  else if (a === 'job-del') { chain.splice(ji, 1); if (!chain.length) s.chains.splice(ci, 1) }
  else if (a === 'job-up') move(chain, ji, -1)
  else if (a === 'job-down') move(chain, ji, 1)
  else if (a === 'regen') {
    F.uuid = uuid64()
    F.stages.forEach((x) => { x.uuid = uuid64(); x.chains.flat().forEach((j) => { j.uuid = uuid64() }) })
    setValue('#f-uuid', F.uuid)
    toast('已重新生成流水线、阶段和任务的 uuid', 'info')
    sync()
    return
  } else if (a === 'copy-json') {
    void copyText(JSON.stringify(requestBody(F), null, 2)).then((ok) => toast(ok ? '请求体已复制（完整的 JSON）' : '复制失败，请手动选择文本', ok ? 'ok' : 'bad'))
    return
  } else if (a === 'pv-toggle') { D.pvOpen = !D.pvOpen; return }
  else if (a === 'pv-full') { D.pvFull = !D.pvFull; sync(); return }
  else if (a === 'tpl') { applyTpl(b.dataset.tpl || ''); return }
  else if (a === 'reset') { resetDraft(); return }
  else return
  D.dirty = true
  gen.stages += 1
  sync()
  if (focusSel) { await nextTick(); $(focusSel)?.focus() }
}
// 页面上的点击（静态页挂在 root 上的那个监听）：分区导航、结构预览、规则清单、按钮、上传名、环境变量
function onClick(e: MouseEvent) {
  const tg = e.target as Element
  const nv = tg.closest<HTMLElement>('[data-pnx-go]')
  if (nv) { goSec(nv.dataset.pnxGo || ''); return }
  const fo = tg.closest<HTMLElement>('[data-pnx-focus]')
  if (fo) { const el = $(fo.dataset.pnxFocus || ''); if (el) { el.scrollIntoView({ behavior: 'smooth', block: 'center' }); el.focus({ preventScroll: true }) } return }
  const fx = tg.closest<HTMLElement>('[data-pnx-fix]')
  if (fx) { void focusKey(fx.dataset.pnxFix || ''); return }
  const b = tg.closest<HTMLButtonElement>('[data-act]')
  if (b && !b.disabled && root && root.contains(b)) { void onAct(b); return }
  const ch = tg.closest<HTMLElement>('[data-upload-name]')
  if (ch) { F.artifact.uploadName = ch.dataset.uploadName || ''; D.dirty = true; setValue('#f-upload', F.artifact.uploadName); sync(); return }
  const ins = tg.closest<HTMLElement>('[data-insert]')
  if (ins) {
    const ta = $<HTMLTextAreaElement>('#' + ins.dataset.target)
    if (!ta) return
    const s0 = ta.selectionStart, s1 = ta.selectionEnd, v = ins.dataset.insert || ''
    ta.setRangeText(v, s0, s1, 'end')
    ta.focus()
    ta.dispatchEvent(new Event('input', { bubbles: true }))
  }
}
async function submit() {
  D.showAll = true
  const E = sync(), n = Object.keys(E).length
  if (n) {
    toast(`还有 ${n} 处需要修改，已经在表单里标出来了`, 'bad')
    await nextTick()
    const first = $('[aria-invalid="true"]') || $('.err:not(:empty)')
    if (first) { first.scrollIntoView({ behavior: 'smooth', block: 'center' }); first.focus({ preventScroll: true }) }
    return
  }
  if (submitting) return
  submitting = true
  // 请求按校验通过那一刻的表单发出：之后整页不能再改（inert），创建出来的流水线也用这份快照
  const S = JSON.parse(JSON.stringify(F)) as PnxForm
  busy.value = true
  if (root) root.inert = true
  await wait(1100)
  const id = Math.max(...PIPELINES.map((p) => p.id)) + 1
  const stages: StageDef[] = S.stages.map((s) => ({ name: s.name, uuid: s.uuid, chains: s.chains.map((c) => c.map((j) => (j.pluginType === 'TEXT'
    ? { name: j.name, uuid: j.uuid, pluginType: 'TEXT' as const, pluginRaw: { text: j.text } }
    : { name: j.name, uuid: j.uuid, pluginType: 'VOLCANO_DEPLOY' as const, pluginRaw: { instanceId: j.deploy.instanceId, appName: j.deploy.appName, deployScript: j.deploy.deployScript.replace(/\r\n/g, '\n'), runAs: j.deploy.runAs || 'root', timeoutSeconds: Number(j.deploy.timeoutSeconds) || 300 } }))) }))
  const branchPattern = S.triggerOrigin === 'GITHUB' && S.triggerModel === 'AUTOMATIC' ? S.branchPattern : ''
  const def: PipelineDef = S.triggerOrigin === 'ARTIFACT'
    ? { id, uuid: S.uuid, name: S.name, triggerMode: S.triggerModel, triggerMatch: S.triggerMatch, triggerOrigin: 'ARTIFACT', branchPattern, originInfo: { repositoryId: S.artifact.repositoryId, uploadName: S.artifact.uploadName }, stages }
    : { id, uuid: S.uuid, name: S.name, triggerMode: S.triggerModel, triggerMatch: S.triggerMatch, triggerOrigin: 'GITHUB', branchPattern, originInfo: { ...S.github, events: S.github.events.length ? S.github.events : ['push', 'pull_request'] }, stages }
  PIPELINES.push(mkPipeline(def))
  PNX.draft = null
  renderTree()
  toast(`流水线 ${esc(S.name)} 已创建，编号 #${id}`)
  location.hash = '#/pipelines'
}

// 右栏放不下时底部渐隐：滚动、改变窗口大小、内容变化时都重新判断
const railFadeOn = ref(false)
function railFade() {
  const rail = railEl.value
  if (rail && rail.isConnected) railFadeOn.value = rail.scrollHeight - rail.scrollTop - rail.clientHeight > 2
}
let railRo: ResizeObserver | null = null
onMounted(() => {
  root = headEl.value ? headEl.value.parentElement : null
  window.addEventListener('scroll', onScroll, { passive: true })
  spy()
  const rail = railEl.value
  window.addEventListener('resize', railFade, { passive: true })
  if (rail) {
    railRo = new ResizeObserver(railFade)
    Array.from(rail.children).forEach((c) => railRo?.observe(c))
  }
  railFade()
})
onBeforeUnmount(() => {
  window.removeEventListener('scroll', onScroll)
  window.removeEventListener('resize', railFade)
  if (railRo) railRo.disconnect()
  if (spyRaf) cancelAnimationFrame(spyRaf)
})
</script>

<template>
  <PageActions>
    <a class="btn ghost" href="#/pipelines">取消</a>
  </PageActions>
  <header ref="headEl" class="ph">
    <div class="ph-eyebrow">流水线</div>
    <h1 class="ph-title">新建流水线 <ApiTag m="POST" path="/create/pipeline" /></h1>
    <p class="ph-lede">先挑一个模板，再按需要修改。旁边会实时画出阶段和任务链的结构，并生成发给后端的请求；所有限制都按后端的规则检查。</p>
  </header>
  <div v-if="resumed" class="callout pnx-note" id="pnx-resume" @click="onClick">
    <Icon name="info" />
    <div class="co-d">接着上次没提交的草稿继续。草稿只保存在这个页面的内存里，刷新页面就没有了。<NoApiTag tip="后端没有草稿接口，草稿只存在浏览器内存里" /> <button type="button" class="linkish" data-act="reset">清空草稿</button></div>
  </div>
  <section class="pnx-tpls" aria-labelledby="pnx-tpl-t" @click="onClick">
    <div class="sec-head">
      <h2 class="sec-title" id="pnx-tpl-t">从模板开始 <NoApiTag tip="后端没有模板接口：模板写在页面里，套用后只是在浏览器里把表单填好" /></h2>
      <span class="sec-sub">套用后会填好名称、触发源、阶段、任务和插件配置，之后每一项都能改。</span>
    </div>
    <div class="pnx-tpl-grid" id="pnx-tpls" :key="gen.tpls">
      <TplCards :tpl="D.tpl" :meta="TPL_META" />
    </div>
  </section>
  <nav ref="navEl" class="pnx-nav" id="pnx-nav" aria-label="表单分区" @click="onClick">
    <button
      v-for="[n, t] in NAV"
      :key="n"
      type="button"
      class="pnx-nav-i"
      :data-pnx-go="n"
      :aria-current="navCur === n ? 'step' : undefined"
    >
      <span class="pnx-nav-n">{{ n }}</span>
      <span>{{ t }}</span>
      <span :class="'pnx-nav-st ' + navSt[n].cls" :data-pnx-st="n" :title="navSt[n].title">
        <Icon v-if="!navSt[n].c" name="check" />
        <template v-else-if="D.showAll">{{ navSt[n].c }}</template>
      </span>
    </button>
  </nav>
  <section class="card pnx-card pnx-struct-top" aria-labelledby="pnx-st-t2" @click="onClick">
    <div class="pnx-card-h">
      <h2 class="card-title" id="pnx-st-t2">结构预览</h2>
      <span class="pnx-card-m" data-pnx-struct-m>{{ sMeta }}</span>
    </div>
    <div :key="gen.sync" data-pnx-struct>
      <StructList />
    </div>
  </section>
  <div class="pnx-layout" @click="onClick">
    <form
      id="pf"
      class="pnx-form"
      novalidate
      @input="onInput"
      @focusout="onFocusOut"
      @change="onChange"
      @keydown="onFormKeydown"
      @submit.prevent="submit"
    >
      <section class="card form-sec pnx-sec" data-pnx-sec="1" aria-labelledby="pnx-h1">
        <div class="fs-head">
          <span class="fs-no">1</span>
          <div>
            <h2 class="fs-title" id="pnx-h1">基本信息</h2>
            <p class="fs-sub">名称会出现在执行记录里。</p>
          </div>
        </div>
        <div class="field">
          <label class="lbl" for="f-name">流水线名称 <code>name</code></label>
          <input
            class="inp mono"
            id="f-name"
            data-f="name"
            v-init-attr:value="name0"
            placeholder="10–64 个字符，例如 order-service-release"
            autocomplete="off"
            spellcheck="false"
            :aria-invalid="inv('name')"
          >
          <div class="field-foot">
            <span class="err" data-err="name">{{ errOf('name') }}</span>
            <CountSpan k="name" />
          </div>
        </div>
        <div class="field" style="margin-top:16px">
          <label class="lbl" for="f-uuid">唯一标识 <code>uuid</code><span class="opt">自动生成，正好 64 个字符</span></label>
          <div class="row" style="flex-wrap:nowrap">
            <input class="inp mono" id="f-uuid" v-init-attr:value="uuid0" readonly style="font-size:12px">
            <button type="button" class="btn" data-act="regen"><Icon name="retry" />重新生成</button>
          </div>
          <p class="help">阶段和任务的 uuid 也会自动生成。重复的 uuid 会让后端返回 500，所以每次创建都用新的。</p>
        </div>
      </section>
      <section class="card form-sec pnx-sec" data-pnx-sec="2" aria-labelledby="pnx-h2">
        <div class="fs-head">
          <span class="fs-no">2</span>
          <div>
            <h2 class="fs-title" id="pnx-h2">触发源</h2>
            <p class="fs-sub">决定流水线从哪里启动，以及每次运行需要什么输入。</p>
          </div>
        </div>
        <div id="trig" :key="gen.trig">
          <TriggerFields />
        </div>
      </section>
      <section class="card form-sec pnx-sec" data-pnx-sec="3" aria-labelledby="pnx-h3">
        <div class="fs-head">
          <span class="fs-no">3</span>
          <div>
            <h2 class="fs-title" id="pnx-h3">阶段与任务</h2>
            <p class="fs-sub">阶段按顺序执行；同一阶段的任务链并行，链内任务一个接一个。每条链的最后一个任务都成功，阶段才算成功。</p>
          </div>
        </div>
        <div id="stages" :key="gen.stages">
          <StageList />
        </div>
      </section>
      <section class="card form-sec pnx-sec" data-pnx-sec="4" aria-labelledby="pnx-h4">
        <div class="fs-head">
          <span class="fs-no">4</span>
          <div style="min-width:0">
            <h2 class="fs-title" id="pnx-h4">确认 <NoApiTag tip="没有接口给出脚本字节上限、超时范围这些服务端限制，规则按后端代码写在页面里；打包后的服务出错时也不返回逐字段的错误" /></h2>
            <p class="fs-sub">后端会按这些规则检查请求，改动时实时打勾。全部满足再创建。</p>
          </div>
        </div>
        <ul class="pnx-checks" id="pnx-checks" :key="gen.sync" aria-label="后端规则检查">
          <RuleList :rules="synced.rules" />
        </ul>
        <div class="pnx-submit">
          <p class="help" id="pf-summary" aria-live="polite">
            <template v-for="g in [gen.sync]" :key="g">
              <template v-if="summary.n && D.showAll"><span style="color:var(--bad)">还有 {{ summary.n }} 处需要修改。</span>流水线创建后不能修改或删除。</template>
              <template v-else>{{ summary.text }}</template>
            </template>
          </p>
          <div class="row">
            <button type="button" class="btn ghost" data-act="reset">清空草稿</button>
            <a class="btn ghost" href="#/pipelines">取消</a>
            <button type="submit" class="btn primary lg" id="pf-submit" :disabled="busy">
              <template v-if="busy"><span class="spin"></span>正在检查并创建…</template>
              <template v-else><Icon name="check" />创建流水线</template>
            </button>
          </div>
        </div>
      </section>
    </form>
    <aside ref="railEl" :class="['pnx-rail', { 'fade-b': railFadeOn }]" aria-label="结构和请求预览" @scroll.passive="railFade">
      <section class="card pnx-card pnx-struct-side" aria-labelledby="pnx-st-t">
        <div class="pnx-card-h">
          <h2 class="card-title" id="pnx-st-t">结构预览</h2>
          <span class="pnx-card-m" data-pnx-struct-m>{{ sMeta }}</span>
        </div>
        <div :key="gen.sync" data-pnx-struct>
          <StructList />
        </div>
        <p class="pnx-card-n">阶段从上到下依次执行；同一阶段的任务链（A、B…）并行，链内任务按箭头顺序执行。点一项可以跳到对应的输入框。</p>
      </section>
      <section class="card pnx-pv" aria-labelledby="pnx-pv-t">
        <div class="pnx-pv-head">
          <button
            type="button"
            class="pnx-pv-tog"
            data-act="pv-toggle"
            :aria-expanded="D.pvOpen"
            aria-controls="pnx-pv-body"
          >
            <Icon name="chevR" />
            <span class="card-title" id="pnx-pv-t">请求预览</span>
          </button>
          <span class="pnx-pv-size" id="pnx-pv-size">{{ pvSize }}</span>
          <span class="spacer"></span>
          <button type="button" class="btn sm ghost" data-act="pv-full" :aria-pressed="D.pvFull">{{ D.pvFull ? '折叠 uuid' : '显示完整' }}</button>
          <button type="button" class="btn sm" data-act="copy-json"><Icon name="copy" />复制</button>
        </div>
        <div class="pnx-pv-body" id="pnx-pv-body" :hidden="!D.pvOpen">
          <div class="pnx-pv-meta">
            <span>POST /create/pipeline（经同源代理转到 :9999）</span>
            <span>Content-Type: application/json</span>
          </div>
          <pre class="code pnx-json" id="pv-json" tabindex="0" aria-label="请求体 JSON"><JsonHtml :key="gen.sync" :value="synced.body" fold :full="D.pvFull" /></pre>
          <p class="pnx-pv-foot">uuid、repositoryId 这类长标识默认只显示前 8 位，悬停看完整的值，复制的总是完整的 JSON。成功时返回 200，响应体是 uuid 原文，用 <code>response.text()</code> 读取，再调用 <code>GET /pipeline?uuid=</code> 取得数字 id。创建时会远程检查制品库和 ECS 实例，可能要等几秒。</p>
        </div>
      </section>
    </aside>
  </div>
</template>
