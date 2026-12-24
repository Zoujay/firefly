<script setup lang="ts">
// 阶段顺序（静态页的 stageFlow）：阶段之间画箭头，有几条任务链并行时注明
import type { PipelineDetail } from '../../api/pipeline'
import Icon from '../../components/Icon.vue'

defineProps<{ p: PipelineDetail }>()
</script>

<template>
  <div class="flow">
    <template v-for="(s, i) in p.stageConfigs" :key="s.id">
      <span v-if="i" class="flow-arr">
        <Icon name="arrowR" />
      </span>
      <span class="flow-st">
        <span class="mono">{{ s.name }}</span>
        <span v-if="s.jobs.length > 1" class="dim">{{ s.jobs.length }} 条并行</span>
      </span>
    </template>
  </div>
</template>
