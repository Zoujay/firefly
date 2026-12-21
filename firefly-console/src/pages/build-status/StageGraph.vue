<script setup lang="ts">
// 执行图（静态页的 stageGraphHtml）：按阶段数和最长的任务链估出横排需要的宽度，CSS 按卡片宽度决定横排还是竖叠
import { computed } from 'vue'
import Icon from '../../components/Icon.vue'
import { ST_ZH, attemptZh } from '../../mock/constants'
import { stageState } from '../../mock/derived'
import type { Build, Pipeline } from '../../mock/types'

const props = defineProps<{ b: Build; p: Pipeline; picked: string }>()
const emit = defineEmits<{ pick: [name: string] }>()

const SG_FITS = [400, 480, 560, 640, 720, 800, 880, 960, 1040]
const NODE = 184, LINK = 18, ARROW = 30, PAD = 26
const graph = computed(() => {
  const b = props.b
  let need = 0
  const stages = props.p.stageConfigs.map((s, si) => {
    const len = Math.max(...s.jobs.map((c) => c.length))
    const all = s.jobs.flat()
    need += PAD + len * NODE + (len - 1) * LINK
    return { s, si, len, done: all.filter((j) => b.jobs[j.name].status === 'SUCCESS').length, total: all.length, ...stageState(b, s) }
  })
  need += (stages.length - 1) * ARROW
  return { stages, fit: String(SG_FITS.find((x) => x >= need) || 'x') }
})
</script>

<template>
  <div class="sg" :data-fit="graph.fit" role="list" :aria-label="`执行图：${graph.stages.length} 个阶段`">
    <template v-for="g in graph.stages" :key="g.si">
      <div v-if="g.si" class="sg-arrow" aria-hidden="true"></div>
      <div
        class="sg-stage"
        role="listitem"
        :style="`--g:${g.len}`"
        :aria-label="`阶段 ${g.si + 1} ${g.s.name}：${ST_ZH[g.status]}，完成 ${g.done}/${g.total} 个任务`"
      >
        <div class="sg-head">
          <span :class="'sdot s-' + g.status"></span>
          <span>阶段 {{ g.si + 1 }}</span>
          <span v-if="g.s.jobs.length > 1" class="dim">· {{ g.s.jobs.length }} 条链并行</span>
          <span class="sg-cnt" title="已完成的任务 / 全部任务">{{ g.done }}/{{ g.total }}</span>
        </div>
        <div class="sg-name" :title="g.s.name">{{ g.s.name }}</div>
        <div class="sg-chains">
          <div v-for="(chain, ci) in g.s.jobs" :key="ci" class="sg-chain">
            <div class="sg-cl"><b>链 {{ String.fromCharCode(65 + ci) }}</b> · {{ chain.length > 1 ? `${chain.length} 个任务依次执行` : '1 个任务' }}</div>
            <div class="sg-nodes">
              <template v-for="(j, ji) in chain" :key="j.name">
                <span v-if="ji" class="sg-link" aria-hidden="true"></span>
                <button
                  type="button"
                  :class="['sg-job', { picked: picked === j.name }]"
                  :data-job="j.name"
                  :data-kbd-row="`job-${j.name}`"
                  data-kbd-open
                  :aria-pressed="picked === j.name"
                  :title="`${j.name} · ${j.pluginType} · ${ST_ZH[b.jobs[j.name].status]} · executionAttempt ${b.jobs[j.name].executionAttempt}（${attemptZh(b.jobs[j.name].executionAttempt)}）`"
                  @click="emit('pick', j.name)"
                >
                  <span :class="'jico s-' + b.jobs[j.name].status">
                    <Icon v-if="b.jobs[j.name].status === 'SUCCESS'" name="check" />
                    <Icon v-else-if="b.jobs[j.name].status === 'FAILURE'" name="x" />
                    <span v-else-if="b.jobs[j.name].status === 'RUNNING'" class="spin"></span>
                    <Icon v-else name="clock" />
                  </span>
                  <span class="sg-jn">{{ j.name }}</span>
                  <span class="sg-jm">
                    <span>{{ j.pluginType === 'VOLCANO_DEPLOY' ? '部署' : '文本' }}</span>
                    <span aria-hidden="true">·</span>
                    <span>{{ ST_ZH[b.jobs[j.name].status] }}</span>
                    <span :class="['sg-att', { re: !!b.jobs[j.name].executionAttempt }]">轮次 {{ b.jobs[j.name].executionAttempt }}</span>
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
