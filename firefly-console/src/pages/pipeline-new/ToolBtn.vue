<script setup lang="ts">
// 阶段和任务右上角的小按钮（静态页 stagesHtml 里的 tool）：上移、下移、删除。点击由页面按 data-act 处理
import Icon from '../../components/Icon.vue'
import type { IconName } from '../../lib/icons'

defineProps<{ act: string; icon: IconName; label: string; dis: boolean; si: number; ci?: number; ji?: number }>()
</script>

<template>
  <button
    type="button"
    class="btn icon sm ghost"
    :data-act="act"
    :data-si="si"
    :data-ci="ci"
    :data-ji="ji"
    :aria-label="label"
    :title="label"
    :disabled="dis"
  >
    <Icon :name="icon" />
  </button>
</template>
