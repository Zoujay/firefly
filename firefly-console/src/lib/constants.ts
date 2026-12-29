// 显示用的常量表：状态、来源、类型的中文说明（静态页“通用片段”一节）
import type { RepoType } from '../api/artifact'
import type { BuildStatus, TriggerOrigin } from '../api/pipeline'
import type { IconName } from './icons'

export const ST_ZH: Record<BuildStatus, string> = { SUCCESS: '成功', FAILURE: '失败', RUNNING: '运行中', PENDING: '等待' }
export const ORIGIN_ZH: Record<TriggerOrigin, string> = { ARTIFACT: '制品库', GITHUB: 'GitHub', VOLCANO: 'Volcano 旧版' }
export const ORIGIN_ICON: Record<TriggerOrigin, IconName> = { ARTIFACT: 'box', GITHUB: 'branch', VOLCANO: 'cloud' }
export const TYPE_ACCEPT: Record<RepoType, string> = { JAVA: '.jar 或 .war 包', GOLANG: '没有扩展名的 Linux ELF 可执行文件', PYTHON: '.tar.gz 或 .zip 包' }
// “只接受 .jar 或 .war 包”：以字母或点开头时中间加一个空格
export const acceptText = (t: RepoType): string => (/^[.A-Za-z]/.test(TYPE_ACCEPT[t]) ? '只接受 ' : '只接受') + TYPE_ACCEPT[t]
export const attemptZh = (n: number): string => (n === 0 ? '首次执行' : `第 ${n} 次重试`)
