// 制品库服务（firefly-artifact）的类型和接口；类型的字段和顺序与接口的 JSON 一致
import { ApiError, SERVICE_BASE, request, responseError, type ReqOpts } from './http'
import { listAll, type Page } from './paging'

export type RepoType = 'JAVA' | 'GOLANG' | 'PYTHON'
// 制品库：GET /api/artifacts/repositories 的一项；id 是公开的 UUID
export interface Repo {
  id: string
  name: string
  type: RepoType
  description: string
  storageType: string
  bucket: string
  status: string
  createdAt: string
}
// 制品：GET …/artifacts 的一项（8 个字段，都不会是 null）
export interface Artifact {
  artifactName: string
  uploadName: string
  version: string
  snapshot: boolean
  sizeBytes: number
  sha256: string
  uploadedAt: string
  uploadedBy: string
}
// 上传成功的响应：201 是新的制品，200 是覆盖了已有的 SNAPSHOT
export type UploadResult = Omit<Artifact, 'uploadedBy'> & { overwritten: boolean }

const REPOS = '/api/artifacts/repositories'
const enc = encodeURIComponent

// 制品库列表：按创建先后倒序（新的在前）
export const listRepositories = (page: number, size: number, o?: ReqOpts): Promise<Page<Repo>> =>
  request<Page<Repo>>('artifact', 'GET', REPOS, { ...o, query: { page, size } })
export const listAllRepositories = (o?: ReqOpts): Promise<Repo[]> => listAll(listRepositories, { ...o, key: (r) => r.id })
// 不存在（或者不是 ACTIVE）时是 404 ARTIFACT_REPOSITORY_NOT_FOUND
export const getRepository = (id: string, o?: ReqOpts): Promise<Repo> => request<Repo>('artifact', 'GET', `${REPOS}/${enc(id)}`, o)
// 新建制品库：201 加完整的制品库；服务端会用 HeadBucket 检查 bucket
export const createRepository = (body: { name: string; type: RepoType; description: string; bucket: string }): Promise<Repo> =>
  request<Repo>('artifact', 'POST', REPOS, { body })
// 删除制品库：204，没有响应体；库里还有制品时是 409 ARTIFACT_REPOSITORY_NOT_EMPTY
export const deleteRepository = (id: string): Promise<void> => request<void>('artifact', 'DELETE', `${REPOS}/${enc(id)}`, { accept: 'none' })
// 库里的制品：按上传时间倒序（被覆盖的 SNAPSHOT 排到最前）；uploadName 精确匹配，空串表示不筛选
export const listArtifacts = (repoId: string, q: { uploadName?: string; page?: number; size?: number }, o?: ReqOpts): Promise<Page<Artifact>> =>
  request<Page<Artifact>>('artifact', 'GET', `${REPOS}/${enc(repoId)}/artifacts`, { ...o, query: { uploadName: q.uploadName, page: q.page, size: q.size } })
export const listAllArtifacts = (repoId: string, q: { uploadName?: string } = {}, o?: ReqOpts): Promise<Artifact[]> =>
  listAll((page, size, ro) => listArtifacts(repoId, { uploadName: q.uploadName, page, size }, ro), { ...o, key: (a) => a.artifactName })
// 一个制品：没有时是 404 ARTIFACT_NOT_FOUND
export const getArtifact = (repoId: string, artifactName: string, o?: ReqOpts): Promise<Artifact> =>
  request<Artifact>('artifact', 'GET', `${REPOS}/${enc(repoId)}/artifacts/${enc(artifactName)}`, o)

// 上传一个制品：PUT …/uploads/{version}/{fileName}，请求体就是文件本身（不是 multipart），浏览器按文件大小带上 Content-Length。
// 用 XMLHttpRequest 而不是 fetch：只有它能报告上传进度。不设超时（上传可能要几分钟）。
// onProgress：已经交给网络的字节数；onSent：字节都交出去了，服务端还要写完 TOS 才回应。
// 失败时 done 以 ApiError 拒绝，分类和 request() 一样；连接断了（status 0）是 network；abort() 之后是 abort
export function uploadArtifact(
  i: { repositoryId: string; version: string; fileName: string; file: File; sha256?: string },
  h: { onProgress?: (loaded: number, total: number) => void; onSent?: () => void },
): { done: Promise<{ status: 200 | 201; body: UploadResult }>; abort: () => void } {
  const xhr = new XMLHttpRequest()
  const path = `${REPOS}/${enc(i.repositoryId)}/uploads/${enc(i.version)}/${enc(i.fileName)}`
  const where = `PUT ${path}`
  const done = new Promise<{ status: 200 | 201; body: UploadResult }>((resolve, reject) => {
    xhr.open('PUT', SERVICE_BASE.artifact + path)
    // 明确写出类型；服务端不看它
    xhr.setRequestHeader('Content-Type', 'application/octet-stream')
    if (i.sha256) xhr.setRequestHeader('X-Firefly-Sha256', i.sha256)
    xhr.upload.onprogress = (e) => { if (h.onProgress) h.onProgress(e.loaded, e.lengthComputable ? e.total : i.file.size) }
    xhr.upload.onload = () => { if (h.onSent) h.onSent() }
    xhr.onload = () => {
      const st = xhr.status
      if (st === 200 || st === 201) {
        try {
          resolve({ status: st, body: JSON.parse(xhr.responseText) as UploadResult })
        } catch (e) {
          reject(new ApiError({ service: 'artifact', kind: 'http', status: st, where, cause: e }))
        }
      } else if (st === 0) reject(new ApiError({ service: 'artifact', kind: 'network', where }))
      else reject(responseError('artifact', st, xhr.responseText, where))
    }
    xhr.onerror = () => reject(new ApiError({ service: 'artifact', kind: 'network', where }))
    xhr.onabort = () => reject(new ApiError({ service: 'artifact', kind: 'abort', where }))
    xhr.send(i.file)
  })
  return { done, abort: () => xhr.abort() }
}
