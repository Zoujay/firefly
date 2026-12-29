// 执行记录页读数据的部分：链接参数的检查、列表的一次读取（连同这一页 SNAPSHOT 快照的对比）、摘要面板的一次读取，
// 以及制品库里现在那一份制品的短时缓存。页面（BuildListPage.vue）的首屏读取和两个轮询都用这里的函数
import { getArtifact, type Artifact } from '../../api/artifact'
import { attempt, ID_RE, isNotFound, SECONDARY_TIMEOUT_MS } from '../../api/http'
import { getBuild, listBuilds, type BuildArtifact, type BuildDetail, type BuildPage, type BuildQuery, type BuildStatus } from '../../api/pipeline'
import { snapshotDrift } from '../../lib/builds'
import { nowMs } from '../../lib/format'

// 每页 10 条
export const SIZE = 10
// 状态筛选的按钮：[状态, 文字]
export const STATUSES = [['ALL', '全部'], ['RUNNING', '运行中'], ['FAILURE', '失败'], ['SUCCESS', '成功'], ['PENDING', '等待']] as const
const KNOWN = new Set<string>(STATUSES.map(([k]) => k))
const isBuildStatus = (s: string): s is BuildStatus => s !== 'ALL' && KNOWN.has(s)
// 页码最大是 Java int 的上限，再大服务端会回 400；超过最后一页时读最后一页（见 fetchList），所以结果一样
const MAX_PAGE = 2147483647

// 页面的筛选状态：status 是链接或按钮给的状态（链接里写错的也原样留着，这时哪个按钮都不按下），
// pipeline 是下拉框的值（链接里写的原文），page 是要看的页码，peek 是摘要面板里的执行
export interface ListState {
  status: string
  pipeline: string
  page: number
  peek: number | null
}

// 链接参数（只在打开页面时读一次，和静态页一样），在发出任何请求之前检查：
// - status 转成大写；不是五个按钮之一时列表是空的（fetchList 不发请求）；
// - pipeline 原样留着（它决定下拉框里选中哪一项），只有写的就是某个编号本身（ID_RE、没有前导 0）时才按它筛选，
//   否则列表是空的、不发请求，和静态页按字符串比较编号的结果一样；
// - page 取整数，至少是 1；
// - peek 符合 ID_RE 时才去读这次执行（读不到时不显示摘要）
export function readLink(q: URLSearchParams): { status: string; pipeline: string; page: number; peek: number | null } {
  const n = Math.floor(Number(q.get('page')))
  const peek = q.get('peek') ?? ''
  return {
    status: (q.get('status') || 'ALL').toUpperCase(),
    pipeline: q.get('pipeline') || '',
    page: n >= 1 ? Math.min(n, MAX_PAGE) : 1,
    peek: ID_RE.test(peek) ? Number(peek) : null,
  }
}
// 下拉框的值对应的流水线编号；对不上任何编号的写法（abc、01）是 null
export const pipelineIdOf = (s: string): number | null => (ID_RE.test(s) && String(Number(s)) === s ? Number(s) : null)
// 一次列表读取对应的筛选条件：状态|流水线|页码
export const listKey = (st: Pick<ListState, 'status' | 'pipeline' | 'page'>): string => `${st.status}|${st.pipeline}|${st.page}`

// 列表轮询的一次结果。key 是发请求时的筛选条件（listKey），pageNo 是实际显示的页码（要看的页超过最后一页时是最后一页），
// drift 是这一页里冻结的 SNAPSHOT 快照和制品库里现在的那一份不一样的执行
export interface ListData {
  key: string
  pageNo: number
  page: BuildPage
  drift: number[]
}
const emptyPage = (): BuildPage => ({ items: [], page: 1, size: SIZE, total: 0, statusCounts: { RUNNING: 0, PENDING: 0, SUCCESS: 0, FAILURE: 0 } })
// 没有读到数据时页面用的空列表
export const emptyList = (key: string): ListData => ({ key, pageNo: 1, page: emptyPage(), drift: [] })

// 制品库里现在的那一份制品（GET …/artifacts/{artifactName}），按制品库和制品名缓存 60 秒，同一个制品同时只读一次。
// 读不到时：404（制品或制品库已经没有了）记成“没有现在的那一份”；其他错误（没有响应、4 秒超时）保留上一次读到的，
// 第一次就读不到时按没有被覆盖处理；两种情况都要过 60 秒才再问，免得制品库服务慢的时候每次轮询都等 4 秒
export interface ArtifactCache {
  // 读这些制品里还没有缓存（或者缓存已经过期）的 SNAPSHOT，读完时返回；之后 drifted 能马上回答
  ensure: (as: ReadonlyArray<BuildArtifact | null>) => Promise<void>
  // 这份冻结的 SNAPSHOT 快照和缓存里现在的那一份不一样吗（sha256 或大小变了）
  drifted: (a: BuildArtifact | null) => boolean
}
const TTL_MS = 60000
export function createArtifactCache(): ArtifactCache {
  interface Entry {
    cur: Artifact | null
    at: number
    p: Promise<void> | null
  }
  const m = new Map<string, Entry>()
  const keyOf = (a: BuildArtifact): string => `${a.repositoryId}\u0000${a.artifactName}`
  function read(a: BuildArtifact, e: Entry): Promise<void> {
    // 次要的数据：最多等 4 秒（首屏和轮询都一样，列表要等它一起回来）；不跟着页面的请求一起取消，几个读取可以共用它
    e.p = attempt(() => getArtifact(a.repositoryId, a.artifactName, { timeoutMs: SECONDARY_TIMEOUT_MS })).then((r) => {
      if (r.ok) e.cur = r.value
      else if (isNotFound(r.error)) e.cur = null
      e.at = nowMs()
      e.p = null
    })
    return e.p
  }
  return {
    ensure(as) {
      const waits: Array<Promise<void>> = []
      for (const a of as) {
        if (!a || !a.snapshot) continue
        const k = keyOf(a)
        let e = m.get(k)
        if (!e) {
          e = { cur: null, at: 0, p: null }
          m.set(k, e)
        }
        if (e.p) waits.push(e.p)
        else if (nowMs() - e.at >= TTL_MS) waits.push(read(a, e))
      }
      return Promise.all(waits).then(() => undefined)
    },
    drifted(a) {
      if (!a || !a.snapshot) return false
      const e = m.get(keyOf(a))
      return !!e && snapshotDrift(a, e.cur)
    },
  }
}

// 列表的一次读取：按 st 现在的筛选条件读一页（GET /pipeline-builds），要看的页超过了最后一页时改读最后一页，
// 再问这一页里 SNAPSHOT 制品现在的那一份。链接里的状态或流水线写错了时不发请求，直接得到空列表（计数都是 0）
export async function fetchList(st: ListState, cache: ArtifactCache, signal: AbortSignal): Promise<ListData> {
  const key = listKey(st)
  const want = st.page
  const status = st.status
  const pipelineId = st.pipeline ? pipelineIdOf(st.pipeline) : undefined
  if (!KNOWN.has(status) || pipelineId === null) return emptyList(key)
  const q: BuildQuery = { pipelineId, status: isBuildStatus(status) ? [status] : undefined, page: want, size: SIZE }
  let page = await listBuilds(q, { signal })
  const last = Math.max(1, Math.ceil(page.total / SIZE))
  let pageNo = want
  if (want > last) {
    pageNo = last
    if (page.total > 0) page = await listBuilds({ ...q, page: last }, { signal })
  }
  await cache.ensure(page.items.map((b) => b.artifact))
  return { key, pageNo, page, drift: page.items.filter((b) => cache.drifted(b.artifact)).map((b) => b.id) }
}

// 摘要面板的一次读取（GET /pipeline-builds/{id}），连同这次执行的 SNAPSHOT 制品现在的那一份（放进缓存，面板画出来时从缓存里读）
export async function fetchPeek(id: number, cache: ArtifactCache, signal: AbortSignal): Promise<BuildDetail> {
  const b = await getBuild(id, { signal })
  await cache.ensure([b.artifact])
  return b
}
