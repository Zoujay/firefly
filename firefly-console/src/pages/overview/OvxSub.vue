<script setup lang="ts">
// 问候下面那句话（#ovx-sub）：今天执行了几次、有没有失败值得先看一眼；随模拟执行更新（见 part.ts）
import NoApiTag from '../../components/NoApiTag.vue'
import { ovxSubText } from './ovx'
import { useOvxPart } from './part'

const { cur: text } = useOvxPart(ovxSubText)
</script>

<template>
  <p class="hello-sub" id="ovx-sub">
    <template v-for="t in [text]" :key="t">{{ t }} <NoApiTag tip="没有执行列表接口，执行也没有时间列：今天执行了几次、几次失败都是控制台自己记下的" /></template>
  </p>
</template>
