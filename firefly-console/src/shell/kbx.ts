// 键盘（静态页“精修：外壳、概览、流水线”一节的 KBX）：j/k 选中行、Enter 打开、r 重试、g 组合键跳转、? 帮助、Shift D 主题、Shift A 接口标注。
// 和静态页一样直接看 DOM：页面在可以选中的行上标 data-kbd-row，行里要打开的链接或按钮标 data-kbd-open，
// 重试按钮标 data-kbd="retry"（或者 data-act="retry"），执行记录的行再标 data-kbd-peek（空格打开摘要）
import { ref } from 'vue'
import { errorText } from '../api/errors'
import { attempt } from '../api/http'
import { listBuilds } from '../api/pipeline'
import { openModal } from '../services/modal'
import { retryFromKeyboard } from '../services/retry'
import { toast } from '../services/toast'
import KbxHelpBody from './KbxHelpBody.vue'
import { setApi, setTheme, ui } from './ui'

const $ = <T extends Element = HTMLElement>(s: string): T | null => document.querySelector<T>(s)
const $$ = <T extends Element = HTMLElement>(s: string): T[] => Array.from(document.querySelectorAll<T>(s))

// sel：j/k 选中的行；key/idx：局部重绘后靠它们找回同一行；g：按下 g 的时刻（等第二个键）
export const KBX: { sel: HTMLElement | null; key: string; idx: number; g: number; gTimer: number } = { sel: null, key: '', idx: -1, g: 0, gTimer: 0 }
// g 组合键提示条是否显示（外壳据此渲染 #kx-chord）
export const kbxChordOn = ref(false)
// g 组合键：[地址, 帮助里的说明, 提示条里的短名]；s 的地址按最新一次执行现查（见 kbxLatestBuild）
export const KBX_GO: Record<string, [string, string, string]> = {
  o: ['#/', '概览', '概览'], p: ['#/pipelines', '流水线列表', '流水线'], b: ['#/builds', '执行记录', '执行记录'], s: ['', '最新一次执行的状态', '执行状态'],
  r: ['#/repositories', '制品库列表', '制品库'], u: ['#/upload', '上传制品', '上传'], n: ['#/pipelines/new', '新建流水线', '新建流水线'], t: ['#/pipelines/trigger', '触发流水线（回到列表，点那一条的“触发”）', '触发'],
}
export const kbxDialogOpen = (): boolean => !!document.querySelector('dialog[open]')
// 在输入框、文本框和下拉框里打字时不响应快捷键（单选框、复选框不算打字）
function kbxTyping(el: EventTarget | null): boolean {
  if (!(el instanceof HTMLElement)) return false
  if (el.isContentEditable || el.tagName === 'TEXTAREA' || el.tagName === 'SELECT') return true
  return el.tagName === 'INPUT' && !/^(checkbox|radio|button|submit|reset|range|color|file|image)$/i.test((el as HTMLInputElement).type)
}
const kbxInteractive = (el: EventTarget | null): boolean => !!(el instanceof Element && el.closest('a[href],button,input,select,textarea,summary,label,[contenteditable="true"],[role="button"],[tabindex]:not([tabindex="-1"])'))
export const kbxVisible = (el: Element): boolean => el.getClientRects().length > 0 && getComputedStyle(el).visibility !== 'hidden'
const kbxRows = (): HTMLElement[] => $$('#view [data-kbd-row]').filter(kbxVisible)
function kbxMark(el: HTMLElement | null, idx: number): void {
  $$('#view .kx-sel').forEach((x) => { if (x !== el) x.classList.remove('kx-sel') })
  KBX.sel = el || null
  KBX.key = el ? el.getAttribute('data-kbd-row') || '' : ''
  KBX.idx = el ? idx : -1
  if (el && !el.classList.contains('kx-sel')) el.classList.add('kx-sel')
}
export function kbxReset(): void {
  if (KBX.sel) KBX.sel.classList.remove('kx-sel')
  KBX.sel = null; KBX.key = ''; KBX.idx = -1
}
// 页面重新渲染后把选中框放回同一行：先按 data-kbd-row 的值找，找不到再按位置。
// Vue 改行的 class 时会把 kx-sel 一起冲掉，所以 class 的变化也要看；已经有 kx-sel 时不再重复加（否则会不停地触发观察器）。
// 静态页重画列表时行都是新建的，找回同一行时顺带记下它的新位置；Vue 保留了原来的行，这里同样更新位置，
// 否则筛选让选中的行挪了位置、之后又被筛掉时，按位置找回的会是另一行
export function kbxReapply(): void {
  if (!KBX.sel) return
  if (KBX.sel.isConnected && kbxVisible(KBX.sel)) {
    if (!KBX.sel.classList.contains('kx-sel')) KBX.sel.classList.add('kx-sel')
    const i = kbxRows().indexOf(KBX.sel)
    if (i >= 0) KBX.idx = i
    return
  }
  const rows = kbxRows()
  let i = KBX.key ? rows.findIndex((r) => r.getAttribute('data-kbd-row') === KBX.key) : -1
  if (i < 0 && KBX.idx >= 0 && rows.length) i = Math.min(KBX.idx, rows.length - 1)
  if (i >= 0) kbxMark(rows[i], i); else kbxReset()
}
function kbxMove(dir: number): boolean {
  const rows = kbxRows()
  if (!rows.length) return false
  let i = KBX.sel && KBX.sel.isConnected ? rows.indexOf(KBX.sel) : -1
  if (i < 0) {
    // 还没有选中时：刚点过或者焦点所在的那一行（执行记录里是打开摘要的那一行）就是起点，j / k 从它往下或往上走
    const ae = document.activeElement
    const anchor = (ae && ae.closest<HTMLElement>('#view [data-kbd-row]')) || $('#view [data-kbd-row].bx-on')
    const a = anchor ? rows.indexOf(anchor) : -1
    if (a >= 0) i = Math.max(0, Math.min(rows.length - 1, a + dir))
    else {
      // 都没有时，从视口里能看到的第一行（按 k 时是最后一行）开始
      const top = 64, bottom = innerHeight - 24
      if (dir > 0) { i = rows.findIndex((r) => r.getBoundingClientRect().bottom > top); if (i < 0) i = 0 }
      else { i = rows.length - 1; for (let k = rows.length - 1; k >= 0; k--) { if (rows[k].getBoundingClientRect().top < bottom) { i = k; break } } }
    }
  } else i = Math.max(0, Math.min(rows.length - 1, i + dir))
  kbxMark(rows[i], i)
  // 焦点停在另一行（或另一行里的单选框、链接）上时，让焦点跟着选中框走，免得回车和空格作用在另一行：
  // 新的一行自己能聚焦就聚焦它；它要打开的是链接或按钮就聚焦那个；否则（比如单选框）让焦点离开，回车交给 j/k 的处理
  const ae = document.activeElement as HTMLElement | null
  const aeRow = ae && ae.closest ? ae.closest('#view [data-kbd-row]') : null
  if (ae && aeRow && aeRow !== rows[i]) {
    const row = rows[i]
    const t = row.matches('[data-kbd-open]') ? row : row.querySelector<HTMLElement>('[data-kbd-open]')
    if (row.tabIndex >= 0) row.focus({ preventScroll: true })
    else if (t && t.matches('a[href],button') && kbxVisible(t)) t.focus({ preventScroll: true })
    else ae.blur()
  }
  rows[i].scrollIntoView({ block: 'nearest' })
  return true
}
// Enter：点选中行里标了 data-kbd-open 的元素；行本身是链接时点它自己
function kbxOpen(): boolean {
  const row = KBX.sel
  if (!row || !row.isConnected) return false
  const t = row.matches('[data-kbd-open]') ? row : row.querySelector<HTMLElement>('[data-kbd-open]')
  if (t) { t.click(); return true }
  if (row.matches('a[href]')) { row.click(); return true }
  return false
}
// r：点页面上第一个可见的重试按钮（约定用 data-kbd="retry" 标出，找不到时退回 data-act="retry"）
function kbxRetry(): void {
  // 执行记录里选中的是一行执行：先读这次执行，失败的打开重试确认，不是失败的说明原因（见 services/retry.ts）
  const sel = KBX.sel && KBX.sel.isConnected ? KBX.sel : null
  const bid = sel && sel.getAttribute('data-bid')
  if (bid) {
    retryFromKeyboard(bid)
    return
  }
  const ok = (x: HTMLElement) => kbxVisible(x) && !(x as HTMLButtonElement).disabled && x.getAttribute('aria-disabled') !== 'true'
  const b = $$('[data-kbd="retry"]').find(ok) || $$('#view [data-act="retry"], #top-actions [data-act="retry"]').find(ok)
  if (b) b.click()
  else if ($('#view [data-bid]')) toast('先选中一条失败的执行（j / k 选中，空格看摘要）再按 r。', 'info', 2600)
  else toast('这个页面上没有可以重试的执行。只有失败的执行能重试。', 'info', 2400)
}
// g 组合键的提示条：按下 g 后显示 1.5 秒，等第二个键
export function kbxChord(on: boolean): void {
  clearTimeout(KBX.gTimer)
  KBX.g = on ? Date.now() : 0
  kbxChordOn.value = on
  if (!on) return
  KBX.gTimer = window.setTimeout(() => kbxChord(false), 1500)
}
// g s：最新一次执行的状态页。现查 GET /pipeline-builds?size=1；还没有执行时去执行记录，读不到时提示原因。
// 查的时候已经去了别的页面（比如紧接着按了 g p）就不再跳转
async function kbxLatestBuild(): Promise<void> {
  const at = location.hash
  const r = await attempt(() => listBuilds({ size: 1 }))
  if (location.hash !== at) return
  if (!r.ok) { toast(errorText(r.error), 'bad'); return }
  const b = r.value.items[0]
  location.hash = b ? `#/builds/${b.id}` : '#/builds'
}
export function kbxHelp(): void {
  openModal({ title: '键盘快捷键', wide: true, confirm: '', cancel: '知道了', body: KbxHelpBody })
}
// 全局快捷键（Esc、菜单和导航树的方向键在外壳的 keydown 处理里先处理）
export function kbxKey(e: KeyboardEvent): void {
  if (e.defaultPrevented || e.metaKey || e.ctrlKey || e.altKey || e.isComposing) return
  if (kbxTyping(e.target)) { if (KBX.g) kbxChord(false); return }
  const k = e.key
  if (KBX.g) {
    const hit = Object.prototype.hasOwnProperty.call(KBX_GO, k) ? KBX_GO[k] : null
    kbxChord(false)
    if (hit) { e.preventDefault(); if (hit[0]) location.hash = hit[0]; else void kbxLatestBuild() }
    return
  }
  if (k === 'g') { e.preventDefault(); kbxChord(true); return }
  if (k === '?') { e.preventDefault(); kbxHelp(); return }
  if (e.shiftKey && (k === 'D' || e.code === 'KeyD')) {
    e.preventDefault()
    setTheme(ui.theme === 'dark' ? 'light' : 'dark')
    toast(ui.theme === 'dark' ? '已切换到深色' : '已切换到浅色', 'info', 1600)
    return
  }
  if (e.shiftKey && (k === 'A' || e.code === 'KeyA')) {
    e.preventDefault()
    setApi(!ui.api)
    toast(ui.api ? '已打开接口标注：页面上会标出对应的后端接口' : '已关闭接口标注', 'info', 2000)
    return
  }
  if (e.shiftKey) return
  if (k === 'j' || k === 'k') { if (kbxMove(k === 'j' ? 1 : -1)) e.preventDefault(); return }
  if (k === 'Enter') { if (KBX.sel && !kbxInteractive(e.target) && kbxOpen()) e.preventDefault(); return }
  // 空格：选中的行标了 data-kbd-peek 时点一下这一行（执行记录里是打开或收起摘要）；焦点在按钮、链接上时照常
  if (k === ' ') { if (KBX.sel && KBX.sel.isConnected && KBX.sel.hasAttribute('data-kbd-peek') && !kbxInteractive(e.target)) { e.preventDefault(); KBX.sel.click() } return }
  if (k === 'r') { e.preventDefault(); kbxRetry() }
}
