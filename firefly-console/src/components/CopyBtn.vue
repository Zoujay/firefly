<script setup lang="ts">
// 只有图标的复制按钮（静态页的 copyBtn）：复制成功后变成对勾 1.4 秒，并提示“已复制到剪贴板”
import { ref } from 'vue'
import { copyWithToast } from '../services/copy'
import Icon from './Icon.vue'

const props = withDefaults(defineProps<{ text: string; label?: string }>(), { label: '复制' })
const done = ref(false)
async function onClick(e: MouseEvent) {
  e.preventDefault()
  if (await copyWithToast(props.text)) {
    done.value = true
    setTimeout(() => { done.value = false }, 1400)
  }
}
</script>

<template>
  <button
    type="button"
    :class="['cbtn', { done }]"
    :data-copy="text"
    :aria-label="label"
    :title="label"
    @click="onClick"
  >
    <Icon :name="done ? 'check' : 'copy'" />
  </button>
</template>
