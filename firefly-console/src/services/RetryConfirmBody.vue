<script setup lang="ts">
// 重试确认对话框的正文：把后端的重试规则讲清楚（静态页 confirmRetry 里的 body）。
// 内容按打开对话框那一刻读到的执行算好再传进来，对话框开着时不跟着执行的变化变
import ApiTag from '../components/ApiTag.vue'
import Icon from '../components/Icon.vue'
import JsonHtml from '../components/JsonHtml.vue'

export interface RetryInfo {
  id: number
  attempt: number
  next: number
  // 已经成功、会保留的任务；失败或没做完、会重跑的任务；重跑的任务里的部署任务
  keep: string[]
  redo: string[]
  deploys: string[]
  // 冻结的制品快照
  artifact: { name: string; sha12: string; snapshot: boolean } | null
  // 制品库里的 SNAPSHOT 已经变了：现在的 sha256 前 12 位和上传时间
  drift: { sha12: string; uploaded: string } | null
  // 没能读到制品库里现在的那一份（服务没有响应、超时等）：errorText 的说明，这时不能确认 SNAPSHOT 有没有变；
  // 读到了、或者不是 SNAPSHOT 时为空
  driftUnknown: string
  // 上次失败的错误码：结果未知（重试可能执行两次）/ 重试没有用（要重新触发）；不是这两类时为空
  risky: string
  useless: string
  // 还停在 DISPATCHING 或 INVOKED 的部署记录
  stuck: Array<{ jobName: string; phase: string }>
}
defineProps<{ info: RetryInfo }>()
</script>

<template>
  <p>重试会在原地继续这次执行：编号仍是 <b>#{{ info.id }}</b>，executionAttempt 从 {{ info.attempt }} 变成 <b>{{ info.next }}</b>。</p>
  <ul>
    <li v-if="info.keep.length">已经成功的任务保持原样，不会再执行：<template v-for="(n, i) in info.keep" :key="i"><template v-if="i">、</template><code class="idn" :title="n">{{ n }}</code></template>。</li>
    <li v-else>已经成功的任务保持原样，不会再执行：无。</li>
    <li v-if="info.redo.length">失败或没有完成的任务回到 PENDING 并重新执行：<template v-for="(n, i) in info.redo" :key="i"><template v-if="i">、</template><code class="idn" :title="n">{{ n }}</code></template>。</li>
    <li v-else>失败或没有完成的任务回到 PENDING 并重新执行：无。</li>
    <li v-if="info.deploys.length"><template v-for="(n, i) in info.deploys" :key="i"><template v-if="i">、</template><code class="idn" :title="n">{{ n }}</code></template> 会新增一条部署记录，之前的记录保留，可以在下面对比。</li>
    <li v-if="info.artifact">制品沿用这次执行冻结的快照 <code class="idn" :title="info.artifact.name">{{ info.artifact.name }}</code>（sha256 {{ info.artifact.sha12 }}…），不会重新选择。</li>
  </ul>
  <div v-if="info.drift" class="callout bad">
    <Icon name="alert" />
    <div>
      <div class="co-t">制品库里的 SNAPSHOT 已经变了，这次重试一定会失败</div>
      <div class="co-d">冻结的快照是 sha256 {{ info.artifact ? info.artifact.sha12 : '' }}…，制品库里现在是 {{ info.drift.sha12 }}…（{{ info.drift.uploaded }} 上传）。部署任务向制品服务要下载地址时会得到 <code>ARTIFACT_OVERWRITTEN</code>，命令不会发出。请重新触发。</div>
    </div>
  </div>
  <div v-else-if="info.artifact && info.artifact.snapshot" class="callout warn">
    <Icon name="alert" />
    <div>
      <div class="co-t">这是 SNAPSHOT 制品</div>
      <div v-if="info.driftUnknown" class="co-d">没能读到制品库里现在的那一份，不能确认内容和快照是否一致：{{ info.driftUnknown }}同名 SNAPSHOT 如果已经被重新上传过，或者在部署任务开始之前被重新上传，重试会以 <code>ARTIFACT_OVERWRITTEN</code> 失败，只能重新触发。</div>
      <div v-else class="co-d">现在的内容和快照一致。如果在部署任务开始之前有人重新上传了同名 SNAPSHOT，重试会以 <code>ARTIFACT_OVERWRITTEN</code> 失败，只能重新触发。</div>
    </div>
  </div>
  <div v-if="info.risky" class="callout warn">
    <Icon name="alert" />
    <div>
      <div class="co-t">上次结果未知</div>
      <div class="co-d">在 <code>{{ info.risky }}</code> 之后重试，部署脚本可能会执行两次。请先确认目标机器的状态。</div>
    </div>
  </div>
  <div v-if="info.useless && !info.drift" class="callout bad">
    <Icon name="alert" />
    <div>
      <div class="co-t">这次重试大概率没有用</div>
      <div class="co-d"><code>{{ info.useless }}</code> 之后请重新触发一次。</div>
    </div>
  </div>
  <section class="rt-when" aria-label="什么时候重试没有用">
    <h3 class="mini-title">什么时候重试没有用 <ApiTag m="POST" path="/pipeline-builds/{pipelineBuildID}/retry" /></h3>
    <ul class="rt-list">
      <li>
        <span class="rt-code">409</span>
        <div>执行不存在；执行不是 FAILURE（PENDING、RUNNING、SUCCESS，也包括有任务失败、但同一阶段的其他任务还在运行）；执行没有失败或没做完的阶段；或者同时发起的另一次重试先成功了。响应是 Spring 的默认错误体，<b>没有 code 字段</b>，只能看 status 和 error。</div>
      </li>
      <li>
        <span class="rt-code bad">500</span>
        <div>这次执行之前的某条部署记录还停在 DISPATCHING 或 INVOKED：服务端抛出 IllegalStateException，<b>整个重试回滚</b>，执行保持原样。先按“一直停在运行中”的办法处理那条记录。<div class="rt-now"><template v-if="info.stuck.length">这次执行现在就有这样的记录：<template v-for="(r, i) in info.stuck" :key="i"><code class="idn">{{ r.jobName }}</code>{{ `（${r.phase}）${i < info.stuck.length - 1 ? '、' : '。'}` }}</template></template><template v-else>这次执行没有这样的记录。</template></div></div>
      </li>
      <li>
        <span class="rt-code">重试</span>
        <div><code>ARTIFACT_OVERWRITTEN</code> 和 <code>VOLCANO_DEPLOY_ARTIFACT_MISSING</code> 之后请重新触发；流水线配置本身写错了，流水线不能修改，请新建一条；<code>VOLCANO_DEPLOY_LOCKED</code> 要先等同一台机器上的另一次部署结束。</div>
      </li>
      <li>
        <span class="rt-code ok">200</span>
        <div>重试事务提交后立即返回，之后的工作经 Kafka 继续：<pre class="code"><JsonHtml :value="{ pipelineBuildID: info.id, executionAttempt: info.next }" /></pre><p class="help" style="margin-top:6px">注意这里是大写的 <code>pipelineBuildID</code>，而 deployments 响应里是 <code>pipelineBuildId</code>。</p></div>
      </li>
    </ul>
  </section>
</template>
