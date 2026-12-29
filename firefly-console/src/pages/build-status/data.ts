// 执行状态页的数据：一次执行（GET /pipeline-builds/{id}：摘要、每个阶段和任务、每一轮的部署记录）、它的流水线
// （GET /api/pipelines/{pipelineId}：结构和插件配置，本次打开期间按编号缓存），以及冻结的是 SNAPSHOT 时制品库里现在的那一份
// （GET …/artifacts/{artifactName}，制品库服务）。首屏和轮询都用 loadBuild 读，三样一起放进页面的快照
import type { InjectionKey, Ref } from 'vue'
import { getArtifact } from '../../api/artifact'
import { attempt, isNotFound, SECONDARY_TIMEOUT_MS } from '../../api/http'
import { getBuild, getPipeline, type BuildArtifact, type BuildDetail, type PipelineDetail } from '../../api/pipeline'
import { buildLive, snapshotDrift } from '../../lib/builds'
import { nowMs } from '../../lib/format'
import { recLive } from '../../lib/rec'

// 触发之后同名 SNAPSHOT 被重新上传过：制品库里现在那一份的大小、sha256 和上传时间
export interface DriftInfo {
  sizeBytes: number
  sha256: string
  uploadedAt: string
}
export interface BuildData {
  build: BuildDetail
  pipeline: PipelineDetail
  // 没有被覆盖、不是 SNAPSHOT 时为 null；读不到制品库时是上一次的结论（第一次就读不到时为 null）
  drift: DriftInfo | null
}

// SNAPSHOT 对比上一次的结论（页面每次打开时新建一份，首屏和轮询共用）：drift 是最近一次读到的结果，
// quietUntil 之前不再去问制品库服务（上一次读不到之后的 60 秒）
export interface DriftMemo {
  drift: DriftInfo | null
  quietUntil: number
}
export const createDriftMemo = (): DriftMemo => ({ drift: null, quietUntil: 0 })
// 读不到之后多久再问
const DRIFT_RETRY_MS = 60000

// 和制品库里现在的那一份对比：只有 SNAPSHOT 才读；sha256 或大小变了才返回 DriftInfo。
// 这是次要的数据，首屏和轮询都最多等 4 秒（执行的数据要等它一起回来，不能让制品库服务拖住状态的更新）：
// - 读到了：按读到的那一份；404（制品或制品库已经没有了）按没有被覆盖处理；
// - 其他错误（没有响应、超时）：沿用上一次的结论（第一次就读不到时按没有被覆盖处理），60 秒内不再问，
//   免得制品库服务慢的时候每一轮轮询都多等 4 秒，也免得一次 502 把已经知道的“被覆盖了”抹掉（和执行记录页一样）
async function readDrift(a: BuildArtifact | null, memo: DriftMemo, signal?: AbortSignal): Promise<DriftInfo | null> {
  if (!a || !a.snapshot) return null
  if (nowMs() < memo.quietUntil) return memo.drift
  const r = await attempt(() => getArtifact(a.repositoryId, a.artifactName, { signal, timeoutMs: SECONDARY_TIMEOUT_MS }))
  if (r.ok) memo.drift = snapshotDrift(a, r.value) ? { sizeBytes: r.value.sizeBytes, sha256: r.value.sha256, uploadedAt: r.value.uploadedAt } : null
  else if (isNotFound(r.error)) memo.drift = null
  // 取消（离开页面、这一轮被新的读取取代）不算读不到：这一轮的结果本来就会被丢掉
  else if (r.error.kind !== 'abort') memo.quietUntil = nowMs() + DRIFT_RETRY_MS
  return memo.drift
}

// 读一次页面要的数据。执行或流水线读不到时抛出 ApiError（页面据此显示 NotFoundView 或 ServiceErrorView）。
// memo 是这次打开页面的 SNAPSHOT 对比结论（createDriftMemo），首屏和轮询传同一份
export async function loadBuild(id: number, memo: DriftMemo, o: { signal?: AbortSignal } = {}): Promise<BuildData> {
  const build = await getBuild(id, { signal: o.signal })
  const [pipeline, drift] = await Promise.all([
    getPipeline(build.pipelineId, { signal: o.signal }),
    readDrift(build.artifact, memo, o.signal),
  ])
  return { build, pipeline, drift }
}

// 轮询的间隔：执行还没有结论，或者有部署记录正在下发、运行（DISPATCHING、INVOKED）时每 3 秒读一次，否则每 30 秒
export const buildPollMs = (d: BuildData): number => (buildLive(d.build) || d.build.deployments.some(recLive) ? 3000 : 30000)
// 轮询的签名：流水线不会变（按编号缓存的同一份），只比较执行和 SNAPSHOT 对比的结果
export const buildSig = (d: BuildData): string => JSON.stringify([d.build, d.drift])

// 页面（BuildPage）把轮询的下一次读取时刻和连续失败次数交给运行中的说明（LiveCallout），它据此显示倒计时
export interface BuildPollState {
  nextAt: Ref<number | null>
  failures: Ref<number>
}
export const BUILD_POLL: InjectionKey<BuildPollState> = Symbol('BUILD_POLL')
