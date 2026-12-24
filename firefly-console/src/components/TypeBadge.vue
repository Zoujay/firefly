<script setup lang="ts">
// 制品库类型标签（静态页的 typeBadge）
import type { RepoType } from '../api/artifact'

defineProps<{ t: RepoType }>()
</script>

<template>
  <span :class="'tb tb-' + t">{{ t }}</span>
</template>
