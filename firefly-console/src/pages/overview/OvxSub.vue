<script setup lang="ts">
// 问候下面那句话（#ovx-sub）：今天执行了几次、有没有失败值得先看一眼；每次刷新时按读到的数据重新整理（见 part.ts）
import ApiTag from '../../components/ApiTag.vue'
import { ovxSubText } from './ovx'
import { useOvxPart } from './part'

const { cur: text } = useOvxPart(ovxSubText)
</script>

<template>
  <p class="hello-sub" id="ovx-sub">
    <template v-for="t in [text]" :key="t">{{ t }} <ApiTag m="GET" path="/pipeline-builds/stats" note="今天（UTC+8）按执行现在的状态计数；失败的个数看每条流水线最近一次执行（GET /api/pipelines）" /></template>
  </p>
</template>
