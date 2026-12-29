// 概览页的数据整理（静态页“页面：概览”和“精修：外壳、概览、流水线”里的 failText、OVX_WD、ovxWeek、ovxChartHtml、
// ovxSuggestions、ovxParts）。静态页拼的是 HTML 字符串，这里只整理出要显示的数据（都是普通数据），标记由各个组件的模板生成。
// 数据是 data.ts 里 OVD 读到的那一份；什么时候重新整理见 part.ts：打开页面时一次，之后每次刷新一次
import type { ArtifactPipelineSummary, BuildDetail, BuildSummary, TriggerOrigin } from '../../api/pipeline'
import { buildJobsOf, runSince } from '../../lib/builds'
import { CODE_ZH } from '../../lib/codes'
import { acceptText } from '../../lib/constants'
import { dayDiff, nowMs, rel } from '../../lib/format'
import type { IconName } from '../../lib/icons'
import { recOverdue } from '../../lib/rec'
import { FRESH_MS, OVD, pickable, usageKey, type ArtRepo, type PipeSide, type Usage } from './data'

// 流水线服务这一侧：页面显示时总是读到了；还没有时（页面设置数据之前）当作什么都没有
const EMPTY: PipeSide = { pipelines: [], stats: { utcOffsetMinutes: 480, days: [] }, recent: [], run: [], fails: [], back: [] }
const pipe = (): PipeSide => OVD.pipe ?? EMPTY

// 今天（计数的最后一天）：一共几次、几次还没有结论（排队和运行）、几次失败
function today(): { total: number; running: number; failed: number } {
  const days = pipe().stats.days
  const t = days[days.length - 1]
  return t ? { total: t.pending + t.running + t.success + t.failure, running: t.pending + t.running, failed: t.failure } : { total: 0, running: 0, failed: 0 }
}
// 最近一次执行失败的流水线，失败的那次新的在前
function failing(): Array<{ name: string; b: BuildSummary }> {
  return pipe().pipelines
    .flatMap((p) => (p.latestBuild && p.latestBuild.status === 'FAILURE' ? [{ name: p.name, b: p.latestBuild }] : []))
    .sort((x, y) => y.b.id - x.b.id)
}

/* —— 问候下面那句话 —— */
// 今天执行了几次、几次失败，以及要不要先看一眼失败（静态页 ovxParts 里的 today + after，后面跟着一个接口标注）
export function ovxSubText(): string {
  const t = today()
  const n = failing().length
  const day = !t.total ? '今天还没有执行。'
    : `今天执行了 ${t.total} 次${t.running ? `，${t.running} 次还在运行` : ''}${t.failed ? `，${t.failed} 次失败` : t.running ? '，其余都成功了' : '，全部成功'}。`
  const after = n === 1 ? '有一个失败值得先看一眼。' : n ? `有 ${n} 个失败值得先看一眼。` : t.running ? '等运行中的执行结束就好。' : '一切都很安静。'
  return day + after
}

/* —— KPI —— */
// 成功率按近 7 天已经结束的执行算；制品库服务没有响应时，库和制品的数字显示“—”
export function ovxKpis() {
  const d = pipe(), t = today(), art = OVD.art
  const by = (o: TriggerOrigin): number => d.pipelines.filter((p) => p.triggerOrigin === o).length
  const ok = d.stats.days.reduce((n, x) => n + x.success, 0)
  const finished = ok + d.stats.days.reduce((n, x) => n + x.failure, 0)
  const uploadsToday = art ? art.repos.reduce((n, r) => n + r.items.filter((a) => dayDiff(a.uploadedAt) === 0).length, 0) : 0
  return {
    pipelines: d.pipelines.length, artifactOrigin: by('ARTIFACT'), githubOrigin: by('GITHUB'), volcanoOrigin: by('VOLCANO'),
    today: t.total, todayRunning: t.running, todayFailed: t.failed,
    rate: ((finished ? ok / finished : 0) * 100).toFixed(1), span: d.stats.days.length, finished,
    repos: art ? String(art.repos.length) : '—', artifacts: art ? String(art.repos.reduce((n, r) => n + r.total, 0)) : '—',
    artFoot: art ? `今天上传了 ${uploadsToday} 个` : '制品库服务没有响应',
  }
}

/* —— 近 7 天的执行 —— */
const OVX_WD = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']
export interface OvxDay { dd: number; M: number; d: number; wd: string; name: string; ok: number; bad: number; run: number }
// 近 7 天（UTC+8，服务端按触发时间分天）每天的执行数，按现在的状态分成功、失败和运行中（排队的也算运行中）
export function ovxWeek(): OvxDay[] {
  const days = pipe().stats.days
  return days.map((x, i) => {
    const [y, M, d] = x.date.split('-').map(Number)
    const dd = days.length - 1 - i
    const wd = OVX_WD[new Date(Date.UTC(y, M - 1, d)).getUTCDay()]
    return { dd, M, d, wd, name: dd === 0 ? '今天' : dd === 1 ? '昨天' : wd, ok: x.success, bad: x.failure, run: x.pending + x.running }
  })
}
export const ovxTot = (x: OvxDay): number => x.ok + x.bad + x.run
// 柱子上的一段：类名（ok / bad / run，最上面一段加 cap）和 style 里的位置
interface OvxSeg { k: 'ok' | 'bad' | 'run'; cap: boolean; style: string }
interface OvxCol {
  x: OvxDay
  t: number
  // 提示框和读屏用的日期（12月17日 周四 · 今天）和整句说明
  day: string
  label: string
  segs: OvxSeg[]
  // 今天那一列柱顶上的总数（没有执行时是 null）
  capStyle: string | null
}
// 图表的几何：纵轴取整到 4 的倍数，刻度 0、一半、顶；柱子最宽 24px，叠放的两段之间留 2px 空隙
export function ovxChart(days: OvxDay[]) {
  const sum = days.reduce((a, x) => ({ ok: a.ok + x.ok, bad: a.bad + x.bad, run: a.run + x.run }), { ok: 0, bad: 0, run: 0 })
  const all = sum.ok + sum.bad + sum.run
  const peak = Math.max(0, ...days.map(ovxTot))
  const top = peak <= 4 ? 4 : Math.ceil(peak / 4) * 4
  const PH = 120, BASE = 36
  const y = (v: number): number => (v / top) * PH
  const grid = [0, top / 2, top].map((v) => ({ v, style: `bottom:${BASE + y(v)}px` }))
  const cols: OvxCol[] = days.map((x) => {
    const parts = ([['ok', x.ok], ['bad', x.bad], ['run', x.run]] as const).filter((q) => q[1] > 0)
    let acc = 0
    const segs = parts.map(([k, v], pi): OvxSeg => {
      const b0 = y(acc), b1 = y(acc + v)
      acc += v
      const last = pi === parts.length - 1
      const bottom = b0 + (pi ? 1 : 0), h = Math.max(2, b1 - b0 - (pi ? 1 : 0) - (last ? 0 : 1))
      return { k, cap: last, style: `bottom:${(BASE + bottom).toFixed(1)}px;height:${h.toFixed(1)}px` }
    })
    const t = ovxTot(x)
    const day = `${x.M}月${x.d}日 ${x.wd}${x.dd === 0 ? ' · 今天' : x.dd === 1 ? ' · 昨天' : ''}`
    const label = `${day}：${t ? `成功 ${x.ok} 次，失败 ${x.bad} 次${x.run ? `，运行中 ${x.run} 次` : ''}，共 ${t} 次` : '没有执行'}`
    return { x, t, day, label, segs, capStyle: x.dd === 0 && t ? `bottom:${(BASE + y(t) + 4).toFixed(1)}px` : null }
  })
  return { sum, all, grid, cols, zeroCapStyle: `bottom:${BASE + 4}px` }
}

/* —— 建议的下一步 —— */
// 一条建议：tone 决定标签的颜色，key 是静态页 data-kbd-row="next-…" 里的那部分，vkey 是 Vue 的 key（同名制品在两个库里时 key 会重复）。
// 标题是“名字 #编号 后半句”或者一整句；说明和按钮按 kind 各写在模板里
interface SuggestionBase { tone: 'bad' | 'run' | 'can'; tag: string; icon: IconName; key: string; vkey: string }
// 需要处理：最近一次执行失败了。after 是标题的后半句，code 是失败的任务名（找不到失败的部署记录时没有），text 是后面的整段文字
interface FailSuggestion extends SuggestionBase { kind: 'fail'; id: number; name: string; after: string; code: string; text: string }
// 进行中：正在运行或排队的执行。what 是“已经过了”前面那半句，since 是计时的起点（这一轮开始运行的时刻，还在排队时是触发的时刻），
// tail 是“这是第 N 次重试。”
type RunWhat =
  | { k: 'pending' }
  | { k: 'over'; job: string; inst: string; timeout: number }
  | { k: 'deploy'; job: string; art: string; inst: string }
  | { k: 'job'; job: string }
  | { k: 'plain' }
interface RunSuggestion extends SuggestionBase { kind: 'run'; id: number; name: string; after: string; what: RunWhat; since: string | null; tail: string }
// 可以做：新上传、还没有执行用过的制品
interface FreshSuggestion extends SuggestionBase { kind: 'fresh'; title: string; art: string; text: string; href: string; pname: string }
// 可以做：最近一次部署失败时，先退回上一次成功的制品
interface BackSuggestion extends SuggestionBase { kind: 'back'; title: string; lastId: number; lastArt: string; goodId: number; goodArt: string; href: string }
// 可以做：还没有制品的库、有制品但还没有流水线使用的库；repoId 是制品库的 UUID（链接里用它）
interface RepoSuggestion extends SuggestionBase { kind: 'empty' | 'nopipe'; title: string; text: string; repoId: string }
type OvxSuggestion = FailSuggestion | RunSuggestion | FreshSuggestion | BackSuggestion | RepoSuggestion

// 失败的那条部署记录怎么了（静态页的 failText）：这次执行当前这一轮里失败的部署记录，code 是任务名，text 是它后面的文字。
// 没有失败的部署记录（失败的是 TEXT 任务，TEXT 任务不记录错误）或者没读到详情时只说有任务失败了
function failText(b: BuildDetail | undefined): { code: string; text: string } {
  const r = b && b.deployments.find((x) => x.result === 'FAILURE' && x.executionAttempt === b.executionAttempt)
  if (!r) return { code: '', text: '有任务失败了。' }
  const zh = CODE_ZH[r.errorCode] as [string, string] | undefined
  const what = r.errorCode === 'VOLCANO_DEPLOY_SCRIPT_FAILED' ? `部署脚本以 ${r.exitCode} 退出` : (zh ? zh[0].replace(/。$/, '') : r.errorCode)
  return { code: r.jobName, text: ` ${what}（${r.errorCode}）。` }
}
// 进行中的执行在做什么：排队；第一条正在下发或已经发出的部署记录（超时了还没有结论、或者正在部署哪个制品）；
// 否则按阶段、任务链的顺序第一个正在运行的任务；都没有时只说正在运行
function runWhat(b: BuildDetail): RunWhat {
  if (b.status === 'PENDING') return { k: 'pending' }
  const r = b.deployments.find((x) => x.phase === 'INVOKED' || x.phase === 'DISPATCHING')
  if (r && recOverdue(r)) return { k: 'over', job: r.jobName, inst: r.instanceId, timeout: r.timeoutSeconds }
  if (r && b.artifact) return { k: 'deploy', job: r.jobName, art: b.artifact.artifactName, inst: r.instanceId }
  const rj = buildJobsOf(b).find((j) => j.status === 'RUNNING')
  return rj ? { k: 'job', job: rj.name } : { k: 'plain' }
}

// 建议的下一步：从这一次读到的数据里整理，最多四条（list）。一条都没有时显示 quiet 这句话（有建议时是空串）。
// 它的后半句“新上传的制品也都部署过了”页面不一定知道：制品库服务这一侧没读到时看不到新上传的制品；
// 三天内新上传、流水线能选到的制品里有还没读到用过情况的（读用过情况的请求失败了，或者流水线是那之后才出现的）时，
// 还不知道它们有没有部署过。这两种情况换掉后半句，不说没有把握的话
export function ovxNext(): { list: OvxSuggestion[]; quiet: string } {
  const d = pipe(), art = OVD.art
  const out: OvxSuggestion[] = []
  // 有三天内新上传、还没读到用过情况的候选
  let unread = false
  const repoOf = (id: string): ArtRepo | undefined => (art ? art.repos.find((r) => r.repo.id === id) : undefined)
  // 制品库来源、引用的库还在的流水线，先建的在前（和静态页的顺序一样；接口返回的是新的在前）；
  // 制品库服务没有响应时没有（新上传和退回两种建议都要看库里有什么）
  const artPipes = d.pipelines.filter((p): p is ArtifactPipelineSummary => p.triggerOrigin === 'ARTIFACT' && !!repoOf(p.originInfo.repositoryId))
    .sort((a, b) => a.id - b.id)
  // 需要处理：最近一次执行失败的流水线
  failing().forEach(({ name, b }) => {
    const det = d.fails.find((x) => x.id === b.id && x.status === 'FAILURE' && x.executionAttempt === b.executionAttempt)
    const f = failText(det)
    out.push({ kind: 'fail', tone: 'bad', tag: '需要处理', icon: 'alert', key: 'fail-' + b.id, vkey: 'fail-' + b.id, id: b.id, name, after: '失败了',
      code: f.code, text: `${f.text}${b.executionAttempt ? `已经重试过 ${b.executionAttempt} 次，` : ''}看过输出之后可以原地重试，已经成功的任务会跳过。` })
  })
  // 进行中：正在运行或排队的执行（编号最大的两次）
  d.run.forEach((b) => {
    out.push({ kind: 'run', tone: 'run', tag: '进行中', icon: 'activity', key: 'run-' + b.id, vkey: 'run-' + b.id, id: b.id, name: b.pipelineName,
      after: b.status === 'PENDING' ? '正在排队' : '正在运行', what: runWhat(b), since: runSince(b), tail: b.executionAttempt ? `这是第 ${b.executionAttempt} 次重试。` : '' })
  })
  // 可以做：三天内新上传、现在这一份还没有任何执行用过的制品（每条流水线取能选到的里最新的一个）。
  // SNAPSHOT 按内容算：被同名上传覆盖之后，之前那些执行用的是旧内容，不算用过现在这一份。还没读过用过情况的制品先不算
  const seen = new Set<string>()
  artPipes.forEach((p) => {
    const ar = repoOf(p.originInfo.repositoryId) as ArtRepo
    const use = (name: string): Usage | undefined => (art && art.usage ? art.usage[usageKey(ar.repo.id, name)] : undefined)
    const fresh = pickable(p, ar).filter((x) => nowMs() - Date.parse(x.uploadedAt) <= FRESH_MS)
    if (fresh.some((x) => !use(x.artifactName))) unread = true
    const a = fresh.find((x) => { const u = use(x.artifactName); return !!u && !u.usedNow })
    if (!a || seen.has(ar.repo.id + '/' + a.artifactName)) return
    seen.add(ar.repo.id + '/' + a.artifactName)
    const again = !!use(a.artifactName)?.again
    out.push({ kind: 'fresh', tone: 'can', tag: '可以做', icon: 'upload', key: 'fresh-' + a.artifactName, vkey: 'fresh-' + ar.repo.id + '/' + a.artifactName,
      title: '有新上传的制品还没部署过', art: a.artifactName,
      text: ` ${rel(a.uploadedAt)}${again ? '被重新上传' : '上传'}到 ${ar.repo.name}，还没有执行用过${again ? '这一份内容' : '它'}${a.snapshot ? '。它是 SNAPSHOT，之后可能还会被同名上传覆盖' : ''}。`,
      href: `#/pipelines/trigger?pipeline=${p.id}&artifact=${encodeURIComponent(a.artifactName)}`, pname: p.name })
  })
  // 可以做：最近一次部署失败时，先用上一次成功的制品再部署一次（它还要在能选到的范围里）
  artPipes.forEach((p) => {
    const last = p.latestBuild
    if (!last || last.status !== 'FAILURE' || !last.artifact) return
    const lastArt = last.artifact.artifactName
    const list = d.back.find((x) => x.pipelineId === p.id)
    const good = list && list.items.find((b) => b.status === 'SUCCESS' && !!b.artifact && b.artifact.artifactName !== lastArt)
    const ga = good && good.artifact
    if (!good || !ga || !pickable(p, repoOf(p.originInfo.repositoryId) as ArtRepo).some((a) => a.artifactName === ga.artifactName)) return
    out.push({ kind: 'back', tone: 'can', tag: '可以做', icon: 'undo', key: 'back-' + p.id, vkey: 'back-' + p.id,
      title: `${p.name} 可以先退回 ${ga.version}`, lastId: last.id, lastArt, goodId: good.id, goodArt: ga.artifactName,
      href: `#/pipelines/trigger?pipeline=${p.id}&artifact=${encodeURIComponent(ga.artifactName)}` })
  })
  if (art) {
    // 可以做：还没有制品的库（新建的在前）
    art.repos.filter((r) => !r.total).forEach((r) => {
      out.push({ kind: 'empty', tone: 'can', tag: '可以做', icon: 'box', key: 'empty-' + r.repo.id, vkey: 'empty-' + r.repo.id, repoId: r.repo.id,
        title: `${r.repo.name} 还是空的`,
        text: `这个 ${r.repo.type} 制品库还没有制品，${acceptText(r.repo.type)}。传上第一个版本后就能用它新建部署流水线；如果不再需要，空库可以删除。` })
    })
    // 可以做：有制品、但还没有流水线从这里取制品的库
    art.repos.filter((r) => r.total && !d.pipelines.some((p) => p.triggerOrigin === 'ARTIFACT' && p.originInfo.repositoryId === r.repo.id)).forEach((r) => {
      out.push({ kind: 'nopipe', tone: 'can', tag: '可以做', icon: 'pipeline', key: 'nopipe-' + r.repo.id, vkey: 'nopipe-' + r.repo.id, repoId: r.repo.id,
        title: `${r.repo.name} 还没有流水线使用`,
        text: `库里已经有 ${r.total} 个制品，但还没有流水线从这里取制品部署。` })
    })
  }
  const shown = out.slice(0, 4)
  const head = '现在没有需要处理的事：没有失败或正在运行的执行'
  const quiet = shown.length ? ''
    : !art ? `${head}；制品库服务没有响应，看不到新上传的制品。`
      : unread ? `${head}；还不知道新上传的制品有没有部署过。`
        : `${head}，新上传的制品也都部署过了。`
  return { list: shown, quiet }
}

/* —— 局部更新时保住焦点 —— */
// 静态页的 ovxUpdate：某一部分变了就整块重画，焦点在里面时记下它从容器往下的位置（ovxPath），重画后放回同一位置的同类元素上（ovxAt）
export function ovxPath(el: Element, box: Element): number[] {
  const path: number[] = []
  for (let x: Element | null = el; x && x !== box; x = x.parentElement) path.unshift(x.parentElement ? Array.prototype.indexOf.call(x.parentElement.children, x) : -1)
  return path
}
export function ovxAt(box: Element, path: number[]): Element | null {
  let x: Element | null = box
  for (const i of path) x = x ? x.children[i] || null : null
  return x
}
