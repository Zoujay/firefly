// 概览页的数据（SPEC 2.7.1）。打开页面时在 setup 里读一遍（loadOverview），之后两个轮询分别重新读流水线服务这一侧
// （loadPipeSide：有执行在排队或运行时每 5 秒，否则每 15 秒）和制品库服务这一侧（pollArtSide：每 60 秒），读到的放进 OVD。
// 六个部分（ovx.ts 的整理函数）只读 OVD，不用 props；页面每次刷新时它们按 OVD 和这一刻的时间重新整理（见 part.ts）。
// OVD 不是响应式的：模板只读整理好的结果，两次刷新之间数据变了也不跟着变（PORTING 3.1）。
// 每次打开页面都重新读，不用上一次打开时的数据；跨导航保留的只有失败执行的详情缓存（failCache）和 OVX.table（state.ts）
import { listAllRepositories, listArtifacts, type Artifact, type Repo } from '../../api/artifact'
import { ApiError, SECONDARY_TIMEOUT_MS, attempt, isNotFound, type ReqOpts } from '../../api/http'
import {
  getBuild, getBuildStats, listAllPipelines, listBuilds,
  type ArtifactPipelineSummary, type BuildDetail, type BuildStats, type BuildSummary, type PipelineSummary,
} from '../../api/pipeline'
import { buildLive } from '../../lib/builds'
import { nowMs } from '../../lib/format'

// 流水线服务这一侧
export interface PipeSide {
  // 全部流水线（GET /api/pipelines 读完），带着各自最近一次执行
  pipelines: PipelineSummary[]
  // 近 7 天每天的计数（按 UTC+8 分天），最后一天是今天
  stats: BuildStats
  // 最近执行：编号最大的六次
  recent: BuildSummary[]
  // 进行中的执行（排队或运行，编号最大的两次）的详情：任务状态和部署记录
  run: BuildDetail[]
  // 最近一次执行失败的流水线（新的在前，最多四条）：那次执行的详情
  fails: BuildDetail[]
  // 上面这些流水线里来自制品库、失败的那次用了制品的：最近 20 次成功的执行（“先退回上一次成功的制品”）
  back: Array<{ pipelineId: number; items: BuildSummary[] }>
}
// 制品库服务这一侧的一个库：第一页的制品（最多 100 个，按上传时间倒序）和库里的制品总数
export interface ArtRepo {
  repo: Repo
  total: number
  items: Artifact[]
}
// 一个三天内上传的制品被执行用过的情况：again = 有执行用过这个名字；usedNow = 有执行用过现在这一份
// （正式版本看名字就够了，SNAPSHOT 还要 sha256 和大小都一样：被同名上传覆盖之前的执行用的是旧内容）
export interface Usage {
  again: boolean
  usedNow: boolean
}
export interface ArtSide {
  // 全部制品库，新的在前（服务端的顺序）
  repos: ArtRepo[]
  // 键是 制品库 id + '/' + 制品名，只有读过的候选才有；null 表示没读到
  usage: Record<string, Usage> | null
}

// 页面这一次打开读到的数据：pipe 在页面显示时总有；art 是 null 表示制品库服务这一侧没读到（没有响应、超过 4 秒）
export const OVD: { pipe: PipeSide | null; art: ArtSide | null } = { pipe: null, art: null }

// “新上传”：三天以内
export const FRESH_MS = 3 * 864e5
export const usageKey = (repoId: string, artifactName: string): string => `${repoId}/${artifactName}`
// 一条制品库来源的流水线能选到的制品：那个库第一页里上传名对得上的（不限上传名时是全部），顺序同第一页（新的在前）。
// 和 selectable-artifacts 的区别：库里超过 100 个制品时只看最新的 100 个
export const pickable = (p: ArtifactPipelineSummary, ar: ArtRepo): Artifact[] =>
  (p.originInfo.uploadName ? ar.items.filter((a) => a.uploadName === p.originInfo.uploadName) : ar.items).slice(0, 100)
const isArtifactPipeline = (p: PipelineSummary): p is ArtifactPipelineSummary => p.triggerOrigin === 'ARTIFACT'

// 有执行在排队或运行：今天的计数里有，或者进行中的执行不是空的（这时流水线这一侧每 5 秒读一次）
export function pipeLive(d: PipeSide): boolean {
  const t = d.stats.days[d.stats.days.length - 1]
  return d.run.length > 0 || (!!t && t.running + t.pending > 0)
}

// 失败执行的详情：FAILURE 的执行在重试之前不会再变，按 编号:状态:轮次 缓存，跨导航保留；每次读完只留这一次用到的
const failCache = new Map<string, BuildDetail>()
const stateKey = (b: Pick<BuildSummary, 'id' | 'status' | 'executionAttempt'>): string => `${b.id}:${b.status}:${b.executionAttempt}`
async function failDetail(b: BuildSummary, o: ReqOpts): Promise<BuildDetail> {
  const k = stateKey(b)
  const hit = failCache.get(k)
  if (hit) return hit
  const d = await getBuild(b.id, o)
  // 两次读之间已经被重试了：读到的不是这个状态，不缓存
  if (stateKey(d) === k) failCache.set(k, d)
  return d
}

// 流水线服务这一侧：先并行读流水线、计数、最近执行和进行中的执行，再读要用到的详情和成功的执行
export async function loadPipeSide(o: ReqOpts): Promise<PipeSide> {
  const [pipelines, stats, recent, live] = await Promise.all([
    listAllPipelines(o),
    getBuildStats(7, 480, o),
    listBuilds({ size: 6 }, o),
    listBuilds({ status: ['RUNNING', 'PENDING'], size: 2 }, o),
  ])
  // 失败的建议排在最前、最多四条，所以只要最新的四次失败
  const failing = pipelines
    .flatMap((p) => (p.latestBuild && p.latestBuild.status === 'FAILURE' ? [{ p, b: p.latestBuild }] : []))
    .sort((x, y) => y.b.id - x.b.id)
    .slice(0, 4)
  const [run, fails, back] = await Promise.all([
    Promise.all(live.items.map((b) => getBuild(b.id, o))),
    Promise.all(failing.map(({ b }) => failDetail(b, o))),
    Promise.all(failing.filter(({ p, b }) => p.triggerOrigin === 'ARTIFACT' && !!b.artifact).map(async ({ p }) => ({
      pipelineId: p.id,
      items: (await listBuilds({ pipelineId: p.id, status: ['SUCCESS'], size: 20 }, o)).items,
    }))),
  ])
  const used = new Set(failing.map(({ b }) => stateKey(b)))
  for (const k of [...failCache.keys()]) if (!used.has(k)) failCache.delete(k)
  // 两次读之间已经结束的执行不算进行中（下一次读取时列表也会跟上）
  return { pipelines, stats, recent: recent.items, run: run.filter(buildLive), fails, back }
}

// 制品库服务这一侧：全部制品库，再逐个库读第一页
async function loadArtSide(o: ReqOpts): Promise<ArtRepo[]> {
  const repos = await listAllRepositories(o)
  const out = await Promise.all(repos.map(async (repo): Promise<ArtRepo | null> => {
    try {
      const pg = await listArtifacts(repo.id, { page: 1, size: 100 }, o)
      return { repo, total: pg.total, items: pg.items }
    } catch (e) {
      // 读列表和读制品之间这个库被删除了：当它已经不在
      if (e instanceof ApiError && isNotFound(e, 'ARTIFACT_REPOSITORY_NOT_FOUND')) return null
      throw e
    }
  }))
  return out.filter((x): x is ArtRepo => x !== null)
}

// 新上传的候选有没有执行用过（流水线服务的 GET /pipeline-builds?repositoryId=&artifactName=）。每条制品库流水线按能选到的制品的顺序
// 找第一个三天内上传、现在这一份还没人用过的（和建议的整理一样），找到就停；两条流水线看到同一个制品时只读一次
async function loadUsage(pipelines: readonly PipelineSummary[], repos: readonly ArtRepo[], o: ReqOpts): Promise<Record<string, Usage>> {
  const byId = new Map(repos.map((r) => [r.repo.id, r]))
  const memo = new Map<string, Promise<Usage>>()
  const usageOf = (repoId: string, a: Artifact): Promise<Usage> => {
    const k = usageKey(repoId, a.artifactName)
    let pr = memo.get(k)
    if (!pr) {
      pr = listBuilds({ repositoryId: repoId, artifactName: a.artifactName, size: 100 }, o).then((pg) => ({
        again: pg.total > 0,
        usedNow: pg.items.some((b) => !a.snapshot || (!!b.artifact && b.artifact.sha256 === a.sha256 && b.artifact.sizeBytes === a.sizeBytes)),
      }))
      memo.set(k, pr)
    }
    return pr
  }
  const now = nowMs()
  await Promise.all(pipelines.filter(isArtifactPipeline).map(async (p) => {
    const ar = byId.get(p.originInfo.repositoryId)
    if (!ar) return
    for (const a of pickable(p, ar)) {
      if (now - Date.parse(a.uploadedAt) > FRESH_MS) continue
      if (!(await usageOf(ar.repo.id, a)).usedNow) break
    }
  }))
  const out: Record<string, Usage> = {}
  for (const [k, pr] of memo) out[k] = await pr
  return out
}

// 打开页面时的读取：流水线服务这一侧是主要的，读不到时整页显示“暂时读不到数据”；制品库服务这一侧是次要的，
// 每个请求最多等 4 秒，读不到时只有它那几部分降级。新上传的候选要两边的数据（流水线的上传名、库的第一页），
// 所以两边都到了以后再读它们有没有被用过，同样最多等 4 秒
export async function loadOverview(signal: AbortSignal): Promise<{ pipe: PipeSide; art: ArtSide | null }> {
  const sec: ReqOpts = { signal, timeoutMs: SECONDARY_TIMEOUT_MS }
  const [pipe, art] = await Promise.all([loadPipeSide({ signal }), attempt(() => loadArtSide(sec))])
  if (!art.ok) return { pipe, art: null }
  const usage = await attempt(() => loadUsage(pipe.pipelines, art.value, sec))
  return { pipe, art: { repos: art.value, usage: usage.ok ? usage.value : null } }
}

// 制品库这一侧的轮询：库和第一页读不到时失败（轮询提示一次，页面保留上一次读到的）；候选的用过情况按 OVD 里现在的流水线读，
// 读不到（流水线服务没有响应，它自己的轮询会提示）时沿用上一次读到的，新的候选等下一次
export async function pollArtSide(signal: AbortSignal): Promise<ArtSide> {
  const repos = await loadArtSide({ signal })
  const usage = await attempt(() => loadUsage(OVD.pipe ? OVD.pipe.pipelines : [], repos, { signal }))
  if (!usage.ok && usage.error.kind === 'abort') throw usage.error
  return { repos, usage: usage.ok ? usage.value : OVD.art ? OVD.art.usage : null }
}
