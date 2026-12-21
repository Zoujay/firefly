// 显示用的常量表：状态、来源、类型的中文说明（静态页“通用片段”一节）
import type { IconName } from '../lib/icons'
import type { BuildStatus, RepoType, TriggerOrigin } from './types'

export const ST_ZH: Record<BuildStatus, string> = { SUCCESS: '成功', FAILURE: '失败', RUNNING: '运行中', PENDING: '等待' }
export const ORIGIN_ZH: Record<TriggerOrigin, string> = { ARTIFACT: '制品库', GITHUB: 'GitHub', VOLCANO: 'Volcano 旧版' }
export const ORIGIN_ICON: Record<TriggerOrigin, IconName> = { ARTIFACT: 'box', GITHUB: 'branch', VOLCANO: 'cloud' }
export const TYPE_ACCEPT: Record<RepoType, string> = { JAVA: '.jar 或 .war 包', GOLANG: '没有扩展名的 Linux ELF 可执行文件', PYTHON: '.tar.gz 或 .zip 包' }
// “只接受 .jar 或 .war 包”：以字母或点开头时中间加一个空格
export const acceptText = (t: RepoType): string => (/^[.A-Za-z]/.test(TYPE_ACCEPT[t]) ? '只接受 ' : '只接受') + TYPE_ACCEPT[t]
export const attemptZh = (n: number): string => (n === 0 ? '首次执行' : `第 ${n} 次重试`)
// 两个服务都没有配置 CORS：浏览器跨源发 JSON 的 POST、PUT、DELETE 会先发预检，被 403 拒绝，真正的请求根本发不出去
export const CORS_NOTE = '后端没有 CORS：浏览器跨源发 JSON POST、PUT 或 DELETE 会先发预检，被 403 拒绝；控制台要放在同源反向代理后面（/api/artifacts/ 转到 9998，其余转到 9999）'
