<script setup lang="ts">
// 文件名（静态页的 fileNameHtml）：只在“上传名-”和“版本.扩展名”之间换行，一段名字内部不断开；放不下的那段末尾省略，悬停看全名
import { computed } from 'vue'
import { splitArtifactName } from '../lib/files'

const props = defineProps<{ name: string; uploadName?: string | null }>()
const segs = computed(() => splitArtifactName(props.name, props.uploadName))
</script>

<template>
  <span class="fname" :title="name">
    <template v-for="(s, i) in segs" :key="i">
      <wbr v-if="i > 0">
      <span class="fn-seg">{{ s }}</span>
    </template>
  </span>
</template>
