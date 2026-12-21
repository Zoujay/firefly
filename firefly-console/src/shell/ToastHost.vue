<script setup lang="ts">
// 右下角的提示（.toasts#toasts）：消息是 HTML，数据部分在调用 toast() 时已经用 esc() 转义
import Icon from '../components/Icon.vue'
import { toasts } from '../services/toast'
</script>

<template>
  <div class="toasts" id="toasts" role="status" aria-live="polite">
    <div v-for="t in toasts" :key="t.id" :class="['toast', t.kind, { out: t.out }]">
      <Icon :name="t.kind === 'bad' ? 'alert' : t.kind === 'info' ? 'info' : 'check'" />
      <span v-html="t.msg"></span>
    </div>
  </div>
</template>
