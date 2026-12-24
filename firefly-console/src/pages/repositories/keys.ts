// 链接里的制品库和制品（#/repositories/<id>、…/artifacts/<制品名>）：页面先检查一遍，不可能存在的不发给后端，直接显示“找不到”。
// 制品库的 id 是 UUID（制品库服务用 UUID.randomUUID() 生成，按 id 查找时不区分大小写）。带 /、\ 的 id 和制品名，以及 .、..，
// 在到达制品库服务之前就被 Tomcat 或 Spring 拒绝了（400，或者没有 code 的 404），得到的不是 ARTIFACT_*_NOT_FOUND
import { ApiError } from '../../api/http'
import { segOk } from '../../lib/validate'

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
export const repoKeyOk = (key: string): boolean => UUID_RE.test(key)
// 制品名是“上传名-版本[.扩展名]”：只有字母、数字、点、下划线和短横线，以字母或数字开头，没有连续两个点，最长 255 个字符
export const artifactNameOk = (name: string): boolean => segOk(name, 255)
// 不发请求就知道不存在时，当作制品库服务回了这个 404：页面走和服务端回 404 时同一条路径，显示 NotFoundView
export const localNotFound = (code: 'ARTIFACT_REPOSITORY_NOT_FOUND' | 'ARTIFACT_NOT_FOUND'): ApiError =>
  new ApiError({ service: 'artifact', kind: 'business', status: 404, code, where: 'checked in the console' })
