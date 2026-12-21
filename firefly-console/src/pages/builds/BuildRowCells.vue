<script setup lang="ts">
// 执行记录里一行的内容（静态页 pageBuilds 里的 rowInner）：状态、执行与轮次、触发与制品、开始时间和耗时。
// 行元素本身留在页面里（键盘选中的标记在行上），这里只渲染行里的四个格子
import { computed } from 'vue'
import Elapsed from '../../components/Elapsed.vue'
import Icon from '../../components/Icon.vue'
import StChip from '../../components/StChip.vue'
import TriggerMain from '../../components/TriggerMain.vue'
import TriggerSub from '../../components/TriggerSub.vue'
import { fmtDay, fmtDur } from '../../lib/format'
import { attemptZh } from '../../mock/constants'
import { buildLive, pipelineById, snapshotDrift } from '../../mock/derived'
import { triggerIcon } from '../../mock/trigger'
import type { Build, Pipeline } from '../../mock/types'

const props = defineProps<{ b: Build }>()
const p = computed(() => pipelineById(props.b.pipelineId) as Pipeline)
const live = computed(() => buildLive(props.b))
// 冻结的 SNAPSHOT 快照被覆盖了：说明行后面加“快照已被覆盖”。只有制品库来源的执行会这样，说明行一定是
// “手动触发 · 制品库 <库名>”（TriggerSub 的第一种写法）；和静态页一样，它和后面的“ · ”是同一个文字节点，所以这里直接写出来
const drift = computed(() => !!snapshotDrift(props.b))
</script>

<template>
  <span class="bx-c1">
    <StChip :s="b.status" />
  </span>
  <div class="bx-c2" style="min-width:0">
    <div class="li-title">
      <a class="bx-id" :href="`#/builds/${b.id}`" data-kbd-open title="打开执行状态">#{{ b.id }}</a>
      <span class="ell" :title="p.name">{{ p.name }}</span>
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
      <Elapsed v-if="live" class="run-t" :since="b.createdAt" />
      <template v-else>{{ fmtDur(b.durationSec ?? 0) }}</template>
    </span>
  </div>
</template>
