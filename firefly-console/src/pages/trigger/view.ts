// 触发页自己重画的三块（静态页的 artStep、pvBody、barHtml）：在重画的那一刻按当时的数据算成普通的值，模板只读这些值。
// 所以轮询读到了新的部署锁、制品的“几分钟前”过了时间，这三块也不会自己变，和静态页一样要等页面下一次重画它们
import type { RepoType } from '../../api/artifact'
import type { PipelineDetail, TriggerRequest } from '../../api/pipeline'
import { deployConfigJobsOf } from '../../lib/builds'
import { fmtDay, fmtSize, rel, shortSha } from '../../lib/format'
import type { SelState, TgxLive } from './data'
import { TGX, locksOf } from './state'

// 链接里的制品用不上时的说明：kind 为 origin 时流水线的触发源不是制品库；kind 为 why 时制品不在可选范围里，why 字段是原因和错误码
export type LinkErr = { kind: 'origin'; name: string; art: string } | { kind: 'why'; art: string; why: string }
// 页面状态（静态页 pageTrigger 里的 st）：选中的制品、筛选词、页码、每页几个、这次触发的 uuid、预选的来源、链接里的制品为什么不能选、是否正在触发
export interface TgxState {
  artifact: string
  text: string
  page: number
  size: number
  uuid: string
  from: string
  linkErr: LinkErr | null
  busy: boolean
}

// 请求体与 POST /manual_trigger/pipeline 一致：triggerModel、triggerMatch 必填但不使用，只有制品库来源带 triggerInput
export function reqBody(p: PipelineDetail, st: TgxState): TriggerRequest {
  const b: TriggerRequest = { pipelineId: p.id, uuid: st.uuid, triggerModel: 'MANUAL', triggerMatch: p.triggerMatch, triggerOrigin: p.triggerOrigin }
  if (p.triggerOrigin === 'ARTIFACT') b.triggerInput = { artifactName: st.artifact || '' }
  return b
}

// 可选制品的一行：显示用的文字在画的时候就算好（包括“几分钟前”）
interface ArtRow {
  name: string
  uploadName: string
  version: string
  snapshot: boolean
  size: string
  sha: string
  short: string
  day: string
  ago: string
}
// 选择制品这一块：input 是不需要输入的来源（GitHub、旧版），gone 是制品库已删除，error 是可选的制品读不到（text 是说明），
// none 是还没有可选的制品（repoId 是制品库的 UUID，上传的链接用它），list 是可选的制品列表
export type ArtView =
  | { kind: 'input'; warn: LinkErr | null; github: boolean }
  | { kind: 'gone' }
  | { kind: 'error'; text: string }
  | { kind: 'none'; repoName: string; uploadName: string; repoId: string }
  | {
    kind: 'list'; warn: LinkErr | null; from: string; artifact: string; repoName: string; repoType: RepoType; uploadName: string; limit: number
    total: number; text: string; size: number; rows: ArtRow[]; count: number; page: number; pages: number; snapChosen: boolean
  }
export function artStep(p: PipelineDetail, sel: SelState | null, st: TgxState): ArtView {
  const warn = st.linkErr
  if (p.triggerOrigin !== 'ARTIFACT' || !sel) return { kind: 'input', warn, github: p.triggerOrigin === 'GITHUB' }
  if (sel.kind === 'gone') return { kind: 'gone' }
  if (sel.kind === 'error') return { kind: 'error', text: sel.text }
  const s = sel.page
  if (!s.total) return { kind: 'none', repoName: s.repository.name, uploadName: s.uploadName, repoId: s.repository.id }
  const f = st.text.trim().toLowerCase()
  const items = s.items.filter((a) => !f || a.artifactName.toLowerCase().includes(f) || a.version.toLowerCase().includes(f))
  const pages = Math.max(1, Math.ceil(items.length / st.size))
  st.page = Math.min(st.page, pages)
  const slice = items.slice((st.page - 1) * st.size, st.page * st.size)
  const chosen = s.items.find((a) => a.artifactName === st.artifact)
  return {
    kind: 'list', warn, from: st.from && st.artifact ? st.from : '', artifact: st.artifact,
    repoName: s.repository.name, repoType: s.repository.type, uploadName: s.uploadName, limit: s.selectableLimit,
    total: s.total, text: st.text, size: st.size,
    rows: slice.map((a) => ({
      name: a.artifactName, uploadName: a.uploadName, version: a.version, snapshot: a.snapshot,
      size: fmtSize(a.sizeBytes), sha: a.sha256, short: shortSha(a.sha256), day: fmtDay(a.uploadedAt), ago: rel(a.uploadedAt),
    })),
    count: items.length, page: st.page, pages, snapChosen: !!(chosen && chosen.snapshot),
  }
}

// 请求预览：请求体、uuid 是否显示完整、这条流水线要不要带 triggerInput、是不是还没选制品
export interface PvView {
  body: TriggerRequest
  full: boolean
  need: boolean
  missing: boolean
}
export function pvBody(p: PipelineDetail, st: TgxState): PvView {
  const need = p.triggerOrigin === 'ARTIFACT'
  return { body: reqBody(p, st), full: TGX.full, need, missing: need && !st.artifact }
}

// 确认栏：title 是第一行的说法（input 不带输入、chosen 已选制品、none 还没选），lock 是画的时候目标机器上第一个还没结束的部署
// （live 是页面最近一次读到的部署锁）
export interface BarView {
  title: 'input' | 'chosen' | 'none'
  name: string
  artifact: string
  ok: boolean
  busy: boolean
  deploys: number
  lock: { id: number; instanceId: string; appName: string; job: string } | null
}
export function barView(p: PipelineDetail, st: TgxState, live: TgxLive): BarView {
  const ok = p.triggerOrigin !== 'ARTIFACT' || !!st.artifact, lk = locksOf(p, live.locks)[0]
  return {
    title: p.triggerOrigin !== 'ARTIFACT' ? 'input' : st.artifact ? 'chosen' : 'none',
    name: p.name, artifact: st.artifact, ok, busy: st.busy, deploys: deployConfigJobsOf(p).length,
    lock: lk ? { id: lk.bid, instanceId: lk.instanceId, appName: lk.appName, job: lk.name } : null,
  }
}
