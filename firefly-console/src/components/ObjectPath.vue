<script setup lang="ts">
// 对象路径 bucket/库名/制品名：只在“/”后面换行（静态页的 objectPathHtml）；没有制品名时最后一段是“…”
import FileName from './FileName.vue'

defineProps<{ bucket: string; repoName: string; artifactName?: string | null }>()
</script>

<template>
  <span class="seg-b nobr">{{ bucket }}</span>/<wbr><span class="seg-r nobr">{{ repoName }}</span>/<wbr><span class="seg-a"><FileName v-if="artifactName" :name="artifactName" /><template v-else>…</template></span>
</template>
