// 概览页的数据整理（静态页“页面：概览”和“精修：外壳、概览、流水线”里的 failText、OVX_WD、ovxWeek、ovxChartHtml、
// ovxSuggestions、ovxParts）。静态页拼的是 HTML 字符串，这里只整理出要显示的数据（都是普通数据），标记由各个组件的模板生成。
// 什么时候重新整理见 part.ts：打开页面时一次，之后每次刷新一次
import type { IconName } from '../../lib/icons'
import { MOCK_NOW, dayDiff, nowMs, rel, tparts } from '../../lib/format'
import { acceptText } from '../../mock/constants'
import { CODE_ZH, PIPELINES, REPOS } from '../../mock/data'
import { BUILDS, artifactsOf, buildLive, jobsOf, latestBuildOf, pipelineById, repoById, reposByCreated, selectableFor, sortedBuilds, stats, usedBy } from '../../mock/derived'
import { recOverdue, recTimeout } from '../../mock/rec'
import type { Artifact, ArtifactPipeline, Build, Pipeline, Repo } from '../../mock/types'

/* —— 问候下面那句话 —— */
// 今天执行了几次、几次失败，以及要不要先看一眼失败（静态页 ovxParts 里的 today + after，后面跟着一个“后端暂无接口”标注）
export function ovxSubText(): string {
  const s = stats()
  const failing = PIPELINES.map(latestBuildOf).filter((b) => b && b.status === 'FAILURE')
  const today = !s.today ? '今天还没有执行。'
    : `今天执行了 ${s.today} 次${s.todayRunning ? `，${s.todayRunning} 次还在运行` : ''}${s.todayFailed ? `，${s.todayFailed} 次失败` : s.todayRunning ? '，其余都成功了' : '，全部成功'}。`
  const after = failing.length === 1 ? '有一个失败值得先看一眼。' : failing.length ? `有 ${failing.length} 个失败值得先看一眼。` : s.todayRunning ? '等运行中的执行结束就好。' : '一切都很安静。'
  return today + after
}

/* —— KPI —— */
export function ovxKpis() {
  const s = stats()
  // 统计范围按模拟数据里最早一次执行算，不写死天数
  const span = Math.max(0, ...BUILDS.map((b) => dayDiff(b.createdAt))) + 1
  return {
    pipelines: s.pipelines, artifactOrigin: s.byOrigin('ARTIFACT'), githubOrigin: s.byOrigin('GITHUB'), volcanoOrigin: s.byOrigin('VOLCANO'),
    today: s.today, todayRunning: s.todayRunning, todayFailed: s.todayFailed,
    rate: (s.rate * 100).toFixed(1), span, finished: s.finished,
    repos: s.repos, artifacts: s.artifacts, uploadsToday: s.uploadsToday,
  }
}

/* —— 近 7 天的执行 —— */
const OVX_WD = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']
export interface OvxDay { dd: number; M: number; d: number; wd: string; name: string; ok: number; bad: number; run: number }
// 近 7 天（UTC+8）每天的执行数，按当前状态分成功、失败和运行中
export function ovxWeek(): OvxDay[] {
  const days: OvxDay[] = []
  for (let i = 6; i >= 0; i--) {
    const p = tparts(new Date(MOCK_NOW - i * 864e5).toISOString())
    const wd = OVX_WD[new Date(Date.UTC(p.y, p.M - 1, p.d)).getUTCDay()]
    days.push({ dd: i, M: p.M, d: p.d, wd, name: i === 0 ? '今天' : i === 1 ? '昨天' : wd, ok: 0, bad: 0, run: 0 })
  }
  BUILDS.forEach((b) => {
    const dd = dayDiff(b.createdAt)
    if (dd < 0 || dd > 6) return
    const x = days[6 - dd]
    if (b.status === 'SUCCESS') x.ok++; else if (b.status === 'FAILURE') x.bad++; else x.run++
  })
  return days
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
// 进行中：正在运行或排队的执行。what 是“已经过了”前面那半句，tail 是“这是第 N 次重试。”
type RunWhat =
  | { k: 'pending' }
  | { k: 'over'; job: string; inst: string; timeout: number }
  | { k: 'deploy'; job: string; art: string; inst: string }
  | { k: 'job'; job: string }
  | { k: 'plain' }
interface RunSuggestion extends SuggestionBase { kind: 'run'; id: number; name: string; after: string; what: RunWhat; since: string; tail: string }
// 可以做：新上传、还没有执行用过的制品
interface FreshSuggestion extends SuggestionBase { kind: 'fresh'; title: string; art: string; text: string; href: string; pname: string }
// 可以做：最近一次部署失败时，先退回上一次成功的制品
interface BackSuggestion extends SuggestionBase { kind: 'back'; title: string; lastId: number; lastArt: string; goodId: number; goodArt: string; href: string }
// 可以做：还没有制品的库、有制品但还没有流水线使用的库
interface RepoSuggestion extends SuggestionBase { kind: 'empty' | 'nopipe'; title: string; text: string; seq: number }
type OvxSuggestion = FailSuggestion | RunSuggestion | FreshSuggestion | BackSuggestion | RepoSuggestion

// 失败的那条部署记录怎么了（静态页的 failText）：code 是任务名，text 是它后面的文字
function failText(b: Build): { code: string; text: string } {
  const r = b.deployments.find((x) => x.result === 'FAILURE' && x.executionAttempt === b.executionAttempt)
  if (!r) return { code: '', text: '有任务失败了。' }
  const zh = CODE_ZH[r.errorCode] as [string, string] | undefined
  const what = r.errorCode === 'VOLCANO_DEPLOY_SCRIPT_FAILED' ? `部署脚本以 ${r.exitCode} 退出` : (zh ? zh[0].replace(/。$/, '') : r.errorCode)
  return { code: r.jobName, text: ` ${what}（${r.errorCode}）。` }
}

// 建议的下一步：从实时的模拟数据里整理，最多四条
export function ovxSuggestions(): OvxSuggestion[] {
  const out: OvxSuggestion[] = []
  const artPipes = PIPELINES.filter((p): p is ArtifactPipeline => p.triggerOrigin === 'ARTIFACT' && !!repoById(p.originInfo.repositoryId))
  // 需要处理：最近一次执行失败的流水线
  PIPELINES.map(latestBuildOf).filter((b): b is Build => !!b && b.status === 'FAILURE').sort((a, b) => b.id - a.id).forEach((b) => {
    const p = pipelineById(b.pipelineId) as Pipeline
    const f = failText(b)
    out.push({ kind: 'fail', tone: 'bad', tag: '需要处理', icon: 'alert', key: 'fail-' + b.id, vkey: 'fail-' + b.id, id: b.id, name: p.name, after: '失败了',
      code: f.code, text: `${f.text}${b.executionAttempt ? `已经重试过 ${b.executionAttempt} 次，` : ''}看过输出之后可以原地重试，已经成功的任务会跳过。` })
  })
  // 进行中：正在运行或排队的执行
  sortedBuilds().filter(buildLive).slice(0, 2).forEach((b) => {
    const p = pipelineById(b.pipelineId) as Pipeline
    const r = b.deployments.find((x) => x.phase === 'INVOKED' || x.phase === 'DISPATCHING')
    const rj = jobsOf(p).find((j) => b.jobs[j.name] && b.jobs[j.name].status === 'RUNNING')
    const what: RunWhat = b.status === 'PENDING' ? { k: 'pending' }
      : r && recOverdue(b, r) ? { k: 'over', job: r.jobName, inst: r.instanceId, timeout: recTimeout(b, r) }
      : r && b.artifact ? { k: 'deploy', job: r.jobName, art: b.artifact.artifactName, inst: r.instanceId }
        : rj ? { k: 'job', job: rj.name } : { k: 'plain' }
    out.push({ kind: 'run', tone: 'run', tag: '进行中', icon: 'activity', key: 'run-' + b.id, vkey: 'run-' + b.id, id: b.id, name: p.name,
      after: b.status === 'PENDING' ? '正在排队' : '正在运行', what, since: b.createdAt, tail: b.executionAttempt ? `这是第 ${b.executionAttempt} 次重试。` : '' })
  })
  // 可以做：三天内新上传、还没有任何执行用过的制品（每条流水线取可选范围里最新的一个）。
  // SNAPSHOT 按内容算：被同名上传覆盖之后，之前那些执行用的是旧内容，不算用过现在这一份
  const seen = new Set<string>()
  const usedNow = (repo: Repo, a: Artifact): boolean => usedBy(repo, a.artifactName).some((b) => !a.snapshot || (!!b.artifact && b.artifact.sha256 === a.sha256 && b.artifact.sizeBytes === a.sizeBytes))
  artPipes.forEach((p) => {
    const repo = repoById(p.originInfo.repositoryId) as Repo
    const a = selectableFor(p).items.find((x) => nowMs() - Date.parse(x.uploadedAt) <= 3 * 864e5 && !usedNow(repo, x))
    if (!a || seen.has(repo.id + '/' + a.artifactName)) return
    seen.add(repo.id + '/' + a.artifactName)
    const again = usedBy(repo, a.artifactName).length > 0
    out.push({ kind: 'fresh', tone: 'can', tag: '可以做', icon: 'upload', key: 'fresh-' + a.artifactName, vkey: 'fresh-' + repo.id + '/' + a.artifactName,
      title: '有新上传的制品还没部署过', art: a.artifactName,
      text: ` ${rel(a.uploadedAt)}${again ? '被重新上传' : '上传'}到 ${repo.name}，还没有执行用过${again ? '这一份内容' : '它'}${a.snapshot ? '。它是 SNAPSHOT，之后可能还会被同名上传覆盖' : ''}。`,
      href: `#/pipelines/trigger?pipeline=${p.id}&artifact=${encodeURIComponent(a.artifactName)}`, pname: p.name })
  })
  // 可以做：最近一次部署失败时，先用上一次成功的制品再部署一次
  artPipes.forEach((p) => {
    const last = latestBuildOf(p)
    if (!last || last.status !== 'FAILURE' || !last.artifact) return
    const lastArt = last.artifact.artifactName
    const good = sortedBuilds().find((b) => b.pipelineId === p.id && b.status === 'SUCCESS' && b.artifact && b.artifact.artifactName !== lastArt)
    const ga = good && good.artifact
    if (!good || !ga || !selectableFor(p).items.some((a) => a.artifactName === ga.artifactName)) return
    out.push({ kind: 'back', tone: 'can', tag: '可以做', icon: 'undo', key: 'back-' + p.id, vkey: 'back-' + p.id,
      title: `${p.name} 可以先退回 ${ga.version}`, lastId: last.id, lastArt, goodId: good.id, goodArt: ga.artifactName,
      href: `#/pipelines/trigger?pipeline=${p.id}&artifact=${encodeURIComponent(ga.artifactName)}` })
  })
  // 可以做：还没有制品的库
  reposByCreated().filter((r) => !artifactsOf(r).length).forEach((r) => {
    out.push({ kind: 'empty', tone: 'can', tag: '可以做', icon: 'box', key: 'empty-' + r.seq, vkey: 'empty-' + r.seq, seq: r.seq,
      title: `${r.name} 还是空的`,
      text: `这个 ${r.type} 制品库还没有制品，${acceptText(r.type)}。传上第一个版本后就能用它新建部署流水线；如果不再需要，空库可以删除。` })
  })
  // 可以做：有制品、但还没有流水线从这里取制品的库
  REPOS.filter((r) => artifactsOf(r).length && !PIPELINES.some((p) => p.triggerOrigin === 'ARTIFACT' && p.originInfo.repositoryId === r.id)).forEach((r) => {
    out.push({ kind: 'nopipe', tone: 'can', tag: '可以做', icon: 'pipeline', key: 'nopipe-' + r.seq, vkey: 'nopipe-' + r.seq, seq: r.seq,
      title: `${r.name} 还没有流水线使用`,
      text: `库里已经有 ${artifactsOf(r).length} 个制品，但还没有流水线从这里取制品部署。` })
  })
  return out.slice(0, 4)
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
