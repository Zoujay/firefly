<script setup lang="ts">
// 给任务选插件（点击由页面按 data-act="plugin-set" 处理）：每个任务正好一个插件。
// 只能用在某种触发来源里的插件（部署到 ECS 只能用在触发来源为制品库的流水线里），来源不对时禁用并写明原因；
// 换触发来源时检查器整块重新创建，这里在创建时取一次
import Icon from '../../components/Icon.vue'
import { ORIGIN_ZH } from '../../lib/constants'
import { usePnx } from './ctx'
import { PNX_PLUGINS } from './pnx'

defineProps<{ si: number; ci: number; ji: number; labelledby: string }>()
const { F } = usePnx()
const origin = F.triggerOrigin
</script>

<template>
  <div class="pe-picker" role="group" :aria-labelledby="labelledby">
    <button
      v-for="p in PNX_PLUGINS"
      :key="p.type"
      type="button"
      class="pe-pick"
      data-act="plugin-set"
      :data-pt="p.type"
      :data-si="si"
      :data-ci="ci"
      :data-ji="ji"
      :disabled="!!p.origin && p.origin !== origin"
    >
      <span class="pe-pick-i"><Icon :name="p.icon" /></span>
      <span class="pe-pick-t">{{ p.title }}<code>{{ p.type }}</code></span>
      <span class="pe-pick-d">{{ p.desc }}</span>
      <span v-if="p.origin && p.origin !== origin" class="pe-pick-n">只能用在触发来源为「{{ ORIGIN_ZH[p.origin] }}」的流水线里</span>
    </button>
  </div>
</template>
