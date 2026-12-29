<script setup lang="ts">
// 失败说明（静态页的 failureBannerHtml）：哪个任务在哪一轮失败、为什么、接下来怎么做。
// drift：触发后同名 SNAPSHOT 被重新上传过（制品库里现在的那一份）；doomed：因此重试一定会以 ARTIFACT_OVERWRITTEN 失败。
// SNAPSHOT 被覆盖的对比放在失败说明里面（白底的一块），页面上只留一个彩色块
import { computed } from 'vue'
import type { BuildDetail, DeployRecord, PipelineDetail } from '../../api/pipeline'
import ApiTag from '../../components/ApiTag.vue'
import Icon from '../../components/Icon.vue'
import { buildJobsOf } from '../../lib/builds'
import { CODE_ZH } from '../../lib/codes'
import { attemptZh } from '../../lib/constants'
import { fmtDay, fmtSize } from '../../lib/format'
import { requestRetry } from '../../services/retry'
import type { DriftInfo } from './data'
import { FIX_HINT, RETRY_RISKY, RETRY_USELESS } from './hints'

const props = defineProps<{ b: BuildDetail; p: PipelineDetail; rec: DeployRecord; drift: DriftInfo | null; doomed: boolean }>()
// “查看部署输出”：失败记录所在的任务（按 jobBuildId）和轮次
const emit = defineEmits<{ toLog: [jobBuildId: number, att: number] }>()

// 建议的说明：普通文字；“看部署输出”（可能带完整日志的位置）；“已经成功的任务会跳过”（带任务名）
type StepDesc = { k: 'text'; v: string } | { k: 'look'; full: boolean } | { k: 'skip'; names: string[] }
const text = (v: string): StepDesc => ({ k: 'text', v })
const z = computed(() => CODE_ZH[props.rec.errorCode] || ['', ''])
const useless = computed(() => RETRY_USELESS.includes(props.rec.errorCode))
const noRetry = computed(() => useless.value || props.doomed)
const what = computed(() => (props.rec.errorCode === 'VOLCANO_DEPLOY_SCRIPT_FAILED' ? `部署脚本以 ${props.rec.exitCode} 退出，实例上的 current 已经切回上一个版本。` : z.value[0]))
// 失败记录所在的任务：按钮的 data-job 和页面上别处一样是任务配置的 jobId
const recJobId = computed(() => buildJobsOf(props.b).find((j) => j.jobBuildId === props.rec.jobBuildId)?.jobId)
const steps = computed((): Array<[string, StepDesc]> => {
  const rec = props.rec
  const skip = buildJobsOf(props.b).filter((j) => j.status === 'SUCCESS').map((j) => j.name)
  // 部署脚本自己的输出只回传最后 8 KiB；脚本运行过时，完整日志留在实例的发布日志里
  const fullLog = rec.errorCode === 'VOLCANO_DEPLOY_SCRIPT_FAILED' && !!rec.releaseId
  const look: [string, StepDesc] = rec.output ? ['看部署输出找原因', { k: 'look', full: fullLog }] : ['看部署记录找原因', text('这一次没有输出，原因在错误码和错误信息里。')]
  const fix: [string, StepDesc] = ['修复脚本或环境', text(FIX_HINT[rec.errorCode] || z.value[1] || '按错误信息处理。')]
  if (useless.value) return [['看部署记录确认原因', text('命令没有发到实例上，所以没有输出；原因在错误码和错误信息里。')], ['不用修复，重试也没有用', text('这次执行冻结的制品快照已经对不上制品库里的内容，重试只会沿用旧快照，再失败一次。')], ['重新触发', text('新的执行会冻结制品库里现在的内容。')]]
  if (props.doomed) return [look, fix, ['重新触发，不要重试', text('同名 SNAPSHOT 在触发之后被重新上传了：重试会沿用旧快照，部署任务以 ARTIFACT_OVERWRITTEN 失败。新的执行会冻结现在的内容。')]]
  if (RETRY_RISKY.includes(rec.errorCode)) return [['先到机器上确认', text('命令可能已经执行过，应用也可能已经部署好了。')], ['确认之后再决定', text('已经部署好就不用再做什么；确实没有执行，再继续。')], ['重试：只重跑失败和没执行的任务', text('部署脚本可能会再执行一次，脚本需要能安全地重复执行。')]]
  return [look, fix, ['重试：只重跑失败和没执行的任务', skip.length ? { k: 'skip', names: skip } : text('已经成功的任务会跳过；编号不变，轮次加一。')]]
})
const againHref = computed(() => `#/pipelines/trigger?pipeline=${props.p.id}${props.b.artifact ? '&artifact=' + encodeURIComponent(props.b.artifact.artifactName) : ''}`)
</script>

<template>
  <div class="callout bad">
    <Icon name="alert" />
    <div style="min-width:0;flex:1">
      <div class="co-t"><span class="mono">{{ rec.jobName }}</span> 在{{ attemptZh(rec.executionAttempt) }}中失败了</div>
      <div class="co-d">{{ what }}</div>
      <div v-if="drift && b.artifact" class="fb-drift">
        <div class="fb-drift-t">{{ useless ? '冻结的快照和制品库里现在的内容不一样' : '选中的 SNAPSHOT 在触发之后被重新上传了' }} <ApiTag m="GET" path="…/artifacts/{artifactName}" :svc="9998" note="和 GET /pipeline-builds/{id} 里的 artifact 对比 sha256 与大小" /></div>
        <div class="snx-cmp">
          <div><b>这次执行冻结的</b><span class="num">{{ fmtSize(b.artifact.sizeBytes) }}</span> · <span class="mono">{{ b.artifact.sha256.slice(0, 12) }}…</span><span class="t2"> · {{ fmtDay(b.createdAt) }} 触发</span></div>
          <div><b>制品库里现在的</b><span class="num">{{ fmtSize(drift.sizeBytes) }}</span> · <span class="mono">{{ drift.sha256.slice(0, 12) }}…</span><span class="t2"> · {{ fmtDay(drift.uploadedAt) }} 上传</span></div>
        </div>
        <a
          class="fb-drift-a"
          :href="`#/repositories/${b.artifact.repositoryId}/artifacts/${encodeURIComponent(b.artifact.artifactName)}`"
        >查看现在的内容</a>
      </div>
      <ol class="fb-steps" aria-label="建议">
        <li v-for="([t, d], i) in steps" :key="i">
          <span class="fb-n">{{ i + 1 }}</span>
          <div>
            <div class="fb-t">{{ t }}</div>
            <div class="fb-d">
              <template v-if="d.k === 'text'">{{ d.v }}</template>
              <template v-else-if="d.k === 'look' && d.full">输出在下面的部署记录里，标红的是可疑的行。脚本自己的输出只回传最后 8 KiB，完整日志在实例的 <code>/opt/firefly/{{ rec.appName }}/logs/{{ rec.releaseId }}.log</code>。</template>
              <template v-else-if="d.k === 'look'">输出在下面的部署记录里，标红的是可疑的行。</template>
              <template v-else>已经成功的 <template v-for="(n, k) in d.names" :key="k"><template v-if="k">、</template><code class="idn" :title="n">{{ n }}</code></template> 会跳过；编号不变，轮次加一。</template>
            </div>
          </div>
        </li>
      </ol>
      <div class="co-a">
        <a v-if="noRetry" class="btn sm primary" :href="againHref"><Icon name="play" />重新触发</a>
        <button
          type="button"
          :class="['btn sm', { primary: !noRetry }]"
          data-act="retry"
          :data-id="b.id"
          data-kbd="retry"
          @click="requestRetry(b.id)"
        ><Icon name="retry" />重试这次执行</button>
        <button
          type="button"
          class="btn sm"
          data-act="to-log"
          :data-job="recJobId"
          :data-att="rec.executionAttempt"
          @click="emit('toLog', rec.jobBuildId, rec.executionAttempt)"
        ><Icon name="terminal" />{{ rec.output ? '查看部署输出' : '查看部署记录' }}</button>
        <ApiTag m="POST" path="/pipeline-builds/{pipelineBuildID}/retry" />
      </div>
    </div>
  </div>
</template>
