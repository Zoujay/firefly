// 重试（静态页全局点击处理里的 [data-act="retry"] 和 confirmRetry）：页面上的重试按钮调用 requestRetry(编号)，
// 键盘的 r 在执行记录里选中的行上调用 retryFromKeyboard(编号)。先读这次执行（GET /pipeline-builds/{id}），
// 是 FAILURE 才打开确认对话框，确认后 POST /pipeline-builds/{id}/retry。
// 按钮上照旧保留 data-act="retry" data-id 属性（以及需要时的 data-kbd="retry"），键盘的 r 靠它们找到按钮
import { getArtifact } from '../api/artifact'
import { errorText, REQUEST_CODE_ZH } from '../api/errors'
import { attempt, ID_RE, SECONDARY_TIMEOUT_MS, type ApiError } from '../api/http'
import { getBuild, retryBuild, type BuildDetail, type BuildStatus } from '../api/pipeline'
import { eachBuildJob, snapshotDrift } from '../lib/builds'
import { ST_ZH } from '../lib/constants'
import { fmtDay } from '../lib/format'
import { emitBuildChange } from '../shell/page'
import { openModal } from './modal'
import RetryConfirmBody, { type RetryInfo } from './RetryConfirmBody.vue'
import { toast } from './toast'

// 重试确认：把后端的重试规则讲清楚。内容按这一刻读到的执行算好（对话框开着时不跟着变）；
// 冻结的是 SNAPSHOT 时再问一次制品库现在的那一份（最多等 4 秒）：变了就说明这次重试一定会失败，读不到就说明没能确认。
// 读的时候已经离开了这个页面（地址变了）：不再弹出对话框，和 openRetry 读执行时一样
export async function confirmRetry(b: BuildDetail): Promise<void> {
  const at = location.hash
  const next = b.executionAttempt + 1
  const keep: string[] = [], redo: string[] = [], deploys: string[] = []
  eachBuildJob(b, (j) => {
    if (j.status === 'SUCCESS') keep.push(j.name)
    else {
      redo.push(j.name)
      if (j.pluginType === 'VOLCANO_DEPLOY') deploys.push(j.name)
    }
  })
  const lastErr = b.deployments.find((r) => r.result === 'FAILURE' && r.executionAttempt === b.executionAttempt)
  const risky = !!lastErr && ['VOLCANO_DISPATCH_UNKNOWN', 'VOLCANO_DEPLOY_RESULT_UNKNOWN'].includes(lastErr.errorCode)
  const useless = !!lastErr && ['ARTIFACT_OVERWRITTEN', 'VOLCANO_DEPLOY_ARTIFACT_MISSING'].includes(lastErr.errorCode)
  // 之前的部署记录还停在 DISPATCHING 或 INVOKED 时，重试会抛 IllegalStateException，整个重试回滚
  const stuck = b.deployments.filter((r) => r.phase === 'DISPATCHING' || r.phase === 'INVOKED')
  const a = b.artifact
  let drift: RetryInfo['drift'] = null
  let driftUnknown = ''
  if (a && a.snapshot) {
    const cur = await attempt(() => getArtifact(a.repositoryId, a.artifactName, { timeoutMs: SECONDARY_TIMEOUT_MS }))
    if (location.hash !== at) return
    if (!cur.ok) driftUnknown = errorText(cur.error)
    else if (snapshotDrift(a, cur.value)) drift = { sha12: cur.value.sha256.slice(0, 12), uploaded: fmtDay(cur.value.uploadedAt) }
  }
  const info: RetryInfo = {
    id: b.id, attempt: b.executionAttempt, next,
    keep, redo, deploys,
    artifact: a ? { name: a.artifactName, sha12: a.sha256.slice(0, 12), snapshot: a.snapshot } : null,
    drift, driftUnknown,
    risky: risky && lastErr ? lastErr.errorCode : '',
    useless: useless && lastErr ? lastErr.errorCode : '',
    stuck: stuck.map((r) => ({ jobName: r.jobName, phase: r.phase })),
  }
  openModal({
    // 说明比较长：底部按钮固定在下面，内容从头开始显示
    title: `重试执行 #${b.id}？`, confirm: '确认重试', wide: true, long: true,
    body: RetryConfirmBody, bodyProps: { info },
    // 不能抛出：对话框在结束后关闭，结果用提示说明
    onConfirm: async () => {
      const r = await attempt(() => retryBuild(b.id))
      if (r.ok) {
        toast(`执行 #${b.id} 已开始第 ${r.value.executionAttempt} 次重试`)
        // 和静态页一样在提示之后刷新：看着这次执行的页面马上重新读，其余页面只重画导航树（见 shell/page.ts）
        emitBuildChange(b.id, 'retry')
        return
      }
      retryFailed(b.id, r.error)
    },
  })
}

// 服务端用 FAILURE → RUNNING 的条件更新：同时发起的重试只有一次成功，其余得到 409（Spring 默认错误体，没有 code）；
// 之前的部署记录还停在 DISPATCHING 或 INVOKED 时是 500，整个重试回滚
function retryFailed(id: number, e: ApiError): void {
  if (e.status === 409) {
    toast(`执行 #${id} 已经不是失败状态，重试得到 409 Conflict。`, 'info')
    emitBuildChange(id, 'retry')
  } else if (e.status === 500) toast('重试失败：服务端返回 500，整个重试已经回滚。通常是之前的某条部署记录还停在 DISPATCHING 或 INVOKED。', 'bad', 6000)
  else toast(errorText(e), 'bad')
}

// 正在为重试读执行：连按两次时只开一个对话框
let opening = false
async function openRetry(id: number | string, notFailure: (status: BuildStatus) => void): Promise<void> {
  const key = String(id)
  if (!ID_RE.test(key)) {
    toast(REQUEST_CODE_ZH.PIPELINE_BUILD_NOT_FOUND, 'bad')
    return
  }
  if (opening) return
  opening = true
  const at = location.hash
  try {
    const r = await attempt(() => getBuild(Number(key)))
    // 读的时候已经离开了这个页面：不再弹出对话框
    if (location.hash !== at) return
    if (!r.ok) toast(errorText(r.error), 'bad')
    else if (r.value.status === 'FAILURE') await confirmRetry(r.value)
    else notFailure(r.value.status)
  } finally {
    opening = false
  }
}

// 页面上的重试按钮：只有失败的执行能重试，其他状态说明会得到 409
export function requestRetry(id: number | string): void {
  void openRetry(id, () => toast('只有失败的执行可以重试，其他状态会得到 409。', 'info'))
}
// 键盘的 r（执行记录里选中了一行）：不是失败的说明它现在是什么状态
export function retryFromKeyboard(id: number | string): void {
  void openRetry(id, (status) => toast(`#${id} 是${ST_ZH[status]}状态，只有失败的执行能重试，其他状态会得到 409。`, 'info', 2600))
}
