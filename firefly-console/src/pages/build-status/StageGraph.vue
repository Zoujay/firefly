<script setup lang="ts">
// 执行图（静态页的 stageGraphHtml）：按阶段数和最长的任务链估出横排需要的宽度，CSS 按卡片宽度决定横排还是竖叠。
// 阶段和任务来自执行详情（stages[].chains，结构和顺序与流水线配置相同）：阶段的状态是服务端记下的，任务按 jobId 认
import { computed } from 'vue'
import type { BuildDetail } from '../../api/pipeline'
import Icon from '../../components/Icon.vue'
import { stageDone, stageTotal } from '../../lib/builds'
import { ST_ZH, attemptZh } from '../../lib/constants'

const props = defineProps<{ b: BuildDetail; picked: number | null }>()
const emit = defineEmits<{ pick: [jobId: number] }>()

const SG_FITS = [400, 480, 560, 640, 720, 800, 880, 960, 1040]
const NODE = 184, LINK = 18, ARROW = 30, PAD = 26
const graph = computed(() => {
  let need = 0
  const stages = props.b.stages.map((s, si) => {
    const len = Math.max(...s.chains.map((c) => c.length))
    need += PAD + len * NODE + (len - 1) * LINK
    return { s, si, len, done: stageDone(s), total: stageTotal(s) }
  })
  need += (stages.length - 1) * ARROW
  return { stages, fit: String(SG_FITS.find((x) => x >= need) || 'x') }
})
</script>

<template>
  <div class="sg" :data-fit="graph.fit" role="list" :aria-label="`执行图：${graph.stages.length} 个阶段`">
    <template v-for="g in graph.stages" :key="g.s.stageBuildId">
      <div v-if="g.si" class="sg-arrow" aria-hidden="true"></div>
      <div
        class="sg-stage"
        role="listitem"
        :style="`--g:${g.len}`"
        :aria-label="`阶段 ${g.si + 1} ${g.s.name}：${ST_ZH[g.s.status]}，完成 ${g.done}/${g.total} 个任务`"
      >
        <div class="sg-head">
          <span :class="'sdot s-' + g.s.status"></span>
          <span>阶段 {{ g.si + 1 }}</span>
          <span v-if="g.s.chains.length > 1" class="dim">· {{ g.s.chains.length }} 条链并行</span>
          <span class="sg-cnt" title="已完成的任务 / 全部任务">{{ g.done }}/{{ g.total }}</span>
        </div>
        <div class="sg-name" :title="g.s.name">{{ g.s.name }}</div>
        <div class="sg-chains">
          <div v-for="(chain, ci) in g.s.chains" :key="ci" class="sg-chain">
            <div class="sg-cl"><b>链 {{ String.fromCharCode(65 + ci) }}</b> · {{ chain.length > 1 ? `${chain.length} 个任务依次执行` : '1 个任务' }}</div>
            <div class="sg-nodes">
              <template v-for="(j, ji) in chain" :key="j.jobId">
                <span v-if="ji" class="sg-link" aria-hidden="true"></span>
                <button
                  type="button"
                  :class="['sg-job', { picked: picked === j.jobId }]"
                  :data-job="j.jobId"
                  :data-kbd-row="`job-${j.jobId}`"
                  data-kbd-open
                  :aria-pressed="picked === j.jobId"
                  :title="`${j.name} · ${j.pluginType} · ${ST_ZH[j.status]} · executionAttempt ${j.executionAttempt}（${attemptZh(j.executionAttempt)}）`"
                  @click="emit('pick', j.jobId)"
                >
                  <span :class="'jico s-' + j.status">
                    <Icon v-if="j.status === 'SUCCESS'" name="check" />
                    <Icon v-else-if="j.status === 'FAILURE'" name="x" />
                    <span v-else-if="j.status === 'RUNNING'" class="spin"></span>
                    <Icon v-else name="clock" />
                  </span>
                  <span class="sg-jn">{{ j.name }}</span>
                  <span class="sg-jm">
                    <span>{{ j.pluginType === 'VOLCANO_DEPLOY' ? '部署' : '文本' }}</span>
                    <span aria-hidden="true">·</span>
                    <span>{{ ST_ZH[j.status] }}</span>
                    <span :class="['sg-att', { re: !!j.executionAttempt }]">轮次 {{ j.executionAttempt }}</span>
                  </span>
                </button>
              </template>
            </div>
          </div>
        </div>
      </div>
    </template>
  </div>
</template>
