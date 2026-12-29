// 触发页的数据：打开页面时读一次这条流水线（结构、触发源）、可选的制品、最近一次执行和部署锁；
// 之后只有最近一次执行和部署锁每 5 秒重新读一次（loadLive，页面的 usePoll），其余的不再变
import { getArtifact } from '../../api/artifact'
import { errorText } from '../../api/errors'
import { attempt, isNotFound, SECONDARY_TIMEOUT_MS, type ReqOpts } from '../../api/http'
import { getDeployLocks, getPipeline, listBuilds, listSelectableArtifacts, type BuildSummary, type DeployLock, type PipelineDetail, type SelectableArtifactsPage } from '../../api/pipeline'
import { segOk } from '../../lib/validate'

type ArtifactPipelineDetail = Extract<PipelineDetail, { triggerOrigin: 'ARTIFACT' }>

// 可选制品的读取结果（只有制品库来源的流水线才读）：list 是读到的第 1 页（每页 100 个，可选的范围不会更大）；
// gone 是制品库已经被删除（404 ARTIFACT_REPOSITORY_NOT_FOUND），这条流水线不能再触发；error 是别的错误，text 是给人看的说明
export type SelState = { kind: 'list'; page: SelectableArtifactsPage } | { kind: 'gone' } | { kind: 'error'; text: string }

// 会自己刷新的那一块（#tgx-sum）用的数据：这条流水线最近一次执行（还没有执行过时是 null）和部署锁（没有部署任务时是空数组）
export interface TgxLive {
  latest: BuildSummary | null
  locks: DeployLock[]
}

export interface TgxData {
  p: PipelineDetail
  // 不是制品库来源的流水线没有可选的制品，是 null
  sel: SelState | null
  live: TgxLive
  // 链接里的制品（?artifact=）不在可选的制品里时，它为什么不能选（和服务端触发时返回的错误码一致）；其余情况是 ''
  why: string
}

// 最近一次执行和部署锁：打开页面时和每次轮询都读这两样，同时读；有一个失败时取消另一个，整体失败
export async function loadLive(p: Pick<PipelineDetail, 'id' | 'deployJobCount'>, o: ReqOpts = {}): Promise<TgxLive> {
  const stop = new AbortController()
  const ro: ReqOpts = { ...o, signal: o.signal ? AbortSignal.any([o.signal, stop.signal]) : stop.signal }
  try {
    const [page, locks] = await Promise.all([
      listBuilds({ pipelineId: p.id, size: 1 }, ro),
      p.deployJobCount > 0 ? getDeployLocks(p.id, ro) : Promise.resolve<DeployLock[]>([]),
    ])
    return { latest: page.items[0] ?? null, locks }
  } catch (e) {
    stop.abort()
    throw e
  }
}

// 可选的制品：制品库被删除和其他错误都不算整页的错误，只有“选择制品”这一块显示说明
async function loadSel(id: number, o: ReqOpts): Promise<SelState> {
  const r = await attempt(() => listSelectableArtifacts(id, 1, 100, o))
  if (r.ok) return { kind: 'list', page: r.value }
  // 离开页面时取消的请求：交给外面按取消处理
  if (r.error.kind === 'abort') throw r.error
  if (isNotFound(r.error, 'ARTIFACT_REPOSITORY_NOT_FOUND')) return { kind: 'gone' }
  return { kind: 'error', text: errorText(r.error) }
}

// 链接里的制品为什么不能选（静态页的 tgxWhyNot），说法和服务端触发时返回的错误码一致。名字不合命名规则的不可能在库里，
// 服务端触发时也直接回 ARTIFACT_NOT_FOUND，不用问；其余的问制品库服务这个制品还在不在、上传名是什么。
// 这是另一个服务的次要数据：最多等 4 秒，读不到时只说它不在可选的制品里、原因没有查到
async function whyNot(p: ArtifactPipelineDetail, sel: SelectableArtifactsPage, name: string, o: ReqOpts): Promise<string> {
  const repo = sel.repository
  if (!segOk(name, 255)) return `${repo.name} 里没有这个制品（ARTIFACT_NOT_FOUND）`
  const r = await attempt(() => getArtifact(repo.id, name, { signal: o.signal, timeoutMs: SECONDARY_TIMEOUT_MS }))
  if (r.ok) {
    const want = p.originInfo.uploadName
    if (want && r.value.uploadName !== want) return `它的上传名是 ${r.value.uploadName}，这条流水线只能选 ${want}（ARTIFACT_SELECTION_NOT_ALLOWED）`
    return `它已经不在最近 ${sel.selectableLimit} 个制品之内（ARTIFACT_SELECTION_OUT_OF_RANGE）`
  }
  if (r.error.kind === 'abort') throw r.error
  if (isNotFound(r.error, 'ARTIFACT_NOT_FOUND')) return `${repo.name} 里没有这个制品（ARTIFACT_NOT_FOUND）`
  if (isNotFound(r.error, 'ARTIFACT_REPOSITORY_NOT_FOUND')) return '流水线的制品库已经不存在（ARTIFACT_REPOSITORY_NOT_FOUND）'
  return `它不在这条流水线现在可选的制品里，原因没有查到：${errorText(r.error).replace(/。$/, '')}`
}

// 打开页面时读的全部数据。先读流水线（GET /api/pipelines/{pipelineId}，本次打开期间有缓存），看触发源和有没有部署任务；
// 再同时读可选的制品（只有制品库来源）、最近一次执行和部署锁（只有含部署任务的流水线）；
// 链接里带的制品不在可选的制品里时，最后再问一次为什么。流水线读不到（包括 404）时整体失败，由页面决定显示什么
export async function loadTrigger(id: number, wantArt: string | null, o: ReqOpts): Promise<TgxData> {
  const p = await getPipeline(id, o)
  const [sel, live] = await Promise.all([p.triggerOrigin === 'ARTIFACT' ? loadSel(p.id, o) : Promise.resolve(null), loadLive(p, o)])
  let why = ''
  if (wantArt && p.triggerOrigin === 'ARTIFACT' && sel && sel.kind === 'list' && !sel.page.items.some((a) => a.artifactName === wantArt)) why = await whyNot(p, sel.page, wantArt, o)
  return { p, sel, live, why }
}
