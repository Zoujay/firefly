<script setup lang="ts">
// 步骤导轨上的一步（静态页的 step(n, s, title, sub, body)）：左边的圆点、右边的卡片。
// 状态 s 由 refreshLive() 原地更新（类名、圆点、状态文字）；上传进行中前三步整块 inert，换制品库、改文件名或版本都不会影响这次上传
import Icon from '../../components/Icon.vue'
import { STATE_ZH, type StepState } from './controller'

defineProps<{ n: number; s: StepState; title: string; inert?: boolean }>()
</script>

<template>
  <li :class="['ux-step', s]" :data-step="n" :inert="inert">
    <span class="ux-dot" aria-hidden="true">
      <Icon v-if="s === 'done'" name="check" />
      <template v-else>{{ n }}</template>
    </span>
    <section class="card form-sec" :aria-label="`第 ${n} 步：${title}`">
      <div class="fs-head">
        <div style="min-width:0">
          <h2 class="fs-title">{{ title }}<span class="ux-state">{{ STATE_ZH[s] }}</span></h2>
          <p class="fs-sub">
            <slot name="sub" />
          </p>
        </div>
      </div>
      <div class="ux-sc">
        <slot />
      </div>
    </section>
  </li>
</template>
