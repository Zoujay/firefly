// 上传制品页面的状态、重画和事件处理（静态页 pageUpload 闭包里的 st、analyze、draw、refreshLive、upload、finish 和各个监听器）。
//
// 静态页不跟着模拟数据刷新（没有 watch），只在自己的事件里重画，而且分两种：
// - draw()：用 innerHTML 整块重建 #up-main、#up-side、#up-rules，原来的元素（连同焦点）都没了，除非处理函数随后自己放回焦点；
// - refreshLive()：输入时调用，只重建侧栏、版本建议（#up-vchips）、三种结果（.ux-oc-wrap）和 SHA-256 状态（#up-shav）；
//   步骤状态、错误提示、aria-invalid、上传按钮和说明只改文字、类名和属性；其余部分（比如“可以改成”的建议、输入框里的值）保持原样。
// 这里照搬这两种重画：每次重画时把要显示的内容算成普通对象（快照；模板只读快照、不读模拟数据，所以不会自己变），
// 再用重画的代数（gen）做 key，让 Vue 像 innerHTML 一样换掉对应的那块 DOM：焦点、CSS 过渡、复制按钮的“已复制”都和静态页一样
import { inject, nextTick, reactive, ref, shallowRef, type InjectionKey, type Ref } from 'vue'
import { esc } from '../../lib/esc'
import { fmtSize, nowIso } from '../../lib/format'
import { hexFrom } from '../../lib/ids'
import { segOk } from '../../lib/validate'
import { acceptText } from '../../mock/constants'
import { REPOS } from '../../mock/data'
import { artifactsOf, findRepo, reposByCreated } from '../../mock/derived'
import { versionSuggestions } from '../../mock/naming'
import { curlUpload, pipesFor } from '../../mock/repos'
import type { Artifact, Repo, RepoType } from '../../mock/types'
import { toast } from '../../services/toast'
import { renderTree } from '../../shell/tree'
import { checkVersion, cleanName, guessVersion, isMock, outcomeFor, resolveName, type Outcome, type Resolved, type UpFile } from './logic'
import { hasSubtle, sha256Hex } from './sha256'

type Phase = 'form' | 'uploading' | 'done'
type ShaState = 'idle' | 'busy' | 'done' | 'error'
// 上传完成后显示的结果：服务端返回的字段，加上是否覆盖了 SNAPSHOT、是否带了 X-Firefly-Sha256
type UploadResult = Omit<Artifact, 'uploadedBy'> & { overwritten: boolean; checked: boolean }
interface UploadState {
  repo: Repo
  file: UpFile | null
  fileName: string
  version: string
  // GOLANG 库里文件的前 4 个字节是不是 ELF 头：null 表示还没检查（或者选文件时不是 GOLANG 库）
  elf: boolean | null
  phase: Phase
  result: UploadResult | null
  // 输入过的输入框：版本框输入过之后，清空了也要提示“请填写版本。”
  touched: Set<'fileName' | 'version'>
  sha: { on: boolean; state: ShaState; hex: string; err: string }
  // 命名规则卡片上选的类型；空表示跟着当前选中的制品库
  ruleType: RepoType | ''
}
interface Analysis {
  E: { file?: string; repo?: string; fileName?: string; version?: string }
  res: Resolved | null
  oc: Outcome | null
  ok: boolean
}

// 步骤导轨的三种状态：已完成、当前、还没到
export type StepState = 'done' | 'cur' | 'todo'
export const STATE_ZH: Record<StepState, string> = { done: '已完成', cur: '当前步骤', todo: '' }

// —— 快照：每次重画时算好，交给模板显示 ——
interface RepoCard {
  seq: number
  name: string
  type: RepoType
  count: number
  checked: boolean
}
// 表单阶段 draw() 画出来、refreshLive() 不碰的部分
export interface StepsDraw {
  uploading: boolean
  hint: string
  repos: RepoCard[]
  // 拖放区说明开头的“库名 只接受 …”
  dropRepo: string
  file: { name: string; size: number; mock: boolean } | null
  golang: boolean
  elf: boolean | null
  errFile: string
  fileName: string
  // “可以改成”的文件名；空表示不显示
  fixName: string
  version: string
  shaOn: boolean
  shaDisabled: boolean
  // 进度条上方“正在上传 …”的制品名
  progName: string
}
export interface VChipsView {
  un: string
  // null：这个上传名在库里还没有版本
  s: { next: string; latest: string; snaps: string[]; all: string[]; count: number } | null
}
export interface OutcomeView {
  k: '' | Outcome['kind']
  res: Resolved | null
  // 同名的已有制品（覆盖、冲突、已存在时）
  ex: { artifactName: string; sizeBytes: number; sha256: string } | null
}
export interface ShaView {
  hasFile: boolean
  on: boolean
  state: ShaState
  hex: string
  err: string
  subtle: boolean
  mock: boolean
  over: boolean
}
// refreshLive() 会更新的部分
export interface LiveView {
  S: StepState[]
  errFileName: string
  fnInvalid: boolean
  errVersion: string
  verInvalid: boolean
  vchips: VChipsView | null
  oc: OutcomeView
  sha: ShaView
  ready: boolean
  help: string
}
export interface SideView {
  res: Resolved | null
  // 还没推导出制品名时，占位里要不要带 .<扩展名>
  extHint: boolean
  bucket: string
  repoName: string
  cmd: string
  sha: string
}
export interface DoneView {
  x: UploadResult
  seq: number
  pipe: { id: number; name: string } | null
}
type MainView = { kind: 'form'; d: StepsDraw } | { kind: 'done'; v: DoneView }

// “用一个示例文件试试”：每种类型一个示例文件，版本没填时顺便填上
const SAMPLES: Record<RepoType, readonly [string, number]> = { JAVA: ['order-service.jar', 48602113], GOLANG: ['gateway', 18946048], PYTHON: ['report-job.tar.gz', 2331904] }
const SAMPLE_VERSIONS: Record<RepoType, string> = { JAVA: '1.8.3', GOLANG: '0.4.2', PYTHON: '1.0.1' }

interface UploadSnap {
  repo: Repo
  file: UpFile
  version: string
  A: Analysis
  sha: string
}

// q：打开页面时的查询参数（?repository=、?uploadName=）；root：页面里 .ux-split 的模板引用，
// 静态页用 $(…, root) 找元素放焦点、改输入框的值，这里同样只在自己的这块 DOM 里找
export function createUpload(q: URLSearchParams, root: Ref<HTMLElement | null>) {
  const pre = findRepo(q.get('repository')) || REPOS.find((x) => x.seq === 1) || REPOS[0]
  const hint = q.get('uploadName') || ''
  const st: UploadState = { repo: pre, file: null, fileName: '', version: '', elf: null, phase: 'form', result: null, touched: new Set(), sha: { on: false, state: 'idle', hex: '', err: '' }, ruleType: '' }
  let timer: ReturnType<typeof setInterval> | null = null
  const $ = (sel: string): HTMLElement | null => (root.value ? root.value.querySelector<HTMLElement>(sel) : null)

  function analyze(): Analysis {
    const E: Analysis['E'] = {}
    let res: Resolved | null = null, oc: Outcome | null = null
    const f = st.file
    if (!f) E.file = '先选择一个文件。'
    else if (f.size === 0) E.file = '空文件不能上传（ARTIFACT_LENGTH_REQUIRED）。'
    else if (f.size > 1073741824) E.file = `文件有 ${fmtSize(f.size)}，超过 1 GiB 的上限（ARTIFACT_TOO_LARGE）。`
    else if (st.repo && st.repo.type === 'GOLANG' && st.elf === false) E.file = '这不是 ELF 可执行文件。GOLANG 制品库只接受用 GOOS=linux 编译的二进制（ARTIFACT_FILE_TYPE_NOT_ALLOWED）。'
    if (!st.repo) E.repo = '请选择制品库。'
    if (f) {
      if (!st.fileName) E.fileName = '请填写文件名。'
      else if (!segOk(st.fileName, 255)) E.fileName = '文件名只能用字母、数字、点、下划线和短横线，以字母或数字开头；空格、括号和中文都不行（ARTIFACT_NAME_INVALID）。'
    }
    const vErr = checkVersion(st.version)
    if (vErr) E.version = vErr
    if (st.repo && f && !E.fileName && !vErr) {
      const r = resolveName(st.repo.type, st.fileName, st.version)
      if ('error' in r) E.fileName = r.error
      else { res = r; oc = outcomeFor(st.repo, r) }
    }
    return { E, res, oc, ok: !Object.keys(E).length && !!oc && (oc.kind === 'new' || oc.kind === 'over') }
  }
  // 要发 X-Firefly-Sha256 时，得等本地算完才能上传
  const shaWaiting = (): boolean => st.sha.on && st.sha.state !== 'done'
  const ready = (A: Analysis): boolean => A.ok && !shaWaiting()
  // 纯文本：refreshLive 只换它的文字
  const helpText = (A: Analysis): string => (ready(A) ? `一切就绪。上传会用 PUT 把文件原样发给服务端，边传边算 SHA-256${st.sha.on ? '，并和请求头里的值核对' : ''}。` : A.ok && shaWaiting() ? '正在本地计算 SHA-256，算完就可以上传。'
    : A.oc && A.oc.code === 409 ? `现在上传会得到 409 ${A.oc.err}：${A.oc.kind === 'exists' ? '这个正式版本已经存在，换一个版本号再上传' : '库里已有同名、但上传名或版本不同的制品，换一个文件名或版本'}。`
      : '选好制品库、文件和版本后就可以上传。')
  // 步骤导轨：已完成、当前、还没到
  function stepStates(A: Analysis): StepState[] {
    const d1 = !!st.repo
    const d2 = d1 && !!st.file && !A.E.file && !A.E.fileName && (st.repo.type !== 'GOLANG' || st.elf === true)
    const d3 = d2 && !!A.res && !A.E.version && A.ok
    const done = [d1, d2, d3, st.phase === 'done']
    const cur = done.indexOf(false)
    return done.map((d, i) => (d ? 'done' : i === cur ? 'cur' : 'todo'))
  }
  // 当前文件名对应的上传名；还没选文件时用链接里带来的 uploadName
  function curUploadName(): string {
    const r = st.repo
    if (r && st.fileName) { const t = resolveName(r.type, st.fileName, st.version && !checkVersion(st.version) ? st.version : 'x'); if (!('error' in t)) return t.uploadName }
    return hint
  }

  // —— 把当前状态算成快照 ——
  function stepsDraw(A: Analysis): StepsDraw {
    const f = st.file
    return {
      uploading: st.phase === 'uploading',
      hint,
      repos: reposByCreated().map((r) => ({ seq: r.seq, name: r.name, type: r.type, count: artifactsOf(r).length, checked: st.repo === r })),
      dropRepo: st.repo ? `${st.repo.name} ${acceptText(st.repo.type)}` : '',
      file: f ? { name: f.name, size: f.size, mock: isMock(f) } : null,
      golang: st.repo.type === 'GOLANG',
      elf: st.elf,
      errFile: A.E.file || '',
      fileName: st.fileName,
      fixName: A.E.fileName && !segOk(st.fileName, 255) ? cleanName(st.fileName) : '',
      version: st.version,
      shaOn: st.sha.on,
      shaDisabled: !st.file || st.phase === 'uploading',
      progName: A.res ? A.res.artifactName : '',
    }
  }
  function vchipsView(): VChipsView | null {
    const un = curUploadName(), s = versionSuggestions(st.repo, un)
    if (!un || !st.repo) return null
    return { un, s: s && { next: s.next, latest: s.latest ? s.latest.version : '', snaps: s.snaps.slice(0, 2).map((x) => x.version), all: s.all.slice(0, 6).map((x) => x.version), count: s.all.length } }
  }
  function liveView(A: Analysis): LiveView {
    const f = st.file, ex = A.oc && A.oc.kind !== 'new' ? A.oc.ex : null
    return {
      S: stepStates(A),
      errFileName: A.E.fileName || '',
      fnInvalid: !!A.E.fileName,
      errVersion: st.version || st.touched.has('version') ? A.E.version || '' : '',
      verInvalid: !!(A.E.version && st.version),
      vchips: vchipsView(),
      oc: { k: A.oc ? A.oc.kind : '', res: A.res, ex: ex && { artifactName: ex.artifactName, sizeBytes: ex.sizeBytes, sha256: ex.sha256 } },
      // 静态页的 shaStatus() 在显示结果时才看 crypto.subtle 和这次是不是覆盖 SNAPSHOT；重画时算出来是一样的
      sha: { hasFile: !!f, on: st.sha.on, state: st.sha.state, hex: st.sha.hex, err: st.sha.err, subtle: hasSubtle(), mock: !!f && isMock(f), over: !!A.oc && A.oc.kind === 'over' },
      ready: ready(A),
      help: helpText(A),
    }
  }
  function sideView(A: Analysis): SideView {
    const r = st.repo, res = A.res
    const fileName = st.fileName || (st.file ? st.file.name : '<fileName>')
    const sha = st.sha.on && st.sha.state === 'done' ? st.sha.hex : ''
    return { res, extHint: !!r && r.type !== 'GOLANG', bucket: r ? r.bucket : '', repoName: r ? r.name : '', cmd: curlUpload(r, st.version || '<version>', st.file ? st.file.name : '<本地文件>', fileName, sha), sha }
  }
  function doneView(): DoneView {
    const x = st.result as UploadResult, r = st.repo
    const p = pipesFor(r, x)[0]
    return { x, seq: r.seq, pipe: p ? { id: p.id, name: p.name } : null }
  }
  // 命名规则卡片显示的类型：点过类型按钮就用它，否则跟着当前选中的制品库
  const ruleType = (): RepoType => st.ruleType || (st.repo ? st.repo.type : 'JAVA')

  // 显示用的快照和重画的代数（模板里用代数做 key）
  const gen = reactive({ draw: 0, live: 0, rules: 0 })
  const A0 = analyze()
  const main = shallowRef<MainView>({ kind: 'form', d: stepsDraw(A0) })
  const live = shallowRef<LiveView>(liveView(A0))
  const side = shallowRef<SideView>(sideView(A0))
  const rule = ref<RepoType>(ruleType())
  // 上传进度：计时器每 120 毫秒更新一次；draw() 重建进度条时回到初始的样子
  const prog = reactive({ width: '0%', pct: '0%', speed: '准备中…' })

  // 要换掉的区域里有焦点时，换之前先让它离开：静态页换掉 innerHTML 之后焦点本来就落到 body（处理函数随后可能再放到别处）。
  // Vue 是一个一个地删掉旧节点，删到有焦点的那个时 Chrome 会按删了一半的页面排一次版，窄屏下窗口会被往回拉（PORTING 6.11）
  function blurInside(boxes: Array<HTMLElement | null>): void {
    const ae = document.activeElement
    if (ae instanceof HTMLElement && boxes.some((b) => !!b && b.contains(ae))) ae.blur()
  }

  function draw(): void {
    blurInside([root.value])
    const A = analyze()
    rule.value = ruleType()
    gen.rules++
    side.value = sideView(A)
    gen.live++
    if (st.phase === 'done') {
      main.value = { kind: 'done', v: doneView() }
      gen.draw++
      return
    }
    main.value = { kind: 'form', d: stepsDraw(A) }
    live.value = liveView(A)
    Object.assign(prog, { width: '0%', pct: '0%', speed: '准备中…' })
    gen.draw++
  }
  // 输入时只更新会变的部分，焦点和光标留在输入框里
  function refreshLive(): void {
    if (st.phase === 'done' || !root.value) return
    const A = analyze()
    side.value = sideView(A)
    live.value = liveView(A)
    blurInside([$('#up-side'), $('#up-vchips'), $('#up-shav')])
    gen.live++
  }

  function setFile(f: UpFile): void {
    st.file = f; st.fileName = f.name; st.elf = null; st.phase = 'form'
    st.sha.hex = ''; st.sha.state = 'idle'; st.sha.err = ''
    if (!st.version) st.version = guessVersion(f.name)
    if (st.repo.type === 'GOLANG') {
      if (isMock(f)) st.elf = true
      else f.slice(0, 4).arrayBuffer().then((buf) => { const u = new Uint8Array(buf); st.elf = u.length === 4 && u[0] === 0x7f && u[1] === 0x45 && u[2] === 0x4c && u[3] === 0x46; draw() }).catch(() => { st.elf = false; draw() })
    }
    draw()
    if (st.sha.on) void computeSha()
  }
  async function computeSha(): Promise<void> {
    const f = st.file
    if (!f) return
    st.sha.state = 'busy'; st.sha.hex = ''; st.sha.err = ''
    refreshLive()
    try {
      const hex = await sha256Hex(f)
      if (st.file !== f || !st.sha.on) return
      st.sha.hex = hex; st.sha.state = 'done'
    } catch {
      if (st.file !== f) return
      st.sha.state = 'error'; st.sha.err = '读取文件或计算失败，请重新选择文件。'
    }
    refreshLive()
  }

  function upload(): void {
    const A = analyze()
    if (!ready(A) || st.phase === 'uploading' || !st.file) return
    // 这次上传用点“上传”那一刻的制品库、文件、版本和校验值；之后页面上的改动都不影响它
    const snap: UploadSnap = { repo: st.repo, file: st.file, version: st.version, A, sha: st.sha.on && st.sha.state === 'done' ? st.sha.hex : '' }
    st.phase = 'uploading'
    draw()
    // 上传按钮换成了进度条，焦点交给“取消上传”
    void nextTick(() => { const cb = $('[data-act="cancel"]'); if (cb) cb.focus({ preventScroll: true }) })
    const total = st.file.size, dur = Math.min(4.2, Math.max(1.4, total / (26 * 1024 * 1024)))
    const t0 = performance.now()
    timer = setInterval(() => {
      const p = Math.min(1, (performance.now() - t0) / 1000 / dur)
      prog.width = (p * 100).toFixed(1) + '%'
      prog.pct = Math.floor(p * 100) + '%'
      prog.speed = `已上传 ${fmtSize(total * p)} / ${fmtSize(total)} · 约 ${fmtSize(total / dur)}/s`
      if (p >= 1) { stopTimer(); finish(snap) }
    }, 120)
  }
  function stopTimer(): void {
    if (timer) clearInterval(timer)
    timer = null
  }
  // 中途取消：服务端只在对象完整写入之后才登记制品，所以不会留下半个制品
  function cancel(): void {
    stopTimer()
    st.phase = 'form'
    draw()
    toast('已取消上传。服务端只在完整写入之后才登记制品，这次什么都没有留下。', 'info', 4200)
    void nextTick(() => { const b = $('[data-act="upload"]'); if (b) b.focus() })
  }
  function finish(snap: UploadSnap): void {
    // 已经取消、或者页面已经不在上传状态：什么也不登记
    if (st.phase !== 'uploading' || !snap.file || !root.value || !root.value.isConnected) return
    const A = snap.A, r = snap.repo, res = A.res, oc = A.oc, list = artifactsOf(r)
    if (!res || !oc) return
    const sent = snap.sha
    const rec: Artifact = { artifactName: res.artifactName, uploadName: res.uploadName, version: snap.version, snapshot: res.snapshot, sizeBytes: snap.file.size, sha256: sent || hexFrom(res.artifactName + snap.file.size + nowIso(), 64), uploadedAt: nowIso(), uploadedBy: '' }
    const over = oc.kind === 'over'
    if (oc.kind === 'over') { const i = list.indexOf(oc.ex); if (i >= 0) list.splice(i, 1) }
    list.unshift(rec)
    st.repo = r
    st.result = { artifactName: rec.artifactName, uploadName: rec.uploadName, version: rec.version, snapshot: rec.snapshot, overwritten: over, sizeBytes: rec.sizeBytes, sha256: rec.sha256, uploadedAt: rec.uploadedAt, checked: !!sent }
    st.phase = 'done'
    renderTree()
    draw()
    // 结果卡片比表单短得多：把它滚到眼前，焦点放到它的标题上（上传按钮已经不在了）
    void nextTick(() => {
      const card = $('.done-card')
      if (!card) return
      const h = card.querySelector('h2')
      if (h) { h.setAttribute('tabindex', '-1'); h.focus({ preventScroll: true }) }
      card.scrollIntoView({ block: 'start', behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth' })
    })
    toast(over ? `已覆盖 ${esc(rec.artifactName)}` : `已上传 ${esc(rec.artifactName)}`)
  }

  // —— 事件处理（静态页挂在 root 上的 change、input、click 监听器）——
  // 换制品库：重画后焦点放回刚选的单选框；换到 GOLANG 库而文件还没检查过 ELF 头时，按新库重新选一次这个文件
  function onRepo(value: string): void {
    const r = findRepo(value)
    if (!r) return
    st.repo = r
    if (st.file && st.repo.type === 'GOLANG' && st.elf === null) setFile(st.file); else draw()
    void nextTick(() => { const again = $(`input[name="up-repo"][value="${value}"]`); if (again) again.focus() })
  }
  // 文件名、版本输入框：每输入一个字都更新（去掉首尾空白），只刷新会变的部分
  function onField(k: 'fileName' | 'version', value: string): void {
    st[k] = value.trim()
    st.touched.add(k)
    refreshLive()
  }
  function onSha(checked: boolean): void {
    st.sha.on = checked
    if (checked) void computeSha(); else { st.sha.state = 'idle'; st.sha.hex = ''; refreshLive() }
  }
  function sample(): void {
    const s = SAMPLES[st.repo.type]
    if (!st.version) st.version = SAMPLE_VERSIONS[st.repo.type]
    setFile({ name: s[0], size: s[1], mock: true })
  }
  function clearFile(): void {
    st.file = null; st.fileName = ''; st.elf = null; st.sha.state = 'idle'; st.sha.hex = ''
    draw()
  }
  function again(): void {
    st.file = null; st.fileName = ''; st.version = ''; st.phase = 'form'; st.result = null; st.sha.state = 'idle'; st.sha.hex = ''
    draw()
  }
  // “可以改成”的建议：换成清理过的文件名，整块重画
  function fix(name: string): void {
    st.fileName = name
    draw()
  }
  // 版本建议：填进输入框（不重建它），只刷新会变的部分
  function pickVersion(v: string): void {
    st.version = v
    const inp = $('#up-ver')
    if (inp instanceof HTMLInputElement) inp.value = st.version
    refreshLive()
  }
  // 命名规则按类型切换：只重建这张卡片，焦点放回刚点的按钮
  function pickRule(t: RepoType): void {
    st.ruleType = t
    rule.value = ruleType()
    gen.rules++
    void nextTick(() => { const again = $(`[data-rule="${st.ruleType}"]`); if (again) again.focus() })
  }
  function unmount(): void {
    stopTimer()
  }

  return { gen, main, live, side, rule, prog, onRepo, onField, onSha, setFile, sample, clearFile, again, fix, pickVersion, pickRule, upload, cancel, unmount }
}

type UploadCtl = ReturnType<typeof createUpload>
export const UPLOAD_KEY: InjectionKey<UploadCtl> = Symbol('upload')
// 子组件拿到页面的状态和事件处理
export function useUploadCtl(): UploadCtl {
  const c = inject(UPLOAD_KEY)
  if (!c) throw new Error('upload controller is not provided')
  return c
}
