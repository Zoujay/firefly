<script setup lang="ts">
// 建议里“已经过了多久”：从这一轮开始运行的时刻（还在排队时从触发的时刻）算起，每秒更新；
// 两个时间都没有（v6 之前的旧执行）时显示“—”
import Elapsed from '../../components/Elapsed.vue'

defineProps<{ since: string | null }>()
</script>

<template>
  <Elapsed v-if="since" :since="since" />
  <template v-else>—</template>
</template>
