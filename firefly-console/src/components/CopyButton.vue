<script setup lang="ts">
// 带文字的复制按钮（静态页里 class="btn sm" data-copy 的按钮，比如命令行和部署输出旁边的“复制”）：
// 复制成功后显示“已复制”1.4 秒。和静态页一样，1.4 秒内再点一次，恢复时恢复成的是点击那一刻的样子
import { ref } from 'vue'
import { copyWithToast } from '../services/copy'
import Icon from './Icon.vue'

const props = defineProps<{ text: string }>()
const done = ref(false)
const shown = ref<'copy' | 'copied'>('copy')
async function onClick(e: MouseEvent) {
  e.preventDefault()
  if (!(await copyWithToast(props.text))) return
  done.value = true
  const old = shown.value
  shown.value = 'copied'
  setTimeout(() => { done.value = false; shown.value = old }, 1400)
}
</script>

<template>
  <button type="button" :class="['btn sm', { done }]" :data-copy="text" @click="onClick">
    <template v-if="shown === 'copied'"><Icon name="check" />已复制</template>
    <template v-else><Icon name="copy" />复制</template>
  </button>
</template>
