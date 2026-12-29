// 打开上传页面时读的数据。UploadPage.vue 在 setup 里 await 它，读完才换掉骨架：
// - 制品库列表和每个库的制品数（制品库服务；页面主要的数据，读不到时整页显示“暂时读不到数据”）；
// - 流水线列表（流水线服务，次要的：最多等 4 秒，读不到时上传完成后的部署链接换成“流水线服务没有响应”）；
// - 链接带着 ?uploadName= 时，先选中的库里这个上传名已有的制品（版本建议；读不到时页面显示出来之后再读）
import { listAllArtifacts, listAllRepositories, listArtifacts, type Artifact, type Repo } from '../../api/artifact'
import { ApiError, attempt, isNotFound, SECONDARY_TIMEOUT_MS, type ReqOpts } from '../../api/http'
import { listAllPipelines, type PipelineSummary } from '../../api/pipeline'

// 第 1 步里的一个制品库：库本身，和它现在有几个制品（列表接口不带这个数：每个库读一次 size=1 的第一页，看 total）
export interface RepoEntry {
  repo: Repo
  count: number
}
export interface UploadData {
  // 按创建时间从新到旧（列表接口的顺序）
  repos: RepoEntry[]
  // 读不到时为 null
  pipelines: PipelineSummary[] | null
  // 先选中的制品库：?repository= 对得上的那一个，对不上时是列表里的第一个；一个库也没有时为 null
  pre: Repo | null
  // ?uploadName=：要上传哪个上传名的新版本（第 2 步的提示和一开始的版本建议）
  hint: string
  // pre 里 hint 这个上传名已有的制品；没有 hint 或者没读到时为 null
  hintArts: Artifact[] | null
}

// 制品库列表和每个库的制品数；读完列表之后才被删除的库不再列出
export async function loadRepos(o: ReqOpts = {}): Promise<RepoEntry[]> {
  const repos = await listAllRepositories(o)
  const counts = await Promise.all(repos.map((r) => listArtifacts(r.id, { size: 1 }, o).then(
    (p): number | null => p.total,
    (e: unknown) => {
      if (e instanceof ApiError && isNotFound(e, 'ARTIFACT_REPOSITORY_NOT_FOUND')) return null
      throw e
    },
  )))
  return repos.flatMap((repo, i) => {
    const count = counts[i]
    return count === null ? [] : [{ repo, count }]
  })
}

// q：打开页面时地址里的查询参数（?repository= 是制品库的 id）
export async function loadUpload(q: URLSearchParams, o: { signal: AbortSignal }): Promise<UploadData> {
  const secondary: ReqOpts = { signal: o.signal, timeoutMs: SECONDARY_TIMEOUT_MS }
  const pipes = attempt(() => listAllPipelines(secondary))
  const repos = await loadRepos({ signal: o.signal })
  const id = q.get('repository')
  const first = repos.find((e) => e.repo.id === id) ?? repos[0]
  const pre = first ? first.repo : null
  const hint = q.get('uploadName') || ''
  const arts = pre && hint ? await attempt(() => listAllArtifacts(pre.id, { uploadName: hint }, secondary)) : null
  const p = await pipes
  return { repos, pipelines: p.ok ? p.value : null, pre, hint, hintArts: arts && arts.ok ? arts.value : null }
}
