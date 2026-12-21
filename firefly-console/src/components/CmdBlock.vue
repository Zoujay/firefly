<script setup lang="ts">
// 深色的命令行块，右边一个复制按钮（静态页的 cmdBlock）
import CmdText from './CmdText.vue'
import CopyButton from './CopyButton.vue'

defineProps<{ text: string }>()
</script>

<template>
  <div class="cmd">
    <pre><span class="p">$ </span><CmdText :text="text" /></pre>
    <CopyButton :text="text" />
  </div>
</template>
