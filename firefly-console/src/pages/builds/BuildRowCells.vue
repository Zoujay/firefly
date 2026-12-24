<script setup lang="ts">
// 执行记录里一行的内容（静态页 pageBuilds 里的 rowInner）：状态、执行与轮次、触发与制品、开始时间和耗时。
// 行元素本身留在页面里（键盘选中的标记在行上），这里只渲染行里的四个格子。数据是 GET /pipeline-builds 的一项。
// 开始是触发时间；耗时是当前这一轮的：没结束时从这一轮开始运行的时刻（还没开始时从触发时刻）算到现在，结束了是结束减开始，没有时间时是“—”
import { computed } from 'vue'
import type { BuildSummary } from '../../api/pipeline'
import Elapsed from '../../components/Elapsed.vue'
import Icon from '../../components/Icon.vue'
import StChip from '../../components/StChip.vue'
import TriggerMain from '../../components/TriggerMain.vue'
import TriggerSub from '../../components/TriggerSub.vue'
import { buildDurationSec, buildLive, runSince, triggerIcon } from '../../lib/builds'
import { attemptZh } from '../../lib/constants'
import { fmtDay, fmtDur } from '../../lib/format'

// drift：冻结的 SNAPSHOT 快照和制品库里现在的那一份不一样（页面读列表时一起问过制品库服务）。这时说明行后面加“快照已被覆盖”。
// 只有制品库来源的执行会这样，说明行一定是“手动触发 · 制品库 <库名>”（TriggerSub 的第一种写法）；
// 和静态页一样，它和后面的“ · ”是同一个文字节点，所以模板里直接写出来
const props = defineProps<{ b: BuildSummary; drift: boolean }>()
const live = computed(() => buildLive(props.b))
const since = computed(() => runSince(props.b))
const done = computed(() => {
  const d = buildDurationSec(props.b)
  return d == null ? '—' : fmtDur(d)
})
</script>

<template>
  <span class="bx-c1">
    <StChip :s="b.status" />
  </span>
  <div class="bx-c2" style="min-width:0">
    <div class="li-title">
      <a class="bx-id" :href="`#/builds/${b.id}`" data-kbd-open title="打开执行状态">#{{ b.id }}</a>
      <span class="ell" :title="b.pipelineName">{{ b.pipelineName }}</span>
    </div>
    <div class="li-line">{{ attemptZh(b.executionAttempt) }}<span class="dim"> · executionAttempt {{ b.executionAttempt }}</span></div>
  </div>
  <div class="bx-c3" style="min-width:0">
    <div class="bx-trig">
      <Icon :name="triggerIcon(b)" />
      <span class="ell" :title="b.artifact ? b.artifact.artifactName : ''">
        <TriggerMain :b="b" />
      </span>
    </div>
    <div class="li-line">
      <template v-if="drift && b.artifact">{{ `手动触发 · 制品库 ${b.artifact.repositoryName} · ` }}<span class="warn-t">快照已被覆盖</span></template>
      <TriggerSub v-else :b="b" />
    </div>
  </div>
  <div class="bx-c4 bx-when">
    <span class="b-time">{{ fmtDay(b.createdAt) }}</span>
    <span class="b-dur">
      <Elapsed v-if="live && since" class="run-t" :since="since" />
      <template v-else-if="live">—</template>
      <template v-else>{{ done }}</template>
    </span>
  </div>
</template>
