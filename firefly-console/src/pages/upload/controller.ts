// 上传制品页面的状态、重画和事件处理（静态页 pageUpload 闭包里的 st、analyze、draw、refreshLive、upload、finish 和各个监听器）。
// 数据来自制品库服务（firefly-artifact）：制品库列表、每个库的制品数和流水线列表是打开页面时读好的（load.ts）；
// 这个制品名在库里现在是什么样、这个上传名已有哪些版本，在页面上按需读（lookup.ts）；上传是一个 PUT，请求体就是文件本身，
// 服务端收全并写进 TOS 之后才登记制品（api/artifact.ts 的 uploadArtifact）。
//
// 页面不轮询，也不跟着别处的改动刷新（静态页没有 watch），只在自己的事件里重画，而且分两种：
// - draw()：用 innerHTML 整块重建 #up-main、#up-side、#up-rules，原来的元素（连同焦点）都没了，除非处理函数随后自己放回焦点；
// - refreshLive()：输入时调用，只重建侧栏、版本建议（#up-vchips）、三种结果（.ux-oc-wrap）和 SHA-256 状态（#up-shav）；
//   步骤状态、错误提示、aria-invalid、上传按钮和说明只改文字、类名和属性；其余部分（比如“可以改成”的建议、输入框里的值）保持原样。
// 这里照搬这两种重画：每次重画时把要显示的内容算成普通对象（快照；模板只读快照，所以不会自己变），
// 再用重画的代数（gen）做 key，让 Vue 像 innerHTML 一样换掉对应的那块 DOM：焦点、CSS 过渡、复制按钮的“已复制”都和静态页一样。
// 按需读的数据回来时也调用 refreshLive()，这时只换掉内容真的变了的那几块（静态页里这些是同步算出来的，没有这一刻）
import { inject, nextTick, onMounted, reactive, ref, shallowRef, type InjectionKey, type Ref } from 'vue'
import { getArtifact, listAllArtifacts, uploadArtifact, type Artifact, type Repo, type RepoType, type UploadResult } from '../../api/artifact'
import { errorText } from '../../api/errors'
import { ApiError, asApiError, attempt, isNotFound } from '../../api/http'
import { acceptText } from '../../lib/constants'
import { esc } from '../../lib/esc'
import { fmtSize } from '../../lib/format'
import { versionSuggestions } from '../../lib/naming'
import { curlUpload, pipesFor } from '../../lib/repos'
import { segOk } from '../../lib/validate'
import { toast } from '../../services/toast'
import { renderTree } from '../../shell/tree'
import { loadRepos, type RepoEntry, type UploadData } from './load'
import { checkVersion, cleanName, guessVersion, outcomeOf, resolveName, type Outcome, type Resolved } from './logic'
import { createLookup, type Got } from './lookup'
import { hasSubtle, sha256Hex } from './sha256'

type Phase = 'form' | 'uploading' | 'done'
type ShaState = 'idle' | 'busy' | 'done' | 'error'
// 上传完成后显示的结果：服务端返回的字段，加上这次有没有带 X-Firefly-Sha256（带了又成功了，就是服务端核对过、一致）
type DoneResult = UploadResult & { checked: boolean }
// 服务端按字段拒绝上传时的说明，显示在那一项下面（本地检查和服务端的规则不一致时才会有，比如服务端配置的大小上限更低）；
// 改了那一项（换了文件、改了文件名或版本、换了库）就不再显示
type SrvField = 'file' | 'fileName' | 'version'
interface UploadState {
  // 一个制品库也没有时为 null
  repo: Repo | null
  file: File | null
  fileName: string
  version: string
  // GOLANG 库里文件的前 4 个字节是不是 ELF 头：null 表示还没检查（或者选文件时不是 GOLANG 库）
  elf: boolean | null
  phase: Phase
  result: DoneResult | null
  // 输入过的输入框：版本框输入过之后，清空了也要提示“请填写版本。”
  touched: Set<'fileName' | 'version'>
  sha: { on: boolean; state: ShaState; hex: string; err: string }
  // 命名规则卡片上选的类型；空表示跟着当前选中的制品库
  ruleType: RepoType | ''
  srv: Partial<Record<SrvField, string>>
}
interface Analysis {
  E: { file?: string; repo?: string; fileName?: string; version?: string }
  res: Resolved | null
  oc: Outcome | null
  // 推导出了制品名、还不知道结果时：'pending' 是还在查，ApiError 是没查到
  q: 'pending' | ApiError | null
  ok: boolean
}

// 步骤导轨的三种状态：已完成、当前、还没到
export type StepState = 'done' | 'cur' | 'todo'
export const STATE_ZH: Record<StepState, string> = { done: '已完成', cur: '当前步骤', todo: '' }

// —— 快照：每次重画时算好，交给模板显示 ——
interface RepoCard {
  id: string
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
  file: { name: string; size: number } | null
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
  // 读这个上传名已有的版本失败时的说明；读到了时为 ''
  err: string
  // null：这个上传名在库里还没有版本（或者没读到）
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
  x: DoneResult
  repoId: string
  // 打开页面时读到的流水线里，能从这个库选到这个制品的第一条（“用 … 部署”）；没有时为 null
  pipe: { id: number; name: string } | null
  // 打开页面时没读到流水线列表：不知道有没有能部署它的流水线
  pipesDown: boolean
}
type MainView = { kind: 'form'; d: StepsDraw } | { kind: 'done'; v: DoneView } | { kind: 'empty' }
// 重画的代数：模板里用它们做 key，变了就整块换掉
export interface Gens {
  draw: number
  side: number
  vchips: number
  oc: number
  sha: number
  rules: number
}

interface UploadSnap {
  repo: Repo
  file: File
  fileName: string
  version: string
  res: Resolved
  over: boolean
  sha: string
}

// 按需读的数据的键：制品库的 id 和名字（制品名，或者上传名）
const okey = (repoId: string, name: string): string => JSON.stringify([repoId, name])
const unkey = (key: string): [string, string] => JSON.parse(key) as [string, string]
const same = (a: unknown, b: unknown): boolean => JSON.stringify(a) === JSON.stringify(b)

// 服务端按字段拒绝时显示在哪一项下面、说什么（ArtifactUploadService 先查这些，再读请求体）；英文的 message 只用来分辨是哪一项
function fieldError(e: ApiError, size: number): [SrvField, string] | null {
  if (e.kind !== 'business') return null
  switch (e.code) {
    case 'ARTIFACT_LENGTH_REQUIRED':
      return ['file', errorText(e)]
    case 'ARTIFACT_TOO_LARGE': {
      const m = /(\d+) bytes/.exec(e.detail)
      return ['file', m ? `文件有 ${fmtSize(size)}，超过了服务端 ${fmtSize(Number(m[1]))} 的上限（ARTIFACT_TOO_LARGE）。` : errorText(e)]
    }
    case 'ARTIFACT_FILE_TYPE_NOT_ALLOWED':
      return /ELF/.test(e.detail) ? ['file', '这不是 ELF 可执行文件。GOLANG 制品库只接受用 GOOS=linux 编译的二进制（ARTIFACT_FILE_TYPE_NOT_ALLOWED）。'] : ['fileName', errorText(e)]
    case 'ARTIFACT_NAME_INVALID':
      return [/^(a )?version/i.test(e.detail) ? 'version' : 'fileName', errorText(e)]
  }
  return null
}

// data：打开页面时读到的数据；root：页面里 .ux-split 的模板引用，
// 静态页用 $(…, root) 找元素放焦点、改输入框的值，这里同样只在自己的这块 DOM 里找
export function createUpload(data: UploadData, root: Ref<HTMLElement | null>) {
  const hint = data.hint
  // 第 1 步的制品库和各自的制品数；上传了新制品之后这个库的数字加一，库在这期间被删除时重新读
  let repos: RepoEntry[] = data.repos
  const st: UploadState = { repo: data.pre, file: null, fileName: '', version: '', elf: null, phase: 'form', result: null, touched: new Set(), sha: { on: false, state: 'idle', hex: '', err: '' }, ruleType: '', srv: {} }
  // 正在进行的上传；它的序号对不上时，回应来自已经不算数的那一次
  let job: { abort: () => void } | null = null
  let jobSeq = 0
  // 页面已经卸载：之后回来的回应什么也不做
  let gone = false
  const $ = (sel: string): HTMLElement | null => (root.value ? root.value.querySelector<HTMLElement>(sel) : null)

  // 这个制品名在库里现在是什么样（GET …/artifacts/{artifactName}；404 ARTIFACT_NOT_FOUND 时为 null，就是新制品）
  const ocL = createLookup<Artifact | null>((key, signal) => {
    const [id, name] = unkey(key)
    return getArtifact(id, name, { signal }).catch((e: unknown) => {
      if (e instanceof ApiError && isNotFound(e, 'ARTIFACT_NOT_FOUND')) return null
      throw e
    })
  }, (key) => settled(key, ocL.get(key)))
  // 这个上传名在库里已有的制品（GET …/artifacts?uploadName=，读完所有页），用来给出版本建议
  const chL = createLookup<Artifact[]>((key, signal) => {
    const [id, un] = unkey(key)
    return listAllArtifacts(id, { uploadName: un }, { signal })
  }, (key) => settled(key, chL.get(key)))
  if (data.pre && hint && data.hintArts) chL.set(okey(data.pre.id, hint), data.hintArts)

  function analyze(): Analysis {
    const E: Analysis['E'] = {}
    let res: Resolved | null = null, oc: Outcome | null = null, q: Analysis['q'] = null
    const f = st.file, r = st.repo
    if (!f) E.file = '先选择一个文件。'
    else if (f.size === 0) E.file = '空文件不能上传（ARTIFACT_LENGTH_REQUIRED）。'
    else if (f.size > 1073741824) E.file = `文件有 ${fmtSize(f.size)}，超过 1 GiB 的上限（ARTIFACT_TOO_LARGE）。`
    else if (r && r.type === 'GOLANG' && st.elf === false) E.file = '这不是 ELF 可执行文件。GOLANG 制品库只接受用 GOOS=linux 编译的二进制（ARTIFACT_FILE_TYPE_NOT_ALLOWED）。'
    else if (st.srv.file) E.file = st.srv.file
    if (!r) E.repo = '请选择制品库。'
    if (f) {
      if (!st.fileName) E.fileName = '请填写文件名。'
      else if (!segOk(st.fileName, 255)) E.fileName = '文件名只能用字母、数字、点、下划线和短横线，以字母或数字开头；空格、括号和中文都不行（ARTIFACT_NAME_INVALID）。'
      else if (st.srv.fileName) E.fileName = st.srv.fileName
    }
    const vErr = checkVersion(st.version) || st.srv.version || ''
    if (vErr) E.version = vErr
    if (r && f && !E.fileName && !vErr) {
      const x = resolveName(r.type, st.fileName, st.version)
      if ('error' in x) E.fileName = x.error
      else {
        res = x
        const got = ocL.get(okey(r.id, x.artifactName))
        if (!got) q = 'pending'
        else if (got.ok) oc = outcomeOf(got.value, x)
        else q = got.error
      }
    }
    return { E, res, oc, q, ok: !Object.keys(E).length && !!oc && (oc.kind === 'new' || oc.kind === 'over') }
  }
  // 要发 X-Firefly-Sha256 时，得等本地算完才能上传
  const shaWaiting = (): boolean => st.sha.on && st.sha.state !== 'done'
  const ready = (A: Analysis): boolean => A.ok && !shaWaiting()
  // 纯文本：refreshLive 只换它的文字
  const helpText = (A: Analysis): string => (ready(A) ? `一切就绪。上传会用 PUT 把文件原样发给服务端，边传边算 SHA-256${st.sha.on ? '，并和请求头里的值核对' : ''}。` : A.ok && shaWaiting() ? '正在本地计算 SHA-256，算完就可以上传。'
    : A.oc && A.oc.code === 409 ? `现在上传会得到 409 ${A.oc.err}：${A.oc.kind === 'exists' ? '这个正式版本已经存在，换一个版本号再上传' : '库里已有同名、但上传名或版本不同的制品，换一个文件名或版本'}。`
      : A.q && !Object.keys(A.E).length ? (A.q === 'pending' ? '正在查询这个制品名…' : `没能查询这个制品名：${errorText(A.q)}改一下文件名或版本会重新查询。`)
        : '选好制品库、文件和版本后就可以上传。')
  // 步骤导轨：已完成、当前、还没到
  function stepStates(A: Analysis): StepState[] {
    const r = st.repo
    const d1 = !!r
    const d2 = !!r && !!st.file && !A.E.file && !A.E.fileName && (r.type !== 'GOLANG' || st.elf === true)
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
  // 这一刻页面要读的两样：这个制品名现在的样子、这个上传名已有的版本。返回 true 表示安排了读取（要重新算一遍 analyze）
  function need(A: Analysis, retry: boolean): boolean {
    const r = st.repo
    const a = ocL.want(r && A.res ? okey(r.id, A.res.artifactName) : '', retry)
    const un = r ? curUploadName() : ''
    const b = chL.want(r && un ? okey(r.id, un) : '', retry)
    return a || b
  }

  // —— 把当前状态算成快照 ——
  function stepsDraw(A: Analysis, r: Repo): StepsDraw {
    const f = st.file
    return {
      uploading: st.phase === 'uploading',
      hint,
      repos: repos.map((e) => ({ id: e.repo.id, name: e.repo.name, type: e.repo.type, count: e.count, checked: e.repo.id === r.id })),
      dropRepo: `${r.name} ${acceptText(r.type)}`,
      file: f ? { name: f.name, size: f.size } : null,
      golang: r.type === 'GOLANG',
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
  // 版本建议：还在读的时候先不显示
  function vchipsView(): VChipsView | null {
    const r = st.repo, un = curUploadName()
    if (!un || !r) return null
    const got = chL.get(okey(r.id, un))
    if (!got) return null
    if (!got.ok) return { un, err: errorText(got.error), s: null }
    const s = versionSuggestions(got.value, un)
    return { un, err: '', s: s && { next: s.next, latest: s.latest ? s.latest.version : '', snaps: s.snaps.slice(0, 2).map((x) => x.version), all: s.all.slice(0, 6).map((x) => x.version), count: s.all.length } }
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
      sha: { hasFile: !!f, on: st.sha.on, state: st.sha.state, hex: st.sha.hex, err: st.sha.err, subtle: hasSubtle(), over: !!A.oc && A.oc.kind === 'over' },
      ready: ready(A),
      help: helpText(A),
    }
  }
  function sideView(A: Analysis): SideView {
    const r = st.repo, res = A.res
    const fileName = st.fileName || (st.file ? st.file.name : '<fileName>')
    const sha = st.sha.on && st.sha.state === 'done' ? st.sha.hex : ''
    // 一个制品库也没有时，bucket、库名和库的 id 都用占位
    return { res, extHint: !!r && r.type !== 'GOLANG', bucket: r ? r.bucket : '<bucket>', repoName: r ? r.name : '<制品库>', cmd: curlUpload(r ? r.id : '<repositoryId>', st.version || '<version>', st.file ? st.file.name : '<本地文件>', fileName, sha), sha }
  }
  function doneView(x: DoneResult, r: Repo): DoneView {
    const pipes = data.pipelines
    const p = pipes ? pipesFor(pipes, r.id, x.uploadName)[0] : undefined
    return { x, repoId: r.id, pipe: p ? { id: p.id, name: p.name } : null, pipesDown: !pipes }
  }
  // 命名规则卡片显示的类型：点过类型按钮就用它，否则跟着当前选中的制品库
  const ruleType = (): RepoType => st.ruleType || (st.repo ? st.repo.type : 'JAVA')

  // 显示用的快照和重画的代数（模板里用代数做 key）
  const gen = reactive<Gens>({ draw: 0, side: 0, vchips: 0, oc: 0, sha: 0, rules: 0 })
  const A0 = analyze()
  const main = shallowRef<MainView>(st.repo ? { kind: 'form', d: stepsDraw(A0, st.repo) } : { kind: 'empty' })
  const live = shallowRef<LiveView>(liveView(A0))
  const side = shallowRef<SideView>(sideView(A0))
  const rule = ref<RepoType>(ruleType())
  // 上传进度：来自 XMLHttpRequest 的 upload 进度事件；sent 表示字节都发出去了，在等服务端确认。draw() 重建进度条时回到初始的样子
  const prog = reactive({ width: '0%', pct: '0%', speed: '准备中…', sent: false })

  // 要换掉的区域里有焦点时，换之前先让它离开：静态页换掉 innerHTML 之后焦点本来就落到 body（处理函数随后可能再放到别处）。
  // Vue 是一个一个地删掉旧节点，删到有焦点的那个时 Chrome 会按删了一半的页面排一次版，窄屏下窗口会被往回拉（PORTING 6.11）
  function blurInside(boxes: Array<HTMLElement | null>): void {
    const ae = document.activeElement
    if (ae instanceof HTMLElement && boxes.some((b) => !!b && b.contains(ae))) ae.blur()
  }

  function draw(): void {
    blurInside([root.value])
    let A = analyze()
    if (st.phase === 'form' && need(A, true)) A = analyze()
    rule.value = ruleType()
    gen.rules++
    side.value = sideView(A)
    gen.side++
    if (st.phase === 'done' && st.result && st.repo) {
      main.value = { kind: 'done', v: doneView(st.result, st.repo) }
      gen.draw++
      return
    }
    if (!st.repo) {
      main.value = { kind: 'empty' }
      gen.draw++
      return
    }
    main.value = { kind: 'form', d: stepsDraw(A, st.repo) }
    live.value = liveView(A)
    gen.vchips++
    gen.oc++
    gen.sha++
    Object.assign(prog, { width: '0%', pct: '0%', speed: '准备中…', sent: false })
    gen.draw++
  }
  // 输入时只更新会变的部分，焦点和光标留在输入框里。async：按需读的数据回来了（不是用户的输入），这时只换掉内容变了的块，
  // 读失败的也不重读
  function refreshLive(async = false): void {
    if (st.phase !== 'form' || !root.value || !st.repo) return
    let A = analyze()
    if (need(A, !async)) A = analyze()
    const s = sideView(A), l = liveView(A), was = live.value
    if (async && same(s, side.value) && same(l, was)) return
    const ch = { side: !async || !same(s, side.value), vchips: !async || !same(l.vchips, was.vchips), oc: !async || !same(l.oc, was.oc), sha: !async || !same(l.sha, was.sha) }
    blurInside([ch.side ? $('#up-side') : null, ch.vchips ? $('#up-vchips') : null, ch.sha ? $('#up-shav') : null])
    live.value = l
    if (ch.side) {
      side.value = s
      gen.side++
    }
    if (ch.vchips) gen.vchips++
    if (ch.oc) gen.oc++
    if (ch.sha) gen.sha++
  }
  // 按需读的一样数据读完了：页面还在表单阶段就刷新；制品库在这期间被删除了时重新读制品库列表
  function settled<T>(key: string, got: Got<T>): void {
    if (gone) return
    if (got && !got.ok && isNotFound(got.error, 'ARTIFACT_REPOSITORY_NOT_FOUND')) repoGone(unkey(key)[0], true)
    refreshLive(true)
  }

  // 制品库在页面打开期间被删除了（上传或者查询得到 404 ARTIFACT_REPOSITORY_NOT_FOUND）：重新读制品库列表和制品数。
  // 选中的库不在了就换成列表里的第一个（和打开页面时 ?repository= 对不上一样），一个也不剩时显示“还没有制品库”；
  // 选中的库还在时不重画，新的列表等下一次重画再用。每个库最多重新读一次（服务端说法前后不一时不会一直读）。
  // say：一个库也不剩时要不要提示（上传失败时 failed() 已经提示过库不存在，那时不再说）
  const goneIds = new Set<string>()
  function repoGone(id: string, say: boolean): void {
    if (gone || goneIds.has(id)) return
    goneIds.add(id)
    void attempt(() => loadRepos()).then((r) => {
      if (gone) return
      if (!r.ok) { toast(errorText(r.error), 'bad'); return }
      repos = r.value
      if (st.phase !== 'form' || !st.repo || repos.some((e) => e.repo.id === (st.repo as Repo).id)) return
      const was = st.repo, next = repos.length ? repos[0].repo : null, hadFile = !!st.file
      st.repo = next
      // 换成了另一个库：选好的文件不带过去，否则表单还是“一切就绪”，再点一次“上传”就传进了用户没有选过的库
      // （制品删不掉，正式版本也不能再传）。提示里说清楚现在选中的是哪个库，上传失败时也说（failed() 的提示只说了库不存在）
      if (next) toast(`制品库 ${esc(was.name)} 已经被删除了，现在选中的是 ${esc(next.name)}。${hadFile ? '请重新选择文件。' : ''}`, 'info', 6000)
      else if (say) toast(`制品库 ${esc(was.name)} 已经被删除了。`, 'info')
      // 和点“换一个”一样：清掉文件、文件名、ELF 检查结果、SHA-256 和服务端的字段错误，再按现在选中的库重画；版本留着
      clearFile()
    })
  }

  function setFile(f: File): void {
    st.file = f; st.fileName = f.name; st.elf = null; st.phase = 'form'; st.srv = {}
    st.sha.hex = ''; st.sha.state = 'idle'; st.sha.err = ''
    if (!st.version) st.version = guessVersion(f.name)
    if (st.repo && st.repo.type === 'GOLANG') {
      // 读前 4 个字节看是不是 ELF 头；读完时已经换了文件（或者离开了页面）就不管了
      f.slice(0, 4).arrayBuffer().then((buf) => {
        if (st.file !== f || gone) return
        const u = new Uint8Array(buf)
        st.elf = u.length === 4 && u[0] === 0x7f && u[1] === 0x45 && u[2] === 0x4c && u[3] === 0x46
        draw()
      }).catch(() => {
        if (st.file !== f || gone) return
        st.elf = false
        draw()
      })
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
    const r = st.repo, f = st.file
    if (!ready(A) || st.phase !== 'form' || !r || !f || !A.res || !A.oc) return
    // 这次上传用点“上传”那一刻的制品库、文件、文件名、版本和校验值；之后页面上的改动都不影响它
    const snap: UploadSnap = { repo: r, file: f, fileName: st.fileName, version: st.version, res: A.res, over: A.oc.kind === 'over', sha: st.sha.on && st.sha.state === 'done' ? st.sha.hex : '' }
    st.phase = 'uploading'
    draw()
    // 上传按钮换成了进度条，焦点交给“取消上传”
    void nextTick(() => { const cb = $('[data-act="cancel"]'); if (cb) cb.focus({ preventScroll: true }) })
    const my = ++jobSeq, t0 = performance.now()
    const u = uploadArtifact({ repositoryId: r.id, version: snap.version, fileName: snap.fileName, file: f, sha256: snap.sha }, {
      // 已经交给网络的字节；速度按开始以来的平均算
      onProgress: (loaded, total) => {
        if (my !== jobSeq || prog.sent || !total) return
        const p = Math.min(1, loaded / total), sec = Math.max(0.05, (performance.now() - t0) / 1000)
        prog.width = (p * 100).toFixed(1) + '%'
        prog.pct = Math.floor(p * 100) + '%'
        prog.speed = `已上传 ${fmtSize(loaded)} / ${fmtSize(total)} · 约 ${fmtSize(Math.round(loaded / sec))}/s`
      },
      // 字节都发出去了，服务端还要写完 TOS、登记制品才回应：这时取消已经来不及，按钮禁用
      onSent: () => {
        if (my !== jobSeq) return
        Object.assign(prog, { width: '100%', pct: '100%', speed: '等待服务端确认…', sent: true })
      },
    })
    job = u
    u.done.then((x) => {
      if (my !== jobSeq) return
      job = null
      finish(snap, x.status, x.body)
    }, (e: unknown) => {
      if (my !== jobSeq) return
      job = null
      failed(snap, asApiError(e))
    })
  }
  // 中途取消：服务端只在收全请求体、完整写进 TOS 之后才登记制品，所以字节还没发完时取消，不会留下半个制品。
  // 字节发完之后按钮就禁用了（那时服务端可能已经在登记）。取消的结果由 failed() 处理（abort）
  function cancel(): void {
    if (job && !prog.sent) job.abort()
  }
  // 上传成功：显示服务端返回的结果
  function finish(snap: UploadSnap, status: 200 | 201, x: UploadResult): void {
    if (gone) return
    const r = snap.repo
    // 记下服务端现在的这一份：再选同一个制品名时不用再查，这个上传名的版本建议里也有它
    const art: Artifact = { artifactName: x.artifactName, uploadName: x.uploadName, version: x.version, snapshot: x.snapshot, sizeBytes: x.sizeBytes, sha256: x.sha256, uploadedAt: x.uploadedAt, uploadedBy: '' }
    ocL.set(okey(r.id, art.artifactName), art)
    const ck = okey(r.id, art.uploadName), list = chL.peek(ck)
    if (list) chL.set(ck, [art, ...list.filter((a) => a.artifactName !== art.artifactName)])
    // 新建的制品让第 1 步里这个库的制品数加一（覆盖 SNAPSHOT 时不变）
    const entry = repos.find((e) => e.repo.id === r.id)
    if (entry && status === 201) entry.count += 1
    st.repo = r
    st.result = { artifactName: x.artifactName, uploadName: x.uploadName, version: x.version, snapshot: x.snapshot, overwritten: x.overwritten, sizeBytes: x.sizeBytes, sha256: x.sha256, uploadedAt: x.uploadedAt, checked: !!snap.sha }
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
    toast(x.overwritten ? `已覆盖 ${esc(x.artifactName)}` : `已上传 ${esc(x.artifactName)}`)
  }
  // 上传没有成功：回到表单，文件、文件名、版本和校验值都留着，说明发生了什么
  function failed(snap: UploadSnap, e: ApiError): void {
    if (gone) return
    const sent = prog.sent
    st.phase = 'form'
    if (e.kind === 'abort') {
      draw()
      toast('已取消上传。服务端只在完整写入之后才登记制品，这次什么都没有留下。', 'info', 4200)
      void nextTick(() => { const b = $('[data-act="upload"]'); if (b) b.focus() })
      return
    }
    const fe = fieldError(e, snap.file.size)
    let msg = errorText(e)
    if (fe) {
      st.srv[fe[0]] = fe[1]
      msg = fe[1]
    } else if (e.kind === 'network') {
      msg = '上传没有完成：连接在服务端回应之前断开了。页面重新查询了这个制品名，服务端有没有登记它，以第 3 步显示的为准。'
    } else if (e.code === 'ARTIFACT_UPLOAD_INCOMPLETE') {
      msg = '上传没有完成（ARTIFACT_UPLOAD_INCOMPLETE）：服务端没有收全文件，这次什么都没有登记。'
    } else if (e.code === 'ARTIFACT_CHECKSUM_MISMATCH' && !/must be/.test(e.detail)) {
      // 服务端收完文件之后核对 SHA-256 不一致：对象已经写进了 TOS
      msg = `上传的内容和请求头里的 SHA-256 对不上（ARTIFACT_CHECKSUM_MISMATCH）。${snap.over ? 'TOS 里的对象已经被替换，索引还是旧的大小和 SHA-256：这个 SNAPSHOT 在重新上传成功之前部署会失败（ARTIFACT_OBJECT_CHANGED）。' : '这个制品没有登记。'}`
    }
    // 这个制品名的结果要重新查：409 说明在这期间有人传了同名的制品；连接断开、或者字节都发出去之后才出错时，服务端可能已经登记了它
    if (e.status === 409 || e.kind === 'network' || sent) ocL.drop(okey(snap.repo.id, snap.res.artifactName))
    if (isNotFound(e, 'ARTIFACT_REPOSITORY_NOT_FOUND')) repoGone(snap.repo.id, false)
    draw()
    toast(msg, 'bad', 6000)
    // 能马上再传就把焦点放到“上传”上；不能时放到要改的那一项上（结果要重新查时先放到版本上）
    void nextTick(() => {
      const b = $('[data-act="upload"]')
      if (b instanceof HTMLButtonElement && !b.disabled) { b.focus(); return }
      const el = $(st.srv.file ? '[data-act="clear-file"]' : st.srv.fileName ? '#up-fn' : '#up-ver')
      if (el) el.focus()
    })
  }

  // —— 事件处理（静态页挂在 root 上的 change、input、click 监听器）——
  // 换制品库：重画后焦点放回刚选的单选框；换到 GOLANG 库而文件还没检查过 ELF 头时，按新库重新选一次这个文件
  function onRepo(value: string): void {
    const e = repos.find((x) => x.repo.id === value)
    // 这个库在重新读列表时已经不在了：按现在的列表重画，单选框回到原来选中的那一个
    if (!e) { draw(); return }
    st.repo = e.repo
    st.srv = {}
    if (st.file && st.repo.type === 'GOLANG' && st.elf === null) setFile(st.file); else draw()
    void nextTick(() => { const again = $(`input[name="up-repo"][value="${CSS.escape(value)}"]`); if (again) again.focus() })
  }
  // 文件名、版本输入框：每输入一个字都更新（去掉首尾空白），只刷新会变的部分
  function onField(k: 'fileName' | 'version', value: string): void {
    st[k] = value.trim()
    st.touched.add(k)
    delete st.srv[k]
    refreshLive()
  }
  function onSha(checked: boolean): void {
    st.sha.on = checked
    if (checked) void computeSha(); else { st.sha.state = 'idle'; st.sha.hex = ''; refreshLive() }
  }
  function clearFile(): void {
    st.file = null; st.fileName = ''; st.elf = null; st.sha.state = 'idle'; st.sha.hex = ''; st.srv = {}
    draw()
  }
  function again(): void {
    st.file = null; st.fileName = ''; st.version = ''; st.phase = 'form'; st.result = null; st.sha.state = 'idle'; st.sha.hex = ''; st.srv = {}
    draw()
  }
  // “可以改成”的建议：换成清理过的文件名，整块重画
  function fix(name: string): void {
    st.fileName = name
    delete st.srv.fileName
    draw()
  }
  // 版本建议：填进输入框（不重建它），只刷新会变的部分
  function pickVersion(v: string): void {
    st.version = v
    delete st.srv.version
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
  // 页面出现之后才开始按需读（打开页面时没读到链接里那个上传名的版本时，现在读）
  onMounted(() => { if (st.repo) need(analyze(), false) })
  // 离开页面：不再读，还在上传就取消（字节还没发完时服务端什么也不登记；已经发完的，服务端可能照样登记，页面看不到结果了）
  function unmount(): void {
    gone = true
    ocL.stop()
    chL.stop()
    if (job) {
      const j = job
      job = null
      j.abort()
    }
  }

  return { gen, main, live, side, rule, prog, onRepo, onField, onSha, setFile, clearFile, again, fix, pickVersion, pickRule, upload, cancel, unmount }
}

type UploadCtl = ReturnType<typeof createUpload>
export const UPLOAD_KEY: InjectionKey<UploadCtl> = Symbol('upload')
// 子组件拿到页面的状态和事件处理
export function useUploadCtl(): UploadCtl {
  const c = inject(UPLOAD_KEY)
  if (!c) throw new Error('upload controller is not provided')
  return c
}
