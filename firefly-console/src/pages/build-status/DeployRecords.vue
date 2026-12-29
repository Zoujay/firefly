<script setup lang="ts">
// 选中的部署任务每一轮一条部署记录（静态页的 deployRecordsHtml）：当前这一轮默认展开，旧的收起，只显示错误码和用时。
// 记录按 jobBuildId 认出是哪个任务的，当前这一轮在前（接口就是这个顺序）。
// 展开状态记在页面状态里（键是“jobId:轮次”），离开页面再回来、页面重画后都保持
import { computed } from 'vue'
import type { BuildDetail, DeployRecord, JobBuild } from '../../api/pipeline'
import Icon from '../../components/Icon.vue'
import StChip from '../../components/StChip.vue'
import { recordsOf } from '../../lib/builds'
import { attemptZh } from '../../lib/constants'
import { recStatus } from '../../lib/rec'
import DeployRecordBody from './DeployRecordBody.vue'
import DeployRecordSummary from './DeployRecordSummary.vue'
import type { BuildUi } from './state'

const props = defineProps<{ b: BuildDetail; j: JobBuild; ui: BuildUi }>()
const emit = defineEmits<{ raw: [att: number] }>()
const recs = computed(() => recordsOf(props.b, props.j.jobBuildId))
const key = (r: DeployRecord): string => `${props.j.jobId}:${r.executionAttempt}`
const isOpen = (r: DeployRecord, i: number): boolean => props.ui.open[key(r)] ?? i === 0
// 点记录的标题：展开或收起这一条，并记下来
function toggle(r: DeployRecord, i: number): void {
  props.ui.open[key(r)] = !isOpen(r, i)
}
</script>

<template>
  <div class="drec-list">
    <article
      v-for="(r, i) in recs"
      :key="key(r)"
      :class="['drec', { open: isOpen(r, i), cur: i === 0 }]"
      :data-rec="r.executionAttempt"
      :data-kbd-row="`rec-${j.jobId}-${r.executionAttempt}`"
    >
      <button
        type="button"
        class="drec-head"
        data-act="rec-toggle"
        data-kbd-open
        :data-att="r.executionAttempt"
        :aria-expanded="isOpen(r, i)"
        :aria-controls="`drec-${r.executionAttempt}`"
        @click="toggle(r, i)"
      >
        <span :class="'sdot s-' + recStatus(r)"></span>
        <span class="drec-t">{{ attemptZh(r.executionAttempt) }}</span>
        <span v-if="i === 0" class="pill">当前</span>
        <span class="drec-sum">
          <DeployRecordSummary :b="b" :r="r" />
        </span>
        <StChip :s="r.result || recStatus(r)" />
        <span class="drec-chev">
          <Icon name="chevD" />
        </span>
      </button>
      <div class="drec-body" :id="`drec-${r.executionAttempt}`">
        <DeployRecordBody :b="b" :r="r" @raw="(att) => emit('raw', att)" />
      </div>
    </article>
  </div>
</template>
